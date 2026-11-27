package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.pipeline.AutomaticObservation
import com.cognitivefirewall.android.core.pipeline.FrameHandle
import com.cognitivefirewall.android.core.pipeline.ObservationKind
import com.cognitivefirewall.android.core.pipeline.ScanPipeline
import com.cognitivefirewall.android.core.pipeline.ScreenFlags
import com.cognitivefirewall.android.core.pipeline.TextRead
import com.cognitivefirewall.android.core.pipeline.TextSupplier
import com.cognitivefirewall.android.platform.capture.IntRect
import com.cognitivefirewall.android.platform.capture.ShotApi
import com.cognitivefirewall.android.platform.capture.ShotRequest
import com.cognitivefirewall.android.platform.capture.WindowShotCapture
import com.cognitivefirewall.android.platform.capture.WindowShotPlanner
import java.security.MessageDigest
import java.util.Base64

/*
 * The reading companion's observation source: on every window sample it is given (the
 * event-driven, dwell-aligned reads scheduled by ReadCadence) it picks the ONE dominant item of the permitted foreground app and hands the ScanCoordinator an
 * observation that carries NO content — only metadata, an opaque salted item key and a lazy accessor:
 *   - an image / video region with little accessible text ⇒ an `android_ocr` window-screenshot item whose
 *     [com.cognitivefirewall.android.platform.capture.WindowShotFrame] captures exactly that window only when the
 *     coordinator invokes OCR (after its dwell and re-checks);
 *   - otherwise ⇒ an `accessibility_text` item whose TextSupplier performs the guarded node read only when the
 *     coordinator reaches step 4.
 * Before anything (even a structure read): Global A, an ACTIVE accessibility session, gates open, an analysis engine
 * (none in this build: so nothing is read), and a FRESH `scan` decision for the verified package. The item key is a salted hash of node
 * STRUCTURE (quantized bounds + text lengths, never text) of the ON-SCREEN nodes only (ScreenTextWalk:
 * also when off-screen web nodes are reported visibleToUser = true, as Chromium's source says (JVM-modelled);
 * within a web page's main / article scope), so scrolling or new content yields a new item and the coordinator's dwell
 * restarts. No screenshot region on or over web content: web nodes are never candidates, and a native region
 * that overlaps a web node or the visible bounds of any web content on screen ([StructureRead.webAreas]) is not taken
 * (the structure omits excluded and out-of-scope web nodes, a sticky nav or an ad over an image, so the sparse-region
 * test could not see them); a native image next to a WebView banner still is. The text read re-derives the item key
 * from the same root first ([readItemText]): another screen of the same app is never judged without its own dwell.
 * Thread-confined to the service's reader thread (CfAccessibilityService: reads are
 * event-driven and scheduled by [ReadCadence], off the main thread); [currentItemKey] and [anchorFor] may be read from
 * the main thread (overlay chip). JVM-tested with fakes.
 */

/** Salted, non-reversible item identities (memory only; a random per-connection salt in production). */
class ItemKeys(private val salt: () -> String) {
    private val regions = RegionKeys(salt)

    fun region(packageName: String, region: MediaRegion): String = regions.keyFor(packageName, region)

    /**
     * Text item: package + window + the quantized layout of the on-screen nodes that show text (lengths only), plus
     * each web node's document position ([RegionNode.webPosition]: a hash of its child-index path; never content).
     */
    fun text(packageName: String, windowId: Int, nodes: List<RegionNode>, quantumPx: Int = 16): String {
        val md = MessageDigest.getInstance("SHA-256")
        fun put(s: String) {
            md.update(s.toByteArray(Charsets.UTF_8))
            md.update(0)
        }
        put(salt())
        put("text")
        put(packageName)
        put(windowId.toString())
        for (n in nodes) {
            if (!n.visibleToUser || n.textChars <= 0) continue
            val b = n.bounds
            val position = if (n.webPosition >= 0) ",#${n.webPosition}" else "" // web nodes only
            put("${Math.floorDiv(b.left, quantumPx)},${Math.floorDiv(b.top, quantumPx)},${Math.floorDiv(b.right, quantumPx)},${Math.floorDiv(b.bottom, quantumPx)},${n.textChars}$position")
        }
        return "ti_" + Base64.getUrlEncoder().withoutPadding().encodeToString(md.digest().copyOf(16))
    }

    /** Caption surface: package underneath + caption window id. */
    fun caption(appId: String, captionWindowId: Int): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (part in listOf(salt(), "caption", appId, captionWindowId.toString())) {
            md.update(part.toByteArray(Charsets.UTF_8))
            md.update(0)
        }
        return "cs_" + Base64.getUrlEncoder().withoutPadding().encodeToString(md.digest().copyOf(16))
    }
}

/**
 * The text item the coordinator's lazy read must still find: the package, the window and the item key the
 * companion submitted. Metadata only; the key is salted and opaque.
 */
data class TextItemRef(val packageName: String, val windowId: Int, val itemKey: String)

/**
 * The text read of a qualified text item on ONE root (a supplier bound only to the package would let a scroll or
 * another screen B of the same app between the sample that qualified the item and this read have B's text judged
 * without B's own dwell). The structure walk runs first on the same root and gives the item key again, exactly as the
 * companion computed it ([structureNodes] kept nodes, [ItemKeys.text]); when the root's window or that key differs from
 * [item], nothing is read ([TextRead.Stale]: no [ScreenNodes.text] call). Else the text walk on that root. Every node either
 * walk fetched is [release]d (the root is the caller's). Pure; JVM-tested.
 */
fun <N> readItemText(
    root: N,
    rootWindowId: Int,
    nodes: ScreenNodes<N>,
    item: TextItemRef,
    keys: ItemKeys,
    release: (N) -> Unit,
    maxDepth: Int = ScreenTextWalk.MAX_DEPTH,
    structureNodes: Int = STRUCTURE_MAX_NODES,
    maxNodes: Int = TEXT_MAX_NODES,
    maxChars: Int,
    enrich: ((ScreenWalk<N>, String?) -> TextRead)? = null,
    /** Write "[image]" / "[images:N]" / "[video]" where media is on screen (the reading flow's text; MediaMarks). */
    mediaMarks: Boolean = true,
): TextRead {
    if (rootWindowId != item.windowId) return TextRead.Stale
    val structure = ScreenTextWalk.walk(root, nodes, ScreenTextWalk.Mode.STRUCTURE, maxDepth = maxDepth)
    val key = try {
        keys.text(item.packageName, rootWindowId, regionNodesOf(structure, nodes, structureNodes))
    } finally {
        structure.fetched.forEach(release)
    }
    if (key != item.itemKey) return TextRead.Stale
    val walk = ScreenTextWalk.walk(root, nodes, ScreenTextWalk.Mode.TEXT, maxDepth = maxDepth)
    try {
        // Images and videos on screen become the training data's placeholders at their place (MediaMarks).
        val rootBounds = IntArray(4).also { nodes.boundsInScreen(root, it) }
        val text = ScreenTextWalk.joinText(walk, nodes, maxNodes, maxChars,
            mediaMinSidePx = if (mediaMarks) MediaMarks.minSideFor(rootBounds[2] - rootBounds[0]) else 0)
        return enrich?.invoke(walk, text) ?: TextRead.Text(text)
    } finally {
        walk.fetched.forEach(release)
    }
}

/** Kept nodes of the structure read (RegionNodeExtractor, and the item key's re-check in [readItemText]). */
const val STRUCTURE_MAX_NODES: Int = 400

/** Kept nodes the text read examines (VisibleTextExtractor). */
const val TEXT_MAX_NODES: Int = 400

/** Where an item is on screen (for an overlay chip) and what a chip must never cover. Metadata only. */
data class ItemAnchor(val packageName: String, val windowId: Int, val content: IntRect, val window: IntRect, val avoid: List<IntRect>)

enum class ReadingStep { PRECONDITION, NOT_SCAN, THROTTLED, NO_TARGET_WINDOW, NO_STRUCTURE, NO_TEXT, TEXT_ITEM, OCR_ITEM }

class ReadingCompanion(
    private val sdkInt: Int,
    private val windowShotsEnabled: () -> Boolean,
    private val snapshot: () -> ProtectionSnapshot,
    private val gates: () -> ProtectionGates,
    private val pipeline: ScanPipeline,
    private val decide: (ForegroundObservation) -> ForegroundDecision,
    /** Guarded structure read (NodeReadGuard) of the package's active window; null when refused. */
    private val readStructure: (expectedPackage: String) -> StructureRead?,
    /** Lazy guarded text read (NodeReadGuard) of the package's active window, only while it is still [TextItemRef]. */
    private val textFor: (TextItemRef) -> TextSupplier,
    private val keys: ItemKeys,
    /** Builds the lazy frame of a window screenshot (WindowShotFrame over [WindowShotCapture]); null = none. */
    private val frameFor: ((ShotRequest) -> FrameHandle?)?,
    private val monoNowMs: () -> Long,
    private val allowDisplayCrop: Boolean = WindowShotPlanner.DISPLAY_CROP_DEFAULT,
    /** Text outside the media region above which the text item is preferred (starting parameter, UNVERIFIED). */
    private val textPreferredChars: Int = TEXT_PREFERRED_CHARS,
    /** Backstop: at most one structure read per this interval (ReadCadence schedules reads; production passes 250 ms). */
    private val continuousVideoEnabled: () -> Boolean = { false },
    private val minSampleIntervalMs: Long = MIN_SAMPLE_INTERVAL_MS,
) {
    private var lastScanPackage: String? = null
    private var lastReadAt: Long? = null
    private val anchors = object : LinkedHashMap<String, ItemAnchor>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ItemAnchor>?): Boolean = size > MAX_ANCHORS
    }

    /** Whether the preconditions held and the last sample was `scan` (diagnostics; reads are scheduled by [ReadCadence]). */
    @Volatile
    var wantsTicks: Boolean = false
        private set

    /** The item key submitted for the latest sample (null when none): overlay chips of any other item are removed. */
    @Volatile
    var currentItemKey: String? = null
        private set

    /** Any thread (the overlay chip asks from the main thread while reads run on the reader thread). */
    fun anchorFor(itemKey: String): ItemAnchor? = synchronized(anchors) { anchors[itemKey] }

    private fun putAnchor(itemKey: String, anchor: ItemAnchor) {
        synchronized(anchors) { anchors[itemKey] = anchor }
    }

    private fun ready(): Boolean {
        val s = snapshot()
        return WindowShotPlanner.isAccessibilitySession(s) && gates().canAutoAnalyze && pipeline.automaticAnalysisAvailable
    }

    private fun shotsUsable(): Boolean =
        frameFor != null && windowShotsEnabled() && ShotApi.of(sdkInt) != ShotApi.NONE && WindowShotPlanner.supported(sdkInt, allowDisplayCrop) && pipeline.wantsFrames()

    /** Nothing can use samples right now: forget per-app stability and stop ticking. */
    fun reset() {
        lastScanPackage = null
        lastReadAt = null
        wantsTicks = false
        currentItemKey = null
    }

    fun clear() {
        reset()
        synchronized(anchors) { anchors.clear() }
    }

    fun onSample(ws: WindowsSample): ReadingStep {
        if (!ready()) {
            reset()
            return ReadingStep.PRECONDITION
        }
        val d = decide(ws.observation)
        val pkg = d.appId
        if (d.action != ForegroundAction.SCAN || pkg == null) {
            reset()
            return ReadingStep.NOT_SCAN
        }
        wantsTicks = true
        val now = monoNowMs()
        val last = lastReadAt
        if (last != null && now >= last && now - last < minSampleIntervalMs && lastScanPackage == pkg) return ReadingStep.THROTTLED
        lastReadAt = now
        val stable = lastScanPackage == pkg
        lastScanPackage = pkg
        val target = WindowShotCapture.targetWindow(ws.windows, pkg)
        val bounds = target?.bounds
        if (target == null || bounds == null || bounds.isEmpty) {
            currentItemKey = null
            return ReadingStep.NO_TARGET_WINDOW
        }
        val structure = readStructure(pkg) ?: run {
            currentItemKey = null
            return ReadingStep.NO_STRUCTURE
        }
        val nodes = structure.nodes
        val s = snapshot()
        val screen = ScreenFlags(
            interactive = s.screen.interactive,
            locked = s.screen.locked,
            foregroundStable = stable,
            offscreenPreload = false,
            secureOrBlackFrame = false,
            overlayOrShadeVisible = !ws.observation.otherWindowTypes.isNullOrEmpty(),
        )
        val avoid = nodes.filter { it.visibleToUser && it.editable }.mapNotNull { it.bounds.intersect(bounds) }
        val totalText = nodes.sumOf { if (it.visibleToUser) it.textChars else 0 }
        // No OCR region on or over web content. Web nodes are never candidates, and a native region over a web
        // node or over the visible bounds of any web content is not taken: web pixels may be there although the structure
        // keeps no web node (excluded or out of scope). A native image next to a WebView banner still is.
        val region = SparseRegionFinder.find(nodes.filter { !it.web }, bounds)
            ?.takeIf { r -> structure.webAreas.none { it.intersects(r.bounds) } && nodes.none { it.web && it.bounds.intersects(r.bounds) } }
        if (region != null && totalText - region.textChars < textPreferredChars && shotsUsable() &&
            !(continuousVideoEnabled() && nodes.any { !it.web && com.cognitivefirewall.android.platform.subtitle.VideoSurfaces.looksLikeVideo(it.className) && it.bounds.intersects(region.bounds) })) {
            val key = keys.region(pkg, region)
            val frame = frameFor?.invoke(ShotRequest(pkg, target.windowId, bounds, region.bounds, s.session.epoch,
                video = nodes.any { !it.web && it.visibleToUser &&
                    com.cognitivefirewall.android.platform.subtitle.VideoSurfaces.looksLikeVideo(it.className) &&
                    it.bounds.intersect(region.bounds)?.area == region.bounds.area },
                uiBounds = nodes.filter { it.visibleToUser && it.textChars > 0 && !it.editable &&
                    !com.cognitivefirewall.android.platform.subtitle.CaptionNodes.isCaptionNode(it.className, it.viewId) &&
                    it.bounds.area <= region.bounds.area * 0.15 && it.bounds.height <= region.bounds.height * 0.15 }
                    .map { it.bounds }))
            if (frame != null) {
                putAnchor(key, ItemAnchor(pkg, target.windowId, region.bounds, bounds, avoid))
                currentItemKey = key
                pipeline.submitAutomatic(
                    AutomaticObservation(
                        kind = ObservationKind.OCR_FRAME,
                        source = ContentSource.ANDROID_OCR,
                        appIdVerified = pkg,
                        windowInfo = ws.observation,
                        windowId = target.windowId,
                        itemKey = key,
                        visibleFraction = region.visibleFraction,
                        screen = screen,
                        frame = frame,
                        epoch = s.session.epoch,
                        at = now,
                    ),
                )
                return ReadingStep.OCR_ITEM
            }
        }
        if (totalText <= 0) {
            currentItemKey = null
            return ReadingStep.NO_TEXT
        }
        val key = keys.text(pkg, target.windowId, nodes)
        val content = nodes.filter { it.visibleToUser && it.textChars > 0 }
            .mapNotNull { it.bounds.intersect(bounds) }
            .reduceOrNull { a, b -> IntRect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }
            ?: bounds
        putAnchor(key, ItemAnchor(pkg, target.windowId, content, bounds, avoid))
        currentItemKey = key
        pipeline.submitAutomatic(
            AutomaticObservation(
                kind = ObservationKind.ACCESSIBILITY_TEXT,
                source = ContentSource.ANDROID_ACCESSIBILITY,
                appIdVerified = pkg,
                windowInfo = ws.observation,
                itemKey = key,
                windowId = target.windowId,
                // The guarded read takes only the on-screen nodes of the active window (ScreenTextWalk).
                visibleFraction = 1.0,
                screen = screen,
                text = textFor(TextItemRef(pkg, target.windowId, key)),
                epoch = s.session.epoch,
                at = now,
            ),
        )
        return ReadingStep.TEXT_ITEM
    }

    companion object {
        const val TEXT_PREFERRED_CHARS: Int = 80
        const val MIN_SAMPLE_INTERVAL_MS: Long = 500
        private const val MAX_ANCHORS = 16
    }
}

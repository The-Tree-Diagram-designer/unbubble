package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.gating.FictionBlocklist

import com.cognitivefirewall.android.platform.subtitle.*
import com.cognitivefirewall.android.platform.capture.IntRect
import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS
import com.cognitivefirewall.android.core.pipeline.TextRead
import com.cognitivefirewall.android.platform.experiment.ReadingTraceBinding

/*
 * THE ONLY FILE that retrieves accessibility node CONTENT (NodeAccessSourceAuditTest enforces it).
 * Everything here is reachable only through NodeReadGuard.readIfPermitted (the scope-aware foreground
 * decision said `scan` for the verified foreground package at that instant) or, for the live-caption
 * experiment, CaptionReadGuard.readIfPermitted. Never call these APIs
 * anywhere else; never call AccessibilityEvent.getSource(). ScreenTextWalk.kt holds the pure on-screen rule
 * and touches nodes only through [AndroidScreenNodes] below, during these guarded reads.
 */

/** [NodeAccess] over the live service. Constructed by CfAccessibilityService and given only to the guard. */
internal class ServiceNodeAccess(private val service: AccessibilityService) : NodeAccess<AccessibilityNodeInfo> {
    override fun activeWindowRoot(): AccessibilityNodeInfo? = try {
        service.rootInActiveWindow
    } catch (_: RuntimeException) {
        null
    }

    override fun packageOf(node: AccessibilityNodeInfo): String? = node.packageName?.toString()

    override fun release(node: AccessibilityNodeInfo) = recycleCompat(node)
}

/**
 * [ScreenNodes] over live AccessibilityNodeInfo (ScreenTextWalk.kt). Used only by the two extractors
 * below, inside NodeReadGuard.readIfPermitted. Reads Chromium's Bundle extras `AccessibilityNodeInfo.offscreen` and
 * `AccessibilityNodeInfo.chromeRole` (absent on native views). Never reads contentDescription.
 */
internal object AndroidScreenNodes : ScreenNodes<AccessibilityNodeInfo> {
    const val EXTRA_OFFSCREEN = "AccessibilityNodeInfo.offscreen"
    const val EXTRA_CHROME_ROLE = "AccessibilityNodeInfo.chromeRole"
    private val rect = ThreadLocal.withInitial { Rect() }

    override fun visibleToUser(node: AccessibilityNodeInfo): Boolean = node.isVisibleToUser

    override fun passwordField(node: AccessibilityNodeInfo): Boolean = node.isPassword

    override fun editableField(node: AccessibilityNodeInfo): Boolean = node.isEditable

    override fun boundsInScreen(node: AccessibilityNodeInfo, out: IntArray) {
        val r = rect.get()!!
        node.getBoundsInScreen(r)
        out[0] = r.left
        out[1] = r.top
        out[2] = r.right
        out[3] = r.bottom
    }

    override fun offscreen(node: AccessibilityNodeInfo): Boolean = try {
        node.extras?.getBoolean(EXTRA_OFFSCREEN, false) == true
    } catch (_: RuntimeException) {
        false
    }

    override fun chromeRole(node: AccessibilityNodeInfo): String? = try {
        node.extras?.getCharSequence(EXTRA_CHROME_ROLE)?.toString()?.takeIf { it.isNotEmpty() }
    } catch (_: RuntimeException) {
        null
    }

    override fun viewId(node: AccessibilityNodeInfo): String? = node.viewIdResourceName

    override fun className(node: AccessibilityNodeInfo): String? = node.className?.toString()

    override fun childCount(node: AccessibilityNodeInfo): Int = node.childCount

    override fun childAt(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? = try {
        node.getChild(index)
    } catch (_: RuntimeException) {
        null
    }

    override fun textLength(node: AccessibilityNodeInfo): Int = node.text?.length ?: 0

    override fun text(node: AccessibilityNodeInfo): CharSequence? = node.text
}

/**
 * Bounded extraction of the ON-SCREEN, non-editable, non-password text below a root (ScreenTextWalk.kt, TEXT mode):
 * never reads edit fields (what the user types), password fields, invisible nodes or off-screen nodes (also off-screen
 * web nodes reported visibleToUser = true, as Chromium's source says, modelled in JVM tests; on API 37 /
 * WebView 145 they came as visibleToUser = false while a system bar was listed above the app), nor web
 * navigation / aside / page header / footer / comment / ad regions; on a web page with a main landmark only the text
 * inside main (else inside on-screen articles), scoped per document (iframes separately). Content descriptions are
 * not read. The returned text is UNREDACTED and must go straight into the pipeline's redaction step:
 * it is never logged, stored or sent as is.
 * Invoked only by the ScanCoordinator via the reading companion's TextSupplier, at step 4, after its gates and
 * dwell, and only for the item that qualified: on the same root the structure is read first and the item key derived
 * again ([readItemText]); another window or another key (the app scrolled or opened another screen) reads nothing
 * ([TextRead.Stale]). Device behavior is UNVERIFIED.
 */
internal object VisibleTextExtractor {
    private val MAX_CHARS = MAX_ENVELOPE_TEXT_CHARS * 2

    fun extract(root: AccessibilityNodeInfo, item: TextItemRef, keys: ItemKeys): TextRead {
        // Reuse the same-root stale check before touching any text.
        return readItemText(root, root.windowId, AndroidScreenNodes, item, keys, ::recycleCompat,
            maxDepth = NodeTraversalBudget.MAX_DEPTH, maxChars = MAX_CHARS,
            enrich = { walk, text -> articleText(root, TextRead.Text(text), walk) })
    }

    private fun articleText(root: AccessibilityNodeInfo, reading: TextRead.Text, walk: ScreenWalk<AccessibilityNodeInfo>): TextRead {
        ReadingTraceBinding.diagnostic(7, 0)
        val owned = ArrayList<AccessibilityNodeInfo>()
        try {
            val kept = walk.kept
            var truncated = reading.value.orEmpty().length >= MAX_CHARS || walk.stats.fetchBudgetHit || walk.stats.admittedCapHit
            val all = listOf(root) + walk.fetched
            // A private/incognito surface never forms a session. Do not infer from the article's prose.
            val privateSurface = all.any { n ->
                val id = n.viewIdResourceName.orEmpty().lowercase()
                id.contains("incognito") || id.contains("private_browsing")
            }
            if (privateSurface) {
                ReadingTraceBinding.diagnostic(7, 1)
                return TextRead.Blocked
            }
            // Novels are never analysed: a browser page on a fiction site (by its address bar) reads nothing.
            // The host goes on to the reading flow (its own URL layer); memory only, never stored or logged.
            val host = try { BrowserAddress.hostOf(all.asSequence().map { it.viewIdResourceName to it.text }) } catch (_: RuntimeException) { null }
            val fictionSite = try { host?.let { FictionBlocklist.bundled.siteMatch(it) } != null } catch (_: RuntimeException) { true }
            if (fictionSite) {
                ReadingTraceBinding.diagnostic(7, 6)
                return TextRead.Blocked
            }
            val web = kept.any { it.inMain || it.inArticle }
            // A browser's omnibox is outside the scoped article. Native editable screens remain per-screen only.
            if (!web && all.any { it.isVisibleToUser && (it.isEditable || it.isPassword) }) {
                ReadingTraceBinding.diagnostic(7, 2)
                return reading
            }
            val titleNode = all.firstOrNull { AndroidScreenNodes.chromeRole(it)?.lowercase() == "rootwebarea" }
            val heading = kept.firstOrNull { it.node.isHeading && it.ownText }
            val title = (titleNode?.text ?: heading?.node?.text)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.take(400)
            ReadingTraceBinding.diagnostic(8, if (title == null) 0 else 1)
            // Native articles require an article heading plus a vertical content container, or its continuation.
            // Native chat/feed lists are deliberately not inferred to be articles.
            val scroller = all.filter { n ->
                val cls = n.className?.toString().orEmpty()
                val r = Rect().also { n.getBoundsInScreen(it) }
                cls.endsWith("ScrollView") || cls.endsWith("ListView") || cls.endsWith("RecyclerView") ||
                    (n.isScrollable && (web || (n.collectionInfo != null && r.height() >= r.width() / 2)))
            }.maxByOrNull { n -> val r = Rect(); n.getBoundsInScreen(r); r.width().toLong() * r.height() }
                ?: run { ReadingTraceBinding.diagnostic(7, 3); return reading }
            val bounds = Rect().also { scroller.getBoundsInScreen(it) }
            // The same media placeholders as the whole-screen text (MediaMarks), sized against the window.
            val mediaSide = MediaMarks.minSideFor(Rect().also { root.getBoundsInScreen(it) }.width())
            val container = scroller.className.toString() + ":" + scroller.viewIdResourceName.orEmpty()
            val forward = scroller.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
                it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id }
            if (!web) {
                // The testbed C8ProbeService's row unwrapping and last-body/clickable-row criterion, on the guarded path.
                fun children(n: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
                    (0 until minOf(n.childCount, 80)).mapNotNull { AndroidScreenNodes.childAt(n, it)?.also(owned::add) }
                        .filter { n2 -> val r = Rect(); n2.getBoundsInScreen(r); n2.isVisibleToUser && Rect.intersects(r, bounds) }
                var rows = children(scroller)
                repeat(3) {
                    if (rows.size == 1 && rows[0].childCount > 1 && AndroidScreenNodes.textLength(rows[0]) == 0 && !rows[0].isClickable)
                        rows = children(rows[0])
                }
                rows = rows.sortedBy { row -> Rect().also { row.getBoundsInScreen(it) }.top }
                val texts = ArrayList<String>()
                var rowBudget = 512
                val features = rows.map { row ->
                    val rw = ScreenTextWalk.walk(row, AndroidScreenNodes, ScreenTextWalk.Mode.TEXT,
                        maxFetches = minOf(32, rowBudget), maxDepth = 4, maxAdmitted = 32)
                    rowBudget = (rowBudget - rw.stats.fetches).coerceAtLeast(0)
                    truncated = truncated || rw.stats.fetchBudgetHit || rw.stats.admittedCapHit
                    try {
                        // The root walk owns visibility and scope. A row at the viewport edge cannot expose new nodes.
                        val scoped = ScreenWalk(rw.kept.filter { n -> kept.any { it.node == n.node } }, rw.fetched, rw.stats)
                        val text = ScreenTextWalk.joinText(scoped, AndroidScreenNodes, 32, MAX_CHARS, mediaMinSidePx = mediaSide).orEmpty()
                        texts += text
                        val r = Rect().also { row.getBoundsInScreen(it) }
                        com.cognitivefirewall.android.core.pipeline.ArticleRow(text.length,
                            row.isHeading || scoped.kept.any { it.node.isHeading },
                            row.isClickable || scoped.kept.any { it.node.isClickable }, r.bottom <= bounds.bottom)
                    } finally { rw.fetched.forEach(::recycleCompat) }
                }
                val end = com.cognitivefirewall.android.core.pipeline.detectArticleEnd(features, forward)
                val body = if (end.confirmed) texts.take(end.bodyEnd + 1).joinToString("\n") else texts.joinToString("\n")
                ReadingTraceBinding.diagnostic(7, 4)
                ReadingTraceBinding.diagnostic(9, body.length.toLong())
                ReadingTraceBinding.diagnostic(10, if (end.confirmed) 1 else 0)
                val more = com.cognitivefirewall.android.core.gating.hasFoldMarker(reading.value.orEmpty())
                return TextRead.Text(body, com.cognitivefirewall.android.core.pipeline.ArticleScreen(title, container, false,
                    end.confirmed && !more, more, end.confirmed, truncated, host))
            }
            val last = kept.lastOrNull { it.ownText && AndroidScreenNodes.textLength(it.node) >= 40 }
            ReadingTraceBinding.diagnostic(7, 5)
            val end = !forward && last != null && last.bottom <= bounds.bottom
            val more = com.cognitivefirewall.android.core.gating.hasFoldMarker(reading.value.orEmpty())
            return TextRead.Text(reading.value, com.cognitivefirewall.android.core.pipeline.ArticleScreen(title, container, true,
                end && !more, more, end, truncated, host))
        } finally {
            owned.forEach(::recycleCompat)
        }
    }

}

/**
 * Bounds on one guarded tree walk (battery): every getChild beyond the OS prefetch is a binder call,
 * so a walk stops descending past [MAX_DEPTH] and makes at most [MAX_FETCHES] getChild calls (plus at most
 * [ScreenTextWalk.LANDMARK_PROBE_FETCHES] for the role-only landmark probe) and collects at most [MAX_ADMITTED] on-screen
 * nodes; off-screen web subtrees are never descended for text, wide web containers are entered by a binary search and
 * left after a run of children below the screen. Deterministic (no time budget), so the same
 * screen always yields the same structure and item key.
 */
internal object NodeTraversalBudget {
    const val MAX_DEPTH: Int = ScreenTextWalk.MAX_DEPTH
    const val MAX_FETCHES: Int = ScreenTextWalk.MAX_FETCHES
    const val MAX_ADMITTED: Int = ScreenTextWalk.MAX_ADMITTED
}

/**
 * Bounded STRUCTURE of the on-screen tree below a root (ScreenTextWalk.kt, STRUCTURE mode), for the item key and the
 * window-screenshot dwell decision (MediaRegions.kt): bounds, class name, view id and the LENGTH of each node's text.
 * No text is kept or returned; password and editable nodes report 0 and their text is never touched. The same
 * on-screen rule and web main / article scope as the text read (plus, with 0 chars, the input fields inside excluded
 * web regions, which the overlay chip must not cover), so the item key changes as the user scrolls a web page; plus the
 * visible bounds of each web content on screen ([StructureRead.webAreas]: no window-screenshot region over web
 * content). Reachable only through NodeReadGuard.readIfPermitted (scan decided for the verified package at that instant).
 */
internal object RegionNodeExtractor {
    fun extract(root: AccessibilityNodeInfo): StructureRead {
        val walk = ScreenTextWalk.walk(root, AndroidScreenNodes, ScreenTextWalk.Mode.STRUCTURE, maxDepth = NodeTraversalBudget.MAX_DEPTH)
        try {
            return structureReadOf(walk, AndroidScreenNodes, STRUCTURE_MAX_NODES)
        } finally {
            walk.fetched.forEach(::recycleCompat) // the root is released by the guard
        }
    }
}

/**
 * [CaptionNodeAccess] over the live service: the root of ONE listed window by id (the caption window that
 * LiveCaptionPolicy selected). Handed only to CaptionReadGuard.
 */
internal class ServiceCaptionNodeAccess(private val service: AccessibilityService) : CaptionNodeAccess<AccessibilityNodeInfo> {
    override fun windowRoot(windowId: Int): AccessibilityNodeInfo? = try {
        service.windows.orEmpty().firstOrNull { it.id == windowId }?.root
    } catch (_: RuntimeException) {
        null
    }

    override fun packageOf(node: AccessibilityNodeInfo): String? = node.packageName?.toString()

    override fun release(node: AccessibilityNodeInfo) = recycleCompat(node)
}

/**
 * Visible, non-editable text of a caption window, bounded ([LiveCaptionPolicy.MAX_CAPTION_CHARS]).
 * UNREDACTED: goes straight into the pipeline's redaction step via a TextSupplier; never logged or stored.
 * The node structure of real caption windows is UNVERIFIED (no device).
 */
internal object CaptionTextExtractor {
    private const val MAX_NODES = 64

    fun extract(root: AccessibilityNodeInfo): String? {
        val out = StringBuilder()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        val owned = ArrayList<AccessibilityNodeInfo>()
        var visited = 0
        stack.addLast(root)
        try {
            while (stack.isNotEmpty() && visited < MAX_NODES && out.length < LiveCaptionPolicy.MAX_CAPTION_CHARS) {
                val node = stack.removeLast()
                visited++
                if (!node.isVisibleToUser || node.isPassword || node.isEditable) continue
                val text = node.text
                if (!text.isNullOrBlank()) {
                    if (out.isNotEmpty()) out.append('\n')
                    out.append(text, 0, minOf(text.length, LiveCaptionPolicy.MAX_CAPTION_CHARS - out.length))
                }
                for (i in node.childCount - 1 downTo 0) {
                    val child = try {
                        node.getChild(i)
                    } catch (_: RuntimeException) {
                        null
                    } ?: continue
                    owned += child
                    stack.addLast(child)
                }
            }
        } finally {
            owned.forEach(::recycleCompat)
        }
        return out.toString().ifBlank { null }
    }
}

/** recycle() is a no-op (deprecated) from API 33; below it, nodes must be recycled. */
internal fun recycleCompat(node: AccessibilityNodeInfo) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        @Suppress("DEPRECATION")
        try {
            node.recycle()
        } catch (_: IllegalStateException) {
            // already recycled
        }
    }
}

/*
 * Shared subtitle capture: structural video cues of the active window, read through the product's guard
 * (ServiceExperimentHost.readNodes → NodeReadGuard). Only class names, bounds, text LENGTHS and keyword booleans of
 * content descriptions / view ids are looked at; no text is kept or returned. Bounded: at most [MAX_NODES] nodes.
 */
internal object NodeCues {
    private const val MAX_NODES = 600
    private const val MAX_DEPTH = 40
    private val VIDEO_CLASS = listOf("SurfaceView", "TextureView", "VideoView", "PlayerView", "VideoSurface")
    private val VIDEO_WORDS = Regex("(?i)video|player|视频|播放器|影片")
    private val CONTROL_WORDS = Regex("(?i)\\bplay\\b|pause|seek|scrub|full ?screen|播放|暂停|进度|全屏")

    class Raw(val videoClassNode: Boolean, val videoDescription: Boolean, val playbackControls: Boolean, val largeImage: Boolean, val textChars: Int)

    fun read(root: AccessibilityNodeInfo, window: IntRect): Raw {
        val minVideo = window.area * 0.12
        val minImage = window.area * 0.20
        var videoClass = false
        var videoDesc = false
        var controls = false
        var largeImage = false
        var chars = 0
        var visited = 0
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        val r = Rect()
        val fetched = ArrayList<AccessibilityNodeInfo>()
        try {
            while (queue.isNotEmpty() && visited < MAX_NODES) {
                val (n, depth) = queue.removeFirst()
                visited++
                if (!n.isVisibleToUser) continue
                n.getBoundsInScreen(r)
                val area = maxOf(0, minOf(r.right, window.right) - maxOf(r.left, window.left)).toLong() *
                    maxOf(0, minOf(r.bottom, window.bottom) - maxOf(r.top, window.top))
                val cls = n.className?.toString().orEmpty()
                val described = (n.contentDescription?.toString().orEmpty() + " " + n.viewIdResourceName.orEmpty())
                if (!n.isPassword && !n.isEditable) chars += n.text?.length ?: 0
                if (area >= minVideo && VIDEO_CLASS.any { cls.contains(it) }) videoClass = true
                if (area >= minVideo && VIDEO_WORDS.containsMatchIn(described)) videoDesc = true
                if (cls.contains("SeekBar") || CONTROL_WORDS.containsMatchIn(described)) controls = true
                if (area >= minImage && cls.contains("ImageView")) largeImage = true
                if (depth < MAX_DEPTH) {
                    for (i in 0 until n.childCount) {
                        val k = n.getChild(i) ?: continue
                        fetched += k
                        queue.addLast(k to depth + 1)
                    }
                }
            }
        } finally {
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT < 33) fetched.forEach { runCatching { it.recycle() } }
        }
        return Raw(videoClass, videoDesc, controls, largeImage, chars)
    }

    fun playback(root: AccessibilityNodeInfo): Boolean {
        var playing = false
        var paused = false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val fetched = ArrayList<AccessibilityNodeInfo>()
        queue.add(root)
        var count = 0
        try {
            while (queue.isNotEmpty() && count++ < MAX_NODES) {
                val n = queue.removeFirst()
                if (!n.isVisibleToUser || n.isPassword || n.isEditable) continue
                // Custom playback actions can remain exposed when the visual controls are hidden.
                val labels = listOf(n.contentDescription?.toString().orEmpty(),
                    if (android.os.Build.VERSION.SDK_INT >= 30) n.stateDescription?.toString().orEmpty() else "") +
                    n.actionList.map { it.label?.toString().orEmpty() }
                for (label in labels) when (PlaybackLabels.state(label)) {
                    PlaybackState.PLAYING -> playing = true
                    PlaybackState.PAUSED -> paused = true
                    PlaybackState.UNKNOWN -> Unit
                }
                if (count + queue.size < MAX_NODES) for (i in 0 until n.childCount) n.getChild(i)?.let { fetched += it; queue.add(it) }
            }
        } finally {
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT < 33) fetched.forEach { runCatching { it.recycle() } }
        }
        return playing && !paused
    }

    /**
     * Some players (e.g. YouTube Shorts) have no play / pause labels but still expose their position, e.g.
     * "0 分钟 49 秒/0 分钟 52 秒" or "0:49 / 0:52". Returns the first such label (digits only, no other text), or null; the
     * caller treats a CHANGED position between two samples as playing.
     */
    fun progress(root: AccessibilityNodeInfo): String? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val fetched = ArrayList<AccessibilityNodeInfo>()
        queue.add(root)
        var count = 0
        try {
            while (queue.isNotEmpty() && count++ < MAX_NODES) {
                val n = queue.removeFirst()
                if (!n.isVisibleToUser || n.isPassword || n.isEditable) continue
                // A position label first (YouTube updates it while playing; its seek bar value stays put), then a seek bar value.
                val label = n.contentDescription?.toString().orEmpty()
                if (PlaybackLabels.isPosition(label)) {
                    // The node cache is not updated while the player sends no events: re-fetch this one node.
                    runCatching { n.refresh() }
                    return n.contentDescription?.toString().orEmpty().filter { it.isDigit() }
                }
                val range = n.rangeInfo
                if (range != null && n.className?.toString().orEmpty().contains("SeekBar")) return "r" + range.current
                if (count + queue.size < MAX_NODES) for (i in 0 until n.childCount) n.getChild(i)?.let { fetched += it; queue.add(it) }
            }
        } finally {
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT < 33) fetched.forEach { runCatching { it.recycle() } }
        }
        return null
    }

    /** Character locations come from the node provider, not its often match-parent container bounds. */
    fun readUi(root: AccessibilityNodeInfo, window: IntRect): UiOcclusion {
        var pageTitle: String? = null
        var sensitive = false
        val masks = ArrayList<IntRect>()
        val fallback = ArrayList<UiText>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        val fetched = ArrayList<AccessibilityNodeInfo>()
        queue.addLast(root to 0)
        var visited = 0
        val rect = Rect()
        try {
            while (queue.isNotEmpty() && visited++ < MAX_NODES) {
                val (n, depth) = queue.removeFirst()
                if (!n.isVisibleToUser) continue
                n.getBoundsInScreen(rect)
                val bounds = IntRect(rect.left, rect.top, rect.right, rect.bottom).intersect(window)
                val id = n.viewIdResourceName.orEmpty().lowercase()
                if (n.isPassword || id.contains("incognito") || id.contains("private_browsing")) sensitive = true
                if (bounds != null) {
                    if (n.isPassword || n.isEditable) masks += bounds
                    else {
                        val text = n.text?.toString().orEmpty()
                        if (text.isNotBlank()) {
                            if (pageTitle == null && text.length <= 200 && id.contains("title") &&
                                !id.contains("author") && !CaptionNodes.isCaptionNode(n.className?.toString(), id)) pageTitle = text
                            // Keep a positional content check even with exact bounds: it removes partially masked UI.
                            fallback += UiText(bounds, text)
                            if (text.length <= 200 && n.availableExtraData.contains(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY)) {
                                val args = android.os.Bundle().apply {
                                    putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, 0)
                                    putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, text.length)
                                }
                                if (runCatching { n.refreshWithExtraData(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, args) }.getOrDefault(false)) {
                                    @Suppress("DEPRECATION")
                                    val boxes = n.extras.getParcelableArray(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY)
                                    boxes?.forEach { value ->
                                        val b = value as? android.graphics.RectF
                                        if (b != null && !b.isEmpty && listOf(b.left, b.top, b.right, b.bottom).all { it.isFinite() }) {
                                            IntRect(kotlin.math.floor(b.left).toInt(), kotlin.math.floor(b.top).toInt(), kotlin.math.ceil(b.right).toInt(), kotlin.math.ceil(b.bottom).toInt())
                                                .intersect(bounds)?.let { masks += it }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (depth < MAX_DEPTH && !n.isPassword && !n.isEditable) for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { fetched += it; queue.addLast(it to depth + 1) }
                }
            }
        } finally {
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT < 33) fetched.forEach { runCatching { it.recycle() } }
        }
        return UiOcclusion(masks, fallback, sensitive, pageTitle)
    }

    /**
     * Accessible caption nodes inside [video] (CaptionNodes rule: class name or view id says caption / subtitle / 字幕):
     * their bounds and text. Editable and password nodes are never read. Bounded like [read].
     */
    fun readCaptions(root: AccessibilityNodeInfo, video: IntRect): List<Pair<IntRect, String>> {
        val out = ArrayList<Pair<IntRect, String>>()
        var visited = 0
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        val r = Rect()
        val fetched = ArrayList<AccessibilityNodeInfo>()
        try {
            while (queue.isNotEmpty() && visited < MAX_NODES) {
                val (n, depth) = queue.removeFirst()
                visited++
                if (!n.isVisibleToUser || n.isPassword || n.isEditable) continue
                n.getBoundsInScreen(r)
                val b = IntRect(r.left, r.top, r.right, r.bottom)
                CaptionNodes.readLine(b, video, n.className?.toString(), n.viewIdResourceName,
                    n.isVisibleToUser, n.isPassword, n.isEditable) { n.text }?.let { out += it }
                if (depth < MAX_DEPTH) {
                    for (i in 0 until n.childCount) {
                        val k = n.getChild(i) ?: continue
                        fetched += k
                        queue.addLast(k to depth + 1)
                    }
                }
            }
        } finally {
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT < 33) fetched.forEach { runCatching { it.recycle() } }
        }
        return out
    }
}

package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.ForegroundSource
import com.cognitivefirewall.android.core.gating.WindowType

/**
 * Metadata of one interactive window from AccessibilityService.getWindows(). Never content: the only
 * identity read is the package of an APPLICATION window's root (see WindowSampler).
 */
data class WindowSample(
    val type: WindowType,
    val active: Boolean,
    val focused: Boolean,
    val pictureInPicture: Boolean,
    /** Root package for APPLICATION windows (null = could not be determined). Always null otherwise. */
    val packageName: String?,
    /** A SYSTEM window that looks like the status or navigation bar (excluded from the decision). */
    val systemBar: Boolean,
    /** AccessibilityWindowInfo.getId(); [NO_WINDOW_ID] when unknown. */
    val windowId: Int = NO_WINDOW_ID,
    /** getBoundsInScreen (window screenshots: target crop and overlap checks). Null when not sampled. */
    val bounds: com.cognitivefirewall.android.platform.capture.IntRect? = null,
    /**
     * Owner package of a NON-application window (live-caption experiment only; API 33+ no-prefetch root,
     * package name only). Always null for application windows (see [packageName]) and when not requested.
     */
    val ownerPackage: String? = null,
) {
    companion object {
        const val NO_WINDOW_ID: Int = -1
    }
}

/** One getWindows() pass: the decision input plus the raw window metadata it was built from. */
data class WindowsSample(
    val observation: ForegroundObservation,
    val windows: List<WindowSample>,
    /** Default display bounds in pixels (window screenshots on API 30-33 depict this rect). */
    val display: com.cognitivefirewall.android.platform.capture.IntRect,
)

/**
 * Whether an APPLICATION window's root may be fetched (only to read its package name).
 *
 * Below API 33 `AccessibilityWindowInfo.getRoot()` has no prefetch control; per the AOSP
 * sources it fetches the root WITH descendant prefetching, which would pull another app's node CONTENT
 * (possibly a banking app's) into this process before any Selective Apps decision. API 33+ has
 * `getRoot(0)` (no prefetch). Below 33 the package is therefore learned only from window-state events
 * ([WindowPackageMemory]). The prefetch behavior is from reading platform sources: UNVERIFIED on device.
 */
object RootFetchPolicy {
    const val NO_PREFETCH_ROOT_API: Int = 33

    fun mayFetchRoot(sdkInt: Int): Boolean = sdkInt >= NO_PREFETCH_ROOT_API
}

/**
 * Below API 33: window id → package, learned ONLY from TYPE_WINDOW_STATE_CHANGED events whose window id
 * (AccessibilityEvent.getWindowId(), set by the system) is a currently listed APPLICATION window. No
 * node is fetched. Windows that disappear are forgotten; unknown windows stay `null` (→ unverified →
 * no prompt, no scan: fail closed). Whether OEM builds always set the event window id is UNVERIFIED.
 * Pure and bounded; holds package names only (app-usage metadata), never content.
 */
class WindowPackageMemory(private val capacity: Int = 32) {
    private val byWindow = LinkedHashMap<Int, String>(16, 0.75f, true)

    init {
        require(capacity in 1..256)
    }

    @Synchronized
    fun update(applicationWindowIds: Set<Int>, eventWindowId: Int?, eventPackage: String?) {
        byWindow.keys.retainAll(applicationWindowIds)
        if (eventWindowId == null || eventWindowId == WindowSample.NO_WINDOW_ID || eventPackage.isNullOrEmpty()) return
        if (eventWindowId !in applicationWindowIds) return // IME, overlay, system window: never attributed
        byWindow[eventWindowId] = eventPackage
        while (byWindow.size > capacity) byWindow.remove(byWindow.keys.first())
    }

    @Synchronized
    fun packageOf(windowId: Int): String? = if (windowId == WindowSample.NO_WINDOW_ID) null else byWindow[windowId]

    @Synchronized
    fun clear() = byWindow.clear()
}

/**
 * Pure: builds the [ForegroundObservation] that decideForeground evaluates.
 * Conservative by construction ("handle keyboards, overlays, split screen and mismatched package events
 * conservatively"):
 * - the foreground app is the ACTIVE (else focused) APPLICATION window; without one → unverified;
 * - an event package that differs from that window's root package (IME, toast, overlay events) →
 *   unverified;
 * - every other application window contributes its package (unknown ones a sentinel that can never be
 *   allowed), every non-application window except status/nav bars its type (IME, overlays, system
 *   dialogs / heads-up, divider) — any of which blocks a scan.
 */
object ForegroundObservationBuilder {
    /** Malformed on purpose: resolves to `unidentified`, so it can never be allowed. */
    const val UNIDENTIFIED_WINDOW_PACKAGE: String = "<unidentified-window>"

    private fun primary(apps: List<WindowSample>): WindowSample? =
        apps.firstOrNull { it.active } ?: apps.firstOrNull { it.focused }

    /** Closed numeric diagnostics from already sampled metadata; no extra OS or content access. */
    fun diagnosticFlags(eventPackage: String?, windows: List<WindowSample>): Long {
        val apps = windows.filter { it.type == WindowType.APPLICATION }
        val primary = primary(apps)
        val pkg = primary?.packageName
        val flags = listOf(
            apps.isNotEmpty(), primary != null, pkg != null, eventPackage != null,
            eventPackage != null && pkg != null && eventPackage != pkg,
            pkg != null && (eventPackage == null || eventPackage == pkg),
            primary?.active == true, primary?.focused == true,
        )
        return flags.withIndex().fold(0L) { mask, flag -> if (flag.value) mask or (1L shl flag.index) else mask }
    }

    fun build(
        eventPackage: String?,
        windows: List<WindowSample>,
        observedAt: String,
        appLabel: (String) -> String? = { null },
    ): ForegroundObservation {
        val apps = windows.filter { it.type == WindowType.APPLICATION }
        val primary = primary(apps)
        val nonAppTypes = windows.filter { it.type != WindowType.APPLICATION && !it.systemBar }.map { it.type }

        if (primary == null) {
            val activeOther = windows.firstOrNull { it.type != WindowType.APPLICATION && (it.active || it.focused) }
            return ForegroundObservation(
                platform = Platform.ANDROID,
                packageName = null,
                verified = false,
                windowType = activeOther?.type ?: WindowType.UNKNOWN,
                multiWindow = apps.size > 1,
                otherVisiblePackages = emptyList(),
                otherWindowTypes = nonAppTypes,
                source = ForegroundSource.ACCESSIBILITY_EVENT,
                observedAt = observedAt,
            )
        }

        val pkg = primary.packageName
        val verified = pkg != null && (eventPackage == null || eventPackage == pkg)
        val others = apps.filter { it !== primary }
        val otherPackages = others.map { it.packageName ?: UNIDENTIFIED_WINDOW_PACKAGE }.filter { it != pkg }.distinct()
        val multiWindow = otherPackages.isNotEmpty() ||
            primary.pictureInPicture ||
            others.any { it.pictureInPicture } ||
            WindowType.SPLIT_SCREEN_DIVIDER in nonAppTypes
        return ForegroundObservation(
            platform = Platform.ANDROID,
            packageName = pkg,
            verified = verified,
            windowType = WindowType.APPLICATION,
            multiWindow = multiWindow,
            otherVisiblePackages = otherPackages,
            otherWindowTypes = nonAppTypes,
            source = ForegroundSource.ACCESSIBILITY_EVENT,
            observedAt = observedAt,
            appLabel = pkg?.takeIf { verified }?.let(appLabel),
        )
    }
}

/**
 * [UNVERIFIED] heuristic, needs device evidence: getWindows() reports the status and navigation bars as
 * TYPE_SYSTEM windows. A SYSTEM window counts as a bar only if it is thin (≤ 56 dp), spans ≥ 90 % of the
 * display along its long side and touches a display edge. Heads-up notifications (taller), the
 * expanded shade and system dialogs therefore still count as covering windows and block scans.
 * Zero-area windows cover nothing and are ignored.
 */
object SystemBarHeuristic {
    const val MAX_BAR_THICKNESS_DP: Float = 56f
    const val MIN_BAR_SPAN: Float = 0.9f

    fun isSystemBar(
        type: WindowType,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        displayWidth: Int,
        displayHeight: Int,
        density: Float,
    ): Boolean {
        if (type != WindowType.SYSTEM) return false
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0) return true
        if (displayWidth <= 0 || displayHeight <= 0 || density <= 0f) return false
        val maxThickness = MAX_BAR_THICKNESS_DP * density
        val horizontal = h <= maxThickness && w >= MIN_BAR_SPAN * displayWidth && (top <= 0 || bottom >= displayHeight)
        val vertical = w <= maxThickness && h >= MIN_BAR_SPAN * displayHeight && (left <= 0 || right >= displayWidth)
        return horizontal || vertical
    }
}

/**
 * Counter + monotonic time of the last accessibility WINDOW event (TYPE_WINDOW_STATE_CHANGED /
 * TYPE_WINDOWS_CHANGED). Metadata only. Window screenshots compare the generation before and after capture;
 * recording-mode frames require the window set to have been quiet for a while ([com.cognitivefirewall.android.platform.capture.FrameSettle]).
 * Thread-safe: written on the main thread, read from the frame thread.
 */
class WindowEventClock(private val monoNowMs: () -> Long) {
    private val gen = java.util.concurrent.atomic.AtomicLong(0)

    @Volatile
    private var lastAt: Long? = null

    fun onWindowEvent() {
        lastAt = monoNowMs()
        gen.incrementAndGet()
    }

    fun generation(): Long = gen.get()

    /** Monotonic time of the last window event, or null if none was seen since the service connected. */
    fun lastEventAt(): Long? = lastAt
}

/**
 * Our own overlay chip (TYPE_ACCESSIBILITY_OVERLAY) must not count as a window covering the app (it would block the
 * very app it labels). Pure: only an accessibility-overlay window whose bounds are EXACTLY the chip's is dropped; any
 * other overlay still blocks (fail closed). [UNVERIFIED] that getWindows() reports the chip with these bounds.
 */
object OwnOverlayFilter {
    fun exclude(windows: List<WindowSample>, ownBounds: com.cognitivefirewall.android.platform.capture.IntRect?): List<WindowSample> {
        if (ownBounds == null) return windows
        return windows.filterNot { it.type == WindowType.ACCESSIBILITY_OVERLAY && it.bounds == ownBounds }
    }
}

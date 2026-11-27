package com.cognitivefirewall.android.platform.capture

import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.WindowType
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Pure decision seams for accessibility window screenshots. JVM-tested with fakes;
 * the Android glue (AccessibilityService.takeScreenshot*, HardwareBuffer, PP-OCR) lives in
 * WindowScreenshotter.kt and only executes a plan produced here.
 *
 * A screenshot is planned ONLY when, at that instant: the user enabled window screenshots; the device has
 * the API (34+: takeScreenshotOfWindow; 30-33: takeScreenshot of the default display, cropped — DISABLED by
 * default, see [WindowShotPlanner.DISPLAY_CROP_DEFAULT]; 29: none);
 * a Global A accessibility session is ACTIVE and the protection gates allow automatic analysis; the
 * pipeline accepts frame-derived content (the fail-closed placeholder never does, so this build never
 * takes one); the fresh foreground decision is `scan` for exactly the package that owns the target window;
 * that window was not refused as secure; the user dwelled (EligibilityTracker QUALIFIED) on a region with
 * sparse accessible text; the crop lies inside that window; on API 30-33 no other window of ANY type
 * (keyboard, overlay, system incl. status/nav bars, divider, another app) overlaps the crop; and the rate
 * limit allows it. Everything else is a typed refusal. Device behavior is UNVERIFIED.
 */

/** Integer rectangle in screen (or buffer) pixels; right/bottom exclusive, like android.graphics.Rect. */
data class IntRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = max(0, right - left)
    val height: Int get() = max(0, bottom - top)
    val isEmpty: Boolean get() = width == 0 || height == 0
    val area: Long get() = width.toLong() * height.toLong()

    fun intersect(o: IntRect): IntRect? {
        val r = IntRect(max(left, o.left), max(top, o.top), min(right, o.right), min(bottom, o.bottom))
        return if (r.isEmpty) null else r
    }

    fun intersects(o: IntRect): Boolean = intersect(o) != null

    fun contains(o: IntRect): Boolean = o.left >= left && o.top >= top && o.right <= right && o.bottom <= bottom

    fun offset(dx: Int, dy: Int): IntRect = IntRect(left + dx, top + dy, right + dx, bottom + dy)

    override fun toString(): String = "IntRect($left,$top,$right,$bottom)"
}

/** Which platform screenshot API this device offers to an accessibility service. */
enum class ShotApi {
    /** API 34+: AccessibilityService.takeScreenshotOfWindow — only that window's pixels. */
    WINDOW,

    /** API 30-33: AccessibilityService.takeScreenshot(DEFAULT_DISPLAY), cropped to the window region. */
    DISPLAY_CROP,

    /** API 29: no accessibility screenshot API. */
    NONE,
    ;

    companion object {
        const val WINDOW_API: Int = 34
        const val DISPLAY_API: Int = 30

        fun of(sdkInt: Int): ShotApi = when {
            sdkInt >= WINDOW_API -> WINDOW
            sdkInt >= DISPLAY_API -> DISPLAY_CROP
            else -> NONE
        }
    }
}

/** One window from getWindows() as the planner sees it (metadata only). */
data class ShotWindow(
    val windowId: Int,
    val type: WindowType,
    /** Root package for APPLICATION windows (from the no-prefetch root on API 33+, or event attribution). */
    val packageName: String?,
    /** AccessibilityWindowInfo.getBoundsInScreen. */
    val bounds: IntRect,
)

enum class ShotRefusal {
    FEATURE_OFF,
    API_UNSUPPORTED,

    /** API 30-33: the display-crop path exists but is off ([WindowShotPlanner.DISPLAY_CROP_DEFAULT]). */
    DISPLAY_CROP_DISABLED,
    NOT_ACCESSIBILITY_SESSION,
    GATES_CLOSED,
    PIPELINE_NOT_ACCEPTING,
    NOT_SCAN,
    NO_TARGET_WINDOW,
    WINDOW_PACKAGE_MISMATCH,
    WINDOW_UNSCANNABLE,
    NOT_DWELLED,
    REGION_OUTSIDE_WINDOW,
    OVERLAPPED,
    RATE_LIMITED,
}

sealed interface ShotPlan {
    /** takeScreenshotOfWindow([windowId]); then crop [cropInWindow] (window-relative pixels). */
    data class Window(val windowId: Int, val packageName: String, val windowBounds: IntRect, val cropInScreen: IntRect) : ShotPlan

    /** takeScreenshot(DEFAULT_DISPLAY); then crop [cropInScreen] (display pixels). */
    data class DisplayCrop(val windowId: Int, val packageName: String, val windowBounds: IntRect, val cropInScreen: IntRect) : ShotPlan

    data class Refused(val why: ShotRefusal) : ShotPlan
}

/** Inputs of one planning step, all observed at the same instant. */
class ShotInputs(
    val sdkInt: Int,
    val featureEnabled: Boolean,
    val snapshot: ProtectionSnapshot,
    val gates: ProtectionGates,
    val pipelineAcceptsFrames: Boolean,
    /** Fresh scope-aware decision (decideForegroundInScope) for the observation built from [windows]. */
    val decision: ForegroundDecision,
    /** Every window getWindows() reported, including status/nav bars. */
    val windows: List<ShotWindow>,
    /** The window that owns the dwelled region (the foreground application window). */
    val targetWindowId: Int?,
    /** The dwelled, sparse-text region in screen pixels. */
    val region: IntRect,
    /** EligibilityTracker said QUALIFIED for this region just now. */
    val dwellQualified: Boolean,
    val unscannable: UnscannableWindows,
    val limiter: ShotRateLimiter,
    val monoNowMs: Long,
    /** API 30-33 display-crop path allowed (production: [WindowShotPlanner.DISPLAY_CROP_DEFAULT] = false). */
    val allowDisplayCrop: Boolean = WindowShotPlanner.DISPLAY_CROP_DEFAULT,
)

object WindowShotPlanner {
    /** Minimum crop side; anything smaller cannot hold OCR-able text (~16 px glyphs). */
    const val MIN_CROP_PX: Int = 48

    /**
     * Privacy (fail closed): the API 30-33 path screenshots the WHOLE display and crops it.
     * getWindows() lists only INTERACTIVE windows, so non-touchable windows — toasts, FLAG_NOT_TOUCHABLE
     * overlays of other apps (e.g. floating lyrics), screen filters — are invisible to the overlap check and
     * could end up in the crop, attributed to the permitted app. That breaks "only the permitted app's
     * window", so the path is OFF until device evidence shows those windows can be excluded. Only API 34+
     * (takeScreenshotOfWindow: that window's own surface) takes shots.
     */
    const val DISPLAY_CROP_DEFAULT: Boolean = false

    /** Whether this device can take window screenshots at all under the current policy (Settings copy). */
    fun supported(sdkInt: Int, allowDisplayCrop: Boolean = DISPLAY_CROP_DEFAULT): Boolean = when (ShotApi.of(sdkInt)) {
        ShotApi.WINDOW -> true
        ShotApi.DISPLAY_CROP -> allowDisplayCrop
        ShotApi.NONE -> false
    }

    /** Bounds used for a window whose bounds are unknown: it covers everything (fail closed on overlap). */
    val UNKNOWN_BOUNDS: IntRect = IntRect(-(1 shl 24), -(1 shl 24), 1 shl 24, 1 shl 24)

    /**
     * API 30-33 only: true if any window other than [targetWindowId] (keyboard, overlay, system window incl.
     * status/nav bars, divider, another app, a dialog of the same app) intersects [crop].
     */
    fun overlapped(windows: List<ShotWindow>, targetWindowId: Int, crop: IntRect): Boolean =
        windows.any { it.windowId != targetWindowId && !it.bounds.isEmpty && it.bounds.intersects(crop) }

    /** Global A, accessibility authorization, ACTIVE. Recording-mode frames never use this path. */
    fun isAccessibilitySession(s: ProtectionSnapshot): Boolean =
        s.mode == PrivacyMode.GLOBAL_PROTECTION &&
            s.session.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY &&
            s.session.state == CaptureSessionState.ACTIVE

    /** Cheap preconditions shared with the dwell ticker: if any fails, nothing (not even a structural read) runs. */
    fun preconditionRefusal(
        sdkInt: Int,
        featureEnabled: Boolean,
        s: ProtectionSnapshot,
        g: ProtectionGates,
        pipelineAcceptsFrames: Boolean,
        allowDisplayCrop: Boolean = DISPLAY_CROP_DEFAULT,
    ): ShotRefusal? = when {
        !featureEnabled -> ShotRefusal.FEATURE_OFF
        ShotApi.of(sdkInt) == ShotApi.NONE -> ShotRefusal.API_UNSUPPORTED
        ShotApi.of(sdkInt) == ShotApi.DISPLAY_CROP && !allowDisplayCrop -> ShotRefusal.DISPLAY_CROP_DISABLED
        !isAccessibilitySession(s) -> ShotRefusal.NOT_ACCESSIBILITY_SESSION
        !g.canAutoAnalyze -> ShotRefusal.GATES_CLOSED
        !pipelineAcceptsFrames -> ShotRefusal.PIPELINE_NOT_ACCEPTING
        else -> null
    }

    fun plan(i: ShotInputs): ShotPlan {
        preconditionRefusal(i.sdkInt, i.featureEnabled, i.snapshot, i.gates, i.pipelineAcceptsFrames, i.allowDisplayCrop)?.let { return ShotPlan.Refused(it) }
        val pkg = i.decision.appId
        if (i.decision.action != ForegroundAction.SCAN || pkg == null) return ShotPlan.Refused(ShotRefusal.NOT_SCAN)
        val target = i.windows.firstOrNull { it.windowId == i.targetWindowId } ?: return ShotPlan.Refused(ShotRefusal.NO_TARGET_WINDOW)
        if (target.type != WindowType.APPLICATION || target.packageName != pkg) return ShotPlan.Refused(ShotRefusal.WINDOW_PACKAGE_MISMATCH)
        if (i.unscannable.isUnscannable(target.windowId, pkg)) return ShotPlan.Refused(ShotRefusal.WINDOW_UNSCANNABLE)
        if (!i.dwellQualified) return ShotPlan.Refused(ShotRefusal.NOT_DWELLED)
        val crop = target.bounds.intersect(i.region)
        if (crop == null || crop.width < MIN_CROP_PX || crop.height < MIN_CROP_PX) return ShotPlan.Refused(ShotRefusal.REGION_OUTSIDE_WINDOW)
        val api = ShotApi.of(i.sdkInt)
        if (api == ShotApi.DISPLAY_CROP) {
            // A display screenshot contains every window: refuse if anything but the target covers the crop.
            if (overlapped(i.windows, target.windowId, crop)) return ShotPlan.Refused(ShotRefusal.OVERLAPPED)
        }
        if (!i.limiter.tryAcquire(i.monoNowMs)) return ShotPlan.Refused(ShotRefusal.RATE_LIMITED)
        return when (api) {
            ShotApi.WINDOW -> ShotPlan.Window(target.windowId, pkg, target.bounds, crop)
            ShotApi.DISPLAY_CROP -> ShotPlan.DisplayCrop(target.windowId, pkg, target.bounds, crop)
            ShotApi.NONE -> ShotPlan.Refused(ShotRefusal.API_UNSUPPORTED)
        }
    }

    /**
     * Maps a screen-pixel crop into the screenshot buffer. [source] is what the buffer depicts in screen
     * pixels (the window bounds for WINDOW, the display rect for DISPLAY_CROP); the buffer may be scaled
     * relative to it ([UNVERIFIED] whether OEM builds ever scale). Returns null if the result is empty.
     */
    fun cropInBuffer(cropInScreen: IntRect, source: IntRect, bufferWidth: Int, bufferHeight: Int): IntRect? {
        if (source.isEmpty || bufferWidth <= 0 || bufferHeight <= 0) return null
        val local = cropInScreen.intersect(source)?.offset(-source.left, -source.top) ?: return null
        val sx = bufferWidth.toDouble() / source.width
        val sy = bufferHeight.toDouble() / source.height
        val r = IntRect(
            (local.left * sx).roundToInt().coerceIn(0, bufferWidth),
            (local.top * sy).roundToInt().coerceIn(0, bufferHeight),
            (local.right * sx).roundToInt().coerceIn(0, bufferWidth),
            (local.bottom * sy).roundToInt().coerceIn(0, bufferHeight),
        )
        return if (r.isEmpty) null else r
    }
}

/**
 * >= 1 s between screenshots (monotonic clock). When the OS answers ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
 * the interval doubles (up to [maxBackoffMs]) until a screenshot succeeds again. A clock regression restarts
 * the interval instead of allowing a burst.
 */
class ShotRateLimiter(private val minIntervalMs: Long = 1_000L, private val maxBackoffMs: Long = 16_000L) {
    private var lastAt: Long? = null
    private var intervalMs: Long = minIntervalMs

    init {
        require(minIntervalMs >= 1_000L) { "window screenshots are never taken more than once per second" }
        require(maxBackoffMs >= minIntervalMs)
    }

    val currentIntervalMs: Long @Synchronized get() = intervalMs

    @Synchronized
    fun tryAcquire(nowMs: Long): Boolean {
        val last = lastAt
        if (last != null && (nowMs < last || nowMs - last < intervalMs)) {
            if (nowMs < last) lastAt = nowMs
            return false
        }
        lastAt = nowMs
        return true
    }

    /** The OS said the interval was too short: back off. */
    @Synchronized
    fun onIntervalTooShort(nowMs: Long) {
        intervalMs = min(maxBackoffMs, intervalMs * 2)
        lastAt = nowMs
    }

    @Synchronized
    fun onSuccess() {
        intervalMs = minIntervalMs
    }
}

/**
 * Windows the OS refused as secure (ERROR_TAKE_SCREENSHOT_SECURE_WINDOW / FLAG_SECURE). They stay unscanned
 * for as long as that window (id + owning package) exists; a disappeared window is forgotten. Memory only.
 */
class UnscannableWindows(private val capacity: Int = 32) {
    private val marked = LinkedHashSet<Pair<Int, String>>()

    @Synchronized
    fun mark(windowId: Int, packageName: String) {
        marked += windowId to packageName
        while (marked.size > capacity) marked.remove(marked.first())
    }

    @Synchronized
    fun isUnscannable(windowId: Int, packageName: String): Boolean = (windowId to packageName) in marked

    /** Keep only entries whose window is still listed by getWindows(). */
    @Synchronized
    fun retainLive(liveWindowIds: Set<Int>) {
        marked.retainAll { it.first in liveWindowIds }
    }

    @Synchronized
    fun clear() = marked.clear()

    val size: Int @Synchronized get() = marked.size
}

/** Platform screenshot outcome, mapped from AccessibilityService.ERROR_TAKE_SCREENSHOT_* codes. */
enum class ShotError { SECURE_WINDOW, INTERVAL_TIME_SHORT, INVALID_WINDOW, INVALID_DISPLAY, NO_ACCESSIBILITY_ACCESS, INTERNAL, OTHER }

/** What to remember after a failed screenshot. Pure. */
object ShotErrorPolicy {
    fun apply(error: ShotError, windowId: Int, packageName: String, nowMs: Long, unscannable: UnscannableWindows, limiter: ShotRateLimiter) {
        when (error) {
            ShotError.SECURE_WINDOW -> unscannable.mark(windowId, packageName)
            ShotError.INTERVAL_TIME_SHORT -> limiter.onIntervalTooShort(nowMs)
            else -> Unit
        }
    }
}

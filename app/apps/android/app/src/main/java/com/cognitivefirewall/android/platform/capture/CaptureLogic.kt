package com.cognitivefirewall.android.platform.capture

import com.cognitivefirewall.android.core.contracts.OsSessionEndCause
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import kotlin.math.max
import kotlin.math.roundToInt

/** Why a frame's pixels were (not) read. Every frame is acquired and closed either way. */
enum class FrameDecision { READ, SKIP_SESSION, SKIP_GATES, SKIP_PIPELINE, SKIP_RATE, SKIP_FOREGROUND }

/**
 * What the accessibility service says about the CURRENT foreground app for a recording-mode frame
 * (frames are dropped unless the accessibility foreground decision allows the current app, whenever the
 * service is connected).
 */
enum class FrameForeground {
    /** Service not connected: no package identity exists; the disclosed full-display behaviour applies. */
    NOT_CONNECTED,

    /** Fresh scope-aware decision is `scan` for the foreground app (sensitive apps never are). */
    ALLOWED,

    /** Connected and the decision is anything but `scan` (sensitive app, keyboard up, overlay, unknown...). */
    BLOCKED,
}

/**
 * ≤ 1 fps sampler (pure, monotonic clock). Pixels are read ONLY if, at that instant, the frame belongs
 * to the controller's current capture session, the protection gates allow automatic analysis, the
 * pipeline wants frames, the rate allows it and — when the accessibility service is connected — its
 * fresh foreground decision allows the current app. Otherwise the image is closed unread. [foreground]
 * is evaluated lazily, only after every cheaper check passed (it samples getWindows()).
 */
class FrameSampler(private val minIntervalMs: Long = 1_000L) {
    private var lastReadAt: Long? = null

    init {
        require(minIntervalMs >= 1_000L) { "the frame sampler never exceeds 1 fps" }
    }

    @Synchronized
    fun decide(
        nowMonoMs: Long,
        gates: ProtectionGates,
        sessionMatches: Boolean,
        pipelineWantsFrames: Boolean,
        foreground: () -> FrameForeground = { FrameForeground.NOT_CONNECTED },
    ): FrameDecision {
        if (!sessionMatches) return FrameDecision.SKIP_SESSION
        if (!gates.canAutoAnalyze) return FrameDecision.SKIP_GATES
        if (!pipelineWantsFrames) return FrameDecision.SKIP_PIPELINE
        val last = lastReadAt
        if (last != null && (nowMonoMs < last || nowMonoMs - last < minIntervalMs)) {
            if (nowMonoMs < last) lastReadAt = nowMonoMs // clock regression: restart the interval, never burst
            return FrameDecision.SKIP_RATE
        }
        lastReadAt = nowMonoMs
        // Any failure to decide counts as BLOCKED (fail closed).
        val fg = try {
            foreground()
        } catch (_: RuntimeException) {
            FrameForeground.BLOCKED
        }
        if (fg == FrameForeground.BLOCKED) return FrameDecision.SKIP_FOREGROUND
        return FrameDecision.READ
    }

    @Synchronized
    fun reset() {
        lastReadAt = null
    }
}

/** Reduced-resolution capture geometry (OCR needs ~16 px glyphs; [UNVERIFIED] on real devices). */
object CaptureGeometry {
    const val MAX_LONG_SIDE: Int = 1280

    data class Size(val width: Int, val height: Int, val densityDpi: Int)

    fun reduced(width: Int, height: Int, densityDpi: Int, maxLongSide: Int = MAX_LONG_SIDE): Size {
        val w0 = max(width, 2)
        val h0 = max(height, 2)
        val long = max(w0, h0)
        val scale = if (long <= maxLongSide) 1.0 else maxLongSide.toDouble() / long
        fun even(v: Double): Int = max(2, v.roundToInt() and 1.inv())
        return Size(even(w0 * scale), even(h0 * scale), max(1, (max(densityDpi, 1) * scale).roundToInt()))
    }
}

/**
 * MediaProjection.Callback.onStop carries no reason. Android 15 QPR1+ stops the
 * projection on every lock, so a stop while the keyguard is up / screen is off is reported as
 * `screen_locked`; everything else as `unknown` (user chip, another projection, system).
 */
object ProjectionStopCause {
    fun of(keyguardLocked: Boolean, interactive: Boolean): OsSessionEndCause =
        if (keyguardLocked || !interactive) OsSessionEndCause.SCREEN_LOCKED else OsSessionEndCause.UNKNOWN
}

/**
 * Recording-mode frame timing. A MediaProjection frame was rendered BEFORE the gate runs, and
 * accessibility window events arrive late (notificationTimeout = 200 ms, plus delivery). So a frame is
 * readable only if no window event happened in the last [SETTLE_MS], and the foreground gate is evaluated
 * again after the pixels were copied ([confirms]); any change drops the frame.
 */
object FrameSettle {
    const val SETTLE_MS: Long = 1_000L

    /** [lastWindowEventAt] null = no window event since the service connected. A clock regression is "not settled". */
    fun settled(lastWindowEventAt: Long?, nowMs: Long): Boolean {
        val last = lastWindowEventAt ?: return true
        return nowMs >= last && nowMs - last >= SETTLE_MS
    }

    /** The second gate evaluation (after the pixels were copied) must not narrow what the first allowed. */
    fun confirms(before: FrameForeground, after: FrameForeground): Boolean = when (before) {
        FrameForeground.BLOCKED -> false
        FrameForeground.ALLOWED -> after == FrameForeground.ALLOWED
        FrameForeground.NOT_CONNECTED -> after != FrameForeground.BLOCKED
    }
}

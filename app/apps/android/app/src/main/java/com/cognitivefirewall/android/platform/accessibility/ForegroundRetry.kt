package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.gating.ForegroundReason

/**
 * A window event may arrive before its application root is available. Content events are not subscribed
 * until SCAN, so waiting for one would strand that window. Retry METADATA only, at most six times per
 * window event; every attempt still needs a live, open accessibility session and a fresh foreground decision.
 * No timer survives closed gates, a non-transient decision, or exhaustion. Main-thread only.
 */
internal class ForegroundRetry {
    var attempts: Int = 0
        private set

    fun reset() { attempts = 0 }

    fun nextDelayMs(reason: ForegroundReason?, ready: Boolean): Long? {
        if (!ready || reason !in TRANSIENT_REASONS || attempts >= DELAYS.size) return null
        return DELAYS[attempts++]
    }

    private companion object {
        val DELAYS = longArrayOf(250, 500, 1_000, 1_000, 1_000, 1_000)
        val TRANSIENT_REASONS = setOf(
            ForegroundReason.PACKAGE_UNVERIFIED,
            ForegroundReason.OBSERVATION_STALE,
            ForegroundReason.WINDOW_SYSTEM,
            ForegroundReason.WINDOW_UNKNOWN,
        )
    }
}

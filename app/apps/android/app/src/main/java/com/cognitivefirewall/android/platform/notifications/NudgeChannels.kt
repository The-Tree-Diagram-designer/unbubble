package com.cognitivefirewall.android.platform.notifications

import com.cognitivefirewall.android.core.pipeline.NudgeEvent
import com.cognitivefirewall.android.core.pipeline.NudgeSink

/*
 * Instant reading nudges pop up (heads-up) by default, WITHOUT sound or
 * vibration; the pacing is unchanged (policy: at least 2 minutes apart, at most 10 per hour, once per item). The user
 * can switch back to quiet delivery with the device-only setting "Pop-up nudges" (Settings › Reading nudges) or in the
 * system's channel settings. EVERY instant nudge follows that one setting: accessibility text, window-screenshot OCR,
 * caption segments and the live-caption experiment alike (video nudges pop up too). Scam alerts and every other channel are unchanged.
 *
 * Pure (JVM-tested). The Android channel objects are built in [ProtectionNotifications.createChannels].
 */
object NudgeChannels {
    /**
     * Pop-up delivery: IMPORTANCE_HIGH (heads-up), no sound, no vibration. A NEW id because Android never lets an app
     * raise the importance of a channel that already exists. Private on the lock screen through the notification itself,
     * not through the channel (Android ignores a lock-screen visibility that an app sets on a channel it creates): while
     * the phone is locked the nudge shows only "1 reading nudge" (LockScreenNudgeGuard).
     */
    const val POP_UP = "cf_reading_nudges_popup"

    /**
     * Quiet delivery: the original silent IMPORTANCE_LOW channel, KEPT (not deleted) and reused as the quiet channel:
     * - quiet delivery is exactly what this channel already is (low importance: no sound, vibration or heads-up);
     * - whatever the user set for it in system settings (blocked, lock-screen choice) keeps applying to quiet delivery;
     * - deleting it would leave a "deleted categories" count in the app's system notification settings, and Android
     *   restores a deleted channel's old settings if the same id is ever created again, so a delete would not give a
     *   clean slate anyway.
     */
    const val QUIET = "cf_reading_nudges"

    /** "Pop-up nudges" default: ON. */
    const val DEFAULT_POP_UP = true

    /** NotificationManager.IMPORTANCE_NONE (a channel the user blocked in system settings). */
    const val IMPORTANCE_BLOCKED = 0

    /**
     * The channel an instant nudge is posted on, read at post time. The source of the nudge plays no role. There is no
     * fallback between the two: a channel the user blocked in system settings shows nothing (that is their choice; to
     * get quiet nudges instead of pop-ups they lower that channel or switch "Pop-up nudges" off).
     */
    fun channelFor(popUp: Boolean): String = if (popUp) POP_UP else QUIET

    /**
     * Upgrade path input: whether the user had BLOCKED the old (now quiet) channel in system settings, read BEFORE the
     * channels are (re)created at process start. Such a user chose not to see nudge notifications at all, and the new
     * pop-up channel must not undo that: the one-time migration (`NudgeDeliveryCodec.migrationWrite`, data package)
     * then seeds "Pop-up nudges" off, so nudges keep going to the blocked channel and nothing shows until the user turns
     * pop-ups on. Only a fully blocked channel (IMPORTANCE_NONE) counts; a "minimized" channel does not.
     *
     * @param quietImportance the importance of the existing [QUIET] channel, null when it does not exist (fresh install).
     */
    fun quietBlocked(quietImportance: Int?): Boolean = quietImportance == IMPORTANCE_BLOCKED
}

/**
 * The platform [NudgeSink]: every instant nudge, whatever produced it, goes to the channel the "Pop-up nudges" setting
 * picks at post time ([popUp] is read for each nudge, never cached). [post] returns false when nothing was posted;
 * then this throws, which the ScanCoordinator counts as `nudge_dispatch_failed` (never retried).
 */
class ChannelRoutedNudgeSink(
    private val popUp: () -> Boolean,
    private val post: (event: NudgeEvent, channelId: String) -> Boolean,
) : NudgeSink {
    override fun nudge(event: NudgeEvent) {
        check(post(event, if (event.silent) NudgeChannels.QUIET else NudgeChannels.channelFor(popUp()))) { "nudge not posted" }
    }
}

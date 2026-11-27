package com.cognitivefirewall.android.ui.reminder

/*
 * How each item reaches the user: THE one place to change delivery.
 *
 * The user can change it in Settings; the defaults:
 * - nudges follow the pop-up mode: ALL pops up every nudge (level 4 and up); LEVEL5_ONLY pops up level 5 only and the
 *   others get NO notification, only the record and the daily digest when it is on (ST3b; [LEVEL5_ONLY_OTHERS]);
 *   QUIET pops up nothing and sends nudges to the daily digest and the record;
 * - "you could look this up" and "check before you pay" items never pop up in any mode: by default they go
 *   only to the day's to-check list and the daily digest; each kind can be switched to one quiet notification per item
 *   (channel CH3, no pop-up, no sound);
 * - the daily digest notification is OFF by default (first-run setup asks); when on it goes out in every mode, at most
 *   once a day (local [DIGEST_HOUR]:00), counts only what did not pop up, and is not sent on a day with nothing to count;
 * - the reading flow may hold a reminder's notification while the user scrolls fast, at most [MAX_HOLD_MS]
 *   (platform/notifications HeldReminders); the record gets it at once;
 * - the strong-signal scam alert is NOT routed here: it keeps its own channel and always pops up, whatever the mode (ST6).
 * Pure; JVM-tested (ReminderDeliveryPolicyTest).
 */

/** Where one group of a post's items goes. */
enum class Route {
    /** Heads-up (pop-up channel, no sound or vibration). */
    POP_UP,

    /** A quiet notification in the shade (no pop-up, no sound). */
    SHADE,

    /** No notification: the to-check list / record and the daily digest only. */
    DIGEST_ONLY,
}

/** What one post produces: the nudge notification's route and the to-check notification's route (null = no such items). */
data class PostDelivery(val nudges: Route?, val toCheck: Route?)

/** Today's digest counts: nudges and to-check items that did not pop up. */
data class DigestCounts(val nudges: Int, val toCheck: Int) {
    val isEmpty: Boolean get() = nudges == 0 && toCheck == 0
}

object ReminderDeliveryPolicy {
    /** The digest goes out in the evening, about 20:00 local time. */
    const val DIGEST_HOUR: Int = 20

    /** ST3b: in LEVEL5_ONLY, level-4 nudges get no notification (record + digest only). ST3a would be [Route.SHADE]. */
    val LEVEL5_ONLY_OTHERS: Route = Route.DIGEST_ONLY

    /** The longest a notification may be held back while the user is scrolling fast. */
    const val MAX_HOLD_MS: Long = 30_000L

    /** The most reminder notifications kept in the shade; older ones fold into "N earlier nudges" (system cap ~50). */
    const val MAX_IN_SHADE: Int = 40

    /** The digest notification is sent in all three modes. */
    const val DIGEST_IN_EVERY_MODE: Boolean = true

    fun nudgeRoute(level: Int?, mode: DeliveryMode): Route = when (mode) {
        DeliveryMode.ALL -> Route.POP_UP
        DeliveryMode.LEVEL5_ONLY -> if ((level ?: 0) >= 5) Route.POP_UP else LEVEL5_ONLY_OTHERS
        DeliveryMode.QUIET -> Route.DIGEST_ONLY
    }

    /** To-check items never pop up (ST5); per-item notifications only when the user switched that kind on. */
    fun toCheckRoute(kind: ReminderKind, settings: ReminderSettings): Route {
        val perItem = when (kind) {
            ReminderKind.LOOK_UP -> settings.lookUpPerItem
            ReminderKind.PAY_CHECK -> settings.payCheckPerItem
            ReminderKind.NUDGE -> error("not a to-check item")
        }
        return if (perItem) Route.SHADE else Route.DIGEST_ONLY
    }

    /** One notification per post for its nudges (the strongest route of its nudges) and one for its notified to-check items. */
    fun forPost(post: ReminderPostUi, settings: ReminderSettings): PostDelivery {
        val nudge = post.nudges.map { nudgeRoute(it.level, settings.deliveryMode) }.minByOrNull { it.ordinal }
        val toCheck = post.toCheck.map { toCheckRoute(it.kind, settings) }.minByOrNull { it.ordinal }
        return PostDelivery(nudge, toCheck)
    }

    /** The to-check items of [post] that get a notification of their own. */
    fun notifiedToCheck(post: ReminderPostUi, settings: ReminderSettings): List<ReminderClaimUi> =
        post.toCheck.filter { toCheckRoute(it.kind, settings) != Route.DIGEST_ONLY }

    /**
     * Today's digest: nudges whose route under the CURRENT mode is not a pop-up (an approximation: a mode changed during the
     * day counts the earlier items under the new mode) and every to-check item (they never pop up).
     */
    fun digestCounts(todayPosts: List<ReminderPostUi>, settings: ReminderSettings): DigestCounts = DigestCounts(
        nudges = todayPosts.sumOf { p -> p.nudges.count { nudgeRoute(it.level, settings.deliveryMode) != Route.POP_UP } },
        toCheck = todayPosts.sumOf { it.toCheck.size },
    )

    /** The posts of the local calendar day of [nowMs] in [zone] (the daily digest's "today"). */
    fun todayPosts(posts: List<ReminderPostUi>, nowMs: Long, zone: java.time.ZoneId): List<ReminderPostUi> {
        val day = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return posts.filter { java.time.Instant.ofEpochMilli(it.seenAtMs).atZone(zone).toLocalDate() == day }
    }

    /** Whether the digest notification goes out today. */
    fun sendDigest(counts: DigestCounts, settings: ReminderSettings): Boolean =
        settings.digestNotification && !counts.isEmpty && (DIGEST_IN_EVERY_MODE || settings.deliveryMode == DeliveryMode.QUIET)

    /**
     * The pipeline's current nudges (core NudgeEvent, which carries no consequence level yet): pop up only in ALL; the other
     * two modes post them quietly (LEVEL5_ONLY cannot tell level 5 apart; QUIET cannot keep them out of the shade until the
     * core hands its results to the reminder record).
     */
    fun legacyPopUp(mode: DeliveryMode): Boolean = mode == DeliveryMode.ALL
}

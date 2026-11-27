package com.cognitivefirewall.android.platform.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.cognitivefirewall.android.MainActivity
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.platform.locale.AppLanguageContext
import com.cognitivefirewall.android.ui.reminder.DigestCounts
import com.cognitivefirewall.android.ui.reminder.ReminderKind
import com.cognitivefirewall.android.ui.reminder.ReminderPostUi
import com.cognitivefirewall.android.ui.reminder.ReminderText
import com.cognitivefirewall.android.ui.reminder.Route
import com.cognitivefirewall.android.ui.reminder.displaySentence

/*
 * Reminder notifications: N1 / N2 for a post's nudges, N4 / N5 for to-check items when the user switched that kind to one
 * notification each, DG1 / DG2 for the daily digest. One notification group per reading session with an N3 summary (the
 * children alert, the summary never); near the system's per-app cap the oldest fold into "N earlier nudges", which opens
 * the record (the record keeps every entry). No Bubbles.
 *
 * - The notification only points the way: which app (small header text), what it relates to (the consequence's short
 *   form). No score, no level, no truth words, never the "no nudge" line.
 * - The sentence: only unlocked: the collapsed view's second line is the sentence, the expanded view the whole
 *   sentence (cut at ~80 characters, [NotificationSentenceText]) with its consequence phrase. Never on the lock screen.
 * - Locked: only how many (P1 / P2 / P3: app name + count; no app, no category, no sentence), whatever the system's
 *   lock-screen setting: while the screen is off or locked each reminder notification is (re)posted in its
 *   count-only form (VISIBILITY_PUBLIC), and on unlock (USER_PRESENT) in its full form, both without alerting again; a
 *   notification posted while locked starts in the count-only form. The publicVersion stays as a second line of defence.
 *   Limits: the forms live in memory, so after the process dies a notification keeps the form it had.
 * - Never on a watch (setLocalOnly). Nudges, group summaries and the fold use CH1 (the summary and the fold silently); CH2
 *   is not used; CH3 / CH4 exist only once the user switched them on ([syncChannels]).
 */

/** The sentence as a notification shows it: numbers hidden, cut to about 80 characters with an ellipsis. Pure. */
object NotificationSentenceText {
    const val MAX_CHARS: Int = 80
    private val HAN = Regex("\\p{IsHan}")

    fun cut(sentence: String, hidden: String): String {
        val shown = displaySentence(sentence.trim(), hidden)
        val points = shown.codePoints().toArray()
        if (points.size <= MAX_CHARS) return shown
        val head = String(points, 0, MAX_CHARS).trimEnd()
        return head + if (HAN.containsMatchIn(head)) "……" else "…"
    }
}

/** Channel ids and notification id ranges of the reminder notifications. */
object ReminderNotificationIds {
    /** CH3 "待核对 / To check": per-item to-check notifications, low importance. */
    const val CHANNEL_TO_CHECK = "cf_to_check"

    /** CH4 "每日摘要 / Daily digest": at most one a day, low importance. */
    const val CHANNEL_DIGEST = "cf_daily_digest"

    const val DIGEST = 1006

    /** "N earlier nudges", the fold of the oldest reminder notifications near the system's per-app cap. */
    const val OLDER = 1007

    /** The first-run test nudge; an example, never in the record. */
    const val SAMPLE = 1008
    private const val NUDGE_BASE = 8000
    private const val TO_CHECK_BASE = 9100
    private const val SUMMARY_BASE = 10_200
    private const val MASK = 0x3FF

    fun nudgeId(postId: String): Int = NUDGE_BASE + (postId.hashCode() and MASK)

    fun toCheckId(postId: String): Int = TO_CHECK_BASE + (postId.hashCode() and MASK)

    /** One group summary per reading session. */
    fun summaryId(group: String): Int = SUMMARY_BASE + (group.hashCode() and MASK)

    /** A per-post reminder notification (not a summary, the digest, the fold or the sample). */
    fun isReminder(id: Int): Boolean = id in NUDGE_BASE..NUDGE_BASE + MASK || id in TO_CHECK_BASE..TO_CHECK_BASE + MASK

    /** The group of [post]'s notifications: its reading session, else its app. */
    fun groupOf(post: ReminderPostUi): String = "cf_reminders_" + (post.sessionId ?: post.appPackage ?: "all")
}

class ReminderNotifier(base: Context, private val lockedNow: () -> Boolean = { false }) {
    private val context = AppLanguageContext(base)
    private val nm: NotificationManager? = base.getSystemService(NotificationManager::class.java)

    /** One posted reminder notification: its full form and its count-only (locked) form, both without alerting again. */
    private class Shown(val full: () -> android.app.Notification, val locked: () -> android.app.Notification)

    private val shown = java.util.concurrent.ConcurrentHashMap<Int, Shown>()

    /**
     * Channels: CH3 "To check" exists only once the user switched to-check
     * items to one notification each; CH4 "Daily digest" only once the digest is on (first-run setup or Settings). Both low
     * importance. Called whenever the reminder settings change. (A channel is kept once created; Android restores a
     * deleted channel's settings anyway.)
     */
    fun syncChannels(settings: com.cognitivefirewall.android.ui.reminder.ReminderSettings) {
        val manager = nm ?: return
        val texts = context.snapshot()
        val wanted = ArrayList<NotificationChannel>()
        if (settings.lookUpPerItem || settings.payCheckPerItem) {
            wanted += NotificationChannel(ReminderNotificationIds.CHANNEL_TO_CHECK, texts.getString(R.string.channel_to_check_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = texts.getString(R.string.channel_to_check_desc)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        }
        if (settings.digestNotification) {
            wanted += NotificationChannel(ReminderNotificationIds.CHANNEL_DIGEST, texts.getString(R.string.channel_digest_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = texts.getString(R.string.channel_digest_desc)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        }
        try {
            if (wanted.isNotEmpty()) manager.createNotificationChannels(wanted)
        } catch (_: RuntimeException) {
        }
    }

    /** CH1 turned off by the user in system settings (the Home card says so). */
    fun nudgeChannelBlocked(): Boolean = try {
        nm?.getNotificationChannel(NudgeChannels.POP_UP)?.importance == NotificationManager.IMPORTANCE_NONE
    } catch (_: RuntimeException) {
        false
    }

    /**
     * N1 / N2 for the nudges of [post] on [route] (POP_UP or SHADE). Unlocked, the collapsed view's second line is the
     * sentence (the system cuts it); expanded (BigTextStyle) shows each whole sentence (cut at ~80 characters) with its
     * consequence phrase. Locked: only the count (public version + the lock-screen forms). False when nothing was posted.
     */
    fun notifyNudges(post: ReminderPostUi, route: Route): Boolean {
        if (route == Route.DIGEST_ONLY) return false
        return postNudges(post, post.nudges, quiet = route == Route.SHADE)
    }

    private fun postNudges(post: ReminderPostUi, nudges: List<com.cognitivefirewall.android.ui.reminder.ReminderClaimUi>, quiet: Boolean): Boolean {
        if (nudges.isEmpty()) return false
        // CH2 is not used: a SHADE route would be CH1, silent.
        val channel = NudgeChannels.POP_UP
        val texts = context.snapshot()
        val n = nudges.size
        val hidden = texts.getString(R.string.reminder_number_hidden)
        // The title is just the count ("{N} 条提醒", the same words as the lock screen); collapsed, the first sentence;
        // expanded, each sentence with the SHORT consequence phrase under it.
        val title = texts.resources.getQuantityString(R.plurals.notif_public_nudges, n, n)
        val body = quoted(texts, nudges.first(), hidden)
        val expanded = listed(texts, nudges, hidden)
        val public = publicVersion(texts, channel, texts.resources.getQuantityString(R.plurals.notif_public_nudges, n, n))
        val ok = post(
            ReminderNotificationIds.nudgeId(post.id), channel, texts, title, body, expanded, subText(texts, post), public, open(post.id, MainActivity.OPEN_REMINDER),
            ReminderNotificationIds.groupOf(post), quiet = quiet,
        )
        if (ok) afterPost(ReminderNotificationIds.groupOf(post))
        return ok
    }

    /**
     * N4 / N5 for the to-check items of [post] that the user wants one by one (CH3, never a pop-up). The title is the
     * count ("{N} 条待核对", as on the lock screen), the body the first sentence; never the word "scam".
     */
    fun notifyToCheck(post: ReminderPostUi, items: List<com.cognitivefirewall.android.ui.reminder.ReminderClaimUi>): Boolean =
        postToCheck(post, items, quiet = false)

    private fun postToCheck(post: ReminderPostUi, items: List<com.cognitivefirewall.android.ui.reminder.ReminderClaimUi>, quiet: Boolean): Boolean {
        if (items.isEmpty()) return false
        val channel = ReminderNotificationIds.CHANNEL_TO_CHECK
        val texts = context.snapshot()
        val hidden = texts.getString(R.string.reminder_number_hidden)
        val title = texts.resources.getQuantityString(R.plurals.notif_public_to_check, items.size, items.size)
        val body = quoted(texts, items.first(), hidden)
        val expanded = listed(texts, items, hidden)
        val public = publicVersion(texts, channel, title)
        val ok = post(ReminderNotificationIds.toCheckId(post.id), channel, texts, title, body, expanded, subText(texts, post), public, open(post.id, MainActivity.OPEN_REMINDER), ReminderNotificationIds.groupOf(post), quiet = quiet)
        if (ok) afterPost(ReminderNotificationIds.groupOf(post))
        return ok
    }

    /** DG1 / DG2 (counts only: no app, no category, no sentence). Opens today's digest (DG3). */
    fun notifyDigest(counts: DigestCounts): Boolean {
        if (counts.isEmpty) return false
        val channel = ReminderNotificationIds.CHANNEL_DIGEST
        val texts = context.snapshot()
        val r = texts.resources
        val parts = listOfNotNull(
            counts.nudges.takeIf { it > 0 }?.let { r.getQuantityString(R.plurals.digest_notif_nudges, it, it) },
            counts.toCheck.takeIf { it > 0 }?.let { r.getQuantityString(R.plurals.digest_notif_to_check, it, it) },
        )
        val body = if (parts.size == 2) texts.getString(R.string.digest_notif_both, parts[0], parts[1]) else parts.single()
        val title = texts.getString(R.string.digest_notif_title)
        val public = publicVersion(texts, channel, title, titleIsAppName = true)
        return post(ReminderNotificationIds.DIGEST, channel, texts, title, body, body, null, public, open(null, MainActivity.OPEN_TODAY), null)
    }

    /** The first-run test nudge (an example: it names no app and is not kept in the record). */
    fun notifySample(): Boolean {
        val channel = NudgeChannels.POP_UP
        val texts = context.snapshot()
        val title = texts.resources.getQuantityString(R.plurals.notif_public_nudges, 1, 1)
        val body = texts.getString(R.string.onboarding_sample_nudge_body)
        val public = publicVersion(texts, channel, texts.resources.getQuantityString(R.plurals.notif_public_nudges, 1, 1))
        return post(ReminderNotificationIds.SAMPLE, channel, texts, title, body, body, null, public, open(null, MainActivity.OPEN_APP), null)
    }

    /**
     * After a reminder notification went up: refresh its group's summary (N3) and keep the shade under the cap by
     * folding the oldest reminder notifications into "N earlier nudges" (opens the record, which keeps every entry).
     */
    private fun afterPost(group: String) {
        try {
            val manager = nm ?: return
            val ours = manager.activeNotifications.filter { ReminderNotificationIds.isReminder(it.id) && (it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY) == 0 }.sortedBy { it.postTime }
            val excess = ours.size - com.cognitivefirewall.android.ui.reminder.ReminderDeliveryPolicy.MAX_IN_SHADE
            val touched = LinkedHashSet<String>().apply { add(group) }
            if (excess > 0) {
                val olderShown = manager.activeNotifications.any { it.id == ReminderNotificationIds.OLDER }
                olderCount = (if (olderShown) olderCount else 0) + excess
                for (old in ours.take(excess)) {
                    old.notification.group?.let(touched::add)
                    shown.remove(old.id)
                    manager.cancel(old.id)
                }
                notifyOlder(olderCount)
            }
            touched.forEach(::updateSummary)
        } catch (_: RuntimeException) {
        }
    }

    @Volatile
    private var olderCount = 0

    private fun notifyOlder(n: Int) {
        val channel = NudgeChannels.POP_UP
        val texts = context.snapshot()
        val title = texts.resources.getQuantityString(R.plurals.notif_older_nudges, n, n)
        val public = publicVersion(texts, channel, title)
        post(ReminderNotificationIds.OLDER, channel, texts, title, "", "", null, public, open(null, MainActivity.OPEN_RECORD), null, quiet = true)
    }

    /** N3: "{n} reading nudges" from {App1} and {App2} / {App1} and {k} other apps; never alerts (children alert). */
    private fun updateSummary(group: String) {
        val manager = nm ?: return
        val children = manager.activeNotifications.filter { ReminderNotificationIds.isReminder(it.id) && (it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY) == 0 && it.notification.group == group }
        val id = ReminderNotificationIds.summaryId(group)
        if (children.isEmpty()) {
            shown.remove(id)
            manager.cancel(id)
            return
        }
        val texts = context.snapshot()
        val n = children.size
        val apps = children.mapNotNull { it.notification.extras.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT)?.toString() }.distinct()
        val zh = texts.resources.configuration.locales[0].language == "zh"
        val body = when (apps.size) {
            0 -> ""
            1 -> texts.getString(R.string.notif_group_from_one, apps[0])
            2 -> texts.getString(R.string.notif_group_from_two, apps[0], apps[1])
            else -> (if (zh) apps.size else apps.size - 1).let { k -> texts.resources.getQuantityString(R.plurals.notif_group_from_many, k, apps[0], k) }
        }
        val title = texts.resources.getQuantityString(R.plurals.notif_public_nudges, n, n)
        val channel = NudgeChannels.POP_UP
        val public = publicVersion(texts, channel, title)
        post(id, channel, texts, title, body, body, null, public, open(null, MainActivity.OPEN_TODAY), group, summary = true, quiet = true)
    }

    /**
     * An item of [post] was deleted. For each of the post's two notifications that is STILL in the shade: re-post
     * it silently with what is left ([nudges] / [toCheck]: the items it would carry now), or cancel it when nothing is left,
     * so no deleted sentence stays in the shade or on the lock screen. A swiped-away or never-posted one is not brought back.
     */
    fun refreshPost(post: ReminderPostUi, nudges: List<com.cognitivefirewall.android.ui.reminder.ReminderClaimUi>, toCheck: List<com.cognitivefirewall.android.ui.reminder.ReminderClaimUi>) {
        try {
            val manager = nm ?: return
            val active = manager.activeNotifications.map { it.id }.toSet()
            val nudgeId = ReminderNotificationIds.nudgeId(post.id)
            val toCheckId = ReminderNotificationIds.toCheckId(post.id)
            var cancelled = false
            if (nudgeId in active) {
                if (nudges.isEmpty() || !postNudges(post, nudges, quiet = true)) { shown.remove(nudgeId); manager.cancel(nudgeId); cancelled = true }
            }
            if (toCheckId in active) {
                if (toCheck.isEmpty() || !postToCheck(post, toCheck, quiet = true)) { shown.remove(toCheckId); manager.cancel(toCheckId); cancelled = true }
            }
            if (cancelled) updateSummary(ReminderNotificationIds.groupOf(post))
        } catch (_: RuntimeException) {
        }
    }

    fun cancelPost(postId: String) {
        try {
            shown.remove(ReminderNotificationIds.nudgeId(postId))
            shown.remove(ReminderNotificationIds.toCheckId(postId))
            val groups = nm?.activeNotifications?.filter { it.id == ReminderNotificationIds.nudgeId(postId) || it.id == ReminderNotificationIds.toCheckId(postId) }
                ?.mapNotNull { it.notification.group }.orEmpty()
            nm?.cancel(ReminderNotificationIds.nudgeId(postId))
            nm?.cancel(ReminderNotificationIds.toCheckId(postId))
            groups.distinct().forEach(::updateSummary)
        } catch (_: RuntimeException) {
        }
    }

    /** The app name; debug SAMPLE / fake-model posts add "调试示例" / "debug sample" (fake data is labelled everywhere). */
    private fun subText(texts: Context, post: ReminderPostUi): String? =
        if (!post.sample) post.appLabel else listOfNotNull(post.appLabel, texts.getString(R.string.reminder_sample_tag)).joinToString(" · ")

    private fun publicVersion(texts: Context, channel: String, line: String, titleIsAppName: Boolean = true) =
        NotificationCompat.Builder(texts, channel)
            .setSmallIcon(R.drawable.ic_stat_protection)
            .setColor(com.cognitivefirewall.android.ui.theme.BRAND_VERMILION_ARGB)
            .setContentTitle(if (titleIsAppName) texts.getString(R.string.app_name) else line)
            .setContentText(line)
            .setLocalOnly(true)
            .build()

    private fun post(
        id: Int,
        channel: String,
        texts: Context,
        title: String,
        body: String,
        expanded: String,
        app: String?,
        public: android.app.Notification,
        tap: PendingIntent,
        group: String?,
        summary: Boolean = false,
        quiet: Boolean = false,
    ): Boolean {
        if (!NotificationPermission.canPost(context, channel)) return false
        fun full(again: Boolean): android.app.Notification {
            val builder = NotificationCompat.Builder(texts, channel)
                .setSmallIcon(R.drawable.ic_stat_protection)
                // Brand vermilion accent (small icon, app name). Android 12+ cannot tint a whole normal notification.
                .setColor(com.cognitivefirewall.android.ui.theme.BRAND_VERMILION_ARGB)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(expanded))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(public)
                .setLocalOnly(true)
                .setAutoCancel(true)
                // No category; setOnlyAlertOnce only on a re-post: a new pop-up must be able to peek.
                .setContentIntent(tap)
            if (app != null) builder.setSubText(app)
            groupInto(builder, group, summary)
            if (again || quiet) builder.setOnlyAlertOnce(true)
            if (quiet) builder.setSilent(true)
            return builder.build()
        }
        fun locked(again: Boolean): android.app.Notification {
            val builder = NotificationCompat.Builder(texts, channel)
                .setSmallIcon(R.drawable.ic_stat_protection)
                .setColor(com.cognitivefirewall.android.ui.theme.BRAND_VERMILION_ARGB)
                .setContentTitle(public.extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
                .setContentText(public.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setLocalOnly(true)
                .setAutoCancel(true)
                .setContentIntent(tap)
            groupInto(builder, group, summary)
            if (again || quiet) builder.setOnlyAlertOnce(true)
            if (quiet) builder.setSilent(true)
            return builder.build()
        }
        return try {
            NotificationManagerCompat.from(context).notify(id, if (lockedNow()) locked(false) else full(false))
            shown[id] = Shown({ full(true) }, { locked(true) })
            true
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    /**
     * Screen off / still locked → every reminder notification still in the shade shows its count-only form; unlocked → its
     * full form. Swiped-away notifications are not brought back (only active ids are re-posted).
     */
    fun onScreenTransition(transition: com.cognitivefirewall.android.platform.wake.ScreenTransition) {
        val toLocked = when (transition) {
            com.cognitivefirewall.android.platform.wake.ScreenTransition.SCREEN_OFF -> true
            com.cognitivefirewall.android.platform.wake.ScreenTransition.USER_PRESENT -> false
            com.cognitivefirewall.android.platform.wake.ScreenTransition.SCREEN_ON -> if (lockedNow()) true else return
        }
        try {
            val active = nm?.activeNotifications?.map { it.id }?.toSet() ?: return
            shown.keys.retainAll(active)
            for ((id, forms) in shown) NotificationManagerCompat.from(context).notify(id, if (toLocked) forms.locked() else forms.full())
        } catch (_: SecurityException) {
        } catch (_: RuntimeException) {
        }
    }

    private fun quoted(texts: Context, c: com.cognitivefirewall.android.ui.reminder.ReminderClaimUi, hidden: String): String =
        texts.getString(R.string.notif_sentence, NotificationSentenceText.cut(c.sentence, hidden))

    /** Expanded view: each sentence, the short consequence phrase on the next line (none for a pay check). */
    private fun listed(texts: Context, items: List<com.cognitivefirewall.android.ui.reminder.ReminderClaimUi>, hidden: String): String =
        items.joinToString("\n\n") { c ->
            listOfNotNull(quoted(texts, c, hidden), c.consequence?.let { texts.getString(ReminderText.shortConsequence(it)) }).joinToString("\n")
        }

    /** Children alert, the summary never does. */
    private fun groupInto(builder: NotificationCompat.Builder, group: String?, summary: Boolean) {
        if (group == null) return
        builder.setGroup(group).setGroupSummary(summary).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
    }

    private fun open(postId: String?, reason: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_REASON, reason)
            if (postId != null) putExtra(MainActivity.EXTRA_REMINDER_POST, postId)
        }
        val request = REQUEST_BASE + ((postId ?: reason).hashCode() and 0x3FF)
        return PendingIntent.getActivity(context, request, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private companion object {
        const val REQUEST_BASE = 70_000
    }
}

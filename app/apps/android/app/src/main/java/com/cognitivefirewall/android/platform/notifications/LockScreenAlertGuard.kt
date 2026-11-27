package com.cognitivefirewall.android.platform.notifications

/*
 * While the phone is locked a SCAM ALERT shows only the app name as its title
 * ("戳泡泡" / "Unbubble") and the text "诈骗风险提醒" / "Scam risk alert" — no excerpt, no score, no source app, no
 * reasons — whatever the system "show sensitive content" setting says; the full alert comes back after unlock. The app
 * name is the lock-screen title.
 *
 * The same mechanism as the nudge ([LockScreenNudgeGuard], whose file comment explains why Android cannot do this with
 * VISIBILITY_PRIVATE and a public version), one guard per notification kind: scam alerts are not one notification but
 * several (one id per alert, NotificationIds.alertId), they live 24 hours (their excerpt's lifetime) instead of 10
 * minutes, and they are safety warnings, so where the nudge is removed the alert keeps its minimal form instead:
 *
 * - FULL (unlocked, with a keep-alive): the full alert (item, "疑似诈骗" + its own score, the template reasons),
 *   VISIBILITY_SECRET (a missed lock still shows nothing on a secure lock screen). A tap opens the app and reports the
 *   alert's serial ([opened]): a tapped alert is never shown again.
 * - LOCKED (screen off or keyguard showing, or no keep-alive): the same id re-rendered with only the title "戳泡泡" /
 *   "Unbubble" and the text "诈骗风险提醒" / "Scam risk alert" (VISIBILITY_PUBLIC: nothing private), its own post time, its
 *   remaining lifetime. A held alert's locked form is NOT auto-cancelled: a tap on the lock screen unlocks, opens the app
 *   and keeps the alert, which comes back in full after the unlock (that tap is the natural way to read it).
 *
 * In either form, an alert is posted at once (no pacing, no extra request), on its own channel with that
 * channel's importance, sound and vibration (a NEW alert alerts in whichever form it is posted; only re-renders are
 * setOnlyAlertOnce), the policy's dedupe decides upstream, it times out after 24 hours, and both delete actions remove it.
 *
 * Transitions: the nudge's ([NudgeScreenTransitions] over a [LockScreenFormsGroup]): hide at SCREEN_OFF (and at SCREEN_ON
 * with the keyguard up), restore after USER_PRESENT / SCREEN_ON without a keyguard, after the 600 ms settle and the
 * unlock re-checks.
 *
 * Paced and verified re-renders: NotificationManager silently drops UPDATES of an app's notifications while
 * the app's enqueue rate is above 5 per second ("Shedding events"; notify() returns normally). So one pass re-renders at
 * most [BURST] alerts, the platform runs follow-up passes ([followUp], one re-render each, [NudgeScreenTransitions.PASS_MS]
 * apart) while [pendingPass], and every re-render is checked against the shade's form marker: a minimal form the shade
 * does not show [CONFIRM_MS] after its post is posted again, up to [MAX_TRIES] times, then the alert is removed (privacy
 * first); a full form that does not show is left minimal until the next unlock.
 *
 * Never stale or deleted after unlock: an alert is shown in full again only while this process holds it, only while it
 * is still listed in the shade (dismissed — its delete intent reports it, [dismissed] —, tapped in full — its content
 * intent reports it, [opened] —, timed out or replaced → forgotten, never resurrected), only before its deadline, only
 * while its item is still valid ([AlertNotificationPort.stillValid]: the wall clock agrees with its age, the excerpt
 * store expires by wall clock), only while the process has a keep-alive ([AlertNotificationPort.keepAlive]), and never
 * after "Delete all local data" / "Delete local history" ([clearAndCancel]).
 *
 * Differences from the nudge, each because an alert is a safety warning that lives 24 hours:
 * - An alert hidden while the shade does not list it yet (posted less than [IN_FLIGHT_GRACE_MS] before the screen-off)
 *   stays restorable: a swipe within that time is still reported by its delete intent, a tap by its content intent.
 * - Alerts this process did not post (posted before a process restart; an older build without the markers):
 *   - in their FULL form at a screen-off or at process start while locked: ADOPTED when the platform could capture the
 *     notification from the shade ([ShownAlert.adoptable], the posted notification itself, kept in memory like any held
 *     alert) and it carries its serial ([ShownAlert.serial], so the earlier process's delete intent still matches it), so
 *     they come back in full after unlock; otherwise re-rendered in the minimal form ([AlertNotificationPort.postLocked]);
 *     with no known deadline they are removed;
 *   - in their LOCKED form (the process died while locked: the content is gone): KEPT as they are, also after unlock,
 *     until their own timeout or a new alert that takes their id. They warn without content; History has the item.
 * - No keep-alive (accessibility service switched off, screen recording mode ended — on Android 15 QPR1+ at every lock —,
 *   or a process started without one; the process may become cached and miss SCREEN_OFF): every alert is re-rendered in
 *   its minimal form and stays held; it comes back in full only once a keep-alive is back and the phone is unlocked
 *   (forgetting the payloads instead would mean that in screen recording mode no alert ever comes back in full).
 *
 * Pure (JVM-tested in LockScreenAlertGuardTest); payloads are kept in memory only, at most [MAX_HELD], until their
 * deadline is next checked (expiry timers, the next screen event), and never logged.
 */

/** One scam alert in the shade, as the platform reads it back: id, form marker, deadline, serial — never its text. */
class ShownAlert<T>(
    val id: Int,
    /** FULL, LOCKED, or UNKNOWN (no form marker: an older build). */
    val form: ShownNudge,
    /** Its deadline on the guard's monotonic clock (from its marker, else estimated from its post time); null = unknown. */
    val deadlineMonoMs: Long?,
    /** A full alert this process did not post, captured from the shade so that it can be shown in full again; else null. */
    val adoptable: T? = null,
    /** The serial in its marker (the one its delete intent reports); null when it has none (an older build). */
    val serial: Long? = null,
)

/** The platform side ([ProtectionNotifications]); every call is quick and may run on any thread. */
interface AlertNotificationPort<T> {
    /** Screen off OR keyguard showing (secure or not, Smart Lock too). Unknown counts as locked (fail closed). */
    fun lockedNow(): Boolean

    /**
     * Whether the process has a keep-alive now (accessibility service bound, or screen recording running). Without one it
     * may become cached and miss the next SCREEN_OFF, so no alert is shown in full.
     */
    fun keepAlive(): Boolean = true

    /**
     * Posts alert [id] in [form] (same id: replaces what is there), timing out at [deadlineMonoMs] (remaining timeout
     * computed right before the post; false, nothing posted, when less than [LockScreenAlertGuard.MIN_REMAINING_MS] is
     * left). [update] = a re-render of an alert already in the shade: it must not alert again. [serial] names the alert
     * (the same for all its re-renders); its delete intent reports it back to [LockScreenAlertGuard.dismissed] and its
     * full form's content intent to [LockScreenAlertGuard.opened].
     */
    fun post(id: Int, payload: T, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean

    /** Re-renders alert [id], which this process cannot show in full, in its LOCKED form until [deadlineMonoMs]. */
    fun postLocked(id: Int, deadlineMonoMs: Long): Boolean

    /** The scam alerts in the shade now (any form); null when the shade cannot be read. */
    fun shown(): List<ShownAlert<T>>?

    /** Removes alert [id] (best effort). */
    fun cancel(id: Int)

    /** Whether [payload]'s item is still the one to show in full (e.g. no wall-clock jump that purged its excerpt). */
    fun stillValid(payload: T): Boolean = true
}

/** A scam alert's lifetime in the shade (its excerpt's, HISTORY_EXCERPT_TTL_MS; LockScreenAlertGuardTest pins both). */
const val ALERT_TIMEOUT_MS: Long = 24L * 60 * 60 * 1000

/**
 * Lock-state handling of the scam alerts (several at once, one notification id each). See the file comment.
 *
 * @param monoNowMs monotonic clock (elapsedRealtime): wall-clock changes neither shorten nor extend an alert.
 * @param firstSerial the first alert's serial; the platform passes elapsedRealtime at process start, so a delete intent
 *   of a previous process's alert never matches a NEW alert of this one (an adopted alert keeps its own serial).
 */
class LockScreenAlertGuard<T : Any>(
    private val port: AlertNotificationPort<T>,
    private val monoNowMs: () -> Long,
    private val lifetimeMs: Long = ALERT_TIMEOUT_MS,
    firstSerial: Long = 1L,
    private val maxHeld: Int = MAX_HELD,
) : LockScreenForms {
    private class Held<T>(val id: Int, val payload: T, val serial: Long, val deadlineMs: Long, var form: NudgeForm, var postedAtMs: Long) {
        /** The last post of [form] has not been seen in the shade yet. */
        var unconfirmed: Boolean = true

        /** Posts of [form] in a row (the shade may drop updates). */
        var tries: Int = 1

        fun posted(form: NudgeForm, now: Long, again: Boolean) {
            this.form = form
            postedAtMs = now
            unconfirmed = true
            tries = if (again) tries + 1 else 1
        }

        fun confirmed() {
            unconfirmed = false
            tries = 0
        }
    }

    /** An alert this process cannot show in full, re-rendered minimal: its posts the shade did not show yet. */
    private class Orphan(var tries: Int, var postedAtMs: Long)

    /** By notification id, in the order they were taken (oldest first). */
    private val held = LinkedHashMap<Int, Held<T>>()
    private val orphans = HashMap<Int, Orphan>()
    private var nextSerial = firstSerial

    /** A re-render was left for a follow-up pass (pacing) or not confirmed yet ([pendingPass]). */
    private var pending = false

    /**
     * A new alert (called only for an alert the policy decided to show): FULL when the phone is unlocked (and the process
     * has a keep-alive), LOCKED otherwise; alerts like any new notification (sound and vibration as its channel says).
     * Returns whether it was posted. [allowed] (the platform passes the protection gates' canAutoAlert) is checked FIRST,
     * inside this lock (the keep-alive may have gone since the caller's own check).
     */
    @Synchronized
    fun show(id: Int, payload: T, allowed: () -> Boolean = { true }): Boolean {
        if (!allowed()) return false
        val now = monoNowMs()
        val deadline = now + lifetimeMs
        val serial = nextSerial++
        val form = if (minimalOnly()) NudgeForm.LOCKED else NudgeForm.FULL
        if (!port.post(id, payload, form, deadline, update = false, serial)) return false
        // The same id (a slot reused) now shows this alert: whatever was held under it is gone from the shade.
        held.remove(id)
        orphans.remove(id)
        val h = Held(id, payload, serial, deadline, form, now)
        if (form == NudgeForm.FULL && minimalOnly()) {
            // The screen went off between the check and the post: re-rendered at once (tried twice: a lost safety
            // warning is the worse outcome); removed only when both fail.
            val ok = port.post(id, payload, NudgeForm.LOCKED, deadline, update = true, serial) ||
                port.post(id, payload, NudgeForm.LOCKED, deadline, update = true, serial)
            if (!ok) {
                port.cancel(id)
                return false
            }
            h.posted(NudgeForm.LOCKED, now, again = false)
            pending = true
        }
        held[id] = h
        if (held.size > maxHeld) trim(port.shown(), now)
        return true
    }

    /**
     * Screen off / keyguard up: no alert stays in its full form. Re-renders at most [BURST] alerts now; the rest, and the
     * check that the shade shows each minimal form, are left to [followUp] ([pendingPass]).
     */
    @Synchronized
    override fun hide() = hidePass(BURST)

    /** Unlocked with a keep-alive → [restore]; otherwise (still locked, or no keep-alive) → [hide]. */
    @Synchronized
    override fun sync() {
        if (minimalOnly()) hide() else restore()
    }

    /** One paced follow-up pass (at most one re-render): towards the minimal forms or the full forms, as [sync]. */
    @Synchronized
    override fun followUp() {
        if (minimalOnly()) hidePass(1) else restorePass(1)
    }

    @Synchronized
    override fun pendingPass(): Boolean = pending

    /**
     * After unlock (with a keep-alive): every held LOCKED alert becomes FULL again with its remaining lifetime, if (and
     * only if) it is still listed in the shade and not expired, deleted, dismissed, tapped, replaced or invalid; at most
     * [BURST] now, the rest in [followUp] passes. Minimal alerts this process does not hold stay as they are.
     */
    @Synchronized
    fun restore() {
        if (minimalOnly()) return
        restorePass(BURST)
    }

    /** The unlock re-checks' condition ([NudgeScreenTransitions]): a held alert waits in its locked form for a restore. */
    @Synchronized
    override fun waitingForUnlock(): Boolean = held.values.any { it.form == NudgeForm.LOCKED } && port.keepAlive()

    /**
     * The user dismissed the alert with [serial] (its delete intent: swiped away or "Clear all"): forgotten, and a
     * re-render that raced the dismissal is removed too. A serial this process does not hold changes nothing.
     */
    @Synchronized
    fun dismissed(serial: Long) {
        val h = held.values.firstOrNull { it.serial == serial } ?: return
        forgetAndCancel(h)
    }

    /**
     * The user tapped the FULL alert with [serial] (its content intent, verified by the platform): it opened the app and
     * auto-cancel removed it. Forgotten like a dismissal, so a locked re-render that raced the tap (a screen-off within the
     * in-flight grace) is removed too and never restored.
     */
    @Synchronized
    fun opened(serial: Long) = dismissed(serial)

    /**
     * "Delete all local data" / "Delete local history": forgets every held alert and removes it in ONE step, so an alert
     * posted in between can neither stay held without a notification nor be brought back later.
     */
    @Synchronized
    fun clearAndCancel() {
        for (h in held.values.toList()) forgetAndCancel(h)
        orphans.clear()
        pending = false
    }

    /** Forgets every alert without touching the shade (when there is no notification manager). */
    @Synchronized
    fun clear() {
        held.clear()
        orphans.clear()
        pending = false
    }

    /**
     * Drops every payload whose deadline has passed (scheduled by the platform) and removes its notification should it
     * still be there (normally its own timeout removed it already).
     */
    @Synchronized
    fun expire() {
        val now = monoNowMs()
        for (h in held.values.toList()) if (h.deadlineMs - now < MIN_REMAINING_MS) forgetAndCancel(h)
    }

    /** The earliest deadline held (the platform's expiry timers), null when nothing is held. */
    @Synchronized
    fun nextDeadlineMs(): Long? = held.values.minOfOrNull { it.deadlineMs }

    /** Test / diagnostics only: the form of each held alert by id. */
    @Synchronized
    fun heldForms(): Map<Int, NudgeForm> = held.values.associate { it.id to it.form }

    /** Test / diagnostics only: the serial held for [id], null when none. */
    @Synchronized
    fun serialOf(id: Int): Long? = held[id]?.serial

    /** Nothing may be in its full form: locked, or no keep-alive. */
    private fun minimalOnly(): Boolean = port.lockedNow() || !port.keepAlive()

    /**
     * Towards the minimal forms, with at most [budget] re-renders. A held FULL alert is re-rendered LOCKED (removed when
     * that fails); one that is no longer listed (and not just posted) is forgotten; a LOCKED one whose shade marker still
     * reads FULL [CONFIRM_MS] after its post (the update was dropped) is posted again, and removed after [MAX_TRIES].
     * Alerts this process does not hold: a full or unmarked one is adopted (captured, with its serial) or else re-rendered
     * minimal; a minimal one stays.
     */
    private fun hidePass(budget: Int) {
        val now = monoNowMs()
        val shade = port.shown()
        var left = budget
        var more = false
        // Alerts handled below as held are never treated again as alerts this process does not hold.
        val heldIds = held.keys.toSet()
        for (h in held.values.toList()) {
            if (h.deadlineMs - now < MIN_REMAINING_MS) {
                forgetAndCancel(h)
                continue
            }
            val s = shade?.firstOrNull { it.id == h.id }
            if (shade != null && s == null) {
                if (inFlight(h, now)) {
                    // Not listed yet: hidden (privacy first) and still restorable; checked again in the next pass.
                    if (h.form == NudgeForm.FULL) {
                        if (left > 0) {
                            left--
                            if (!postOrForget(h, NudgeForm.LOCKED, now, again = false)) continue
                        }
                    }
                    more = true
                } else {
                    // Dismissed, tapped, timed out or replaced: nothing to hide, nothing to bring back.
                    held.remove(h.id)
                }
                continue
            }
            when (h.form) {
                NudgeForm.FULL -> {
                    // A full restore the shade dropped (it still shows the minimal form): nothing to post.
                    if (s != null && s.form == ShownNudge.LOCKED && now - h.postedAtMs >= CONFIRM_MS) {
                        h.form = NudgeForm.LOCKED
                        h.confirmed()
                        continue
                    }
                    if (left == 0) {
                        more = true
                        continue
                    }
                    left--
                    // An unreadable shade counts as listed: re-rendered (privacy first).
                    if (postOrForget(h, NudgeForm.LOCKED, now, again = false)) more = true
                }
                NudgeForm.LOCKED -> {
                    if (s == null) continue // unreadable shade: nothing to verify
                    if (s.form == ShownNudge.LOCKED) {
                        h.confirmed()
                        continue
                    }
                    // The shade still shows the full (or another) form.
                    if (h.unconfirmed && now - h.postedAtMs < CONFIRM_MS) {
                        more = true
                        continue
                    }
                    if (h.tries >= MAX_TRIES) {
                        // NotificationManager keeps dropping the minimal form: removed rather than left full.
                        forgetAndCancel(h)
                        continue
                    }
                    if (left == 0) {
                        more = true
                        continue
                    }
                    left--
                    if (postOrForget(h, NudgeForm.LOCKED, now, again = true)) more = true
                }
            }
        }
        for (s in shade.orEmpty()) {
            if (s.id in heldIds) continue
            when (lockNotHeld(s, now, left > 0)) {
                Outcome.POSTED -> {
                    left--
                    more = true
                }
                Outcome.WAITING -> more = true
                Outcome.DONE -> Unit
            }
        }
        // Orphans no longer in the shade need no more checks.
        if (shade != null) orphans.keys.retainAll(shade.map { it.id }.toSet())
        pending = more
        trim(shade, now)
    }

    /**
     * Towards the full forms (unlocked, keep-alive), with at most [budget] re-renders. A held LOCKED alert still listed
     * (in either form) becomes FULL; not listed (dismissed on the lock screen, timed out) or unreadable → forgotten. A
     * FULL one whose shade marker still reads LOCKED [CONFIRM_MS] after its post (the update was dropped) is posted again,
     * up to [MAX_TRIES], then left minimal until the next unlock.
     */
    private fun restorePass(budget: Int) {
        val now = monoNowMs()
        val shade = port.shown()
        var left = budget
        var more = false
        for (h in held.values.toList()) {
            if (h.deadlineMs - now < MIN_REMAINING_MS) {
                forgetAndCancel(h)
                continue
            }
            val s = shade?.firstOrNull { it.id == h.id }
            if (h.form == NudgeForm.FULL) {
                // Verify a full post; a full alert no longer listed is forgotten at the next screen-off.
                if (s == null) continue
                if (s.form == ShownNudge.FULL) {
                    h.confirmed()
                    continue
                }
                if (s.form != ShownNudge.LOCKED) continue
                if (h.unconfirmed && now - h.postedAtMs < CONFIRM_MS) {
                    more = true
                    continue
                }
                if (h.tries >= MAX_TRIES) {
                    // Left minimal (it still warns) until the next unlock event.
                    h.form = NudgeForm.LOCKED
                    h.confirmed()
                    continue
                }
                if (left == 0) {
                    more = true
                    continue
                }
                left--
                if (port.post(h.id, h.payload, NudgeForm.FULL, h.deadlineMs, update = true, h.serial)) {
                    h.posted(NudgeForm.FULL, now, again = true)
                    more = true
                    if (lockedAgain()) return
                }
                continue
            }
            if (!port.stillValid(h.payload)) {
                forgetAndCancel(h)
                continue
            }
            // FULL here only when the shade has not caught up with the LOCKED re-render yet (same alert either way).
            if (s == null || (s.form != ShownNudge.LOCKED && s.form != ShownNudge.FULL)) {
                // Dismissed on the lock screen, timed out, or unreadable: the full form is never resurrected. A minimal
                // form that may still be there times out by itself.
                held.remove(h.id)
                continue
            }
            if (left == 0) {
                more = true
                continue
            }
            left--
            if (port.post(h.id, h.payload, NudgeForm.FULL, h.deadlineMs, update = true, h.serial)) {
                h.posted(NudgeForm.FULL, now, again = false)
                more = true
                if (lockedAgain()) return
            }
            // A failed restore keeps the minimal form; the next unlock event tries again until the deadline.
        }
        pending = more
    }

    /** Locked again between the check and a full post: everything hidden again at once. */
    private fun lockedAgain(): Boolean {
        if (!minimalOnly()) return false
        hidePass(BURST)
        return true
    }

    private enum class Outcome { POSTED, WAITING, DONE }

    /**
     * An alert in the shade this process does not hold: a full or unmarked one never stays. Adopted when the platform
     * captured it and it carries its serial (then held, LOCKED, and restorable like any held alert), else re-rendered
     * minimal; removed when its deadline is unknown or passed, the re-render fails, or the shade keeps dropping it. A
     * minimal one stays as it is. [canPost]: whether the pass has a re-render left.
     */
    private fun lockNotHeld(s: ShownAlert<T>, now: Long, canPost: Boolean): Outcome {
        if (s.form != ShownNudge.FULL && s.form != ShownNudge.UNKNOWN) {
            orphans.remove(s.id)
            return Outcome.DONE
        }
        val deadline = s.deadlineMonoMs
        if (deadline == null || deadline - now < MIN_REMAINING_MS) {
            orphans.remove(s.id)
            port.cancel(s.id)
            return Outcome.DONE
        }
        val o = orphans[s.id]
        if (o != null && now - o.postedAtMs < CONFIRM_MS) return Outcome.WAITING
        if (o != null && o.tries >= MAX_TRIES) {
            orphans.remove(s.id)
            port.cancel(s.id)
            return Outcome.DONE
        }
        if (!canPost) return Outcome.WAITING
        val captured = s.adoptable
        val serial = s.serial
        if (o == null && captured != null && serial != null) {
            // Its own serial: the earlier process's delete intent, or a swipe racing this re-render, still
            // matches it. Serials of an earlier process are below this process's first serial: no collision.
            if (port.post(s.id, captured, NudgeForm.LOCKED, deadline, update = true, serial)) {
                held[s.id] = Held(s.id, captured, serial, deadline, NudgeForm.LOCKED, now)
                return Outcome.POSTED
            }
        } else if (port.postLocked(s.id, deadline)) {
            if (o == null) orphans[s.id] = Orphan(1, now) else {
                o.tries++
                o.postedAtMs = now
            }
            return Outcome.POSTED
        }
        orphans.remove(s.id)
        port.cancel(s.id)
        return Outcome.DONE
    }

    /** Posts [form] for [h]; when that fails, [h] is forgotten and removed (never left full). Returns whether it posted. */
    private fun postOrForget(h: Held<T>, form: NudgeForm, now: Long, again: Boolean): Boolean {
        if (port.post(h.id, h.payload, form, h.deadlineMs, update = true, h.serial)) {
            h.posted(form, now, again)
            return true
        }
        forgetAndCancel(h)
        return false
    }

    private fun forgetAndCancel(h: Held<T>) {
        held.remove(h.id)
        port.cancel(h.id)
    }

    /**
     * Beyond [maxHeld]: first the held alerts the shade no longer lists (and not just posted), then the oldest is forgotten
     * (its notification stays; it is then an alert this process does not hold).
     */
    private fun trim(shade: List<ShownAlert<T>>?, now: Long) {
        if (held.size <= maxHeld) return
        if (shade != null) {
            val listed = shade.map { it.id }.toSet()
            for (h in held.values.toList()) {
                if (held.size <= maxHeld) break
                if (h.id !in listed && !inFlight(h, now)) held.remove(h.id)
            }
        }
        while (held.size > maxHeld) held.remove(held.keys.first())
    }

    /** NotificationManager enqueues asynchronously: right after a post the shade may not list it yet. */
    private fun inFlight(h: Held<T>, now: Long): Boolean = now - h.postedAtMs in 0 until IN_FLIGHT_GRACE_MS

    companion object {
        /** Below this, re-posting is pointless: the alert is removed instead. */
        const val MIN_REMAINING_MS: Long = LockScreenNudgeGuard.MIN_REMAINING_MS

        /** How long a just-posted alert counts as shown although the shade does not list it yet. */
        const val IN_FLIGHT_GRACE_MS: Long = LockScreenNudgeGuard.IN_FLIGHT_GRACE_MS

        /**
         * At most this many alerts are held for a restore: NotificationManagerService keeps at most 50 notifications per
         * app, so a 51st could not be listed anyway.
         */
        const val MAX_HELD: Int = 50

        /**
         * Re-renders in one pass of a screen transition (the nudge's own re-render comes first in the same burst):
         * NotificationManager drops updates above 5 per second (MAX_NOTIFICATION_ENQUEUE_RATE, an estimate that reacts
         * within a few updates); follow-up passes add one each.
         */
        const val BURST: Int = 3

        /** A re-render the shade does not show this long after its post was dropped: posted again. */
        const val CONFIRM_MS: Long = 1_000L

        /** Posts of one form in a row before the guard gives up (minimal: the alert is removed; full: left minimal). */
        const val MAX_TRIES: Int = 3
    }
}

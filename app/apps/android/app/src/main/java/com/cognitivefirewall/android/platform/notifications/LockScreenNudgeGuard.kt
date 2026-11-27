package com.cognitivefirewall.android.platform.notifications

import com.cognitivefirewall.android.platform.wake.OneShotTimer
import com.cognitivefirewall.android.platform.wake.ScreenTransition
import kotlin.math.abs

/*
 * While the phone is locked, a reading nudge shows ONLY its public version "1 条阅读提醒" / "1 reading nudge", whatever the
 * system "show sensitive content" setting says; the full nudge only after unlock.
 *
 * Android cannot do this with VISIBILITY_PRIVATE + a public version alone: with the system default ("show sensitive
 * content", lock_screen_allow_private_notifications=1) the lock screen shows the whole private notification, and an app
 * can neither read nor override that setting or a channel's lock-screen visibility. So the nudge itself changes form with
 * the lock state:
 *
 * - FULL (unlocked): the full nudge (item, problems, "存疑" score, self-question), posted VISIBILITY_SECRET. SECRET is the
 *   fail-safe: if a lock is ever missed below, by Android's rule a SECURE lock screen hides the notification completely
 *   instead of showing its content; a swipe-only keyguard is NOT covered: by the platform documentation it may show the
 *   full form then.
 *   A lock is missed when the process is not running (killed) or is CACHED: Android 14+
 *   delivers SCREEN_ON / SCREEN_OFF to a cached app only once it becomes active again (AOSP Notifier: deferral until
 *   active, most recent of one delivery group). The process becomes cached when its keep-alive goes: the accessibility
 *   service switched off, or screen recording mode ended with no Activity visible; so the nudge is forgotten and removed
 *   at that moment ([clearAndCancel] from ProtectionNotifications.onKeepAliveLost). A nudge decided just
 *   before that moment and posted just after it is refused: [show] re-checks the gates inside its lock (the gates
 *   close before the keep-alive goes).
 * - LOCKED (screen off or keyguard showing): the same notification id re-rendered with only the fixed title "1 条阅读提醒"
 *   (VISIBILITY_PUBLIC: it holds nothing private) — no excerpt, no score, no problems, no question, no custom view.
 *
 * Transitions (ScreenStateReceiver, a process-lifetime context-registered receiver, through [NudgeScreenTransitions]):
 * - SCREEN_OFF → [hide]: a FULL nudge still in the shade becomes LOCKED before the lock screen can be seen.
 * - USER_PRESENT (keyguard dismissed) or SCREEN_ON without a keyguard → [sync] (after a short settle delay, so that a
 *   tap on the lock-screen notification that unlocked the phone has removed it first) → [restore]: a LOCKED nudge still
 *   in the shade becomes FULL again, with its REMAINING lifetime (never a fresh 10 minutes).
 * - A nudge decided while the phone is locked (the gates normally prevent it; the controller can lag the screen state by
 *   a broadcast) is posted LOCKED and restored the same way; a screen-off between the lock check and the post is caught
 *   by a second check inside the same lock ([show], [restore]).
 * - Process start while locked ([hide] with nothing held): a full or unmarked nudge this process did not post (posted
 *   before a process restart, or by an older build without the form marker, VISIBILITY_PRIVATE then) is removed; it is
 *   removed the same way at any later screen-off. SECRET alone does not cover a swipe-only keyguard.
 *
 * Never stale or wrong after unlock: the full form is re-posted only for THE nudge this process posted last, only while
 * its notification is still listed in the shade (dismissed — its delete intent reports it, [dismissed] —, opened, timed
 * out or replaced → forgotten, never resurrected; a nudge that was not listed when it was hidden may have been
 * dismissed, so it is never restored either), only before its deadline and while its item is still valid
 * ([NudgeNotificationPort.stillValid]: a wall-clock jump may have purged the excerpt), and never after
 * "Delete all local data" / "Delete local history" ([clearAndCancel]). A LOCKED notification this process cannot
 * restore (the process restarted) is removed at unlock. Re-renders set setOnlyAlertOnce (`update = true`): they never
 * make a sound or vibrate, and a form that already popped up does not pop up again; System UI may pop the restored full
 * form up once, silently, when the earlier form never popped up. The pop-up of a new nudge, the
 * pacing (2 minutes, 10 per hour, once per item: the policy's job) and "no sound, no vibration" are unaffected.
 * Pure (JVM-tested in LockScreenNudgeGuardTest); the payload is kept in memory only, until its deadline is next checked
 * (timers about 10 minutes after the post — later while the phone sleeps — or the next screen event), and never logged.
 */

/** What the one nudge notification shows. */
enum class NudgeForm {
    /** The whole nudge; VISIBILITY_SECRET. */
    FULL,

    /** Only "1 条阅读提醒" / "1 reading nudge"; shown while the screen is off or the keyguard is up. */
    LOCKED,
}

/** What the shade holds under the nudge id right now. */
enum class ShownNudge {
    NONE,
    FULL,
    LOCKED,

    /** The platform could not read it, or it has no form marker (an older build): treated as "maybe the full form". */
    UNKNOWN,
}

/** The platform side ([ProtectionNotifications]); every call is quick and may run on any thread. */
interface NudgeNotificationPort<T> {
    /** Screen off OR keyguard showing (secure or not, Smart Lock too). Unknown counts as locked (fail closed). */
    fun lockedNow(): Boolean

    /**
     * Posts the one nudge notification (same id: replaces whatever is there) in [form], timing out at [deadlineMonoMs]
     * (the nudge's deadline on the monotonic clock of [LockScreenNudgeGuard]'s `monoNowMs`): the platform computes the
     * remaining timeout right before it posts, so the time spent building the notification never extends the nudge's
     * lifetime, and posts nothing (false) when less than [LockScreenNudgeGuard.MIN_REMAINING_MS] is left.
     * [update] = a re-render of the nudge already in the shade: it must not alert again. [serial] names the nudge (the
     * same for all its re-renders); its delete intent reports it back to [LockScreenNudgeGuard.dismissed]. False when
     * nothing was posted.
     */
    fun post(payload: T, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean

    fun shown(): ShownNudge

    /** Removes the nudge notification (best effort). */
    fun cancel()

    /** Whether [payload]'s item is still the one to show in full (e.g. no wall-clock jump that purged its excerpt). */
    fun stillValid(payload: T): Boolean = true
}

/** The nudge's lifetime in the shade (its own setTimeoutAfter); the full form is never re-posted after it. */
const val NUDGE_TIMEOUT_MS: Long = 10 * 60 * 1000L

/**
 * Pure (JVM-tested; the platform's [NudgeNotificationPort.stillValid]): whether the wall clock still agrees with a nudge's
 * age on the monotonic clock, within [slackMs] (small NTP corrections). The excerpt store expires by wall clock, so any
 * wall-clock jump larger than [slackMs] in either direction since the post means the nudge is not shown in full again
 * (merely bounding the wall-clock age by the lifetime would let a set-back of up to that much pass).
 */
fun wallClockAgrees(wallNowMs: Long, postedWallMs: Long, monoNowMs: Long, postedMonoMs: Long, slackMs: Long): Boolean =
    abs((wallNowMs - postedWallMs) - (monoNowMs - postedMonoMs)) <= slackMs

/**
 * Lock-state handling of the ONE nudge notification (a new nudge replaces the previous one). See the file comment.
 *
 * @param monoNowMs monotonic clock (elapsedRealtime): wall-clock changes neither shorten nor extend a nudge.
 * @param firstSerial the first nudge's serial; the platform passes elapsedRealtime at process start, so a delete intent
 *   of a previous process's nudge never matches a nudge of this one.
 */
class LockScreenNudgeGuard<T : Any>(
    private val port: NudgeNotificationPort<T>,
    private val monoNowMs: () -> Long,
    private val lifetimeMs: Long = NUDGE_TIMEOUT_MS,
    firstSerial: Long = 1L,
) : LockScreenForms {
    private class Current<T>(val payload: T, val serial: Long, val deadlineMs: Long, var form: NudgeForm, var postedAtMs: Long) {
        /** False once it was hidden while not listed in the shade (maybe dismissed or opened): never shown in full again. */
        var restorable: Boolean = true
    }

    private var current: Current<T>? = null
    private var nextSerial = firstSerial

    /**
     * A new nudge (called only for a nudge the policy decided to show): FULL when the phone is unlocked, LOCKED otherwise;
     * alerts like any new notification. Returns whether it was posted; when not, the previous nudge (if any) stays as it was.
     *
     * [allowed] (the platform passes the protection gates' canAutoAlert) is checked FIRST, inside this lock:
     * the caller's own gate check ran before the content was built, and the keep-alive may have gone in between
     * ([clearAndCancel] from ProtectionNotifications.onKeepAliveLost, after the gates closed). A show that takes the lock
     * after that clear sees the gates closed and posts nothing; one that took it before is removed by the clear.
     */
    @Synchronized
    fun show(payload: T, allowed: () -> Boolean = { true }): Boolean {
        if (!allowed()) return false
        val now = monoNowMs()
        val deadline = now + lifetimeMs
        val serial = nextSerial++
        var form = if (port.lockedNow()) NudgeForm.LOCKED else NudgeForm.FULL
        if (!port.post(payload, form, deadline, update = false, serial)) return false
        if (form == NudgeForm.FULL && port.lockedNow()) {
            // The screen went off between the check and the post: the SCREEN_OFF hide waits on this lock, but the brand-new
            // full post must not wait for it. Re-rendered at once; removed when that fails.
            if (port.post(payload, NudgeForm.LOCKED, deadline, update = true, serial)) {
                form = NudgeForm.LOCKED
            } else {
                forget()
                port.cancel()
                return false
            }
        }
        current = Current(payload, serial, deadline, form, now)
        return true
    }

    /**
     * Screen off / keyguard up: the full form never stays in the shade. When the re-render fails, the notification is
     * removed rather than left in its full form. With nothing held (process restart, older build), a full or unmarked
     * nudge in the shade is removed.
     */
    @Synchronized
    override fun hide() {
        val c = current
        if (c == null) {
            // Not re-renderable: posted before a process restart, or by an older build without the form marker
            // (VISIBILITY_PRIVATE then). A full or unmarked nudge never stays while locked (SECRET does not cover a
            // swipe-only keyguard). A minimal one is harmless and removed at unlock ([restore]).
            when (port.shown()) {
                ShownNudge.FULL, ShownNudge.UNKNOWN -> port.cancel()
                ShownNudge.NONE, ShownNudge.LOCKED -> Unit
            }
            return
        }
        val now = monoNowMs()
        val remaining = c.deadlineMs - now
        if (remaining < MIN_REMAINING_MS) {
            forget()
            port.cancel()
            return
        }
        if (c.form == NudgeForm.LOCKED) return
        val listed = port.shown() != ShownNudge.NONE
        if (!listed && !inFlight(c, now)) {
            // Dismissed, opened or timed out while unlocked: nothing to hide, and nothing to bring back later.
            forget()
            return
        }
        if (port.post(c.payload, NudgeForm.LOCKED, c.deadlineMs, update = true, c.serial)) {
            c.form = NudgeForm.LOCKED
            c.postedAtMs = now
            // Not listed yet: still in flight, or already dismissed / opened within the grace. Hidden either way (privacy
            // first), but never shown in full again: a dismissed nudge is never resurrected.
            if (!listed) c.restorable = false
        } else {
            forget()
            port.cancel()
        }
    }

    /** Unlocked → [restore]; still locked (SCREEN_ON with the keyguard up) → [hide]. */
    @Synchronized
    override fun sync() {
        if (port.lockedNow()) hide() else restore()
    }

    /** The unlock re-checks' condition ([NudgeScreenTransitions]): the nudge waits in its locked form. */
    @Synchronized
    override fun waitingForUnlock(): Boolean = current?.form == NudgeForm.LOCKED

    /**
     * After unlock: the LOCKED nudge becomes FULL again with its remaining lifetime, if (and only if) it is still listed in
     * the shade and not expired, deleted, dismissed, replaced or invalid. A LOCKED notification without a restorable nudge
     * is removed.
     */
    @Synchronized
    fun restore() {
        if (port.lockedNow()) return
        val c = current
        val now = monoNowMs()
        if (c == null) {
            if (port.shown() == ShownNudge.LOCKED) port.cancel()
            return
        }
        // The deadline first, also for a nudge already in its full form (otherwise a FULL nudge's payload would stay in
        // memory past the deadline until the expiry timer or the next screen-off).
        if (c.deadlineMs - now < MIN_REMAINING_MS) {
            forget()
            port.cancel()
            return
        }
        if (c.form == NudgeForm.FULL) return
        if (!c.restorable || !port.stillValid(c.payload)) {
            forget()
            port.cancel()
            return
        }
        val shown = port.shown()
        // FULL here only when the shade has not caught up with the LOCKED re-render yet (same nudge either way). NONE is
        // never "in flight" here: the locked form was posted at least a settle delay before any unlock.
        val stillThere = shown == ShownNudge.LOCKED || shown == ShownNudge.FULL
        if (!stillThere) {
            // Dismissed on the lock screen, tapped (which unlocked and opened the app), timed out, or unreadable: the
            // full form is never resurrected. A minimal form that may still be there times out by itself.
            forget()
            return
        }
        if (port.post(c.payload, NudgeForm.FULL, c.deadlineMs, update = true, c.serial)) {
            c.form = NudgeForm.FULL
            c.postedAtMs = now
            // Locked again between the check and the post: hidden again at once.
            if (port.lockedNow()) hide()
        }
        // A failed restore keeps the minimal form; the next unlock event tries again until the deadline.
    }

    /**
     * The user dismissed the nudge with [serial] (its delete intent: swiped away or "Clear all"): forgotten, and a
     * re-render that raced the dismissal is removed too. A serial of an earlier nudge changes nothing.
     */
    @Synchronized
    fun dismissed(serial: Long) {
        val c = current ?: return
        if (c.serial != serial) return
        forget()
        port.cancel()
    }

    /**
     * "Delete all local data" / "Delete local history", and the process's keep-alive lost (accessibility service switched
     * off, screen recording mode ended; ProtectionNotifications.onKeepAliveLost): forgets the nudge and removes it in ONE
     * step, so a nudge posted in between can neither stay held without a notification nor be brought back later.
     */
    @Synchronized
    fun clearAndCancel() {
        forget()
        port.cancel()
    }

    /** Forgets the nudge without touching the shade (when there is no notification manager to cancel with). */
    @Synchronized
    fun clear() = forget()

    /**
     * Drops the payload from memory once the nudge's deadline has passed (scheduled by the platform), and removes its
     * notification should it still be there (normally its own timeout removed it already). Safe: the one held
     * nudge is always the last one posted under the nudge id.
     */
    @Synchronized
    fun expire() {
        val c = current ?: return
        if (c.deadlineMs - monoNowMs() < MIN_REMAINING_MS) {
            forget()
            port.cancel()
        }
    }

    /** The form this guard believes is shown, null when it holds no nudge (also the unlock re-check's condition). */
    @Synchronized
    fun currentForm(): NudgeForm? = current?.form

    /** Test / diagnostics only: the serial of the nudge held, null when none. */
    @Synchronized
    fun currentSerial(): Long? = current?.serial

    private fun forget() {
        current = null
    }

    /** NotificationManager enqueues asynchronously: right after a post the shade may not list it yet. */
    private fun inFlight(c: Current<T>, now: Long): Boolean = now - c.postedAtMs in 0 until IN_FLIGHT_GRACE_MS

    companion object {
        /** Below this, re-posting is pointless: the nudge is removed instead. */
        const val MIN_REMAINING_MS: Long = 1_000L

        /** How long a just-posted nudge counts as shown although the shade does not list it yet (hide only). */
        const val IN_FLIGHT_GRACE_MS: Long = 2_000L
    }
}

/**
 * A notification kind whose content changes form with the lock state: the reading nudge ([LockScreenNudgeGuard]) and
 * the scam alerts ([LockScreenAlertGuard]). Driven by [NudgeScreenTransitions].
 */
interface LockScreenForms {
    /** Screen off / keyguard up: nothing of this kind stays in its full form. */
    fun hide()

    /** Unlocked → back in full where allowed; still locked → [hide]. */
    fun sync()

    /** Whether something held waits in its locked form for the unlock (the unlock re-checks' condition). */
    fun waitingForUnlock(): Boolean

    /**
     * Whether a paced follow-up pass is needed ([followUp]): re-renders left over by the update pacing, or not yet seen in
     * the shade (NotificationManager drops updates above 5 per second). The nudge never needs one.
     */
    fun pendingPass(): Boolean = false

    /** One follow-up pass (at most one re-render), towards the forms [sync] would choose. */
    fun followUp() = Unit
}

/**
 * Several [LockScreenForms] driven as one (the nudge and the scam alerts share the screen transitions, the settle
 * delay and the unlock re-checks). In order; a failure in one never skips the others.
 */
class LockScreenFormsGroup(private val members: List<LockScreenForms>) : LockScreenForms {
    override fun hide() = members.forEach { m ->
        try {
            m.hide()
        } catch (_: RuntimeException) {
        }
    }

    override fun sync() = members.forEach { m ->
        try {
            m.sync()
        } catch (_: RuntimeException) {
        }
    }

    override fun waitingForUnlock(): Boolean = members.any { m ->
        try {
            m.waitingForUnlock()
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun pendingPass(): Boolean = members.any { m ->
        try {
            m.pendingPass()
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun followUp() = members.forEach { m ->
        try {
            m.followUp()
        } catch (_: RuntimeException) {
        }
    }
}

/**
 * The screen broadcasts → the lock-screen forms ([LockScreenForms]: the nudge and the scam alerts; main thread
 * only; pure, JVM-tested with a fake timer). Screen off: everything is re-rendered in its locked form at once and a
 * pending restore is cancelled. Screen on with the keyguard still up: the same (in case a screen-off was missed). Then,
 * after [UNLOCK_SETTLE_MS] (so that a tap on the lock-screen notification, which asks for the unlock, is not undone),
 * [LockScreenForms.sync] shows the full forms again if the phone is unlocked by then. After USER_PRESENT, while
 * KeyguardManager still reports the keyguard up and something waits in its locked form, it re-checks every
 * [UNLOCK_RECHECK_MS], up to [UNLOCK_RECHECKS] times (each notification's own deadline still applies); a screen-off
 * cancels the re-checks. After every pass that left work ([LockScreenForms.pendingPass]: paced or unconfirmed
 * re-renders), [LockScreenForms.followUp] runs every [PASS_MS], up to [MAX_PASSES] times; any transition restarts this.
 */
class NudgeScreenTransitions(
    private val guard: LockScreenForms,
    private val lockedNow: () -> Boolean,
    private val timer: OneShotTimer,
) {
    private var rechecksLeft = 0
    private var passesLeft = 0
    private var settling = false

    fun onTransition(transition: ScreenTransition) {
        timer.cancel()
        rechecksLeft = 0
        passesLeft = 0
        settling = false
        if (transition == ScreenTransition.SCREEN_OFF) {
            guard.hide()
            followUpIfPending()
            return
        }
        if (lockedNow()) guard.hide()
        if (transition == ScreenTransition.USER_PRESENT) rechecksLeft = UNLOCK_RECHECKS
        settling = true
        timer.schedule(UNLOCK_SETTLE_MS, ::settled)
    }

    /**
     * After a change outside the screen broadcasts (a keep-alive lost or back): starts the paced follow-up passes
     * if a member needs them. Never during the settle delay or the unlock re-checks: they end with a pass of their own.
     */
    fun followUpIfPending() {
        if (settling || !guard.pendingPass()) return
        passesLeft = MAX_PASSES
        timer.schedule(PASS_MS, ::pass)
    }

    private fun settled() {
        if (rechecksLeft > 0 && guard.waitingForUnlock() && lockedNow()) {
            rechecksLeft--
            timer.schedule(UNLOCK_RECHECK_MS, ::settled)
            return
        }
        rechecksLeft = 0
        settling = false
        guard.sync()
        followUpIfPending()
    }

    private fun pass() {
        guard.followUp()
        if (guard.pendingPass() && --passesLeft > 0) timer.schedule(PASS_MS, ::pass)
    }

    companion object {
        /** After an unlock, how long the full nudge waits (a lock-screen tap removes the notification first). */
        const val UNLOCK_SETTLE_MS: Long = 600L

        /** After USER_PRESENT, how many more checks wait for KeyguardManager to report the keyguard gone. */
        const val UNLOCK_RECHECKS: Int = 30

        /** The interval of those checks. */
        const val UNLOCK_RECHECK_MS: Long = 1_000L

        /**
         * Follow-up passes: one re-render each, this far apart, keeps the app's enqueue rate below
         * NotificationManager's 5 updates per second.
         */
        const val PASS_MS: Long = 300L

        /** At most this many follow-up passes after one pass that left work (about 30 seconds). */
        const val MAX_PASSES: Int = 100
    }
}

package com.cognitivefirewall.android.platform.notifications

import com.cognitivefirewall.android.data.HISTORY_EXCERPT_TTL_MS
import com.cognitivefirewall.android.platform.wake.OneShotTimer
import com.cognitivefirewall.android.platform.wake.ScreenTransition
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * While the phone is locked a scam alert shows ONLY the app name and "诈骗风险提醒" /
 * "Scam risk alert", whatever the system "show sensitive content" setting; the full alert after unlock, never a stale,
 * dismissed or deleted one; still posted at once on its own channel (a new alert alerts, re-renders never do), 24 hours
 * of lifetime, removed by the delete actions. The guard against a fake shade with several alert ids (which can model
 * NotificationManager's update rate limit), the shared screen transitions with the nudge, plus source checks of the
 * Android wiring. Each regression has its own test.
 */
class LockScreenAlertGuardTest {
    private data class Post(val id: Int, val payload: String?, val form: NudgeForm, val timeoutMs: Long, val update: Boolean)

    private class Slot(var payload: String?, var form: ShownNudge, var deadline: Long?, var adoptable: String? = null, var serial: Long? = null)

    /** A fake NotificationManager shade with any number of alert ids, the keyguard, the screen and the keep-alive. */
    private inner class FakeShade : AlertNotificationPort<String> {
        var locked = false
        var keepAlive = true
        val slots = LinkedHashMap<Int, Slot>()
        val posts = mutableListOf<Post>()
        val serials = mutableListOf<Long>()
        val cancels = mutableListOf<Int>()
        var acceptPosts = true
        var readable = true
        var listImmediately = true
        var invalid = emptySet<String>()
        var duringPost: (Post) -> Unit = {}

        /** Models NotificationManagerService's enqueue rate limit: UPDATES above 5 per second are dropped silently. */
        var rateLimited = false

        /** Ids whose updates are always dropped (a shade that never takes the re-render). */
        var dropUpdatesOf = emptySet<Int>()
        var dropped = 0
        private var lastEnqueueMs: Long? = null
        private var interarrivalS = 1000.0

        override fun lockedNow(): Boolean = locked

        override fun keepAlive(): Boolean = keepAlive

        override fun post(id: Int, payload: String, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean =
            record(id, payload, form, deadlineMonoMs, update, serial)

        override fun postLocked(id: Int, deadlineMonoMs: Long): Boolean =
            record(id, null, NudgeForm.LOCKED, deadlineMonoMs, update = true, serial = slots[id]?.serial ?: 0L)

        private fun record(id: Int, payload: String?, form: NudgeForm, deadline: Long, update: Boolean, serial: Long): Boolean {
            if (!acceptPosts) return false
            val timeout = deadline - now
            if (timeout < LockScreenAlertGuard.MIN_REMAINING_MS) return false
            val p = Post(id, payload, form, timeout, update)
            posts += p
            serials += serial
            // AOSP RateEstimator (RATE_ALPHA 0.7, MINIMUM_DT 0.0005 s): the rate is read before this enqueue is counted.
            val last = lastEnqueueMs
            val rate = if (last == null) 0.0 else 1.0 / (0.3 * maxOf((now - last) / 1000.0, 0.0005) + 0.7 * interarrivalS)
            if (last != null) interarrivalS = 0.3 * maxOf((now - last) / 1000.0, 0.0005) + 0.7 * interarrivalS
            lastEnqueueMs = now
            val isUpdate = slots.containsKey(id)
            if (isUpdate && (id in dropUpdatesOf || (rateLimited && rate > 5.0))) {
                dropped++
                duringPost(p)
                return true // notify() returns normally; the shade keeps the old form
            }
            if (listImmediately) {
                slots[id] = Slot(payload, if (form == NudgeForm.FULL) ShownNudge.FULL else ShownNudge.LOCKED, deadline, serial = serial)
            }
            duringPost(p)
            return true
        }

        override fun shown(): List<ShownAlert<String>>? =
            if (!readable) null else slots.map { (id, s) -> ShownAlert(id, s.form, s.deadline, s.adoptable, s.serial) }

        override fun cancel(id: Int) {
            cancels += id
            slots.remove(id)
        }

        override fun stillValid(payload: String): Boolean = payload !in invalid

        /** Swiped, tapped in full (auto-cancel) or timed out: gone from the shade without the guard's doing. */
        fun removedBySystem(id: Int) {
            slots.remove(id)
        }

        fun formOf(id: Int): ShownNudge = slots[id]?.form ?: ShownNudge.NONE

        /** The app has just posted a burst (another notification's updates): its enqueue rate is high right now. */
        fun recentBurst() {
            interarrivalS = 0.01
            lastEnqueueMs = now
        }
    }

    private inner class FakeTimer : OneShotTimer {
        var dueAt: Long? = null
        var task: (() -> Unit)? = null

        override fun schedule(delayMs: Long, task: () -> Unit) {
            dueAt = now + delayMs
            this.task = task
        }

        override fun cancel() {
            dueAt = null
            task = null
        }

        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val at = dueAt ?: break
                if (at > end) break
                now = at
                val t = task!!
                cancel()
                t()
            }
            now = end
        }
    }

    private var now = 5_000_000L
    private val shade = FakeShade()
    private val guard = LockScreenAlertGuard(shade, monoNowMs = { now })
    private val timer = FakeTimer()
    private val transitions = NudgeScreenTransitions(guard, lockedNow = { shade.locked }, timer = timer)

    private fun minutes(m: Long) = m * 60_000L

    private fun hours(h: Long) = h * 3_600_000L

    @Test
    fun theLifetimeIsTheExcerptsAndAnUnlockedAlertIsFullAndAlertsLikeAnyNewNotification() {
        assertEquals(24 * 60 * 60 * 1000L, ALERT_TIMEOUT_MS)
        assertEquals(HISTORY_EXCERPT_TTL_MS, ALERT_TIMEOUT_MS)
        assertTrue(guard.show(4001, "alert-1"))
        // Immediately, in full, as a NEW notification (update = false: its channel's sound and vibration), 24 hours.
        assertEquals(listOf(Post(4001, "alert-1", NudgeForm.FULL, ALERT_TIMEOUT_MS, update = false)), shade.posts)
        assertEquals(mapOf(4001 to NudgeForm.FULL), guard.heldForms())
        assertFalse(guard.pendingPass())
    }

    @Test
    fun anAlertDecidedWhileLockedIsPostedMinimalAndStillAlerts() {
        // Locked post: the minimal form, but as a NEW notification, so the alert sound / vibration of its channel is kept.
        shade.locked = true
        assertTrue(guard.show(4001, "alert-locked"))
        assertEquals(Post(4001, "alert-locked", NudgeForm.LOCKED, ALERT_TIMEOUT_MS, update = false), shade.posts.single())
        // Locked screen events never show it in full.
        guard.hide()
        guard.sync()
        guard.restore()
        guard.followUp()
        assertEquals(1, shade.posts.size)
        // Unlock: the full alert, with the rest of its 24 hours, as an update (no second sound).
        now += minutes(30)
        shade.locked = false
        guard.sync()
        assertEquals(Post(4001, "alert-locked", NudgeForm.FULL, ALERT_TIMEOUT_MS - minutes(30), update = true), shade.posts.last())
        assertEquals(ShownNudge.FULL, shade.formOf(4001))
    }

    @Test
    fun screenOffHidesEveryFullAlertAndUnlockRestoresEachWithItsRemainingLifetime() {
        guard.show(4001, "alert-1")
        now += hours(2)
        guard.show(4002, "alert-2")
        now += minutes(5)
        shade.locked = true
        guard.hide()
        assertEquals(
            listOf(
                Post(4001, "alert-1", NudgeForm.LOCKED, ALERT_TIMEOUT_MS - hours(2) - minutes(5), update = true),
                Post(4002, "alert-2", NudgeForm.LOCKED, ALERT_TIMEOUT_MS - minutes(5), update = true),
            ),
            shade.posts.drop(2),
        )
        assertEquals(ShownNudge.LOCKED, shade.formOf(4001))
        assertEquals(ShownNudge.LOCKED, shade.formOf(4002))
        assertTrue(guard.waitingForUnlock())
        // The re-renders still need the shade's confirmation; one follow-up pass gets it and posts nothing.
        assertTrue(guard.pendingPass())
        guard.followUp()
        assertFalse(guard.pendingPass())
        // SCREEN_ON with the keyguard still up: nothing new.
        guard.sync()
        assertEquals(4, shade.posts.size)
        now += minutes(1)
        shade.locked = false
        guard.sync()
        assertEquals(
            listOf(
                Post(4001, "alert-1", NudgeForm.FULL, ALERT_TIMEOUT_MS - hours(2) - minutes(6), update = true),
                Post(4002, "alert-2", NudgeForm.FULL, ALERT_TIMEOUT_MS - minutes(6), update = true),
            ),
            shade.posts.drop(4),
        )
        assertFalse(guard.waitingForUnlock())
        // A second unlock event changes nothing; only show() ever posts a new (alerting) notification.
        guard.restore()
        guard.followUp()
        assertEquals(6, shade.posts.size)
        assertEquals(listOf(false, false, true, true, true, true), shade.posts.map { it.update })
        // One serial per alert in every form (its delete intent).
        assertEquals(2, shade.serials.distinct().size)
    }

    @Test
    fun swipedAwayOnTheLockScreenIsNeverShownAgainAndTheOthersStillAre() {
        guard.show(4001, "alert-1")
        guard.show(4002, "alert-2")
        shade.locked = true
        guard.hide()
        // The user swipes alert-1's minimal form away on the lock screen: its delete intent reports its serial.
        val serial = guard.serialOf(4001)!!
        shade.removedBySystem(4001)
        guard.dismissed(serial)
        assertEquals(mapOf(4002 to NudgeForm.LOCKED), guard.heldForms())
        shade.locked = false
        guard.sync()
        assertEquals(Post(4002, "alert-2", NudgeForm.FULL, ALERT_TIMEOUT_MS, update = true), shade.posts.last())
        assertTrue(shade.posts.none { it.id == 4001 && it.form == NudgeForm.FULL && it.update })
        assertEquals(ShownNudge.NONE, shade.formOf(4001))
        // A serial this process does not hold (an earlier process's, or 0 for an alert re-rendered without content).
        guard.dismissed(12345L)
        guard.dismissed(0L)
        assertEquals(mapOf(4002 to NudgeForm.FULL), guard.heldForms())
    }

    @Test
    fun aDismissalRacingTheLockedReRenderRemovesItToo() {
        guard.show(4001, "alert-1")
        val serial = guard.serialOf(4001)!!
        shade.locked = true
        guard.hide()
        // The delete intent of the swipe arrives after the re-render put the minimal form back: removed again.
        guard.dismissed(serial)
        assertEquals(listOf(4001), shade.cancels)
        assertEquals(ShownNudge.NONE, shade.formOf(4001))
        shade.locked = false
        guard.sync()
        assertEquals(2, shade.posts.size)
    }

    @Test
    fun dismissedOrTappedWhileUnlockedIsForgottenAtTheNextScreenOff() {
        guard.show(4001, "alert-1")
        guard.show(4002, "alert-2")
        now += minutes(1)
        shade.removedBySystem(4001)
        shade.locked = true
        guard.hide()
        // Not re-posted (never resurrected), not held any more.
        assertEquals(listOf(4002), shade.posts.drop(2).map { it.id })
        assertEquals(mapOf(4002 to NudgeForm.LOCKED), guard.heldForms())
    }

    /** Tapping the minimal form on the lock screen opens the app and keeps the alert (no auto-cancel). */
    @Test
    fun aTapOnTheLockScreenKeepsTheAlertAndItComesBackInFullAfterTheUnlock() {
        guard.show(4001, "alert-1")
        now += minutes(1)
        shade.locked = true
        transitions.onTransition(ScreenTransition.SCREEN_OFF)
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        // The tap asks for the unlock and opens the app; the held minimal form is not auto-cancelled, so it stays listed.
        shade.locked = false
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS)
        assertEquals(Post(4001, "alert-1", NudgeForm.FULL, ALERT_TIMEOUT_MS - minutes(1) - NudgeScreenTransitions.UNLOCK_SETTLE_MS, update = true), shade.posts.last())
        assertEquals(ShownNudge.FULL, shade.formOf(4001))
    }

    @Test
    fun anAlertTheSystemRemovedWithinTheSettleDelayIsNotRestored() {
        // E.g. its own timeout, or "Clear all" whose delete intent has not arrived yet: never resurrected.
        guard.show(4001, "alert-1")
        now += minutes(1)
        shade.locked = true
        transitions.onTransition(ScreenTransition.SCREEN_OFF)
        shade.locked = false
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(200)
        shade.removedBySystem(4001)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS)
        assertEquals(2, shade.posts.size)
        assertTrue(guard.heldForms().isEmpty())
    }

    @Test
    fun anAlertNotListedYetAtTheScreenOffIsHiddenAndStillRestored() {
        // NotificationManager enqueues asynchronously: an alert posted just before the power key is not listed yet. It is
        // hidden (privacy first) and, unlike a nudge, stays restorable (a safety warning is not lost); a swipe within that
        // time is still reported by its delete intent, a tap by its content intent.
        shade.listImmediately = false
        guard.show(4001, "alert-1")
        now += 500
        shade.locked = true
        guard.hide()
        assertEquals(Post(4001, "alert-1", NudgeForm.LOCKED, ALERT_TIMEOUT_MS - 500, update = true), shade.posts.last())
        assertTrue(guard.pendingPass())
        // The shade catches up (it lists the minimal form now).
        shade.slots[4001] = Slot("alert-1", ShownNudge.LOCKED, now + ALERT_TIMEOUT_MS)
        shade.listImmediately = true
        now += minutes(1)
        shade.locked = false
        guard.sync()
        assertEquals(NudgeForm.FULL, shade.posts.last().form)
        // Past the grace, an alert the shade does not list is not hidden but forgotten.
        shade.listImmediately = false
        guard.show(4002, "alert-2")
        now += LockScreenAlertGuard.IN_FLIGHT_GRACE_MS
        shade.locked = true
        val before = shade.posts.size
        guard.hide()
        assertEquals(listOf(4001), shade.posts.drop(before).map { it.id })
        assertNull(guard.heldForms()[4002])
    }

    /** A tap on the FULL alert reports its serial, so a screen-off in the grace never brings it back. */
    @Test
    fun aFullAlertTappedJustBeforeTheScreenOffIsNeverRestored() {
        guard.show(4001, "alert-1")
        val serial = guard.serialOf(4001)!!
        now += 800
        // Tapped: auto-cancel removes it and MainActivity reports the serial (ProtectionNotifications.onAlertOpened).
        shade.removedBySystem(4001)
        guard.opened(serial)
        now += 500
        shade.locked = true
        guard.hide()
        assertEquals("no locked re-render of a tapped alert", 1, shade.posts.size)
        shade.locked = false
        guard.sync()
        assertTrue(shade.posts.none { it.update })
        assertTrue(guard.heldForms().isEmpty())
        // The same tap report after the re-render (a screen-off between the tap and the report) removes the re-render.
        guard.show(4002, "alert-2")
        val serial2 = guard.serialOf(4002)!!
        shade.locked = true
        guard.hide()
        guard.opened(serial2)
        assertEquals(ShownNudge.NONE, shade.formOf(4002))
        assertTrue(4002 in shade.cancels)
        shade.locked = false
        guard.sync()
        assertTrue(shade.posts.none { it.id == 4002 && it.form == NudgeForm.FULL && it.update })
    }

    @Test
    fun expiryWhileLockedDropsTheFullVersionAndExpireWorksWithoutAScreenEvent() {
        guard.show(4001, "alert-1")
        shade.locked = true
        guard.hide()
        now += ALERT_TIMEOUT_MS - 500
        shade.locked = false
        guard.sync()
        assertEquals(listOf(NudgeForm.FULL, NudgeForm.LOCKED), shade.posts.map { it.form })
        assertEquals(listOf(4001), shade.cancels)
        assertTrue(guard.heldForms().isEmpty())
        // expire(): the payload leaves memory at the deadline, and its notification is removed should it still be there.
        guard.show(4002, "alert-2")
        assertEquals(now + ALERT_TIMEOUT_MS, guard.nextDeadlineMs())
        now += hours(23)
        guard.expire()
        assertEquals(mapOf(4002 to NudgeForm.FULL), guard.heldForms())
        now += hours(1)
        guard.expire()
        assertTrue(guard.heldForms().isEmpty())
        assertNull(guard.nextDeadlineMs())
        assertEquals(listOf(4001, 4002), shade.cancels)
    }

    @Test
    fun aWallClockJumpBeforeUnlockDropsTheFullVersion() {
        guard.show(4001, "alert-1")
        guard.show(4002, "alert-2")
        shade.locked = true
        guard.hide()
        shade.invalid = setOf("alert-1")
        shade.locked = false
        guard.sync()
        assertEquals(listOf(4001), shade.cancels)
        assertEquals(mapOf(4002 to NudgeForm.FULL), guard.heldForms())
    }

    @Test
    fun theDeleteActionsForgetAndCancelEveryAlertInOneStep() {
        guard.show(4001, "alert-1")
        guard.show(4002, "alert-2")
        shade.locked = true
        guard.hide()
        guard.clearAndCancel()
        assertEquals(listOf(4001, 4002), shade.cancels)
        assertTrue(shade.slots.isEmpty())
        assertFalse(guard.pendingPass())
        shade.locked = false
        guard.sync()
        assertEquals("nothing deleted ever comes back", 4, shade.posts.size)
        guard.show(4003, "alert-3")
        guard.clear()
        assertTrue(guard.heldForms().isEmpty())
    }

    @Test
    fun aProcessRestartWhileLockedAdoptsAFullAlertAndShowsItInFullAfterUnlock() {
        // A process restart: this guard holds nothing. Alert 4001 is still full (posted by the earlier process, captured
        // by the platform as adoptable, with its serial), 4002 is already minimal (the earlier process died while locked:
        // its content is gone), 4003 is full but could not be captured, 4004 is an older build's unmarked alert with no
        // known deadline.
        val deadline1 = now + hours(20)
        shade.slots[4001] = Slot("earlier-1", ShownNudge.FULL, deadline1, adoptable = "earlier-1", serial = 77L)
        shade.slots[4002] = Slot(null, ShownNudge.LOCKED, now + hours(3), serial = 78L)
        shade.slots[4003] = Slot("earlier-3", ShownNudge.FULL, now + hours(5), serial = 79L)
        shade.slots[4004] = Slot("older", ShownNudge.UNKNOWN, null)
        shade.locked = true
        guard.hide() // ProtectionNotifications.onProcessStart while locked
        assertEquals(
            listOf(
                Post(4001, "earlier-1", NudgeForm.LOCKED, hours(20), update = true),
                Post(4003, null, NudgeForm.LOCKED, hours(5), update = true),
            ),
            shade.posts,
        )
        // The adopted alert keeps its own serial (its delete intent's).
        assertEquals(listOf(77L, 79L), shade.serials)
        assertEquals(77L, guard.serialOf(4001))
        assertEquals(listOf(4004), shade.cancels)
        assertEquals(mapOf(4001 to NudgeForm.LOCKED), guard.heldForms())
        // Unlock: the adopted alert in full again (same deadline); the minimal ones stay minimal (they still warn), never
        // with content.
        now += minutes(10)
        shade.locked = false
        guard.sync()
        assertEquals(Post(4001, "earlier-1", NudgeForm.FULL, hours(20) - minutes(10), update = true), shade.posts.last())
        assertEquals(ShownNudge.LOCKED, shade.formOf(4002))
        assertEquals(ShownNudge.LOCKED, shade.formOf(4003))
        assertEquals(listOf(4004), shade.cancels)
        assertEquals(3, shade.posts.size)
        // A full orphan seen while UNLOCKED is left alone (it is adopted at the next screen-off).
        shade.slots[4005] = Slot("earlier-5", ShownNudge.FULL, now + hours(1), adoptable = "earlier-5", serial = 80L)
        guard.sync()
        assertEquals(3, shade.posts.size)
        shade.locked = true
        guard.hide()
        assertEquals(NudgeForm.LOCKED, guard.heldForms()[4005])
    }

    /** The earlier process's delete intent still matches an adopted alert (it keeps its serial). */
    @Test
    fun aSwipeRacingTheAdoptionIsHonouredBecauseTheAdoptedAlertKeepsItsSerial() {
        shade.slots[4001] = Slot("earlier-1", ShownNudge.FULL, now + hours(20), adoptable = "earlier-1", serial = 4242L)
        shade.locked = true
        // The user swipes the full orphan between the guard's shade read and its locked re-render: the re-render puts it
        // back, then the delete intent of the earlier process arrives with the earlier serial.
        guard.hide()
        assertEquals(ShownNudge.LOCKED, shade.formOf(4001))
        guard.dismissed(4242L)
        assertEquals(listOf(4001), shade.cancels)
        assertEquals(ShownNudge.NONE, shade.formOf(4001))
        shade.locked = false
        guard.sync()
        assertTrue("nothing posted in full", shade.posts.none { it.form == NudgeForm.FULL })
    }

    /** An alert without a serial marker (an older build: no delete intent) is never adopted. */
    @Test
    fun anAlertWithoutASerialMarkerIsOnlyReRenderedMinimal() {
        shade.slots[4001] = Slot("older", ShownNudge.FULL, now + hours(2), adoptable = "older", serial = null)
        shade.locked = true
        guard.hide()
        assertEquals(listOf(Post(4001, null, NudgeForm.LOCKED, hours(2), update = true)), shade.posts)
        assertTrue(guard.heldForms().isEmpty())
        shade.locked = false
        guard.sync()
        assertEquals(ShownNudge.LOCKED, shade.formOf(4001))
    }

    @Test
    fun anOrphanPastItsDeadlineOrWhoseReRenderFailsIsRemoved() {
        shade.slots[4001] = Slot("earlier-1", ShownNudge.FULL, now + 500, adoptable = "earlier-1", serial = 1L)
        shade.slots[4002] = Slot("earlier-2", ShownNudge.FULL, now + hours(1), adoptable = "earlier-2", serial = 2L)
        shade.acceptPosts = false
        shade.locked = true
        guard.hide()
        assertEquals(listOf(4001, 4002), shade.cancels)
        assertTrue(guard.heldForms().isEmpty())
    }

    /**
     * Without a keep-alive (accessibility service off, screen recording ended — on Android 15 QPR1+ at
     * every lock —, or a process started without one) every alert is minimal and stays held; it comes back in full once a
     * keep-alive is back and the phone is unlocked.
     */
    @Test
    fun withoutAKeepAliveEveryAlertIsMinimalAndKeptUntilAKeepAliveIsBack() {
        guard.show(4001, "alert-1")
        shade.locked = true
        guard.show(4002, "alert-2") // already minimal
        shade.locked = false
        shade.slots[4003] = Slot("earlier", ShownNudge.FULL, now + hours(2), adoptable = "earlier", serial = 9L)
        now += minutes(1)
        // ProtectionNotifications.onKeepAliveLost: the flag, then sync().
        shade.keepAlive = false
        guard.sync()
        assertEquals(
            listOf(
                Post(4001, "alert-1", NudgeForm.LOCKED, ALERT_TIMEOUT_MS - minutes(1), update = true),
                Post(4003, "earlier", NudgeForm.LOCKED, hours(2) - minutes(1), update = true),
            ),
            shade.posts.drop(2),
        )
        assertTrue(shade.slots.values.all { it.form == ShownNudge.LOCKED })
        assertEquals(mapOf(4001 to NudgeForm.LOCKED, 4002 to NudgeForm.LOCKED, 4003 to NudgeForm.LOCKED), guard.heldForms())
        assertTrue(shade.cancels.isEmpty())
        // Unlocks and locks without a keep-alive never bring any of them back in full; no unlock re-checks wait for them.
        assertFalse(guard.waitingForUnlock())
        guard.sync()
        guard.restore()
        shade.locked = true
        guard.hide()
        shade.locked = false
        guard.sync()
        guard.followUp()
        assertEquals(4, shade.posts.size)
        // A new alert without a keep-alive is posted minimal.
        guard.show(4004, "alert-4")
        assertEquals(Post(4004, "alert-4", NudgeForm.LOCKED, ALERT_TIMEOUT_MS, update = false), shade.posts.last())
        // The keep-alive is back (onKeepAliveGained → sync) and the phone is unlocked: every held alert in full.
        shade.keepAlive = true
        guard.sync()
        guard.followUp()
        assertEquals(setOf(4001, 4002, 4003, 4004), shade.posts.drop(5).filter { it.form == NudgeForm.FULL }.map { it.id }.toSet())
        assertTrue(shade.slots.values.all { it.form == ShownNudge.FULL })
    }

    @Test
    fun aRestoreWithoutAKeepAliveLeavesTheAlertMinimal() {
        guard.show(4001, "alert-1")
        shade.locked = true
        guard.hide()
        shade.keepAlive = false
        shade.locked = false
        guard.restore()
        assertEquals(ShownNudge.LOCKED, shade.formOf(4001))
        assertEquals(NudgeForm.LOCKED, guard.heldForms()[4001])
    }

    @Test
    fun aFailedMinimalReRenderStillRemovesTheAlertInsteadOfLeavingItFull() {
        guard.show(4001, "alert-1")
        shade.acceptPosts = false
        shade.keepAlive = false
        guard.sync()
        assertEquals(listOf(4001), shade.cancels)
        assertTrue(guard.heldForms().isEmpty())
    }

    @Test
    fun theGatesAreCheckedInsideTheLockBeforeAnyPost() {
        assertFalse(guard.show(4001, "alert-1") { false })
        assertTrue(shade.posts.isEmpty())
        assertTrue(guard.heldForms().isEmpty())
    }

    @Test
    fun aScreenOffRacingShowOrRestoreIsCaughtInsideTheSameLock() {
        shade.duringPost = { if (it.form == NudgeForm.FULL) shade.locked = true }
        assertTrue(guard.show(4001, "alert-1"))
        assertEquals(listOf(NudgeForm.FULL to false, NudgeForm.LOCKED to true), shade.posts.map { it.form to it.update })
        assertEquals(mapOf(4001 to NudgeForm.LOCKED), guard.heldForms())
        // The same during restore(): hidden again at once.
        shade.locked = false
        guard.restore()
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        assertEquals(ShownNudge.LOCKED, shade.formOf(4001))
        // When both locked re-renders fail, the brand-new post is removed and nothing is held.
        shade.duringPost = {
            if (it.form == NudgeForm.FULL) {
                shade.locked = true
                shade.acceptPosts = false
            }
        }
        shade.locked = false
        assertFalse(guard.show(4002, "alert-2"))
        assertTrue(4002 in shade.cancels)
        assertNull(guard.heldForms()[4002])
    }

    /** A locked re-render that fails once is tried again before the new alert is given up. */
    @Test
    fun aRacingLockedReRenderThatFailsOnceIsTriedAgain() {
        var failNextLocked = false
        shade.duringPost = {
            if (it.form == NudgeForm.FULL) {
                shade.locked = true
                failNextLocked = true
            }
        }
        // The first locked re-render fails, the second succeeds.
        val port = object : AlertNotificationPort<String> by shade {
            override fun post(id: Int, payload: String, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean {
                if (form == NudgeForm.LOCKED && failNextLocked) {
                    failNextLocked = false
                    return false
                }
                return shade.post(id, payload, form, deadlineMonoMs, update, serial)
            }
        }
        val g = LockScreenAlertGuard(port, monoNowMs = { now })
        assertTrue(g.show(4001, "alert-1"))
        assertEquals(mapOf(4001 to NudgeForm.LOCKED), g.heldForms())
        assertEquals(ShownNudge.LOCKED, shade.formOf(4001))
        assertTrue(shade.cancels.isEmpty())
    }

    @Test
    fun aFailedReRenderNeverLeavesTheFullFormAndAFailedRestoreIsRetried() {
        guard.show(4001, "alert-1")
        shade.acceptPosts = false
        shade.locked = true
        guard.hide()
        assertEquals(listOf(4001), shade.cancels)
        assertTrue(guard.heldForms().isEmpty())
        shade.acceptPosts = true
        guard.show(4002, "alert-2")
        shade.acceptPosts = false
        shade.locked = false
        guard.sync()
        assertEquals(ShownNudge.LOCKED, shade.formOf(4002))
        shade.acceptPosts = true
        guard.sync()
        assertEquals(ShownNudge.FULL, shade.formOf(4002))
    }

    @Test
    fun anUnreadableShadeHidesButNeverRestores() {
        guard.show(4001, "alert-1")
        shade.readable = false
        shade.locked = true
        guard.hide()
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        shade.locked = false
        guard.sync()
        // Unreadable: it may have been dismissed; the full form is not resurrected (the minimal one times out).
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        assertTrue(guard.heldForms().isEmpty())
    }

    @Test
    fun aReusedIdReplacesTheAlertHeldUnderItAndTheHeldSetIsBounded() {
        guard.show(4001, "alert-1")
        guard.show(4001, "alert-1b")
        shade.locked = true
        guard.hide()
        assertEquals("alert-1b", shade.posts.last().payload)
        assertEquals(1, guard.heldForms().size)
        val small = LockScreenAlertGuard(shade, monoNowMs = { now }, maxHeld = 2)
        shade.locked = false
        small.show(4101, "a")
        small.show(4102, "b")
        small.show(4103, "c")
        assertEquals(setOf(4102, 4103), small.heldForms().keys)
    }

    /** Android lists up to 50 per app, so 50 are held; a held alert no longer listed goes first. */
    @Test
    fun fiftyAlertsAreHeldAndTheOnesNoLongerListedAreDroppedFirst() {
        assertEquals(50, LockScreenAlertGuard.MAX_HELD)
        shade.locked = true
        for (i in 1..33) {
            assertTrue(guard.show(4000 + i, "alert-$i"))
            now += 10_000
        }
        assertEquals(33, guard.heldForms().size)
        // Unlock through the screen transitions: all 33 back in full (paced: 3 at once, then one per follow-up pass).
        shade.locked = false
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS + 40 * NudgeScreenTransitions.PASS_MS)
        assertTrue(shade.slots.values.all { it.form == ShownNudge.FULL })
        assertEquals((4001..4033).toSet(), shade.slots.keys)
        assertNull("passes stop when nothing is left", timer.task)
        // Above 50: the held alert the shade no longer lists (4001, swiped while its delete intent was lost) goes first.
        for (i in 34..50) {
            guard.show(4000 + i, "alert-$i")
            now += 10_000
        }
        shade.removedBySystem(4005)
        guard.show(4051, "alert-51")
        assertEquals(50, guard.heldForms().size)
        assertNull(guard.heldForms()[4005])
        assertEquals(NudgeForm.FULL, guard.heldForms()[4001])
    }

    // ---------------------------------------------------------------------------------------------
    // NotificationManager's update rate limit: paced, verified re-renders
    // ---------------------------------------------------------------------------------------------

    private fun manyFullAlerts(n: Int) {
        for (i in 1..n) {
            guard.show(4000 + i, "alert-$i")
            now += minutes(1)
        }
        now += minutes(5)
    }

    @Test
    fun theFakeDropsABurstOfUpdatesLikeNotificationManager() {
        // Control: twelve re-renders at once, as the guard did before the fix, leave some alerts FULL in the shade.
        shade.rateLimited = true
        manyFullAlerts(12)
        shade.recentBurst()
        for (i in 1..12) shade.post(4000 + i, "alert-$i", NudgeForm.LOCKED, now + hours(1), update = true, serial = 1L)
        assertTrue(shade.dropped > 0)
        assertTrue(shade.slots.values.any { it.form == ShownNudge.FULL })
    }

    @Test
    fun aScreenOffWithManyAlertsReRendersAllOfThemDespiteTheRateLimit() {
        shade.rateLimited = true
        manyFullAlerts(12)
        // The screen goes off right after another burst of the app's notifications: the first re-renders are dropped.
        shade.recentBurst()
        shade.locked = true
        transitions.onTransition(ScreenTransition.SCREEN_OFF)
        // At once: at most BURST re-renders; the rest in follow-up passes.
        assertEquals(LockScreenAlertGuard.BURST, shade.posts.count { it.update })
        assertTrue(shade.dropped > 0)
        assertTrue(guard.pendingPass())
        timer.advance(12 * NudgeScreenTransitions.PASS_MS)
        timer.advance(20 * NudgeScreenTransitions.PASS_MS)
        assertTrue("every alert minimal in the shade", shade.slots.values.all { it.form == ShownNudge.LOCKED })
        assertEquals(12, shade.slots.size)
        assertTrue("none given up", shade.cancels.isEmpty())
        assertFalse(guard.pendingPass())
        assertNull(timer.task)
        // Unlock: all full again, the same way.
        shade.locked = false
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS + 40 * NudgeScreenTransitions.PASS_MS)
        assertTrue(shade.slots.values.all { it.form == ShownNudge.FULL })
    }

    @Test
    fun aMinimalFormTheShadeKeepsDroppingIsRemovedAfterThreeTries() {
        manyFullAlerts(2)
        shade.dropUpdatesOf = setOf(4002)
        shade.locked = true
        transitions.onTransition(ScreenTransition.SCREEN_OFF)
        assertEquals(ShownNudge.FULL, shade.formOf(4002))
        timer.advance(10 * LockScreenAlertGuard.CONFIRM_MS)
        assertEquals(ShownNudge.LOCKED, shade.formOf(4001))
        // Posted LOCKED MAX_TRIES times, never shown: removed (privacy first), and forgotten.
        assertEquals(LockScreenAlertGuard.MAX_TRIES, shade.posts.count { it.id == 4002 && it.update && it.form == NudgeForm.LOCKED })
        assertEquals(ShownNudge.NONE, shade.formOf(4002))
        assertEquals(listOf(4002), shade.cancels)
        assertNull(guard.heldForms()[4002])
        assertNull(timer.task)
    }

    @Test
    fun aFullFormTheShadeKeepsDroppingStaysMinimalUntilTheNextUnlock() {
        manyFullAlerts(1)
        shade.locked = true
        transitions.onTransition(ScreenTransition.SCREEN_OFF)
        timer.advance(10 * NudgeScreenTransitions.PASS_MS)
        shade.dropUpdatesOf = setOf(4001)
        shade.locked = false
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS + 10 * LockScreenAlertGuard.CONFIRM_MS)
        assertEquals(ShownNudge.LOCKED, shade.formOf(4001))
        assertEquals(LockScreenAlertGuard.MAX_TRIES, shade.posts.count { it.id == 4001 && it.form == NudgeForm.FULL && it.update })
        assertEquals(NudgeForm.LOCKED, guard.heldForms()[4001])
        assertNull(timer.task)
        // The next unlock tries again.
        shade.dropUpdatesOf = emptySet()
        shade.locked = true
        transitions.onTransition(ScreenTransition.SCREEN_OFF)
        shade.locked = false
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS + 5 * NudgeScreenTransitions.PASS_MS)
        assertEquals(ShownNudge.FULL, shade.formOf(4001))
    }

    @Test
    fun aDroppedRestoreIsReRenderedMinimalWithoutAPostAtTheNextLock() {
        manyFullAlerts(1)
        shade.locked = true
        guard.hide()
        guard.followUp()
        // The FULL restore is dropped by the shade: the guard believes FULL, the shade shows LOCKED.
        shade.dropUpdatesOf = setOf(4001)
        shade.locked = false
        guard.sync()
        assertEquals(ShownNudge.LOCKED, shade.formOf(4001))
        now += LockScreenAlertGuard.CONFIRM_MS
        val before = shade.posts.size
        shade.locked = true
        guard.hide()
        assertEquals("already minimal in the shade: nothing to post", before, shade.posts.size)
        assertEquals(NudgeForm.LOCKED, guard.heldForms()[4001])
    }

    // ---------------------------------------------------------------------------------------------
    // The shared screen transitions (nudge + alerts)
    // ---------------------------------------------------------------------------------------------

    @Test
    fun theNudgeAndTheAlertsShareTheTransitionsAndTheUnlockReChecks() {
        val nudges = NudgeShadeStub()
        val nudgeGuard = LockScreenNudgeGuard(nudges, monoNowMs = { now })
        val t = NudgeScreenTransitions(LockScreenFormsGroup(listOf(nudgeGuard, guard)), lockedNow = { shade.locked }, timer = timer)
        nudgeGuard.show("nudge-1")
        guard.show(4001, "alert-1")
        shade.locked = true
        nudges.locked = true
        t.onTransition(ScreenTransition.SCREEN_OFF)
        assertEquals(NudgeForm.LOCKED, nudgeGuard.currentForm())
        assertEquals(mapOf(4001 to NudgeForm.LOCKED), guard.heldForms())
        // The alert's re-render waits for the shade's confirmation: one follow-up pass.
        assertEquals(NudgeScreenTransitions.PASS_MS, timer.dueAt!! - now)
        timer.advance(NudgeScreenTransitions.PASS_MS)
        assertNull(timer.task)
        // The nudge is dismissed on the lock screen; only the alert waits: the unlock re-checks still run for it.
        nudgeGuard.dismissed(nudgeGuard.currentSerial()!!)
        t.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS + 3 * NudgeScreenTransitions.UNLOCK_RECHECK_MS)
        assertEquals(NudgeForm.LOCKED, guard.heldForms()[4001])
        shade.locked = false
        nudges.locked = false
        timer.advance(NudgeScreenTransitions.UNLOCK_RECHECK_MS)
        assertEquals(NudgeForm.FULL, guard.heldForms()[4001])
        timer.advance(NudgeScreenTransitions.PASS_MS)
        assertNull(timer.task)
    }

    @Test
    fun followUpPassesNeverCutTheSettleDelayShort() {
        guard.show(4001, "alert-1")
        shade.locked = true
        transitions.onTransition(ScreenTransition.SCREEN_OFF)
        shade.locked = false
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        // A keep-alive event during the settle delay (onKeepAliveGained → followUpIfPending) does not replace it.
        shade.keepAlive = false
        guard.sync()
        shade.keepAlive = true
        transitions.followUpIfPending()
        assertEquals(NudgeScreenTransitions.UNLOCK_SETTLE_MS, timer.dueAt!! - now)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS)
        assertEquals(ShownNudge.FULL, shade.formOf(4001))
    }

    @Test
    fun aFailureInOneMemberNeverSkipsTheOthers() {
        val failing = object : LockScreenForms {
            override fun hide() {
                throw IllegalStateException("x")
            }

            override fun sync() {
                throw IllegalStateException("x")
            }

            override fun waitingForUnlock(): Boolean = throw IllegalStateException("x")

            override fun pendingPass(): Boolean = throw IllegalStateException("x")

            override fun followUp() {
                throw IllegalStateException("x")
            }
        }
        val group = LockScreenFormsGroup(listOf(failing, guard))
        guard.show(4001, "alert-1")
        shade.locked = true
        group.hide()
        assertEquals(mapOf(4001 to NudgeForm.LOCKED), guard.heldForms())
        assertTrue(group.waitingForUnlock())
        assertTrue(group.pendingPass())
        group.followUp()
        assertFalse(group.pendingPass())
        shade.locked = false
        group.sync()
        assertEquals(mapOf(4001 to NudgeForm.FULL), guard.heldForms())
    }

    /** A minimal nudge shade for the shared-transition test. */
    private inner class NudgeShadeStub : NudgeNotificationPort<String> {
        var locked = false
        var shown = ShownNudge.NONE

        override fun lockedNow(): Boolean = locked

        override fun post(payload: String, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean {
            shown = if (form == NudgeForm.FULL) ShownNudge.FULL else ShownNudge.LOCKED
            return true
        }

        override fun shown(): ShownNudge = shown

        override fun cancel() {
            shown = ShownNudge.NONE
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Notification ids
    // ---------------------------------------------------------------------------------------------

    @Test
    fun promptAndAlertIdsNeverOverlapAndAFreeAlertIdSkipsTheOnesInUse() {
        val fixed = setOf(NotificationIds.STATUS, NotificationIds.START_PROTECTION, NotificationIds.SENSITIVE_CONFIRM, NotificationIds.RECONSENT, NotificationIds.NUDGE)
        val alerts = (0..0x3FF).map { NotificationIds.alertId(it) }.toSet()
        val prompts = (0..0x3FF).map { NotificationIds.promptId("app.$it") }.toSet() + (0 until 20_000).map { NotificationIds.promptId("p$it") }
        assertEquals(1024, alerts.size)
        assertTrue("prompts and alerts share no id", prompts.none { it in alerts || NotificationIds.isAlertId(it) })
        assertTrue(prompts.all { NotificationIds.isPromptId(it) } && alerts.none { NotificationIds.isPromptId(it) })
        assertTrue(fixed.none { it in alerts || it in prompts || NotificationIds.isAlertId(it) || NotificationIds.isPromptId(it) })
        // The old prompt range overlapped the alerts: its clean-up is restricted to the prompts channel.
        assertTrue(NotificationIds.isLegacyPromptId(4001) && NotificationIds.isAlertId(4001))
        assertTrue(prompts.none { NotificationIds.isLegacyPromptId(it) })
        // A free alert id: the slot's, else the next ones' (wrapping), never one the shade lists.
        assertEquals(4001, NotificationIds.freeAlertId(1, emptySet()))
        assertEquals(4003, NotificationIds.freeAlertId(1, setOf(4001, 4002)))
        assertEquals(4000, NotificationIds.freeAlertId(0x3FF, setOf(5023)))
        assertEquals(4001, NotificationIds.freeAlertId(1, alerts))
    }

    @Test
    fun theFirstAlertAfterAProcessRestartDoesNotTakeTheIdOfAnEarlierAlertStillInTheShade() {
        // The earlier process's alert 4001 (slot 1) is still in the shade; this process's first slot is 1 again.
        shade.slots[4001] = Slot(null, ShownNudge.LOCKED, now + hours(10), serial = 3L)
        val id = NotificationIds.freeAlertId(1, shade.shown()!!.map { it.id }.toSet())
        assertEquals(4002, id)
        guard.show(id, "alert-new")
        assertEquals(ShownNudge.LOCKED, shade.formOf(4001))
        assertEquals(ShownNudge.FULL, shade.formOf(4002))
    }

    // ---------------------------------------------------------------------------------------------
    // The Android side
    // ---------------------------------------------------------------------------------------------

    /** The two forms, their flags, the markers, the delete and content intents, the wiring of every path. */
    @Test
    fun platformWiring() {
        val src = source("platform/notifications/ProtectionNotifications.kt")
        // showRiskAlert goes through the guard, at once, with the gates checked again inside its lock, on a free id.
        val show = src.substringAfter("fun showRiskAlert(").substringBefore("\n    }\n")
        assertTrue(show, show.contains("val id = NotificationIds.freeAlertId(slot, alertIdsInUse())"))
        assertTrue(show, show.contains("if (!alertGuard.show(id, payload) { currentGates().canAutoAlert }) return false"))
        assertTrue(show, show.indexOf("if (!currentGates().canAutoAlert) return false") in 0 until show.indexOf("alertGuard.show("))
        assertTrue(show, show.contains("NotificationPermission.canPost(context, NotificationIds.CHANNEL_ALERTS)") && show.contains("scheduleAlertExpiry()"))
        assertFalse(show, show.contains("manager.notify(") || show.contains("setVisibility"))
        val inUse = src.substringAfter("private fun alertIdsInUse(): Set<Int> = try {").substringBefore("\n    }\n")
        assertTrue(inUse, inUse.contains("it.tag == null && NotificationIds.isAlertId(it.id) && it.notification.channelId == NotificationIds.CHANNEL_ALERTS"))
        // The alerts channel itself is unchanged: default importance (its sound and vibration), no override.
        val channel = src.substringAfter("NotificationChannel(NotificationIds.CHANNEL_ALERTS").substringBefore("NotificationChannel(NotificationIds.CHANNEL_NUDGES_POP_UP")
        assertTrue(channel, channel.contains("NotificationManager.IMPORTANCE_DEFAULT"))
        for (forbidden in listOf("setSound", "enableVibration", "lockscreenVisibility")) assertFalse(channel, channel.contains(forbidden))
        // FULL: VISIBILITY_SECRET, the reading layout or the template fallback; never a public version; its tap reports it.
        val post = src.substringAfter("private fun postAlert(").substringBefore("\n    }\n")
        val full = post.substringAfter("is PostedAlert -> {").substringBefore("is AdoptedAlert ->")
        assertTrue(full, full.contains(".setVisibility(NotificationCompat.VISIBILITY_SECRET)") && full.contains("applyReadingLayout(texts, builder, content)"))
        assertTrue(full, full.contains("alertReasonsIn(alert.risk, locale)") && full.contains("builder.setContentTitle(alert.title).setContentText(alert.body)"))
        assertTrue(full, full.contains("alertOpened(serial), autoCancel = true)"))
        val adopted = post.substringAfter("is AdoptedAlert -> try {").substringBefore("} catch (_: RuntimeException) {")
        for (
            call in listOf(
                "Notification.Builder.recoverBuilder(context, p.notification.clone())", ".setVisibility(Notification.VISIBILITY_SECRET)", ".setPublicVersion(null)",
                ".setLocalOnly(true)", ".setContentIntent(alertOpened(serial))", ".setDeleteIntent(alertDismissed(serial))", "alertExtras(NudgeForm.FULL, deadlineMonoMs",
            )
        ) {
            assertTrue(call, adopted.contains(call))
        }
        assertFalse(post, post.contains("VISIBILITY_PRIVATE") || post.contains("setPublicVersion(publicVersion"))
        // Every form: the remaining lifetime computed LAST, nothing posted with less than a second left; a re-render never
        // alerts again; a new alert is not muted.
        for (body in listOf(full, adopted, src.substringAfter("private fun notifyLockedAlert(").substringBefore("\n    }\n"))) {
            val timeout = body.indexOf("val timeoutMs = deadlineMonoMs - SystemClock.elapsedRealtime()")
            assertTrue(body, timeout > body.indexOf("if (update) builder.setOnlyAlertOnce(true)") && body.indexOf("if (update) builder.setOnlyAlertOnce(true)") >= 0)
            assertTrue(body, body.indexOf("if (timeoutMs < LockScreenAlertGuard.MIN_REMAINING_MS) return false") in timeout until body.indexOf("builder.setTimeoutAfter(timeoutMs)"))
            assertEquals(body, 1, Regex("""setTimeoutAfter\(""").findAll(body).count())
            for (muted in listOf("setSilent", "setSound", "setVibrate", "setDefaults", "setGroup")) assertFalse("$muted: $body", body.contains(muted))
            assertEquals(body, 1, Regex("""setOnlyAlertOnce""").findAll(body).count())
        }
        // LOCKED: only the app name and "诈骗风险提醒" / "Scam risk alert", VISIBILITY_PUBLIC; nothing from the item; its tap
        // only opens the app; a held alert's locked form is not auto-cancelled, an orphan's is.
        val locked = src.substringAfter("private fun notifyLockedAlert(").substringBefore("\n    }\n")
        assertTrue(locked, locked.contains(".setVisibility(NotificationCompat.VISIBILITY_PUBLIC)"))
        assertTrue(locked, locked.contains(".setContentTitle(texts.getString(R.string.app_name))") && locked.contains(".setContentText(texts.getString(R.string.alert_public_text))"))
        assertTrue(locked, locked.contains("openApp(REQUEST_OPEN_APP, null, null), autoCancel)"))
        for (forbidden in listOf("setSubText", "setCustom", "setStyle", "content", "excerpt", "score", "reasons", "appLabels", "setPublicVersion", "BigTextStyle", "alertOpened")) {
            assertFalse("$forbidden in the locked form: $locked", locked.contains(forbidden))
        }
        assertTrue(post, post.contains("if (form == NudgeForm.LOCKED) return notifyLockedAlert(manager, id, p.postedWallMs, deadlineMonoMs, p.postedMonoMs, update, serial, autoCancel = false)"))
        val orphan = src.substringAfter("private fun postAlertLocked(").substringBefore("\n    }\n")
        assertTrue(orphan, orphan.contains("update = true, serial = serial, autoCancel = true)") && orphan.contains("EXTRA_ALERT_SERIAL_MARK"))
        // Shared by both forms: the channel, default priority, no watch, no system actions, the alert's own time, its
        // delete intent, its markers.
        val common = src.substringAfter("private fun alertBuilder(").substringBefore("\n\n")
        for (
            call in listOf(
                "NotificationCompat.Builder(texts, NotificationIds.CHANNEL_ALERTS)", ".setPriority(NotificationCompat.PRIORITY_DEFAULT)", ".setLocalOnly(true)",
                ".setAllowSystemGeneratedContextualActions(false)", ".setAutoCancel(autoCancel)", ".setContentIntent(contentIntent)", ".setWhen(postedWallMs)",
                ".setShowWhen(true)", ".setDeleteIntent(alertDismissed(serial))", ".addExtras(extras)",
            )
        ) {
            assertTrue(call, common.contains(call))
        }
        val extras = src.substringAfter("private fun alertExtras(").substringBefore("\n    }\n")
        for (key in listOf("EXTRA_ALERT_FORM, form.name", "EXTRA_ALERT_DEADLINE, deadlineMonoMs", "EXTRA_ALERT_POSTED_WALL, postedWallMs", "EXTRA_ALERT_POSTED_MONO, postedMonoMs", "EXTRA_ALERT_SERIAL_MARK, serial")) {
            assertTrue(key, extras.contains(key))
        }
        // The shade read: only our alert ids on the alerts channel; never their text; adopted only with a serial marker.
        val shown = src.substringAfter("private fun shownAlerts(").substringBefore("\n    }\n")
        assertTrue(shown, shown.contains("NotificationIds.isAlertId(it.id) && it.notification.channelId == NotificationIds.CHANNEL_ALERTS"))
        for (text in listOf("EXTRA_TITLE", "EXTRA_TEXT", "tickerText", "Log.")) assertFalse(shown, shown.contains(text))
        assertTrue(shown, shown.contains("if (form != ShownNudge.LOCKED && deadline != null && serial != null) AdoptedAlert(n, postedWall, postedMono) else null"))
        assertTrue(shown, shown.contains("ShownAlert<AlertPayload>(sbn.id, form, deadline, adoptable, serial)"))
        // The delete intent: one PendingIntent per alert (serial in the data), to the non-exported receiver.
        val dismissed = src.substringAfter("private fun alertDismissed(serial: Long): PendingIntent {").substringBefore("\n    }\n")
        for (call in listOf("Intent(context, NotificationActionReceiver::class.java)", "NotificationActions.ACTION_ALERT_DISMISSED", "Uri.fromParts(ALERT_URI_SCHEME, serial.toString(), null)", "PendingIntent.FLAG_IMMUTABLE")) {
            assertTrue(call, dismissed.contains(call))
        }
        val receiver = source("platform/notifications/NotificationActionReceiver.kt")
        assertTrue(receiver, receiver.contains("graph.notifications.onAlertDismissed(intent.getLongExtra(NotificationActions.EXTRA_ALERT_SERIAL, 0L))"))
        assertTrue(src.contains("fun onAlertDismissed(serial: Long) = alertGuard.dismissed(serial)"))
        // The content intent of the full form: one PendingIntent per alert to MainActivity with the
        // serial and this process's nonce; MainActivity reports it, and only a matching nonce counts.
        val opened = src.substringAfter("private fun alertOpened(serial: Long): PendingIntent {").substringBefore("\n    }\n")
        for (call in listOf("Intent(context, MainActivity::class.java)", "Uri.fromParts(ALERT_OPEN_URI_SCHEME, serial.toString(), null)", "EXTRA_ALERT_OPENED_SERIAL, serial", "EXTRA_ALERT_OPENED_NONCE, alertOpenNonce", "PendingIntent.FLAG_IMMUTABLE")) {
            assertTrue(call, opened.contains(call))
        }
        val onOpened = src.substringAfter("fun onAlertOpened(serial: Long, nonce: String?) {").substringBefore("\n    }\n")
        assertTrue(onOpened, onOpened.trimStart().startsWith("if (nonce == null || nonce != alertOpenNonce) return") && onOpened.contains("alertGuard.opened(serial)"))
        assertTrue(src.contains("private val alertOpenNonce: String = SecureIds.opaqueId()"))
        val main = source("MainActivity.kt").substringAfter("private fun handleIntent(").substringBefore("\n    }\n")
        assertTrue(main, main.contains("graph.notifications.onAlertOpened(intent.getLongExtra(EXTRA_ALERT_OPENED_SERIAL, 0L), intent.getStringExtra(EXTRA_ALERT_OPENED_NONCE))"))
        assertTrue(main, main.contains("intent.removeExtra(EXTRA_ALERT_OPENED_NONCE)"))
        // The guard's construction: 24 hours, serials of an earlier process never match, the wall-clock check, keep-alive.
        val construction = src.substringAfter("private val alertGuard = LockScreenAlertGuard(").substringBefore("\n    )\n")
        for (
            call in listOf(
                "lifetimeMs = HISTORY_EXCERPT_TTL_MS", "firstSerial = SystemClock.elapsedRealtime()", "monoNowMs = SystemClock::elapsedRealtime",
                "wallClockAgrees(System.currentTimeMillis(), payload.postedWallMs, SystemClock.elapsedRealtime(), payload.postedMonoMs, WALL_CLOCK_SLACK_MS)",
                "override fun lockedNow(): Boolean = screenOffOrLocked()", "override fun keepAlive(): Boolean = keepAliveNow()",
            )
        ) {
            assertTrue(call, construction.contains(call))
        }
        // One set of transitions for both kinds.
        assertTrue(src.contains("LockScreenFormsGroup(listOf(nudgeGuard, alertGuard))"))
        // Process start: the old prompt ids cleaned up (prompts channel only); while locked, both guards hide.
        val start = src.substringAfter("fun onProcessStart() {").substringBefore("\n    }\n")
        assertTrue(start, start.trimStart().startsWith("cancelLegacyPrompts()"))
        assertTrue(start, start.contains("if (screenOffOrLocked()) {") && start.contains("alertGuard.hide()") && start.contains("nudgeGuard.hide()") && start.contains("screenTransitions.followUpIfPending()"))
        val legacy = src.substringAfter("private fun cancelLegacyPrompts() {").substringBefore("\n    }\n")
        assertTrue(legacy, legacy.contains("NotificationIds.isLegacyPromptId(sbn.id) && sbn.notification.channelId == NotificationIds.CHANNEL_PROMPTS"))
        // Keep-alive: lost → the alerts minimal and kept (no forgetting, timers re-armed); gained → sync.
        val lost = src.substringAfter("fun onKeepAliveLost(source: KeepAlive) {").substringBefore("\n    }\n")
        assertTrue(lost, lost.indexOf("if (keepAliveNow()) return") in 0 until lost.indexOf("alertGuard.sync()"))
        assertTrue(lost, lost.indexOf("alertGuard.sync()") < lost.indexOf("screenTransitions.followUpIfPending()") && lost.contains("scheduleAlertExpiry()"))
        assertFalse(lost, lost.contains("cancelAlertExpiry()") || lost.contains("releaseAll") || lost.contains("alertGuard.clear"))
        val gained = src.substringAfter("fun onKeepAliveGained(source: KeepAlive) {").substringBefore("\n    }\n")
        assertTrue(gained, gained.indexOf("KeepAlive.ACCESSIBILITY -> keepAliveAccessibility = true") in 0 until gained.indexOf("alertGuard.sync()"))
        val a11y = source("platform/accessibility/CfAccessibilityService.kt")
        val connected = a11y.substringAfter("override fun onServiceConnected() {").substringBefore("\n    }\n")
        assertTrue(connected, connected.indexOf("graph.notifications.onKeepAliveGained(KeepAlive.ACCESSIBILITY)") > connected.indexOf("graph.controller.onAccessibilityServiceConnected()"))
        val capture = source("platform/capture/ProtectionCaptureService.kt")
        val started = capture.substringAfter("override fun onStartCommand(").substringBefore("\n    }\n")
        assertTrue(started, started.indexOf("g.notifications.onKeepAliveGained(KeepAlive.CAPTURE)") > started.indexOf("ServiceCompat.startForeground("))
        val cancel = src.substringAfter("fun cancelReadingNotifications(").substringBefore("\n    }\n")
        assertTrue(cancel, cancel.indexOf("manager.cancel(sbn.tag, sbn.id)") in 0 until cancel.indexOf("alertGuard.clearAndCancel()"))
        assertTrue(cancel, cancel.substringBefore("val reading").contains("alertGuard.clear()") && cancel.substringBefore("val manager").contains("cancelAlertExpiry()"))
        // The payloads never print content; expiry timers are never wakeups.
        assertTrue(src.contains("override fun toString(): String = \"PostedAlert\"") && src.contains("override fun toString(): String = \"AdoptedAlert\""))
        val expiry = src.substringAfter("private fun scheduleAlertExpiry() {").substringBefore("\n    }\n")
        assertTrue(expiry, expiry.contains("AlarmManager.ELAPSED_REALTIME") && expiry.contains("alertGuard.nextDeadlineMs()") && expiry.contains("mainHandler.postDelayed(expireAlerts, delay)"))
        assertFalse(expiry, expiry.contains("_WAKEUP"))
        // The pure guard: show() checks the gates first; only show() posts a new (alerting) alert; no Android, no logs.
        val guardSrc = source("platform/notifications/LockScreenAlertGuard.kt")
        val guardShow = guardSrc.substringAfter("fun show(id: Int, payload: T, allowed: () -> Boolean = { true }): Boolean {").substringBefore("\n    }\n")
        assertTrue(guardShow, guardShow.trimStart().startsWith("if (!allowed()) return false"))
        assertEquals("only show() posts a new (alerting) alert", 1, Regex("""update = false""").findAll(guardSrc).count())
        for (android in listOf("import android.", "Log.")) assertFalse(guardSrc.contains(android))
    }

    private fun source(path: String): String {
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java"))
            .firstOrNull { it.isDirectory } ?: error("main sources not found from ${File(".").absolutePath}")
        return File(root, "com/cognitivefirewall/android/$path").readText().replace("\r\n", "\n")
    }
}

package com.cognitivefirewall.android.platform.notifications

import com.cognitivefirewall.android.platform.wake.OneShotTimer
import com.cognitivefirewall.android.platform.wake.ScreenTransition
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * While the phone is locked a nudge shows ONLY "1 条阅读提醒" /
 * "1 reading nudge", whatever the system "show sensitive content" setting; the full nudge only after unlock, and never a
 * stale, dismissed or deleted one. The guard against a fake shade (what NotificationManager would list), the screen
 * transitions against a fake timer, plus source checks of the Android wiring (forms, flags, receiver order).
 */
class LockScreenNudgeGuardTest {
    private data class Post(val payload: String, val form: NudgeForm, val timeoutMs: Long, val update: Boolean)

    /**
     * A fake NotificationManager shade with one nudge slot, the keyguard and the screen. Like the platform's postNudge it
     * turns the nudge's deadline into the remaining timeout at post time ([Post.timeoutMs]) and posts nothing with less
     * than [LockScreenNudgeGuard.MIN_REMAINING_MS] left.
     */
    private inner class FakeShade : NudgeNotificationPort<String> {
        var locked = false
        var shown: ShownNudge = ShownNudge.NONE
        var showing: String? = null
        var acceptPosts = true
        val posts = mutableListOf<Post>()
        val serials = mutableListOf<Long>()
        val deadlines = mutableListOf<Long>()
        var cancels = 0

        /** Mirrors NotificationManager's asynchronous enqueue when false: a post is not listed yet. */
        var listImmediately = true

        /** The item is still valid (no wall-clock jump that purged its excerpt). */
        var valid = true

        /** Runs inside post(), after the post: e.g. the screen goes off between the guard's lock check and its post. */
        var duringPost: (Post) -> Unit = {}

        /**
         * Runs at the top of post(), before the platform computes the remaining timeout: e.g. the clock reaches the
         * deadline between the guard's own deadline check and the post (building the notification takes time), or another
         * thread waits on the guard's lock meanwhile.
         */
        var beforePost: () -> Unit = {}

        override fun lockedNow(): Boolean = locked

        override fun post(payload: String, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean {
            beforePost()
            if (!acceptPosts) return false
            val timeoutMs = deadlineMonoMs - now
            if (timeoutMs < LockScreenNudgeGuard.MIN_REMAINING_MS) return false
            val p = Post(payload, form, timeoutMs, update)
            posts += p
            serials += serial
            deadlines += deadlineMonoMs
            if (listImmediately) {
                showing = payload
                shown = if (form == NudgeForm.FULL) ShownNudge.FULL else ShownNudge.LOCKED
            }
            duringPost(p)
            return true
        }

        override fun shown(): ShownNudge = shown

        override fun cancel() {
            cancels++
            showing = null
            shown = ShownNudge.NONE
        }

        override fun stillValid(payload: String): Boolean = valid

        /** The user swiped it away, tapped it, or setTimeoutAfter removed it. */
        fun removedBySystem() {
            showing = null
            shown = ShownNudge.NONE
        }
    }

    /** A fake main-thread Handler: one pending task, run by [advance]. */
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

        /** Moves the clock forward by [ms], running every task that falls due on the way. */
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

    private var now = 1_000_000L
    private val shade = FakeShade()
    private val guard = LockScreenNudgeGuard(shade, monoNowMs = { now })

    private fun minutes(m: Long) = m * 60_000L

    @Test
    fun anUnlockedNudgeIsFullAndAlertsLikeAnyNewNotification() {
        assertTrue(guard.show("nudge-1"))
        assertEquals(listOf(Post("nudge-1", NudgeForm.FULL, NUDGE_TIMEOUT_MS, update = false)), shade.posts)
        assertEquals(NudgeForm.FULL, guard.currentForm())
        assertEquals(10 * 60 * 1000L, NUDGE_TIMEOUT_MS)
    }

    @Test
    fun screenOffHidesTheFullNudgeAndUnlockBringsItBackWithItsRemainingLifetime() {
        guard.show("nudge-1")
        now += minutes(3)
        shade.locked = true
        guard.hide()
        assertEquals(Post("nudge-1", NudgeForm.LOCKED, minutes(7), update = true), shade.posts.last())
        assertEquals(ShownNudge.LOCKED, shade.shown)
        // SCREEN_ON with the keyguard still up: still locked, nothing new.
        now += minutes(1)
        guard.sync()
        assertEquals(2, shade.posts.size)
        // Unlocked: the full nudge again, with what is left of its 10 minutes (never a fresh 10), without alerting.
        shade.locked = false
        now += minutes(1)
        guard.sync()
        assertEquals(Post("nudge-1", NudgeForm.FULL, minutes(5), update = true), shade.posts.last())
        assertEquals(NudgeForm.FULL, guard.currentForm())
        // A second unlock event (SCREEN_ON + USER_PRESENT both arrive) changes nothing.
        guard.restore()
        assertEquals(3, shade.posts.size)
        // Every re-render is an update: only show() ever alerts (pacing and once-per-item stay the policy's).
        assertEquals(listOf(false, true, true), shade.posts.map { it.update })
        // One nudge, one serial in every form (its delete intent).
        assertEquals(1, shade.serials.distinct().size)
    }

    @Test
    fun aNudgePostedWhileLockedIsMinimalUntilUnlock() {
        shade.locked = true
        assertTrue(guard.show("nudge-locked"))
        assertEquals(Post("nudge-locked", NudgeForm.LOCKED, NUDGE_TIMEOUT_MS, update = false), shade.posts.single())
        assertEquals(NudgeForm.LOCKED, guard.currentForm())
        // Locked screen events never show it in full.
        guard.hide()
        guard.sync()
        guard.restore()
        assertEquals(1, shade.posts.size)
        now += minutes(2)
        shade.locked = false
        guard.sync()
        assertEquals(Post("nudge-locked", NudgeForm.FULL, minutes(8), update = true), shade.posts.last())
    }

    @Test
    fun aScreenOffRacingShowOrRestoreIsCaughtInsideTheSameLock() {
        // The screen goes off between show()'s lock check and its post: re-rendered at once, before the SCREEN_OFF hide.
        shade.duringPost = { if (it.form == NudgeForm.FULL) shade.locked = true }
        assertTrue(guard.show("nudge-1"))
        assertEquals(listOf(NudgeForm.FULL to false, NudgeForm.LOCKED to true), shade.posts.map { it.form to it.update })
        assertEquals(NudgeForm.LOCKED, guard.currentForm())
        assertEquals(ShownNudge.LOCKED, shade.shown)
        // The same during restore(): the full form is hidden again at once.
        shade.duringPost = {}
        now += minutes(1)
        shade.locked = false
        shade.duringPost = { if (it.form == NudgeForm.FULL) shade.locked = true }
        guard.restore()
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        assertEquals(NudgeForm.LOCKED, guard.currentForm())
        assertEquals(ShownNudge.LOCKED, shade.shown)
        // And unlock later still brings it back.
        shade.duringPost = {}
        shade.locked = false
        now += minutes(1)
        guard.sync()
        assertEquals(Post("nudge-1", NudgeForm.FULL, minutes(8), update = true), shade.posts.last())
        // When that locked re-render fails, the brand-new post is removed (never left in full) and nothing is held.
        shade.duringPost = {
            if (it.form == NudgeForm.FULL) {
                shade.locked = true
                shade.acceptPosts = false
            }
        }
        val cancels = shade.cancels
        assertFalse(guard.show("nudge-2"))
        assertEquals(cancels + 1, shade.cancels)
        assertEquals(ShownNudge.NONE, shade.shown)
        assertNull(guard.currentForm())
    }

    @Test
    fun expiryBeforeUnlockDropsTheFullVersion() {
        guard.show("nudge-1")
        shade.locked = true
        guard.hide()
        // The 10 minutes pass while locked (setTimeoutAfter removes it from the shade, or it is still listed).
        now += NUDGE_TIMEOUT_MS
        shade.locked = false
        guard.sync()
        assertEquals(2, shade.posts.size)
        assertTrue(shade.cancels >= 1)
        assertNull(guard.currentForm())
        // Almost expired (less than a second left) counts as expired too.
        shade.posts.clear()
        guard.show("nudge-2")
        shade.locked = true
        guard.hide()
        now += NUDGE_TIMEOUT_MS - 500
        shade.locked = false
        guard.restore()
        assertEquals(listOf(NudgeForm.FULL, NudgeForm.LOCKED), shade.posts.map { it.form })
        assertNull(guard.currentForm())
        assertEquals(ShownNudge.NONE, shade.shown)
    }

    @Test
    fun aWallClockJumpBeforeUnlockDropsTheFullVersion() {
        // The excerpt store expires by wall clock: a jump while locked may have purged the item although the nudge's own
        // monotonic deadline has not passed. The platform's stillValid says so; the full form is not shown again.
        guard.show("nudge-1")
        shade.locked = true
        guard.hide()
        now += minutes(2)
        shade.valid = false
        shade.locked = false
        val cancels = shade.cancels
        guard.sync()
        assertEquals(listOf(NudgeForm.FULL, NudgeForm.LOCKED), shade.posts.map { it.form })
        assertEquals(cancels + 1, shade.cancels)
        assertEquals(ShownNudge.NONE, shade.shown)
        assertNull(guard.currentForm())
    }

    @Test
    fun expireDropsThePayloadFromMemoryWithoutAnyScreenEvent() {
        guard.show("nudge-1")
        now += minutes(9)
        guard.expire()
        assertEquals(NudgeForm.FULL, guard.currentForm())
        assertEquals(0, shade.cancels)
        now += minutes(1)
        guard.expire()
        assertNull(guard.currentForm())
        // Review fix: the notification is removed too, should it have outlived its own timeout (it is the last one posted).
        assertEquals(1, shade.cancels)
        assertEquals(ShownNudge.NONE, shade.shown)
        shade.locked = true
        guard.hide()
        assertEquals(1, shade.posts.size)
        // expire() with nothing held changes nothing.
        guard.expire()
        assertEquals(1, shade.cancels)
    }

    /** Review fix: a nudge already in its full form is dropped at its deadline by the next unlock event too. */
    @Test
    fun aFullNudgePastItsDeadlineIsForgottenAtTheNextUnlockEvent() {
        guard.show("nudge-1")
        // Tapped while unlocked (auto-cancel): the shade no longer lists it, the guard still holds it until its deadline.
        shade.removedBySystem()
        now += minutes(5)
        guard.restore()
        assertEquals(NudgeForm.FULL, guard.currentForm())
        now += minutes(5)
        val cancels = shade.cancels
        guard.restore()
        assertNull(guard.currentForm())
        assertEquals(cancels + 1, shade.cancels)
        // Almost expired (less than a second left) counts as expired, also via sync() on an unlocked SCREEN_ON.
        guard.show("nudge-2")
        now += NUDGE_TIMEOUT_MS - 500
        guard.sync()
        assertNull(guard.currentForm())
        assertEquals(1, shade.posts.count { it.payload == "nudge-2" })
    }

    /**
     * Review fix: every form of a nudge is posted with the SAME deadline (the platform turns it into the remaining timeout
     * right before it posts), never with a timeout computed earlier; a post with less than a second left posts nothing.
     */
    @Test
    fun everyFormCarriesTheNudgesOwnDeadline() {
        val start = now
        guard.show("nudge-1")
        now += minutes(3)
        shade.locked = true
        guard.hide()
        now += minutes(2)
        shade.locked = false
        guard.restore()
        assertEquals(listOf(NudgeForm.FULL, NudgeForm.LOCKED, NudgeForm.FULL), shade.posts.map { it.form })
        assertEquals(List(3) { start + NUDGE_TIMEOUT_MS }, shade.deadlines)
        assertEquals(listOf(NUDGE_TIMEOUT_MS, minutes(7), minutes(5)), shade.posts.map { it.timeoutMs })
    }

    /** Review fix: the wall clock must agree with the nudge's monotonic age, a jump of more than the slack either way fails. */
    @Test
    fun theWallClockMustAgreeWithTheNudgesAge() {
        val slack = 60_000L
        val wall0 = 1_700_000_000_000L
        val mono0 = 5_000_000L
        // Both clocks moved 9 minutes: valid.
        assertTrue(wallClockAgrees(wall0 + minutes(9), wall0, mono0 + minutes(9), mono0, slack))
        // NTP correction within the slack: valid.
        assertTrue(wallClockAgrees(wall0 + minutes(9) - 59_000, wall0, mono0 + minutes(9), mono0, slack))
        // The case the old bound missed: 9 minutes old, wall clock set back 9 minutes (wall age 0): invalid now.
        assertFalse(wallClockAgrees(wall0, wall0, mono0 + minutes(9), mono0, slack))
        // Forward jumps: two minutes, and a day (the excerpt store may have purged the item).
        assertFalse(wallClockAgrees(wall0 + minutes(4), wall0, mono0 + minutes(2), mono0, slack))
        assertFalse(wallClockAgrees(wall0 + 24 * minutes(60), wall0, mono0 + minutes(1), mono0, slack))
        // Just past the slack.
        assertFalse(wallClockAgrees(wall0 + minutes(1) + slack + 1, wall0, mono0 + minutes(1), mono0, slack))
    }

    @Test
    fun deletionBeforeUnlockNeverBringsTheNudgeBack() {
        guard.show("nudge-1")
        shade.locked = true
        guard.hide()
        // "Delete all local data" / "Delete local history": forgotten and cancelled in one step.
        guard.clearAndCancel()
        assertEquals(ShownNudge.NONE, shade.shown)
        shade.locked = false
        guard.sync()
        assertEquals(listOf(NudgeForm.FULL, NudgeForm.LOCKED), shade.posts.map { it.form })
        assertNull(guard.currentForm())
        // Even if the minimal form were still listed (a cancel that did not land), it is removed, never restored.
        guard.show("nudge-2")
        shade.locked = true
        guard.hide()
        guard.clear()
        shade.locked = false
        val cancelsBefore = shade.cancels
        guard.sync()
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        assertEquals(cancelsBefore + 1, shade.cancels)
        assertEquals(ShownNudge.NONE, shade.shown)
    }

    @Test
    fun aNudgePostedJustBeforeTheDeleteIsRemovedAndForgottenTogether() {
        // The pipeline thread posts nudge-2 while "Delete all local data" runs: whichever comes first, the guard never
        // holds a nudge whose notification was cancelled (which a screen-off within the grace would re-post).
        guard.show("nudge-1")
        now += minutes(3)
        guard.show("nudge-2")
        guard.clearAndCancel()
        assertNull(guard.currentForm())
        assertEquals(ShownNudge.NONE, shade.shown)
        now += 500
        shade.locked = true
        guard.hide()
        shade.locked = false
        guard.sync()
        assertEquals(listOf(NudgeForm.FULL, NudgeForm.FULL), shade.posts.map { it.form })
        // A nudge posted after the delete is a new one and is kept.
        guard.show("nudge-3")
        assertEquals(NudgeForm.FULL, guard.currentForm())
    }

    /**
     * Review fix (T4): the accessibility service is switched off while a nudge is being built on the pipeline thread.
     * disconnect() closes the gates, then onKeepAliveLost clears the guard; the nudge's show() takes the lock after that
     * clear. The gates are checked again inside the lock, so nothing is posted and nothing is held (before the fix the full
     * nudge was posted and held in a process that may be cached and miss the next SCREEN_OFF).
     */
    @Test
    fun aNudgeBuiltWhileTheKeepAliveGoesIsNotPostedAfterTheClear() {
        val gatesOpen = java.util.concurrent.atomic.AtomicBoolean(true)
        val built = CountDownLatch(1)
        val cleared = CountDownLatch(1)
        var posted: Boolean? = null
        val pipeline = thread(name = "cf-pipeline-test") {
            // showNudge: the early gate check passes, then the content build (binder calls) ...
            check(gatesOpen.get())
            built.countDown()
            cleared.await(5, TimeUnit.SECONDS)
            posted = guard.show("nudge-1") { gatesOpen.get() }
        }
        assertTrue(built.await(5, TimeUnit.SECONDS))
        // ... meanwhile on the main thread: onUnbind -> disconnect() (gates closed) -> onKeepAliveLost -> clearAndCancel.
        gatesOpen.set(false)
        guard.clearAndCancel()
        cleared.countDown()
        pipeline.join(5_000)
        assertEquals(false, posted)
        assertTrue("nothing posted", shade.posts.isEmpty())
        assertNull(guard.currentForm())
        assertEquals(ShownNudge.NONE, shade.shown)
    }

    /** The other order: the show holds the lock and posts first; the clear waits for it and then removes it. */
    @Test
    fun aNudgePostedJustBeforeTheKeepAliveGoesIsRemovedByTheClear() {
        val gatesOpen = java.util.concurrent.atomic.AtomicBoolean(true)
        val inPost = CountDownLatch(1)
        val release = CountDownLatch(1)
        shade.beforePost = {
            inPost.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        var posted: Boolean? = null
        val pipeline = thread(name = "cf-pipeline-test") { posted = guard.show("nudge-1") { gatesOpen.get() } }
        assertTrue(inPost.await(5, TimeUnit.SECONDS))
        val main = thread(name = "main-test") {
            gatesOpen.set(false)
            guard.clearAndCancel()
        }
        // The clear is blocked on the guard's lock until the post returns.
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (main.state != Thread.State.BLOCKED && System.nanoTime() < until) Thread.sleep(1)
        assertEquals(Thread.State.BLOCKED, main.state)
        release.countDown()
        pipeline.join(5_000)
        main.join(5_000)
        assertEquals(true, posted)
        assertEquals(listOf(NudgeForm.FULL), shade.posts.map { it.form })
        assertNull(guard.currentForm())
        assertEquals(ShownNudge.NONE, shade.shown)
        assertEquals(1, shade.cancels)
    }

    @Test
    fun aShowRefusedByTheGatesInsideTheLockPostsNothingAndKeepsTheHeldNudge() {
        // Nothing held (the keep-alive went): refused, nothing posted or cancelled.
        assertFalse(guard.show("nudge-1") { false })
        assertTrue(shade.posts.isEmpty())
        assertEquals(0, shade.cancels)
        assertNull(guard.currentForm())
        // A nudge held: a refused show leaves it exactly as it was (in the shade, held, its serial).
        assertTrue(guard.show("nudge-2"))
        val serial = guard.currentSerial()
        assertFalse(guard.show("nudge-3") { false })
        assertEquals(serial, guard.currentSerial())
        assertEquals(NudgeForm.FULL, guard.currentForm())
        assertEquals("nudge-2", shade.showing)
        assertEquals(1, shade.posts.size)
        assertEquals(0, shade.cancels)
        // The check comes first, before the lock-state check and any post.
        var postsWhenChecked = -1
        assertTrue(
            guard.show("nudge-4") {
                postsWhenChecked = shade.posts.size
                true
            },
        )
        assertEquals(1, postsWhenChecked)
        assertEquals("nudge-4", shade.showing)
    }

    /**
     * The platform posts nothing with less than a second left, computed right before notify: the clock can
     * reach the deadline between the guard's own deadline check and that post. Each caller's "post failed" branch.
     */
    @Test
    fun aNewNudgeWhosePostIsRefusedAtItsDeadlineKeepsThePreviousOne() {
        assertTrue(guard.show("nudge-1"))
        val serial = guard.currentSerial()
        // The new nudge's own deadline is 500 ms away when the platform posts (an absurdly slow build, but the branch).
        shade.beforePost = { now += NUDGE_TIMEOUT_MS - 500 }
        assertFalse(guard.show("nudge-2"))
        assertEquals(serial, guard.currentSerial())
        assertEquals(NudgeForm.FULL, guard.currentForm())
        assertEquals("nudge-1", shade.showing)
        assertEquals(listOf("nudge-1"), shade.posts.map { it.payload })
        assertEquals(0, shade.cancels)
    }

    @Test
    fun aHideRefusedAtTheDeadlineForgetsAndRemovesTheNudge() {
        val deadline = now + NUDGE_TIMEOUT_MS
        guard.show("nudge-1")
        now += minutes(9)
        shade.locked = true
        // The guard sees a minute left; the platform's post finds 500 ms.
        shade.beforePost = { now = deadline - 500 }
        guard.hide()
        assertNull(guard.currentForm())
        assertEquals(1, shade.cancels)
        assertEquals(ShownNudge.NONE, shade.shown)
        assertEquals(listOf(NudgeForm.FULL), shade.posts.map { it.form })
    }

    @Test
    fun aRestoreRefusedAtTheDeadlineKeepsTheLockedFormUntilItExpires() {
        val deadline = now + NUDGE_TIMEOUT_MS
        guard.show("nudge-1")
        now += minutes(1)
        shade.locked = true
        guard.hide()
        now += minutes(8)
        shade.locked = false
        shade.beforePost = { now = deadline - 500 }
        guard.restore()
        assertEquals(NudgeForm.LOCKED, guard.currentForm())
        assertEquals(ShownNudge.LOCKED, shade.shown)
        assertEquals(0, shade.cancels)
        // Past the deadline the expiry drops it and removes the minimal form.
        shade.beforePost = {}
        now = deadline + 1_000
        guard.expire()
        assertNull(guard.currentForm())
        assertEquals(1, shade.cancels)
        assertEquals(ShownNudge.NONE, shade.shown)
    }

    /** A late expiry of an earlier nudge (its timer fires after a newer nudge replaced it) never touches the newer one. */
    @Test
    fun anEarlierNudgesExpiryLeavesTheNewerNudgeAlone() {
        guard.show("nudge-1")
        now += minutes(5)
        guard.show("nudge-2")
        val serial = guard.currentSerial()
        // nudge-1's deadline + 1 s: nudge-2 still has about 5 minutes.
        now += minutes(5) + 1_000
        guard.expire()
        assertEquals(serial, guard.currentSerial())
        assertEquals(NudgeForm.FULL, guard.currentForm())
        assertEquals("nudge-2", shade.showing)
        assertEquals(0, shade.cancels)
        // At nudge-2's own deadline it goes.
        now += minutes(5)
        guard.expire()
        assertNull(guard.currentForm())
        assertEquals(1, shade.cancels)
    }

    @Test
    fun dismissedOrTappedOnTheLockScreenIsNeverResurrected() {
        guard.show("nudge-1")
        now += minutes(1)
        shade.locked = true
        guard.hide()
        now += minutes(1)
        // Swiped away on the lock screen, or tapped (Android asks for the unlock, opens the app and auto-cancels it).
        shade.removedBySystem()
        shade.locked = false
        guard.sync()
        assertEquals(2, shade.posts.size)
        assertNull(guard.currentForm())
        // And dismissed while unlocked: nothing is hidden or restored later.
        guard.show("nudge-2")
        now += minutes(1)
        shade.removedBySystem()
        shade.locked = true
        guard.hide()
        shade.locked = false
        guard.sync()
        assertEquals(listOf("nudge-1", "nudge-1", "nudge-2"), shade.posts.map { it.payload })
    }

    @Test
    fun aNudgeDismissedWithinTheGraceWindowIsHiddenButNeverRestored() {
        // The pop-up is swiped away (or tapped) half a second after the post, then the power key: the shade no longer lists
        // it, but within the in-flight grace the guard cannot tell. Privacy first: the locked form is posted; it is never
        // shown in full again, and removed at unlock.
        guard.show("nudge-1")
        now += 500
        shade.removedBySystem()
        now += 1_000
        shade.locked = true
        guard.hide()
        assertEquals(Post("nudge-1", NudgeForm.LOCKED, NUDGE_TIMEOUT_MS - 1_500, update = true), shade.posts.last())
        now += minutes(1)
        shade.locked = false
        val cancels = shade.cancels
        guard.sync()
        assertEquals(listOf(NudgeForm.FULL, NudgeForm.LOCKED), shade.posts.map { it.form })
        assertEquals(cancels + 1, shade.cancels)
        assertEquals(ShownNudge.NONE, shade.shown)
        assertNull(guard.currentForm())
    }

    @Test
    fun restoreNeverCountsAnUnlistedNudgeAsShown() {
        // The locked form is listed, then dismissed on the lock screen; an unlock within 2 s of that
        // locked post must not bring it back (restore has no in-flight grace).
        guard.show("nudge-1")
        now += minutes(1)
        shade.locked = true
        guard.hide()
        now += 300
        shade.removedBySystem()
        now += 300
        shade.locked = false
        guard.restore()
        assertEquals(listOf(NudgeForm.FULL, NudgeForm.LOCKED), shade.posts.map { it.form })
        assertNull(guard.currentForm())
    }

    @Test
    fun theDeleteIntentForgetsOnlyThatNudgeAndRemovesARacingRePost() {
        val serialGuard = LockScreenNudgeGuard(shade, monoNowMs = { now }, firstSerial = 7_000L)
        serialGuard.show("nudge-1")
        val first = shade.serials.single()
        assertEquals(7_000L, first)
        assertEquals(first, serialGuard.currentSerial())
        now += minutes(3)
        serialGuard.show("nudge-2")
        val second = shade.serials.last()
        assertNotEquals(first, second)
        // A late delete intent of nudge-1 changes nothing.
        serialGuard.dismissed(first)
        assertEquals(NudgeForm.FULL, serialGuard.currentForm())
        assertEquals(0, shade.cancels)
        // Re-renders keep the serial.
        shade.locked = true
        serialGuard.hide()
        assertEquals(second, shade.serials.last())
        // The user swipes the locked form away while the screen-off re-render was racing it (the shade still lists a
        // form): the delete intent forgets it and removes what is there; unlock shows nothing.
        serialGuard.dismissed(second)
        assertNull(serialGuard.currentForm())
        assertEquals(1, shade.cancels)
        assertEquals(ShownNudge.NONE, shade.shown)
        shade.locked = false
        serialGuard.sync()
        assertEquals(listOf(NudgeForm.FULL, NudgeForm.FULL, NudgeForm.LOCKED), shade.posts.map { it.form })
        // Dismissed within the grace window, delete intent first: the screen-off finds nothing to hide.
        serialGuard.show("nudge-3")
        now += 500
        shade.removedBySystem()
        serialGuard.dismissed(shade.serials.last())
        now += 500
        shade.locked = true
        serialGuard.hide()
        assertEquals("nudge-3", shade.posts.last().payload)
        assertEquals(NudgeForm.FULL, shade.posts.last().form)
    }

    @Test
    fun anUnreadableShadeHidesButNeverRestores() {
        guard.show("nudge-1")
        shade.shown = ShownNudge.UNKNOWN
        shade.locked = true
        guard.hide()
        // Privacy first: hidden although the shade could not be read.
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        shade.shown = ShownNudge.UNKNOWN
        shade.locked = false
        guard.sync()
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        assertNull(guard.currentForm())
    }

    @Test
    fun aJustPostedNudgeNotListedYetIsStillHidden() {
        // NotificationManager lists a post a few ms later: a screen-off right after it must still hide it.
        shade.listImmediately = false
        guard.show("nudge-1")
        assertEquals(ShownNudge.NONE, shade.shown)
        now += 300
        shade.locked = true
        guard.hide()
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        // Long after, an unlisted nudge is gone (not in flight any more).
        shade.listImmediately = true
        shade.removedBySystem()
        now += LockScreenNudgeGuard.IN_FLIGHT_GRACE_MS + 1
        shade.locked = false
        guard.sync()
        assertEquals(2, shade.posts.size)
        assertNull(guard.currentForm())
    }

    @Test
    fun aFailedHideRemovesTheNudgeAndAFailedRestoreKeepsTheMinimalForm() {
        guard.show("nudge-1")
        shade.acceptPosts = false
        shade.locked = true
        guard.hide()
        assertEquals(1, shade.cancels)
        assertNull(guard.currentForm())
        assertEquals(ShownNudge.NONE, shade.shown)

        shade.acceptPosts = true
        guard.show("nudge-2")
        guard.hide()
        shade.acceptPosts = false
        shade.locked = false
        guard.sync()
        assertEquals(ShownNudge.LOCKED, shade.shown)
        assertEquals(NudgeForm.LOCKED, guard.currentForm())
        // The next unlock event tries again.
        shade.acceptPosts = true
        guard.sync()
        assertEquals(ShownNudge.FULL, shade.shown)
    }

    @Test
    fun aNewNudgeReplacesThePreviousOneAndAFailedPostKeepsIt() {
        guard.show("nudge-1")
        now += minutes(4)
        guard.show("nudge-2")
        shade.locked = true
        guard.hide()
        assertEquals(Post("nudge-2", NudgeForm.LOCKED, NUDGE_TIMEOUT_MS, update = true), shade.posts.last())
        shade.locked = false
        guard.sync()
        assertEquals("nudge-2", shade.posts.last().payload)
        // A post that did not happen changes nothing.
        shade.acceptPosts = false
        assertFalse(guard.show("nudge-3"))
        assertEquals("nudge-2", shade.showing)
        assertEquals(NudgeForm.FULL, guard.currentForm())
    }

    @Test
    fun anOrphanedMinimalFormIsRemovedAtUnlock() {
        // A process that restarted while locked has no full version to restore: the minimal one is removed.
        shade.shown = ShownNudge.LOCKED
        shade.locked = false
        guard.sync()
        assertEquals(1, shade.cancels)
        assertTrue(shade.posts.isEmpty())
        // A full nudge from an earlier process (still in the shade, VISIBILITY_SECRET) is left alone while unlocked.
        shade.shown = ShownNudge.FULL
        guard.sync()
        assertEquals(1, shade.cancels)
    }

    @Test
    fun anOrphanedFullOrUnmarkedNudgeIsRemovedWhileLocked() {
        // Process restart (FULL, VISIBILITY_SECRET: not hidden by a swipe-only keyguard) or an older build's nudge after
        // an update (no form marker → UNKNOWN; VISIBILITY_PRIVATE: shown in full under "show sensitive content"). This
        // process cannot re-render either, so it removes them at screen-off and at process start while locked
        // (ProtectionNotifications.onProcessStart → hide()).
        shade.locked = true
        shade.shown = ShownNudge.FULL
        guard.hide()
        assertEquals(1, shade.cancels)
        shade.shown = ShownNudge.UNKNOWN
        guard.sync()
        assertEquals(2, shade.cancels)
        // A minimal orphan is harmless while locked (removed at unlock), and nothing is ever posted for an orphan.
        shade.shown = ShownNudge.LOCKED
        guard.hide()
        assertEquals(2, shade.cancels)
        shade.shown = ShownNudge.NONE
        guard.hide()
        assertEquals(2, shade.cancels)
        assertTrue(shade.posts.isEmpty())
        assertNull(guard.currentForm())
    }

    // ---------------------------------------------------------------------------------------------
    // Screen transitions: settle delay, unlock re-checks, cancellation (NudgeScreenTransitions)
    // ---------------------------------------------------------------------------------------------

    private val timer = FakeTimer()
    private val transitions = NudgeScreenTransitions(guard, lockedNow = { shade.locked }, timer = timer)

    private fun lockedNudge() {
        guard.show("nudge-1")
        now += minutes(1)
        shade.locked = true
        transitions.onTransition(ScreenTransition.SCREEN_OFF)
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
    }

    @Test
    fun unlockRestoresOnlyAfterTheSettleDelay() {
        lockedNudge()
        shade.locked = false
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS - 1)
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        timer.advance(1)
        assertEquals(NudgeForm.FULL, shade.posts.last().form)
        assertNull(timer.task)
    }

    @Test
    fun aLockScreenTapWithinTheSettleDelayIsNotUndone() {
        // Tapping "1 条阅读提醒" on the lock screen asks for the unlock, opens the app and auto-cancels the notification.
        lockedNudge()
        shade.locked = false
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(200)
        shade.removedBySystem()
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS)
        assertEquals(2, shade.posts.size)
        assertNull(guard.currentForm())
    }

    @Test
    fun screenOffDuringTheSettleDelayCancelsTheRestore() {
        lockedNudge()
        shade.locked = false
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(300)
        shade.locked = true
        transitions.onTransition(ScreenTransition.SCREEN_OFF)
        assertNull(timer.task)
        timer.advance(minutes(1))
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        assertEquals(2, shade.posts.size)
    }

    @Test
    fun aKeyguardReportedUpLongAfterUserPresentIsReCheckedUntilItGoes() {
        // KeyguardManager can still report the keyguard 5 s after USER_PRESENT (earlier: 2.4 s at most).
        lockedNudge()
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(5_000)
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        shade.locked = false
        timer.advance(NudgeScreenTransitions.UNLOCK_RECHECK_MS)
        assertEquals(NudgeForm.FULL, shade.posts.last().form)
        assertNull(timer.task)
    }

    @Test
    fun theReChecksEndAndTheNudgeStaysMinimalWhileTheKeyguardStaysUp() {
        lockedNudge()
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS + NudgeScreenTransitions.UNLOCK_RECHECKS * NudgeScreenTransitions.UNLOCK_RECHECK_MS)
        assertNull("bounded: no endless polling", timer.task)
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        assertEquals(NudgeForm.LOCKED, guard.currentForm())
        // The next screen event still restores it (the deadline permitting).
        shade.locked = false
        transitions.onTransition(ScreenTransition.SCREEN_ON)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS)
        assertEquals(NudgeForm.FULL, shade.posts.last().form)
    }

    @Test
    fun noReChecksWithoutALockedNudgeOrAfterScreenOnWithTheKeyguardUp() {
        // Nothing held: one settle, then nothing more.
        shade.locked = true
        transitions.onTransition(ScreenTransition.USER_PRESENT)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS)
        assertNull(timer.task)
        // SCREEN_ON with the keyguard up: hidden at once (a missed screen-off), no re-checks, no restore.
        shade.locked = false
        guard.show("nudge-1")
        shade.locked = true
        transitions.onTransition(ScreenTransition.SCREEN_ON)
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
        timer.advance(NudgeScreenTransitions.UNLOCK_SETTLE_MS)
        assertNull(timer.task)
        assertEquals(NudgeForm.LOCKED, shade.posts.last().form)
    }

    @Test
    fun screenBroadcastsMapToTransitions() {
        assertEquals(ScreenTransition.SCREEN_OFF, ScreenTransition.of("android.intent.action.SCREEN_OFF"))
        assertEquals(ScreenTransition.SCREEN_ON, ScreenTransition.of("android.intent.action.SCREEN_ON"))
        assertEquals(ScreenTransition.USER_PRESENT, ScreenTransition.of("android.intent.action.USER_PRESENT"))
        assertNull(ScreenTransition.of("android.intent.action.BOOT_COMPLETED"))
        assertNull(ScreenTransition.of(null))
    }

    /** The Android side: the two forms, their flags, the receiver order and the delete path. */
    @Test
    fun platformWiring() {
        val src = source("platform/notifications/ProtectionNotifications.kt")
        val post = src.substringAfter("private fun postNudge(").substringBefore("\n    }\n")
        // FULL: the reading layout, VISIBILITY_SECRET (a missed lock still shows nothing on a secure lock screen).
        val full = post.substringAfter("NudgeForm.FULL -> {").substringBefore("NudgeForm.LOCKED ->")
        assertTrue(full, full.contains("setVisibility(NotificationCompat.VISIBILITY_SECRET)") && full.contains("applyReadingLayout(texts, builder, content)"))
        // LOCKED: only the fixed title; nothing from the item.
        val locked = post.substringAfter("NudgeForm.LOCKED -> builder").substringBefore("if (channelId == NudgeChannels.POP_UP)")
        assertTrue(locked, locked.contains("setVisibility(NotificationCompat.VISIBILITY_PUBLIC)") && locked.contains("setContentTitle(texts.getString(R.string.nudge_public_title))"))
        for (forbidden in listOf("setContentText", "setSubText", "setCustom", "setStyle", "content", "excerpt", "score", "setPublicVersion")) {
            assertFalse("$forbidden in the locked form: $locked", locked.contains(forbidden))
        }
        assertFalse("a nudge has no public version any more", post.contains("setPublicVersion") || post.contains("VISIBILITY_PRIVATE"))
        // Both forms: no watch, no system actions, auto-cancel, the remaining lifetime, the form marker, the nudge's own
        // time (not the re-render's), its delete intent (the serial).
        for (
            call in listOf(
                ".setLocalOnly(true)", ".setAllowSystemGeneratedContextualActions(false)", ".setAutoCancel(true)", ".setTimeoutAfter(timeoutMs)",
                "putString(EXTRA_NUDGE_FORM, form.name)", ".setWhen(p.postedWallMs)", ".setShowWhen(true)", ".setDeleteIntent(nudgeDismissed(serial))",
            )
        ) {
            assertTrue(call, post.contains(call))
        }
        // Re-renders never alert again; a new pop-up nudge is not muted (asserted in NudgeChannelsTest too).
        assertTrue(post, post.contains("if (update) builder.setOnlyAlertOnce(true)"))
        // The timeout from the nudge's deadline, computed LAST, right before the post, and nothing posted with
        // less than a second left.
        val timeout = post.indexOf("val timeoutMs = deadlineMonoMs - SystemClock.elapsedRealtime()")
        assertTrue(post, timeout > post.indexOf("if (update) builder.setOnlyAlertOnce(true)"))
        assertTrue(post, post.indexOf("if (timeoutMs < LockScreenNudgeGuard.MIN_REMAINING_MS) return false") in timeout until post.indexOf("builder.setTimeoutAfter(timeoutMs)"))
        assertTrue(post, post.indexOf("builder.setTimeoutAfter(timeoutMs)") < post.indexOf("manager.notify(NotificationIds.NUDGE, builder.build())"))
        assertEquals(post, 1, Regex("""setTimeoutAfter\(""").findAll(post).count())
        assertTrue(src.contains("override fun post(payload: PostedNudge, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean ="))
        // The delete intent: one PendingIntent per nudge (serial in the data), to the non-exported receiver.
        val dismissed = src.substringAfter("private fun nudgeDismissed(serial: Long): PendingIntent {").substringBefore("\n    }\n")
        for (call in listOf("Intent(context, NotificationActionReceiver::class.java)", "NotificationActions.ACTION_NUDGE_DISMISSED", "Uri.fromParts(NUDGE_URI_SCHEME, serial.toString(), null)", "PendingIntent.FLAG_IMMUTABLE")) {
            assertTrue(call, dismissed.contains(call))
        }
        val receiver = source("platform/notifications/NotificationActionReceiver.kt")
        assertTrue(receiver, receiver.contains("graph.notifications.onNudgeDismissed(intent.getLongExtra(NotificationActions.EXTRA_NUDGE_SERIAL, 0L))"))
        assertTrue(src.contains("fun onNudgeDismissed(serial: Long) = nudgeGuard.dismissed(serial)"))
        // Serials of an earlier process never match; the wall-clock validity check.
        assertTrue(src.contains("firstSerial = SystemClock.elapsedRealtime()"))
        // Review fix: the wall clock must agree with the monotonic age (wallClockAgrees, tested above), both taken at the post.
        assertTrue(src.contains("wallClockAgrees(System.currentTimeMillis(), payload.postedWallMs, SystemClock.elapsedRealtime(), payload.postedMonoMs, WALL_CLOCK_SLACK_MS)"))
        assertTrue(src.contains("const val WALL_CLOCK_SLACK_MS = 60_000L"))
        // showNudge goes through the guard; the payload's expiry timers.
        val show = src.substringAfter("fun showNudge(").substringBefore("fun onScreenTransition(")
        assertTrue(show, show.contains("nudgeGuard.show(PostedNudge(nudge, channelId, System.currentTimeMillis(), SystemClock.elapsedRealtime()))") && show.contains("currentGates().canAutoAlert"))
        assertFalse(show, show.contains("manager.notify("))
        // Review fix (T4): the gates are checked again INSIDE the guard's lock (a show that races the keep-alive loss posts
        // nothing after the clear: aNudgeBuiltWhileTheKeepAliveGoesIsNotPostedAfterTheClear); the early check stays first.
        val inLock = show.indexOf("SystemClock.elapsedRealtime())) { currentGates().canAutoAlert }) return false")
        assertTrue(show, inLock > 0 && show.indexOf("if (!currentGates().canAutoAlert) return false") in 0 until inLock)
        val guardSrc = source("platform/notifications/LockScreenNudgeGuard.kt")
        val guardShow = guardSrc.substringAfter("fun show(payload: T, allowed: () -> Boolean = { true }): Boolean {").substringBefore("\n    }\n")
        assertTrue(guardShow, guardShow.trimStart().startsWith("if (!allowed()) return false"))
        val expiry = src.substringAfter("private fun scheduleNudgeExpiry() {").substringBefore("\n    }\n")
        assertTrue(expiry, expiry.contains("mainHandler.postDelayed(expireNudge, delay)") && expiry.contains("AlarmManager.ELAPSED_REALTIME") && expiry.contains("expireNudgeAlarm"))
        assertFalse("never a wakeup alarm", expiry.contains("_WAKEUP"))
        // Screen broadcasts go to the tested NudgeScreenTransitions on the main-thread Handler.
        // One set of transitions drives the nudge and the scam alerts (LockScreenAlertGuardTest).
        assertTrue(src.substringAfter("fun onScreenTransition(transition: ScreenTransition) {").substringBefore("\n    }\n").contains("screenTransitions.onTransition(transition)"))
        assertTrue(src.contains("NudgeScreenTransitions(\n        LockScreenFormsGroup(listOf(nudgeGuard, alertGuard)),\n        lockedNow = ::screenOffOrLocked,\n        timer = HandlerOneShotTimer(mainHandler),\n    )"))
        // Process start while locked removes a full or unmarked orphan.
        val start = src.substringAfter("fun onProcessStart() {").substringBefore("\n    }\n")
        assertTrue(start, start.contains("if (screenOffOrLocked()) {") && start.contains("nudgeGuard.hide()"))
        val app = source("CfApplication.kt")
        assertTrue(app, app.indexOf("g.screenReceiver.register(this)") in 0 until app.indexOf("g.notifications.onProcessStart()"))
        // Locked = screen off OR keyguard showing; unknown = locked.
        val lockedNow = src.substringAfter("private fun screenOffOrLocked(): Boolean").substringBefore("\n    }\n")
        assertTrue(lockedNow, lockedNow.contains("!s.interactive || s.locked") && lockedNow.contains("true"))
        val probe = source("platform/wake/ScreenState.kt")
        assertTrue(probe.contains("val locked = keyguard?.isKeyguardLocked ?: true") && probe.contains("val interactive = power?.isInteractive ?: false"))
        // The delete paths: every other reading notification first, then the nudge forgotten and cancelled in ONE step
        // under the guard's lock; without a notification manager it is forgotten.
        val cancel = src.substringAfter("fun cancelReadingNotifications(").substringBefore("\n    }\n")
        assertTrue(cancel, cancel.contains("if (sbn.id == NotificationIds.NUDGE && sbn.tag == null) continue"))
        assertTrue(cancel, cancel.trimEnd().endsWith("nudgeGuard.clearAndCancel()"))
        assertTrue(cancel, cancel.indexOf("manager.cancel(sbn.tag, sbn.id)") in 0 until cancel.indexOf("nudgeGuard.clearAndCancel()"))
        assertFalse(cancel, cancel.contains("manager.cancel(NotificationIds.NUDGE)"))
        assertTrue(cancel, cancel.substringBefore("val reading").contains("nudgeGuard.clear()"))
        // Both expiry timers are cancelled FIRST (hygiene): a nudge posted in between schedules its own again.
        assertTrue(cancel, cancel.substringAfter("{").trimStart().startsWith("cancelNudgeExpiry()"))
        val cancelExpiry = src.substringAfter("private fun cancelNudgeExpiry() {").substringBefore("\n    }\n")
        assertTrue(cancelExpiry, cancelExpiry.contains("mainHandler.removeCallbacks(expireNudge)") && cancelExpiry.contains("?.cancel(expireNudgeAlarm)"))
        // Review fix (T4): when the process's keep-alive goes (accessibility service unbound, screen recording service
        // destroyed) it may become cached and miss SCREEN_OFF, so the nudge is forgotten and removed in one step then.
        val keepAlive = src.substringAfter("fun onKeepAliveLost(source: KeepAlive) {").substringBefore("\n    }\n")
        assertTrue(keepAlive, keepAlive.indexOf("cancelNudgeExpiry()") in 0 until keepAlive.indexOf("nudgeGuard.clearAndCancel()"))
        val a11y = source("platform/accessibility/CfAccessibilityService.kt")
        val unbind = a11y.substringAfter("override fun onUnbind(intent: Intent?): Boolean {").substringBefore("\n    }\n")
        val lost = unbind.indexOf("(application as? CfApplication)?.graph?.notifications?.onKeepAliveLost(KeepAlive.ACCESSIBILITY)")
        assertTrue(unbind, unbind.indexOf("disconnect()") in 0 until lost && lost < unbind.indexOf("return super.onUnbind(intent)"))
        val capture = source("platform/capture/ProtectionCaptureService.kt")
        val destroy = capture.substringAfter("override fun onDestroy() {").substringBefore("\n    }\n")
        val captureLost = destroy.indexOf("graph?.notifications?.onKeepAliveLost(KeepAlive.CAPTURE)")
        // Unconditional (outside the session branch), before super.onDestroy().
        assertTrue(destroy, captureLost > destroy.indexOf("\n        }\n") && captureLost < destroy.indexOf("super.onDestroy()"))
        // The receiver forwards every screen broadcast to the notifications FIRST, then to the controller.
        val receive = probe.substringAfter("override fun onReceive(").substringBefore("fun register(")
        assertTrue(receive, receive.indexOf("onTransition(transition)") in 0 until receive.indexOf("controller.dispatch("))
        // A keyguard reported up at USER_PRESENT is re-checked for the controller too (KeyguardLagRecheck).
        assertTrue(receive, receive.contains("recheck.onTransition(transition, locked = s.locked)"))
        // SCREEN_ON / SCREEN_OFF (system_server) not exported; USER_PRESENT (sent by System UI under its own uid, skipped
        // for a not-exported receiver: emulator API 37) exported — a protected broadcast no app can send.
        val register = probe.substringAfter("fun register(context: Context) {")
        for (action in listOf("ACTION_SCREEN_ON", "ACTION_SCREEN_OFF")) assertTrue(register.contains("addAction(Intent.$action)"))
        assertTrue(register, register.contains("ContextCompat.registerReceiver(context, this, screen, ContextCompat.RECEIVER_NOT_EXPORTED)"))
        assertTrue(register, register.contains("ContextCompat.registerReceiver(context, this, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_EXPORTED)"))
        assertFalse(register, register.contains("addAction(Intent.ACTION_USER_PRESENT)"))
        // The receiver also forwards every transition to the reminder notifications' lock-screen forms.
        val screenWiring = source("app/AppGraph.kt").substringAfter("val screenReceiver = ScreenStateReceiver(controller, screenProbe, onTransition = { t ->").substringBefore("})")
        assertTrue(screenWiring, screenWiring.contains("notifications.onScreenTransition(t)") && screenWiring.contains("reminderNotifier.onScreenTransition(t)"))
        assertTrue(app.contains("g.screenReceiver.register(this)"))
        // Scam alerts have their own guard now (LockScreenAlertGuardTest); none is VISIBILITY_PRIVATE any more.
        assertFalse(src.contains("VISIBILITY_PRIVATE)\n            .setPublicVersion(publicVersion("))
        assertTrue(src.substringAfter("fun showRiskAlert(").substringBefore("\n    }\n").contains("alertGuard.show("))
        // The payload never prints content.
        assertTrue(src.contains("override fun toString(): String = \"PostedNudge(channel=\$channelId)\""))
    }

    private fun source(path: String): String {
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java"))
            .firstOrNull { it.isDirectory } ?: error("main sources not found from ${File(".").absolutePath}")
        return File(root, "com/cognitivefirewall/android/$path").readText().replace("\r\n", "\n")
    }
}

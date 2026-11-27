package com.cognitivefirewall.android.platform.wake

import com.cognitivefirewall.android.core.contracts.ScreenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * After a USER_PRESENT whose keyguard KeyguardManager still reported up (it can lag System UI), the controller gets the
 * real state once the keyguard is gone, so the session does not stay "paused: screen locked". Bounded, cancelled by the next screen broadcast.
 */
class KeyguardLagRecheckTest {
    private var now = 0L
    private var state = ScreenState(interactive = true, locked = true)
    private val reports = mutableListOf<ScreenState>()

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

    private val timer = FakeTimer()
    private val recheck = KeyguardLagRecheck(timer, { state }) { reports += it }

    @Test
    fun reportsTheUnlockOnceTheKeyguardIsGone() {
        recheck.onTransition(ScreenTransition.USER_PRESENT, locked = true)
        timer.advance(4_500)
        assertTrue(reports.isEmpty())
        state = ScreenState(interactive = true, locked = false)
        timer.advance(KeyguardLagRecheck.CHECK_INTERVAL_MS)
        assertEquals(listOf(ScreenState(interactive = true, locked = false)), reports)
        assertNull("done: no more checks", timer.task)
    }

    @Test
    fun nothingWhenUserPresentAlreadyReadUnlockedOrForOtherBroadcasts() {
        recheck.onTransition(ScreenTransition.USER_PRESENT, locked = false)
        recheck.onTransition(ScreenTransition.SCREEN_ON, locked = true)
        recheck.onTransition(ScreenTransition.SCREEN_OFF, locked = true)
        assertNull(timer.task)
        timer.advance(60_000)
        assertTrue(reports.isEmpty())
    }

    @Test
    fun theNextScreenBroadcastCancelsIt() {
        recheck.onTransition(ScreenTransition.USER_PRESENT, locked = true)
        timer.advance(2_000)
        recheck.onTransition(ScreenTransition.SCREEN_OFF, locked = true)
        state = ScreenState(interactive = false, locked = false)
        timer.advance(60_000)
        assertTrue(reports.isEmpty())
    }

    @Test
    fun boundedWhileTheKeyguardStaysUpAndAProbeFailureCountsAsLocked() {
        var calls = 0
        val failing = KeyguardLagRecheck(timer, {
            calls++
            if (calls % 2 == 0) throw IllegalStateException("probe") else state
        }) { reports += it }
        failing.onTransition(ScreenTransition.USER_PRESENT, locked = true)
        timer.advance(10 * 60_000)
        assertTrue(reports.isEmpty())
        assertEquals(KeyguardLagRecheck.MAX_CHECKS, calls)
        assertNull(timer.task)
    }
}

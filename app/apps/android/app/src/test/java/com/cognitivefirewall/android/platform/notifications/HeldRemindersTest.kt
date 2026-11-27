package com.cognitivefirewall.android.platform.notifications

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Held notifications go out once (release, leave or the 30 s cap), clear drops them, ids + times only are stored. */
@OptIn(ExperimentalCoroutinesApi::class)
class HeldRemindersTest {
    private class MemoryStore : HeldReminderStore {
        var saved: List<HeldReminder> = emptyList()
        var clears = 0
        override fun save(held: List<HeldReminder>) { saved = held }
        override fun clear() { saved = emptyList(); clears++ }
    }

    private fun TestScope.queue(store: MemoryStore, sent: MutableList<String>) =
        HeldReminders(backgroundScope, store, wallClock = { testScheduler.currentTime }) { sent += it }

    @Test fun aHeldNotificationGoesOutOnceOnReleaseOrAtTheCap() = runTest {
        val store = MemoryStore(); val sent = ArrayList<String>()
        val q = queue(store, sent)
        q.hold("rd_a", 60_000) // capped at 30 s
        q.hold("rd_b", 5_000)
        assertEquals(setOf("rd_a", "rd_b"), store.saved.map { it.postId }.toSet())
        assertTrue("ids and times only", store.saved.all { it.postId.startsWith("rd_") })
        q.release("rd_b"); runCurrent()
        assertEquals(listOf("rd_b"), sent)
        advanceTimeBy(30_001); runCurrent()
        assertEquals(listOf("rd_b", "rd_a"), sent)
        q.releaseAll(); runCurrent()
        assertEquals(2, sent.size); assertEquals(0, q.heldCount); assertTrue(store.saved.isEmpty())
    }

    @Test fun zeroHoldNotifiesAtOnce() = runTest {
        val sent = ArrayList<String>()
        queue(MemoryStore(), sent).hold("rd_now", 0); runCurrent()
        assertEquals(listOf("rd_now"), sent)
    }

    @Test fun clearDropsEverythingWithoutANotification() = runTest {
        val store = MemoryStore(); val sent = ArrayList<String>()
        val q = queue(store, sent)
        q.hold("rd_a", 10_000); q.hold("rd_b", 10_000)
        q.clear()
        advanceTimeBy(31_000); runCurrent()
        assertTrue(sent.isEmpty()); assertEquals(0, q.heldCount); assertTrue(store.saved.isEmpty()); assertTrue(store.clears >= 1)
    }

    @Test fun restoreReArmsWhatIsStillDueAndDropsTheRest() = runTest {
        val store = MemoryStore(); val sent = ArrayList<String>()
        val q = queue(store, sent)
        val now = testScheduler.currentTime
        q.restore(listOf(HeldReminder("rd_late", now - 1), HeldReminder("rd_soon", now + 4_000), HeldReminder("rd_far", now + 3_600_000)))
        assertEquals(1, q.heldCount)
        advanceTimeBy(4_001); runCurrent()
        assertEquals(listOf("rd_soon"), sent)
    }
}

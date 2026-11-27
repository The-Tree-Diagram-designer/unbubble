package com.cognitivefirewall.android.ui.reminder

import com.cognitivefirewall.android.data.ReminderRecordPersistence
import com.cognitivefirewall.android.data.ReminderRecordStore
import com.cognitivefirewall.android.data.ReminderSettingsPort
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Detail page / record / digest state (MOCK ports): stop reading + undo, confirmed deletes, today, B4a pages, D2a, Q6 form. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReminderViewModelTest {
    private class Memory : ReminderRecordPersistence {
        var text: String? = null
        override suspend fun load() = text
        override suspend fun save(json: String) { text = json }
        override suspend fun clear() { text = null }
    }

    private class Settings : ReminderSettingsPort {
        val flow = MutableStateFlow(ReminderSettings())
        override val settings: StateFlow<ReminderSettings> = flow
        override suspend fun update(transform: (ReminderSettings) -> ReminderSettings) { flow.value = transform(flow.value) }
    }

    private val utc = ZoneId.of("UTC")
    private val day = 1_763_683_200_000L // 2025-11-21T00:00:00Z

    private fun nudge(id: String, level: Int = 5) = ReminderClaimUi(id, ReminderKind.NUDGE, "S $id.", level = level, consequence = ConsequenceKey.C1, reason = ReasonKey.R1H)
    private fun look(id: String) = ReminderClaimUi(id, ReminderKind.LOOK_UP, "T $id.", lookUp = LookUpKey.T3, consequence = ConsequenceKey.C8, searchTerms = "x")

    private val cancelled = mutableListOf<String>()
    private val refreshed = mutableListOf<ReminderPostUi>()

    private fun TestScope.vm(store: ReminderRecordStore, now: Long = day + 20 * 3_600_000L) =
        ReminderViewModel(
            store, Settings(), nowMs = { now }, zone = { utc }, scope = TestScope(UnconfinedTestDispatcher(testScheduler)),
            cancelNotifications = { cancelled += it }, refreshNotifications = { refreshed += it },
        )

    @Test
    fun deletesWaitForConfirmation() = runTest(UnconfinedTestDispatcher()) {
        val store = ReminderRecordStore(Memory(), wallClock = { day + 21 * 3_600_000L }).apply { load() }
        store.add(ReminderPostUi("p", "com.example", "Example", day, listOf(nudge("a"), look("b"))))
        val vm = vm(store)
        vm.requestDeleteItem("p", "a")
        assertEquals(2, store.posts.value.single().claims.size)
        vm.confirmDelete()
        assertEquals(listOf("b"), store.posts.value.single().claims.map { it.id })
        assertEquals(ReminderMessage.Deleted, vm.state.value.message)
        vm.requestDeleteAll()
        vm.dismissDelete()
        assertEquals(1, store.posts.value.size)
        assertTrue("the post is still there: its notification stays", cancelled.isEmpty())
        // ...but shows only what is left (no deleted sentence in the shade).
        assertEquals(listOf("b"), refreshed.single().claims.map { it.id })
        vm.requestDeleteAll()
        vm.confirmDelete()
        assertTrue(store.posts.value.isEmpty())
        assertEquals("deleted posts lose their notifications", listOf("p"), cancelled)
    }

    /** Deleting the last item of a post cancels its notifications instead of refreshing them. */
    @Test
    fun deletingTheLastItemCancelsInsteadOfRefreshing() = runTest(UnconfinedTestDispatcher()) {
        val store = ReminderRecordStore(Memory(), wallClock = { day + 21 * 3_600_000L }).apply { load() }
        store.add(ReminderPostUi("q", "com.example", "Example", day, listOf(nudge("a"))))
        val vm = vm(store)
        vm.requestDeleteItem("q", "a")
        vm.confirmDelete()
        assertTrue(store.posts.value.isEmpty())
        assertEquals(listOf("q"), cancelled)
        assertTrue(refreshed.isEmpty())
    }

    @Test
    fun todayAndTheTwoRecordPages() = runTest(UnconfinedTestDispatcher()) {
        val store = ReminderRecordStore(Memory(), wallClock = { day + 21 * 3_600_000L }).apply { load() }
        store.add(ReminderPostUi("today", "a", "A", day + 3_600_000L, listOf(nudge("a"), look("b"))))
        store.add(ReminderPostUi("yesterday", "a", "A", day - 3_600_000L, listOf(look("c"))))
        val vm = vm(store)
        assertEquals(listOf("today"), vm.today().map { it.id })
        assertEquals(listOf("a"), vm.entries(toCheck = false).map { it.item.id })
        assertEquals(listOf("b", "c"), vm.entries(toCheck = true).map { it.item.id })
    }

    @Test
    fun timeLineAndOneFactLinePerRow() {
        val now = day + 21 * 3_600_000L
        assertEquals("今天 21:05", ReminderText.time(day + 21 * 3_600_000L + 5 * 60_000L, now, utc, Locale.SIMPLIFIED_CHINESE, "今天 %1\$s", "M月d日 HH:mm", "HH:mm"))
        assertEquals("11月20日 21:05", ReminderText.time(day - 3 * 3_600_000L + 5 * 60_000L, now, utc, Locale.SIMPLIFIED_CHINESE, "今天 %1\$s", "M月d日 HH:mm", "HH:mm"))
        assertTrue(ReminderText.time(day + 21 * 3_600_000L + 5 * 60_000L, now, utc, Locale.US, "Today, %1\$s", "MMM d, h:mm a", "h:mm a").startsWith("Today, 9:05"))
        // One fact line per row (variants included), no question and no statement form.
        assertEquals(ReasonKey.entries.size, ReasonKey.entries.map { ReminderText.fact(it) }.toSet().size)
        for (k in ConsequenceKey.entries) ReminderText.consequence(k)
    }
}

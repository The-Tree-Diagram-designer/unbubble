package com.cognitivefirewall.android.ui.home

import com.cognitivefirewall.android.app.CaptureFeatures
import com.cognitivefirewall.android.data.ReminderRecordPersistence
import com.cognitivefirewall.android.data.ReminderRecordStore
import com.cognitivefirewall.android.data.ReminderSettingsPort
import com.cognitivefirewall.android.ui.GLOBAL_READY
import com.cognitivefirewall.android.ui.RecordingProtectionPort
import com.cognitivefirewall.android.ui.bootedHarness
import com.cognitivefirewall.android.ui.platform
import com.cognitivefirewall.android.ui.reminder.ConsequenceKey
import com.cognitivefirewall.android.ui.reminder.LookUpKey
import com.cognitivefirewall.android.ui.reminder.ReasonKey
import com.cognitivefirewall.android.ui.reminder.ReminderClaimUi
import com.cognitivefirewall.android.ui.reminder.ReminderKind
import com.cognitivefirewall.android.ui.reminder.ReminderPostUi
import com.cognitivefirewall.android.ui.reminder.ReminderSettings
import com.cognitivefirewall.android.ui.reminder.ReminderViewModel
import com.cognitivefirewall.android.ui.reminder.latestNudgeEntries
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Home "Latest nudges" reads the on-device reminder record, the store the
 * History tab shows, with the same rules: deleted items are gone, items marked "not right" stay labelled, to-check
 * items belong to the History tab's other page. Before, Home read the old score-based history rows that only the old
 * ScanCoordinator writes (always empty in release builds). Mock persistence only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeLatestNudgesTest {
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

    private val day = 1_763_683_200_000L // 2025-11-21T00:00:00Z

    private fun nudge(id: String) = ReminderClaimUi(id, ReminderKind.NUDGE, "S $id.", level = 5, consequence = ConsequenceKey.C1, reason = ReasonKey.R1H)
    private fun look(id: String) = ReminderClaimUi(id, ReminderKind.LOOK_UP, "T $id.", lookUp = LookUpKey.T3, consequence = ConsequenceKey.C8, searchTerms = "x")
    private fun post(id: String, at: Long, vararg c: ReminderClaimUi) = ReminderPostUi(id, "com.example", "Example", at, c.toList())

    private class Fixture(val home: HomeViewModel, val reminders: ReminderViewModel, val store: ReminderRecordStore)

    private suspend fun TestScope.fixture(): Fixture {
        val store = ReminderRecordStore(Memory(), wallClock = { day + 21 * 3_600_000L }).apply { load() }
        val h = bootedHarness(backgroundScope, GLOBAL_READY)
        val home = HomeViewModel(
            RecordingProtectionPort(h.controller), platform(), MutableStateFlow(CaptureFeatures()),
            engineAvailable = { true }, scope = backgroundScope, reminders = store.posts,
        )
        val reminders = ReminderViewModel(store, Settings(), nowMs = { day + 20 * 3_600_000L }, scope = TestScope(UnconfinedTestDispatcher(testScheduler)))
        return Fixture(home, reminders, store)
    }

    private fun Fixture.rows() = home.state.value.latestNudges.map { it.post.id + "/" + it.item.id }

    @Test
    fun anEmptyRecordShowsNothingAndNoHistoryLink() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        assertTrue(f.home.state.value.latestNudges.isEmpty())
        assertFalse(f.home.state.value.hasReminders)
    }

    @Test
    fun homeShowsTheNewestRowsOfTheHistoryNudgesPage() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.store.add(post("old", day + 1_000, nudge("a")))
        f.store.add(post("mixed", day + 2_000, nudge("b"), look("c")))
        f.store.add(post("new", day + 3_000, nudge("d"), nudge("e")))
        // Newest post first, each post's items in display order, no to-check items (the History tab's other page).
        assertEquals(listOf("new/d", "new/e", "mixed/b", "old/a"), f.rows())
        assertEquals(f.reminders.entries(f.store.posts.value, toCheck = false), f.home.state.value.latestNudges)
        assertTrue(f.home.state.value.hasReminders)
    }

    @Test
    fun atMostFiveRowsAndTheRestStaysOnTheHistoryTab() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        for (i in 1..8) f.store.add(post("p$i", day + i * 1_000L, nudge("n$i")))
        assertEquals(MAX_HOME_NUDGES, f.home.state.value.latestNudges.size)
        assertEquals(listOf("p8/n8", "p7/n7", "p6/n6", "p5/n5", "p4/n4"), f.rows())
        assertEquals(f.reminders.entries(f.store.posts.value, toCheck = false).take(MAX_HOME_NUDGES), f.home.state.value.latestNudges)
    }

    @Test
    fun deletesFromTheHistoryPageLeaveHomeToo() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.store.add(post("p", day + 1_000, nudge("a"), nudge("b")))
        f.store.add(post("q", day + 2_000, nudge("c")))
        f.reminders.requestDeleteItem("p", "a")
        f.reminders.confirmDelete()
        assertEquals(listOf("q/c", "p/b"), f.rows())
        f.reminders.requestDeleteAll()
        f.reminders.confirmDelete()
        assertTrue(f.home.state.value.latestNudges.isEmpty())
        assertFalse(f.home.state.value.hasReminders)
    }

    @Test
    fun aNotRightItemFollowsTheHistoryRuleAndStaysLabelled() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.store.add(post("p", day + 1_000, nudge("a"), nudge("b")))
        f.reminders.markWrong("p", "a")
        // The History tab keeps the row with "Marked not right"; Home shows the same row with the same flag.
        assertEquals(listOf("p/a", "p/b"), f.rows())
        assertTrue(f.home.state.value.latestNudges.first().item.markedWrong)
        assertEquals(f.reminders.entries(f.store.posts.value, toCheck = false), f.home.state.value.latestNudges)
        f.reminders.undoWrong()
        assertFalse(f.home.state.value.latestNudges.first().item.markedWrong)
    }

    @Test
    fun onlyToCheckItemsMeanNoRowsButTheHistoryLink() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.store.add(post("p", day + 1_000, look("a")))
        assertTrue(f.home.state.value.latestNudges.isEmpty())
        assertTrue(f.home.state.value.hasReminders)
        assertTrue(latestNudgeEntries(f.store.posts.value, MAX_HOME_NUDGES).isEmpty())
    }

    /** Screen wiring (source check): a row opens the detail page, "Nudge history" opens the History tab, no old note text. */
    @Test
    fun homeRowsOpenTheDetailPageAndTheButtonOpensHistory() {
        val ui = sequenceOf(File("."), File("app"), File("apps/android/app"))
            .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile }
            ?.let { File(it, "src/main/java/com/cognitivefirewall/android/ui") } ?: error("app module not found")
        val card = File(ui, "home/HomeScreen.kt").readText().substringAfter("private fun NudgesCard(").substringBefore("\n}\n")
        assertTrue(card.contains("EntryRow(entry, onOpenReminder)"))
        assertTrue(card.contains("SecondaryButton(onClick = onOpenHistory"))
        assertTrue(card.contains("R.string.history_record_title"))
        assertTrue(card.contains("R.string.today_digest_empty"))
        assertTrue(card.contains("R.string.home_recent_note"))
        assertFalse(card.contains("home_nudges_note"))
        val app = File(ui, "CfApp.kt").readText().substringAfter("AppTab.HOME -> Column {").substringBefore("AppTab.ANALYZE ->")
        assertTrue(app.contains("onOpenReminder = vms.nav::openReminder"))
        assertTrue(app.contains("onOpenHistory = { vms.nav.select(AppTab.HISTORY) }"))
        val factories = File(ui, "ViewModelFactories.kt").readText().substringAfter("HomeViewModel(").substringBefore("initializer")
        assertTrue(factories.contains("reminders = graph.reminderRecords.posts"))
        assertFalse(factories.contains("historyStore"))
    }
}

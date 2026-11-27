package com.cognitivefirewall.android.ui.reminder

import com.cognitivefirewall.android.data.ReminderRecordPersistence
import com.cognitivefirewall.android.data.ReminderRecordStore
import com.cognitivefirewall.android.data.ReminderSettingsPort
import com.cognitivefirewall.android.data.WrongMarkPort
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The "Deleted." / "Hidden… Undo" snackbar shows once, right after the action. Before, leaving the history or
 * detail page while it was up cancelled the snackbar before it could clear the message, so the next visit showed it again.
 * Now every message has its own number and the snackbar clears it in a `finally` (timed out, swiped or cancelled). MOCK ports.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SnackbarOnceTest {
    private val day = 1_763_683_200_000L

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

    /** In-memory marks (key = "k:" + sentence; fictional). */
    private class Marks : WrongMarkPort {
        val keys = MutableStateFlow(setOf<String>())
        override val count: StateFlow<Int> = MutableStateFlow(0)
        override suspend fun mark(sentence: String): String? = ("k:$sentence").also { keys.value = keys.value + it }
        override suspend fun unmark(key: String) { keys.value = keys.value - key }
    }

    private fun nudge(id: String) = ReminderClaimUi(id, ReminderKind.NUDGE, "S $id.", level = 5, consequence = ConsequenceKey.C1, reason = ReasonKey.R1H)

    private fun TestScope.vm(store: ReminderRecordStore, marks: WrongMarkPort) = ReminderViewModel(
        store, Settings(), nowMs = { day + 3_600_000L }, zone = { ZoneId.of("UTC") },
        scope = TestScope(UnconfinedTestDispatcher(testScheduler)), wrongMarks = marks,
    )

    private fun TestScope.store() = ReminderRecordStore(Memory(), wallClock = { day + 7_200_000L })

    @Test
    fun aMessageIsClearedWhenItsSnackbarGoesSoTheNextVisitShowsNothing() = runTest(UnconfinedTestDispatcher()) {
        val store = store().apply { load() }
        store.add(ReminderPostUi("p", "org.example.news", "Example", day, listOf(nudge("a"), nudge("b"), nudge("c"))))
        val marks = Marks()
        val vm = vm(store, marks)

        vm.markWrong("p", "a")
        val first = vm.state.value
        assertEquals(ReminderMessage.MarkedWrong, first.message)
        // The page is left while the snackbar is up: the cancelled snackbar reports its message gone.
        vm.messageGone(first.messageSeq)
        assertNull("coming back shows no snackbar", vm.state.value.message)
        // ...and its undo went with it (the mark stays; the history row says "marked not right").
        vm.undoWrong()
        assertTrue(store.posts.value.single().claims.first { it.id == "a" }.markedWrong)
        assertEquals(setOf("k:S a."), marks.keys.value)

        // A newer message is not cleared by an older snackbar's late report.
        vm.markWrong("p", "b")
        val second = vm.state.value.messageSeq
        assertNotEquals(first.messageSeq, second)
        vm.messageGone(first.messageSeq)
        assertEquals(ReminderMessage.MarkedWrong, vm.state.value.message)
        // Undo from the live snackbar still works.
        vm.undoWrong()
        assertFalse(store.posts.value.single().claims.first { it.id == "b" }.markedWrong)
        assertNull(vm.state.value.message)
        vm.messageGone(second) // the snackbar's finally after Undo: nothing to clear
        assertNull(vm.state.value.message)
    }

    @Test
    fun twoEqualMessagesGetTwoNumbers() = runTest(UnconfinedTestDispatcher()) {
        val store = store().apply { load() }
        store.add(ReminderPostUi("p", "org.example.news", "Example", day, listOf(nudge("a"), nudge("b"))))
        val vm = vm(store, Marks())
        vm.requestDeleteItem("p", "a"); vm.confirmDelete()
        val s1 = vm.state.value
        assertEquals(ReminderMessage.Deleted, s1.message)
        vm.requestDeleteItem("p", "b"); vm.confirmDelete()
        val s2 = vm.state.value
        assertEquals(ReminderMessage.Deleted, s2.message)
        assertNotEquals("the snackbar effect restarts for the second delete", s1.messageSeq, s2.messageSeq)
        vm.messageGone(s2.messageSeq)
        assertNull(vm.state.value.message)
    }

    private val ui: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile }
        ?.let { File(it, "src/main/java/com/cognitivefirewall/android/ui") } ?: error("app module not found")

    @Test
    fun theSnackbarsClearTheirMessageInAFinally() {
        val detail = File(ui, "reminder/ReminderDetailScreen.kt").readText()
        val snack = detail.substringAfter("internal fun ReminderSnackbar(").substringBefore("\n}\n")
        assertTrue(snack.contains("LaunchedEffect(message, seq)"))
        assertTrue(snack.contains("finally {") && snack.substringAfter("finally {").contains("vm.messageGone(seq)"))
        assertFalse("no clearing that a cancelled snackbar would skip", snack.contains("vm.dismissMessage()"))
        assertTrue(detail.contains("ReminderSnackbar(vm, state.message, state.messageSeq, snackbar)"))
        assertTrue(File(ui, "reminder/ReminderHistoryScreen.kt").readText().contains("ReminderSnackbar(vm, state.message, state.messageSeq, snackbar)"))
        // The manual result card's "Hidden… Undo" works the same way (its tab can be left while the snackbar is up).
        val manual = File(ui, "manual/ManualAnalysisScreen.kt").readText().substringAfter("LaunchedEffect(state.wrongUndo)").substringBefore("Box(")
        assertTrue(manual.contains("finally {") && manual.substringAfter("finally {").contains("vm.wrongUndoGone(shown)"))
    }
}

package com.cognitivefirewall.android.ui.reminder

import com.cognitivefirewall.android.app.LocalDataEraser
import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.SentencePosition
import com.cognitivefirewall.android.core.reading.ReadingPipeline
import com.cognitivefirewall.android.core.reading.ReadingPorts
import com.cognitivefirewall.android.core.reading.ReadingReminder
import com.cognitivefirewall.android.core.reading.ReadingUnit
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.UnitAnalyzer
import com.cognitivefirewall.android.core.reading.UnitJudgment
import com.cognitivefirewall.android.data.ReadingStatePersistence
import com.cognitivefirewall.android.data.ReadingStateStore
import com.cognitivefirewall.android.data.ReminderRecordCodec
import com.cognitivefirewall.android.data.ReminderRecordPersistence
import com.cognitivefirewall.android.data.ReminderRecordStore
import com.cognitivefirewall.android.data.ReminderSettingsPort
import com.cognitivefirewall.android.data.SaltedWrongMarks
import com.cognitivefirewall.android.data.WrongMarks
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local-only "Not right" (MOCK ports, fictional sentences): the item is hidden and the shade follows it, the SAME sentence
 * is never reminded again by the reading flow (any kind, any app, after a restart), undo takes both back, the Settings counter
 * counts the kept keys, nothing is stored as text, and "Delete all local data" / consent withdrawal clear the marks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WrongMarkTest {
    private val salt = "test-salt-0123456789abcdef"
    private val a = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。"
    private val b = "公告还称，停转是因为河道里的淤泥让水位下降了百分之四十。"
    private val day = 1_763_683_200_000L

    private class Records : ReminderRecordPersistence {
        var text: String? = null
        override suspend fun load() = text
        override suspend fun save(json: String) { text = json }
        override suspend fun clear() { text = null }
    }

    private class State : ReadingStatePersistence {
        val map = LinkedHashMap<String, String>()
        override suspend fun read(): Map<String, String> = LinkedHashMap(map)
        override suspend fun write(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
        override suspend fun clear(keys: Set<String>) { keys.forEach { map.remove(it) } }
    }

    private class Settings : ReminderSettingsPort {
        val flow = MutableStateFlow(ReminderSettings())
        override val settings: StateFlow<ReminderSettings> = flow
        override suspend fun update(transform: (ReminderSettings) -> ReminderSettings) { flow.value = transform(flow.value) }
    }

    private fun nudge(id: String, sentence: String) =
        ReminderClaimUi(id, ReminderKind.NUDGE, sentence, level = 5, consequence = ConsequenceKey.C1, reason = ReasonKey.R1H)

    private fun look(id: String, sentence: String) =
        ReminderClaimUi(id, ReminderKind.LOOK_UP, sentence, lookUp = LookUpKey.T3, consequence = ConsequenceKey.C8, searchTerms = "x")

    private val cancelled = mutableListOf<String>()
    private val refreshed = mutableListOf<ReminderPostUi>()

    private fun TestScope.vm(records: ReminderRecordStore, marks: SaltedWrongMarks) = ReminderViewModel(
        records, Settings(), nowMs = { day + 3_600_000L }, zone = { ZoneId.of("UTC") },
        scope = TestScope(UnconfinedTestDispatcher(testScheduler)),
        cancelNotifications = { cancelled += it }, refreshNotifications = { refreshed += it }, wrongMarks = marks,
    )

    /** The reading flow with a scripted analyzer that nudges [targets] (fictional; no model). */
    private fun pipeline(marks: WrongMarks, targets: List<String>, kind: ClaimVerdictKind = ClaimVerdictKind.NUDGE, sink: MutableList<ReadingReminder>) =
        ReadingPipeline(
            ports = object : ReadingPorts { override fun authorized(appId: String) = true },
            analyzer = object : UnitAnalyzer {
                override fun analyze(unit: ReadingUnit): UnitJudgment {
                    val vs = targets.mapIndexedNotNull { i, t ->
                        val at = unit.text.indexOf(t)
                        if (at < 0) null else ClaimVerdict(kind, i, targets.size, ClaimScope.MAIN_CLAIM,
                            SentencePosition(i + 1, "s0${i + 1}", at, at + t.length, false), t, 5, "nudge.unsourced_claim", null, true, i == 0)
                    }
                    return UnitJudgment(vs, if (vs.isEmpty()) "no_nudge" else "nudge", 1, 1_000, false, false)
                }
            },
            sink = { sink.add(it) }, salt = salt, wallClock = { day },
            suppressedSentence = marks::contains,
        )

    private fun ReadingPipeline.dwell(text: String, appId: String = "org.example.news") {
        onRead(ScreenRead(appId, null, text, null, "w7:list", at = 0))
        onRead(ScreenRead(appId, null, text, null, "w7:list", at = 1_500))
    }

    @Test
    fun notRightHidesTheItemUpdatesTheShadeAndSilencesTheSameSentence() = runTest(UnconfinedTestDispatcher()) {
        val state = ReadingStateStore(State(), backgroundScope)
        val marks = SaltedWrongMarks(state) { salt }
        val records = ReminderRecordStore(Records(), wallClock = { day + 7_200_000L }).apply { load() }
        records.add(ReminderPostUi("p", "org.example.news", "Example", day, listOf(nudge("n", a), look("l", b))))
        val vm = vm(records, marks)

        vm.markWrong("p", "n")
        // The record keeps the row, flagged (no new text); the detail page / today / the shade show only what is left.
        val post = records.posts.value.single()
        assertEquals(listOf(true, false), post.claims.map { it.markedWrong })
        assertEquals(listOf("l"), post.withoutWrong()!!.claims.map { it.id })
        assertEquals(listOf("l"), vm.today().single().claims.map { it.id })
        assertEquals("the posted notification is re-posted without the hidden item", listOf("l"), refreshed.single().claims.map { it.id })
        assertTrue(cancelled.isEmpty())
        assertEquals(ReminderMessage.MarkedWrong, vm.state.value.message)
        assertEquals("Settings counter", 1, vm.state.value.wrongMarks)
        // The history still lists both rows; the marked one carries the flag.
        assertEquals(listOf("n"), vm.entries(toCheck = false).map { it.item.id })
        assertTrue(vm.entries(toCheck = false).single().item.markedWrong)

        // The reading flow never brings that sentence up again: another app, a fresh process (no already-reminded keys), even as a look-up.
        val shown = ArrayList<ReadingReminder>()
        pipeline(state.wrong, listOf(a, b), sink = shown).dwell(a + "\n" + b, appId = "org.example.other")
        assertEquals(listOf(b), shown.map { it.verdict.sentenceText })
        val p2 = pipeline(state.wrong, listOf(a), kind = ClaimVerdictKind.NEEDS_TRACE, sink = shown)
        p2.dwell(a)
        assertEquals(listOf(b), shown.map { it.verdict.sentenceText })
        assertEquals(1L, p2.counters.get("reminders_suppressed_wrong"))

        // Hiding the last item removes the post's notifications instead of re-posting them.
        vm.markWrong("p", "l")
        assertEquals(listOf("p"), cancelled)
        assertNull(records.posts.value.single().withoutWrong())
        assertTrue(vm.today().isEmpty())
        assertEquals(2, vm.state.value.wrongMarks)
    }

    @Test
    fun undoTakesTheItemAndTheKeyBack() = runTest(UnconfinedTestDispatcher()) {
        val state = ReadingStateStore(State(), backgroundScope)
        val marks = SaltedWrongMarks(state) { salt }
        val records = ReminderRecordStore(Records(), wallClock = { day + 7_200_000L }).apply { load() }
        records.add(ReminderPostUi("p", "org.example.news", "Example", day, listOf(nudge("n", a))))
        val vm = vm(records, marks)
        vm.markWrong("p", "n")
        vm.markWrong("p", "n") // a second tap does nothing
        assertEquals(listOf("p"), cancelled)
        assertEquals(1, vm.state.value.wrongMarks)

        vm.undoWrong()
        assertFalse(records.posts.value.single().claims.single().markedWrong)
        assertEquals(0, vm.state.value.wrongMarks)
        assertNull(vm.state.value.message)
        val shown = ArrayList<ReadingReminder>()
        pipeline(state.wrong, listOf(a), sink = shown).dwell(a)
        assertEquals("after undo the sentence can be reminded again", listOf(a), shown.map { it.verdict.sentenceText })
        vm.undoWrong() // nothing left to undo
        assertEquals(0, vm.state.value.wrongMarks)
    }

    @Test
    fun theMarksAreTextFreeSurviveARestartAndDeleteAllResetsThem() = runTest(UnconfinedTestDispatcher()) {
        val disk = State()
        val state = ReadingStateStore(disk, backgroundScope)
        val marks = SaltedWrongMarks(state) { salt }
        val records = Records()
        val store = ReminderRecordStore(records, wallClock = { day + 7_200_000L }).apply { load() }
        store.add(ReminderPostUi("p", "org.example.news", "Example", day, listOf(nudge("n", a))))
        vm(store, marks).markWrong("p", "n")
        runCurrent()
        val stored = disk.map[ReadingStateStore.KEY_WRONG]!!
        assertFalse("no text in the marks", stored.contains("水车") || stored.contains("青石镇"))
        // The record's copy of the sentence is the one the record already kept; only a flag was added to it.
        assertEquals(1, Regex("水车").findAll(records.text!!).count())
        assertTrue(ReminderRecordCodec.decode(records.text).single().claims.single().markedWrong)

        // A new process reads them back (the counter too).
        val again = ReadingStateStore(disk, backgroundScope)
        again.loadWrong()
        assertEquals(1, again.wrong.count.value)
        assertEquals(1, SaltedWrongMarks(again) { salt }.count.value)

        // "Delete all local data" (READING_MEMORY step -> ReadingStateStore.clearAll): marks and counter gone, on disk too.
        again.clearAll()
        runCurrent()
        assertEquals(0, again.wrong.count.value)
        assertNull(disk.map[ReadingStateStore.KEY_WRONG])
        val shown = ArrayList<ReadingReminder>()
        pipeline(again.wrong, listOf(a), sink = shown).dwell(a)
        assertEquals(listOf(a), shown.map { it.verdict.sentenceText })

        // Consent withdrawal (the flow's memory clear) clears them as well.
        val m2 = SaltedWrongMarks(again) { salt }
        m2.mark(b)
        assertEquals(1, again.wrong.count.value)
        again.memory.clear()
        runCurrent()
        assertEquals(0, again.wrong.count.value)
        assertNull(disk.map[ReadingStateStore.KEY_WRONG])
    }

    @Test
    fun aMarkBeforeTheStoreWasReadKeepsTheStoredKeys() = runTest(UnconfinedTestDispatcher()) {
        val disk = State()
        val first = ReadingStateStore(disk, backgroundScope)
        SaltedWrongMarks(first) { salt }.mark(a)
        runCurrent()
        // A new process: the first mark happens before anything loaded the marks.
        val second = ReadingStateStore(disk, backgroundScope)
        SaltedWrongMarks(second) { salt }.mark(b)
        runCurrent()
        assertEquals(2, second.wrong.count.value)
        val third = ReadingStateStore(disk, backgroundScope).apply { loadWrong() }
        assertEquals(2, third.wrong.count.value)
    }

    @Test
    fun onlyDigestShapedKeysAreKept() {
        val w = WrongMarks(maxEntries = 2)
        assertFalse("text is never a key", w.add("这句话不是一个指纹，而是一段文字"))
        assertFalse(w.add("short"))
        assertTrue(w.add("abcdefghijklmnop0123_-"))
        assertFalse(w.add("abcdefghijklmnop0123_-"))
        assertTrue(w.add("bbcdefghijklmnop0123_-"))
        assertTrue(w.add("cbcdefghijklmnop0123_-"))
        assertEquals("bounded: the oldest goes", listOf("bbcdefghijklmnop0123_-", "cbcdefghijklmnop0123_-"), w.snapshot())
        assertEquals("WrongMarks(2)", w.toString())
    }

    /** The eraser still runs the reading-memory step (which clears the marks) and the Settings wiring passes the counter. */
    @Test
    fun deleteAllAndSettingsAreWired() {
        assertTrue(LocalDataEraser.Step.READING_MEMORY in LocalDataEraser.Step.entries)
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java")).first { it.isDirectory }
        val graph = File(root, "com/cognitivefirewall/android/app/AppGraph.kt").readText()
        assertTrue(graph.contains("LocalDataEraser.Step.READING_MEMORY to ::clearReadingMemory"))
        assertTrue(graph.contains("readingState.clearAll()"))
        assertTrue(graph.contains("suppressedSentence = readingState.wrong::contains"))
        val app = File(root, "com/cognitivefirewall/android/ui/CfApp.kt").readText()
        assertTrue(app.contains("wrongMarks = reminderState.wrongMarks"))
    }
}

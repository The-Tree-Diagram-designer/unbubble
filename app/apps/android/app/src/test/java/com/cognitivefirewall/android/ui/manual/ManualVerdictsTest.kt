package com.cognitivefirewall.android.ui.manual

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.SearchLead
import com.cognitivefirewall.android.core.contracts.SentencePosition
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.pipeline.ManualAnalysisResult
import com.cognitivefirewall.android.core.pipeline.ManualStatus
import com.cognitivefirewall.android.core.policy.FormattedAlert
import com.cognitivefirewall.android.core.reading.ReadingUnit
import com.cognitivefirewall.android.core.reading.UnitAnalyzer
import com.cognitivefirewall.android.core.reading.UnitJudgment
import com.cognitivefirewall.android.core.scoring.abstainedPreliminaryRisk
import com.cognitivefirewall.android.core.text.TextLanguage
import com.cognitivefirewall.android.ui.CountingPipeline
import com.cognitivefirewall.android.ui.FakeImageExtractor
import com.cognitivefirewall.android.ui.model.ImageExtraction
import com.cognitivefirewall.android.ui.reminder.ConsequenceKey
import com.cognitivefirewall.android.ui.reminder.ReasonKey
import com.cognitivefirewall.android.ui.reminder.ReminderKind
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The manual card shows the law program's verdict the way a reminder does. Fictional sentences only. */
@OptIn(ExperimentalCoroutinesApi::class)
class ManualVerdictsTest {
    private val s1 = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。"
    private val s2 = "公告还称，停转是因为河道里的淤泥让水位下降了百分之四十。"
    private val body = "$s1\n$s2"

    private fun at(s: String, index: Int): SentencePosition {
        val i = body.indexOf(s)
        return SentencePosition(index, "s%02d".format(index), i, i + s.length, false)
    }

    private fun nudge(s: String, claim: Int) =
        ClaimVerdict(ClaimVerdictKind.NUDGE, claim, 2, ClaimScope.MAIN_CLAIM, at(s, claim + 1), s, 5, "nudge.unsourced_claim", null, true, claim == 0,
            impact = "med_drugs", f2 = "asserts_own", f7 = "L_none", f8 = "not_specific", f9 = "none")

    private fun trace(s: String, claim: Int) =
        ClaimVerdict(ClaimVerdictKind.NEEDS_TRACE, claim, 2, ClaimScope.MAIN_CLAIM, at(s, claim + 1), s, 4, "trace.public_record", SearchLead.PUBLIC_RECORD, true, false,
            impact = "act_on_rules_or_vote", f2 = "asserts_own", f7 = "L_none", f8 = "public_record", f9 = "none")

    private val scamWarning = ClaimVerdict(ClaimVerdictKind.SCAM_WARNING, null, 1, ClaimScope.POST, null, null, null, "scam.warning", null, null, false)
    private val scamVerify = ClaimVerdict(ClaimVerdictKind.SCAM_VERIFY, null, 1, ClaimScope.POST, null, null, null, "scam.verify", SearchLead.PUBLIC_CHANNEL, null, false)

    private val limits = listOf(Limitation.SUBMITTED_TEXT_ONLY)

    private fun unit(appId: String) = ReadingUnit(null, appId, null, body, TextLanguage.ZH, emptyList(), truncated = false, wholeText = true, single = true)

    private fun judgment(post: String?, vararg v: ClaimVerdict, failed: Boolean = false, fake: Boolean = false) =
        UnitJudgment(v.toList(), post, 1, 0L, failed, fake)

    @Test
    fun aNudgeAndALookUpItemReadLikeAReminder() {
        val ui = manualVerdictUiOf(ManualJudgment("nudge", listOf(nudge(s1, 0), trace(s2, 1))), limits, 0L)
        assertEquals(ManualVerdict.ITEMS, ui.verdict)
        val items = ui.post!!.claims
        assertEquals(listOf(ReminderKind.NUDGE, ReminderKind.LOOK_UP), items.map { it.kind })
        // The consequence phrase and one plain fact line; no score, no question.
        assertEquals(ConsequenceKey.C1, items[0].consequence)
        assertEquals(ReasonKey.R1H, items[0].reason)
        assertEquals(s1, items[0].sentence)
        // "Look it up": a needs-trace item carries its search terms.
        assertNotNull(items[1].searchTerms)
        assertEquals(limits, ui.limitations)
        assertFalse(ui.post!!.sample)
    }

    @Test
    fun aScamWarningShowsNoFactItems() {
        val ui = manualVerdictUiOf(ManualJudgment("scam_warning", listOf(scamWarning, nudge(s1, 0))), limits, 0L)
        assertEquals(ManualVerdict.SCAM_WARNING, ui.verdict)
        assertNull("the law: no fact items under a scam warning", ui.post)
    }

    private fun unlocated(v: ClaimVerdict) = v.copy(sentence = SentencePosition(v.sentence!!.index, v.sentence!!.key, -1, -1, false), sentenceText = null)

    private val incidental5 =
        ClaimVerdict(ClaimVerdictKind.NUDGE, 0, 1, ClaimScope.INCIDENTAL_SENTENCE, null, null, 5, "nudge.incidental_level5", null, true, false, impact = "ordinary_choice")

    private fun card(post: String?, vararg v: ClaimVerdict) = manualVerdictUiOf(ManualJudgment(post, v.toList()), limits, 0L)

    @Test
    fun nothingAndNotJudged() {
        assertEquals(ManualVerdict.NOTHING, card("no_nudge").verdict)
        assertEquals(ManualVerdict.NOT_JUDGED, card("not_judged").verdict)
        assertEquals(ManualVerdict.NOT_JUDGED, card(null).verdict)
    }

    /** Case A: the pay-check prompt (post-level, no sentence) is a notice of its own, nothing else. */
    @Test
    fun caseAPayCheckAlone() {
        val ui = card("scam_verify", scamVerify)
        assertEquals(ManualVerdict.ITEMS, ui.verdict)
        assertTrue(ui.payCheck)
        assertNull(ui.post)
        assertTrue(ui.unlocated.isEmpty())
        assertFalse(ui.incidentalUnlocated)
    }

    /** A scam warning shows alone: no pay-check notice, no B / C either. */
    @Test
    fun caseANotUnderAScamWarning() {
        val ui = card("scam_warning", scamWarning, scamVerify, unlocated(nudge(s1, 0)), incidental5)
        assertEquals(ManualVerdict.SCAM_WARNING, ui.verdict)
        assertFalse(ui.payCheck)
        assertTrue(ui.unlocated.isEmpty())
        assertFalse(ui.incidentalUnlocated)
        assertNull(ui.post)
    }

    /** Case B, nudge: the same consequence phrase and fact line as the located item, no sentence. */
    @Test
    fun caseBNudgeWithoutItsSentence() {
        val located = card("nudge", nudge(s1, 0)).post!!.claims.single()
        val ui = card("nudge", unlocated(nudge(s1, 0)))
        assertEquals(ManualVerdict.ITEMS, ui.verdict)
        assertNull("nothing located, so no reminder post", ui.post)
        val b = ui.unlocated.single()
        assertEquals(ReminderKind.NUDGE, b.kind)
        assertEquals(located.consequence, b.consequence)
        assertEquals(located.reason, b.reason)
        assertNull(b.searchTerms)
        assertFalse("no text in toString", b.toString().contains("青石镇"))
        assertFalse(ui.payCheck)
        assertFalse(ui.incidentalUnlocated)
    }

    /** Case B, needs-trace: the same look-up line; no sentence and no clue, so no search terms (no "Look it up" button). */
    @Test
    fun caseBLookUpWithoutItsSentence() {
        val located = card("needs_trace", trace(s2, 1)).post!!.claims.single()
        val b = card("needs_trace", unlocated(trace(s2, 1))).unlocated.single()
        assertEquals(ReminderKind.LOOK_UP, b.kind)
        assertEquals(located.lookUp, b.lookUp)
        assertEquals(located.consequence, b.consequence)
        assertNotNull("the located item has terms from its sentence", located.searchTerms)
        assertNull("without a sentence nothing to search with", b.searchTerms)
    }

    /** Case C: an incidental level-5 claim without a sentence is one line, not an item. */
    @Test
    fun caseCIncidentalWithoutASentence() {
        val ui = card("nudge", incidental5)
        assertEquals(ManualVerdict.ITEMS, ui.verdict)
        assertTrue(ui.incidentalUnlocated)
        assertTrue(ui.unlocated.isEmpty())
        assertNull(ui.post)
    }

    /** Located items, B, C and A can come together; the card keeps them apart (rendered in that order). */
    @Test
    fun locatedBCAndATogether() {
        val ui = card("nudge", nudge(s1, 0), unlocated(trace(s2, 1)), unlocated(nudge(s2, 1)), incidental5, scamVerify)
        assertEquals(ManualVerdict.ITEMS, ui.verdict)
        assertEquals(listOf(ReminderKind.NUDGE), ui.post!!.claims.map { it.kind })
        assertEquals(s1, ui.post!!.claims.single().sentence)
        // B: nudges before look-up items, as on the reminder page.
        assertEquals(listOf(ReminderKind.NUDGE, ReminderKind.LOOK_UP), ui.unlocated.map { it.kind })
        assertTrue(ui.incidentalUnlocated)
        assertTrue(ui.payCheck)
        // The screen draws post → unlocated → incidental line → pay-check notice, in that order.
        val src = screenSource()
        val iPost = src.indexOf("post?.let { ReminderItems(it, search, onWrong) }") // minus the items marked "Not right"
        val iB = src.indexOf("UnlocatedReminderItems(result.unlocated")
        val iC = src.indexOf("R.string.manual_unlocated_incidental")
        val iA = src.indexOf("R.string.manual_pay_check_notice")
        assertTrue("order post < B < C < A: $iPost $iB $iC $iA", iPost in 0 until iB && iB < iC && iC < iA)
    }

    /** Many B items follow the located items' cap: at most three, nudges first. */
    @Test
    fun caseBKeepsAtMostThree() {
        val v = (0 until 3).map { unlocated(nudge(s1, 0).copy(claimIndex = it)) } + unlocated(trace(s2, 1).copy(claimIndex = 3))
        val ui = manualVerdictUiOf(ManualJudgment("nudge", v), limits, 0L)
        assertEquals(3, ui.unlocated.size)
        assertTrue(ui.unlocated.all { it.kind == ReminderKind.NUDGE })
        assertEquals(listOf(0, 1, 2), ui.unlocated.map { it.orderInPost })
    }

    private fun screenSource(): String {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main/java").isDirectory }
        return File(root, "src/main/java/com/cognitivefirewall/android/ui/manual/ManualAnalysisScreen.kt").readText()
    }

    @Test
    fun theCaptureKeepsOnlyTheManualUnitAndHandsItOverOnce() {
        val capture = ManualVerdictCapture()
        var next = judgment("nudge", nudge(s1, 0))
        val wrapped = capture.wrap(UnitAnalyzer { next })
        val mark = capture.mark()
        wrapped.analyze(unit("org.example.news")) // a reading-flow unit (never wrapped in the app, but ignored anyway)
        assertNull(capture.take(mark))
        wrapped.analyze(unit(MANUAL_UNIT_APP_ID))
        val j = capture.take(mark)
        assertEquals("nudge", j!!.postVerdict)
        assertEquals(1, j.verdicts.size)
        assertFalse("no text in toString", j.toString().contains("青石镇"))
        assertNull("taken once", capture.take(mark))

        // Two manual analyses since the mark (Analyze tab + Share sheet): neither gets the other's result.
        val m2 = capture.mark()
        wrapped.analyze(unit(MANUAL_UNIT_APP_ID))
        wrapped.analyze(unit(MANUAL_UNIT_APP_ID))
        assertNull(capture.take(m2))

        // A failed or FAKE run is never shown; "Delete all local data" drops a kept one.
        val m3 = capture.mark()
        next = judgment(null, failed = true)
        wrapped.analyze(unit(MANUAL_UNIT_APP_ID))
        assertNull(capture.take(m3))
        val m4 = capture.mark()
        next = judgment("nudge", nudge(s1, 0), fake = true)
        wrapped.analyze(unit(MANUAL_UNIT_APP_ID))
        assertNull(capture.take(m4))
        val m5 = capture.mark()
        next = judgment("no_nudge")
        wrapped.analyze(unit(MANUAL_UNIT_APP_ID))
        capture.clear()
        assertNull(capture.take(m5))
    }

    @Test
    fun aJudgmentWinsOverTheContractRiskAndNoJudgmentIsNotAGuess() {
        val abstained = abstainedPreliminaryRisk(AbstainReason.LOW_EXTRACTION_QUALITY, UiLocale.EN_US, "on-device-student", 1)
        val notJudged = ManualAnalysisResult(ManualStatus.ABSTAINED, abstained, FormattedAlert("t", "b"), null, null, null)
        val ui = manualResultUiOf(notJudged, false, null, false, judgment = ManualJudgment("not_judged", emptyList()))
        assertEquals(ManualVerdict.NOT_JUDGED, (ui as ManualResultUi.Verdict).verdict)
        // Without a judgment an abstention stays "Not analyzed".
        assertTrue(manualResultUiOf(notJudged, false, null, false) is ManualResultUi.NotAnalyzed)
        // A judgment never overrides a status where nothing was analysed.
        val sensitive = notJudged.copy(status = ManualStatus.SKIPPED_SENSITIVE)
        assertTrue(manualResultUiOf(sensitive, false, null, false, judgment = ManualJudgment("nudge", listOf(nudge(s1, 0)))) is ManualResultUi.NotAnalyzed)
    }

    @Test
    fun theViewModelTakesTheJudgmentOfItsOwnAnalysis() = runTest(UnconfinedTestDispatcher()) {
        val pipeline = CountingPipeline()
        val abstained = abstainedPreliminaryRisk(AbstainReason.LOW_EXTRACTION_QUALITY, UiLocale.EN_US, "on-device-student", 1)
        pipeline.resultOverride = ManualAnalysisResult(ManualStatus.COMPLETED, abstained.copy(abstained = false), FormattedAlert("t", "b"), null, "cid", null)
        val capture = ManualVerdictCapture()
        val analyzer = capture.wrap(UnitAnalyzer { judgment("nudge", nudge(s1, 0)) })
        // Stand-in for the coordinator: the manual engine runs the wrapped analyzer during analyzeManual.
        val source = object : ManualVerdictSource {
            override fun mark(): Long = capture.mark().also { analyzer.analyze(unit(MANUAL_UNIT_APP_ID)) }

            override fun take(mark: Long): ManualJudgment? = capture.take(mark)
        }
        val vm = ManualAnalysisViewModel(pipeline, FakeImageExtractor(ImageExtraction.Text("", 0.0)), { UiLocale.ZH_CN }, backgroundScope, verdicts = source, nowMs = { 42L })
        vm.onTextChanged(body)
        vm.analyze()
        val r = vm.state.value.result as ManualResultUi.Verdict
        assertEquals(ManualVerdict.ITEMS, r.verdict)
        assertEquals(42L, r.post!!.seenAtMs)
        assertFalse("UI state never prints the text", vm.state.value.toString().contains("青石镇"))
    }

    /** The capture recognises the manual unit by its appId: ReadingManualTransport must keep giving it. */
    @Test
    fun theManualEngineStillMarksItsUnit() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main/java").isDirectory }
        val src = File(root, "src/main/java/com/cognitivefirewall/android/platform/ondevice/ReadingManualTransport.kt").readText()
        assertTrue(src.contains("ReadingUnit(null, \"$MANUAL_UNIT_APP_ID\""))
        val graph = File(root, "src/main/java/com/cognitivefirewall/android/app/AppGraph.kt").readText()
        assertTrue(graph.contains("readingAnalyzer()?.let(manualVerdicts::wrap)"))
    }
}

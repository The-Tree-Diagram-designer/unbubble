package com.cognitivefirewall.android.ui.manual

import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.RUBRIC_VERSION
import com.cognitivefirewall.android.core.contracts.ReasonCode
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.pipeline.ManualAnalysisResult
import com.cognitivefirewall.android.core.pipeline.ManualStatus
import com.cognitivefirewall.android.core.policy.FormattedAlert
import com.cognitivefirewall.android.ui.CountingPipeline
import com.cognitivefirewall.android.ui.FakeImage
import com.cognitivefirewall.android.ui.FakeImageExtractor
import com.cognitivefirewall.android.ui.model.ImageExtraction
import com.cognitivefirewall.android.ui.model.ImageFailure
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ManualAnalysisViewModelTest {
    private class Fixture(val vm: ManualAnalysisViewModel, val pipeline: CountingPipeline, val ocr: FakeImageExtractor)

    private fun TestScope.fixture(ocr: ImageExtraction = ImageExtraction.Text("", 0.0)): Fixture {
        val pipeline = CountingPipeline()
        val extractor = FakeImageExtractor(ocr)
        return Fixture(ManualAnalysisViewModel(pipeline, extractor, locale = { UiLocale.EN_US }, scope = backgroundScope), pipeline, extractor)
    }

    private fun risk(score: Int?, abstain: AbstainReason? = null) = PreliminaryRisk(
        suspicionScore = score,
        categories = if (score != null) listOf(RiskCategory.PAYMENT_OR_TRANSFER_REQUEST) else emptyList(),
        reasonCodes = if (score != null) listOf(ReasonCode.ASKS_FOR_MONEY_OR_TRANSFER) else listOf(ReasonCode.INSUFFICIENT_TEXT),
        reasons = listOf("x"),
        abstained = score == null,
        abstainReason = abstain,
        alertKind = if (score != null) AlertKind.POSSIBLE_SCAM else null,
        modelId = "mock-jev",
        rubricVersion = RUBRIC_VERSION,
        modelConfidence = null,
        levelProbabilities = null,
        elapsedMs = 5,
        contentKind = null,
        evidenceGapScore = null,
        signals = emptyList(),
        selfQuestions = emptyList(),
        topic = null,
        nudgeTier = if (score != null) NudgeTier.SCAM_ALERT else NudgeTier.NONE,
    )

    @Test
    fun pastedTextGoesToThePipelineAndAnUnavailableAnswerIsShownHonestly() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        assertFalse(f.vm.state.value.canAnalyze)
        f.vm.analyze() // empty: nothing
        assertTrue(f.pipeline.manualInputs.isEmpty())
        f.vm.onTextChanged("Send 500 USD in gift cards now to keep your account open")
        f.vm.analyze()
        val input = f.pipeline.manualInputs.single()
        assertEquals(ContentSource.MANUAL_PASTE, input.source)
        assertNull(input.imageOcrText)
        val r = f.vm.state.value.result as ManualResultUi.NotAnalyzed
        assertEquals(NotAnalyzedReason.UNAVAILABLE, r.reason)
        assertEquals(ReasonCode.MODEL_UNAVAILABLE, r.reasonCode)
        assertTrue(Limitation.SUBMITTED_TEXT_ONLY in r.limitations)
        assertFalse(f.vm.state.value.busy)
    }

    @Test
    fun sharedTextOnlyPrefillsUntilTheUserTapsAnalyze() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.onSharedText("Your parcel is held; pay the fee at this link")
        assertTrue("a share never triggers analysis by itself", f.pipeline.manualInputs.isEmpty())
        assertTrue(f.vm.state.value.fromShare)
        f.vm.analyze()
        assertEquals(ContentSource.ANDROID_SHARE, f.pipeline.manualInputs.single().source)
    }

    @Test
    fun imageWithNoTextIsNotAnalyzedAndNothingIsSent() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(ImageExtraction.Text("   ", 0.9))
        f.vm.onImageChosen(FakeImage(), shared = true)
        assertEquals("OCR runs only when the user taps Analyze", 0, f.ocr.calls)
        f.vm.analyze()
        assertEquals(1, f.ocr.calls)
        assertTrue(f.pipeline.manualInputs.isEmpty())
        val r = f.vm.state.value.result as ManualResultUi.NotAnalyzed
        assertEquals(NotAnalyzedReason.NO_ACCESSIBLE_TEXT, r.reason)
        assertTrue(Limitation.NOTHING_SENT in r.limitations)
    }

    @Test
    fun unreadableImageIsNotAnalyzed() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(ImageExtraction.Failed(ImageFailure.UNREADABLE))
        f.vm.onImageChosen(FakeImage(), shared = false)
        f.vm.analyze()
        assertEquals(NotAnalyzedReason.IMAGE_UNREADABLE, (f.vm.state.value.result as ManualResultUi.NotAnalyzed).reason)
        assertTrue(f.pipeline.manualInputs.isEmpty())
    }

    /** No usable on-device OCR engine on this device ⇒ "Not analyzed" (unavailable), nothing read or sent. */
    @Test
    fun unavailableOcrIsNotAnalyzedAndNothingIsSent() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(ImageExtraction.Failed(ImageFailure.OCR_UNAVAILABLE))
        f.vm.onImageChosen(FakeImage(), shared = false)
        f.vm.analyze()
        assertEquals(NotAnalyzedReason.UNAVAILABLE, (f.vm.state.value.result as ManualResultUi.NotAnalyzed).reason)
        assertTrue(f.pipeline.manualInputs.isEmpty())
    }

    @Test
    fun imageOcrTextGoesToThePipelineButNeverIntoUiState() = runTest(UnconfinedTestDispatcher()) {
        val secretish = "Transfer to account 12345678 today"
        val f = fixture(ImageExtraction.Text(secretish, 0.4))
        f.vm.onImageChosen(FakeImage(), shared = false)
        f.vm.analyze()
        val input = f.pipeline.manualInputs.single()
        assertNull(input.text)
        assertEquals(secretish, input.imageOcrText)
        assertEquals(0.4, input.ocrQuality!!, 0.0)
        assertEquals(ContentSource.MANUAL_PASTE, input.source)
        val s = f.vm.state.value
        assertEquals("", s.text)
        assertFalse(s.toString().contains("12345678"))
        val r = s.result as ManualResultUi.NotAnalyzed
        assertTrue(Limitation.IMAGE_OCR_ON_DEVICE in r.limitations)
        assertTrue(Limitation.LOW_OCR_QUALITY in r.limitations)
    }

    @Test
    fun longInputIsCappedAndFlagged() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.onTextChanged("a".repeat(ManualAnalysisViewModel.MAX_MANUAL_INPUT_CHARS + 50))
        assertEquals(ManualAnalysisViewModel.MAX_MANUAL_INPUT_CHARS, f.vm.state.value.text.length)
        assertTrue(f.vm.state.value.truncated)
        f.vm.analyze()
        assertTrue(Limitation.INPUT_TRUNCATED in f.vm.state.value.result!!.limitations)
    }

    @Test
    fun clearDropsEverything() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.onTextChanged("hello")
        f.vm.analyze()
        f.vm.clear()
        assertEquals(ManualUiState(), f.vm.state.value)
    }

    /** The old score card is gone; a completed result without the law program's verdicts is not a guess. */
    @Test
    fun aCompletedScoreWithoutVerdictsIsNotAnalyzed() {
        val result = ManualAnalysisResult(ManualStatus.COMPLETED, risk(92), FormattedAlert("t", "b"), null, "cid", null)
        val ui = manualResultUiOf(result, fromImage = false, ocrQuality = null, truncated = false) as ManualResultUi.NotAnalyzed
        assertEquals(NotAnalyzedReason.UNAVAILABLE, ui.reason)
        assertFalse(Limitation.NOTHING_SENT in ui.limitations)
    }

    @Test
    fun abstentionsNeverShowANumber() {
        val abstained = ManualAnalysisResult(ManualStatus.ABSTAINED, risk(null, AbstainReason.INSUFFICIENT_TEXT), FormattedAlert("t", "b"), null, null, null)
        val ui = manualResultUiOf(abstained, fromImage = false, ocrQuality = null, truncated = false) as ManualResultUi.NotAnalyzed
        assertEquals(NotAnalyzedReason.ABSTAINED, ui.reason)
        assertEquals(ReasonCode.INSUFFICIENT_TEXT, ui.reasonCode)

        // A "completed" status carrying an abstained risk is still shown as Not analyzed (never 0).
        val odd = ManualAnalysisResult(ManualStatus.COMPLETED, risk(null, AbstainReason.MODEL_UNAVAILABLE), FormattedAlert("t", "b"), null, null, null)
        assertTrue(manualResultUiOf(odd, false, null, false) is ManualResultUi.NotAnalyzed)

        val unavailable = ManualAnalysisResult(ManualStatus.UNAVAILABLE, risk(null, AbstainReason.MODEL_UNAVAILABLE), FormattedAlert("t", "b"), null, null, null)
        assertEquals(ReasonCode.MODEL_UNAVAILABLE, (manualResultUiOf(unavailable, false, null, false) as ManualResultUi.NotAnalyzed).reasonCode)

        val sensitive = ManualAnalysisResult(ManualStatus.SKIPPED_SENSITIVE, risk(null, AbstainReason.SENSITIVE_SCREEN_SKIPPED), FormattedAlert("t", "b"), null, null, null)
        val s = manualResultUiOf(sensitive, false, null, false) as ManualResultUi.NotAnalyzed
        assertEquals(NotAnalyzedReason.SENSITIVE_SKIPPED, s.reason)
        assertTrue(Limitation.NOTHING_SENT in s.limitations)
    }
}

package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.QuickScanRequest
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.digest.DigestRecorder
import com.cognitivefirewall.android.core.gating.UnitCompleteness
import com.cognitivefirewall.android.core.gating.completenessCases
import com.cognitivefirewall.android.core.scoring.applyIncompleteUnitPolicy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** TS reference vectors drive both local entry points; all transports/OCR are fakes, no network/device. */
class ScanCoordinatorCompletenessTest {
    private val prefs = NudgePreferences(instantNudges = true, overlayLabels = true, readingDigest = true)
    private fun manual(text: String, source: UnitCompleteness? = null) =
        ManualAnalysisInput(text, null, null, ContentSource.MANUAL_PASTE, completeness = source)

    @Test
    fun everyBlockedVectorStopsBeforeSelectionOrSendInBothPaths() = runTest {
        for (c in completenessCases().filter { it.expected.abstainIncomplete }) {
            val digest = DigestRecorder(clock = { T0_WALL })
            val p = makePipeline(claimPrefilter = TextClaimPrefilter, nudgePreferences = prefs, digest = digest,
                config = ScanCoordinatorConfig(history = HistoryPolicyConfig(AutomaticHistoryPolicy.SETTLED)))
            p.transport.autoRisk = nudgeV2Risk(100)
            val out = qualifyAndObserve(p) { p.text(rawText = c.input, completeness = c.source) }.second.await()
            assertEquals(c.name, AutomaticOutcome.Skipped(AutomaticSkipReason.PREFLIGHT_ABSTAIN, AbstainReason.INCOMPLETE_UNIT), out)
            val result = p.coordinator.analyzeManual(manual(c.input, c.source))
            assertEquals(c.name, AbstainReason.INCOMPLETE_UNIT, result.risk.abstainReason)
            assertEquals(listOf("To be continued; not assessed"), result.risk.reasons)
            assertNull(result.historyRowId)
            assertTrue(p.transport.quick.isEmpty() && p.transport.manual.isEmpty())
            assertTrue(p.notifier.alerts.isEmpty() && p.nudgeSink.nudges.isEmpty() && p.overlaySink.shown.isEmpty())
            assertTrue(p.history.rows.isEmpty())
            assertTrue(digest.rows().isEmpty())
        }
    }

    @Test
    fun completeControlsStillSendEvenWithMoreContentMetadata() = runTest {
        for (c in completenessCases().filter { it.expected.cue == null && it.expected.preflight == null }) {
            val p = makePipeline(nudgePreferences = prefs)
            p.transport.autoRisk = nudgeV2Risk(100)
            assertTrue(c.name, qualifyAndObserve(p) { p.text(rawText = c.input, completeness = c.source) }.second.await() is AutomaticOutcome.Completed)
            assertEquals(c.name, ManualStatus.COMPLETED, p.coordinator.analyzeManual(manual(c.input, c.source)).status)
            assertEquals(1, p.transport.quick.size)
            val wire = ContractJson.json.encodeToString(QuickScanRequest.serializer(), p.transport.quick.single().request)
            assertFalse(wire.contains("completeness") || wire.contains("hasMore"))
            assertEquals(1, p.transport.manual.size)
        }
    }

    @Test
    fun completeTextWithMoreMetadataDoesNotInvalidateAPendingResult() = runTest {
        val p = makePipeline()
        val text = "the fictional mill always doubles output."
        val pending = qualifyAndObserve(p) { p.text(rawText = text) }.second
        p.coordinator.observeAutomatic(p.text(rawText = text, completeness = UnitCompleteness(hasMore = true)))
        p.transport.resolveQuick(0, nudgeV2Risk(100))
        assertTrue(pending.await() is AutomaticOutcome.Completed)
        assertEquals(1, p.transport.quick.size)
    }

    @Test
    fun localCharacterBudgetDoesNotMakeACompleteCaptureIncomplete() = runTest {
        val text = "The fictional mill always doubles output. ".repeat(MAX_ENVELOPE_TEXT_CHARS / 30 + 1)
        assertTrue(minimizeText(text).text.length < text.length)
        val p = makePipeline()
        p.transport.autoRisk = nudgeV2Risk(100)
        assertTrue(qualifyAndObserve(p) { p.text(rawText = text) }.second.await() is AutomaticOutcome.Completed)
        assertEquals(1, p.transport.quick.size)
    }

    @Test
    fun ocrOutputUsesTheRawCaptureGateToo() = runTest {
        val p = makePipeline()
        p.ocr.text = "The fictional mill always doubles output,"
        p.ocr.quality = 1.0
        val out = qualifyAndObserve(p) { p.frame() }.second.await()
        assertEquals(AutomaticOutcome.Skipped(AutomaticSkipReason.PREFLIGHT_ABSTAIN, AbstainReason.INCOMPLETE_UNIT), out)
        assertTrue(p.transport.quick.isEmpty())
    }

    @Test
    fun incompleteScamCandidatesKeepScamAlertsButNeverNudgesOrLabels() = runTest {
        val cut = "Pay a release fee in gift cards to our parcel agent, however"
        for (risk in listOf(nudgeV2Risk(100), labelV2Risk(), scamV2Risk(60), scamV2Risk(92))) {
            val p = makePipeline(nudgePreferences = prefs, config = ScanCoordinatorConfig(history = HistoryPolicyConfig(AutomaticHistoryPolicy.SETTLED)))
            p.transport.autoRisk = risk
            val out = qualifyAndObserve(p) { p.text(rawText = cut, completeness = UnitCompleteness(hasMore = true)) }.second.await()
            assertEquals(1, p.transport.quick.size)
            assertEquals(if (risk == scamV2Risk(92)) 1 else 0, p.notifier.alerts.size)
            assertTrue(p.nudgeSink.nudges.isEmpty() && p.overlaySink.shown.isEmpty())
            val manual = p.coordinator.analyzeManual(manual(cut))
            assertEquals(1, p.transport.manual.size)
            if (risk == nudgeV2Risk(100) || risk == labelV2Risk()) {
                assertEquals(AutomaticOutcome.Skipped(AutomaticSkipReason.PREFLIGHT_ABSTAIN, AbstainReason.INCOMPLETE_UNIT), out)
                assertEquals(AbstainReason.INCOMPLETE_UNIT, manual.risk.abstainReason)
                assertTrue(p.history.rows.isEmpty())
                assertNull(manual.nudge)
            } else {
                val result = (out as AutomaticOutcome.Completed).risk
                assertNull(result.contentKind)
                assertNull(result.evidenceGapScore)
                assertTrue(result.signals.isEmpty() && result.selfQuestions.isEmpty())
                assertEquals(NudgeTier.SCAM_ALERT, result.nudgeTier)
                assertTrue(result.validate().isEmpty())
            }
            val filtered = applyIncompleteUnitPolicy(risk, true, UiLocale.EN_US)
            assertTrue(filtered.validate().isEmpty())
        }
    }
}

package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.ConsentProof
import com.cognitivefirewall.android.core.contracts.ConsentProofKind
import com.cognitivefirewall.android.core.contracts.ContentCoverage
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_THRESHOLD
import com.cognitivefirewall.android.core.contracts.ExtractionMethod
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.digest.DigestRecorder
import com.cognitivefirewall.android.core.policy.formatAlert
import com.cognitivefirewall.android.data.HistoryOrigin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/pipeline/manual.test.ts. Fake transport only. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanCoordinatorManualTest {
    private fun input(text: String? = SCAM_TEXT, image: String? = null, source: ContentSource = ContentSource.MANUAL_PASTE, locale: UiLocale? = null, signal: AbortSignal? = null, quality: Double? = null) =
        ManualAnalysisInput(text, image, quality, source, locale, signal)

    @Test
    fun allowedInEveryModeRedactedManualShareConsentShownInAppOnly() = runTest {
        for (state in listOf(PipelineState.PRIVATE, PipelineState.UNSELECTED, PipelineState.GLOBAL_INACTIVE)) {
            val p = makePipeline(state = state)
            val pending = async { p.coordinator.analyzeManual(input(source = ContentSource.ANDROID_SHARE)) }
            runCurrent()
            assertEquals(1, p.transport.manual.size)
            assertTrue(p.transport.quick.isEmpty())
            val req = p.transport.manual[0].request
            assertTrue(req.validate().isEmpty())
            assertEquals(ConsentProof(ConsentProofKind.MANUAL_SHARE, "consent-2026-11-26.v7"), req.envelope.consentProof)
            assertEquals(ContentCoverage.USER_SUPPLIED, req.envelope.contentCoverage)
            assertNull(req.envelope.captureSessionId)
            assertNull(req.envelope.appId)
            assertEquals(ExtractionMethod.SHARE_PAYLOAD, req.envelope.extraction.method)
            assertFalse(req.envelope.text.contains(FAKE_PHONE))

            p.transport.resolveManual(0, scamRisk(88))
            val result = pending.await()
            assertEquals(ManualStatus.COMPLETED, result.status)
            assertTrue(result.showInApp && result.notFactChecked)
            assertEquals("Possible scam warning · Suspicion 88/100 · Not fact-checked", result.display.title)
            assertEquals("Possible scam warning", result.nudge?.headline)
            assertTrue(p.notifier.alerts.isEmpty())
            val row = p.history.rows.single()
            assertEquals(HistoryOrigin.MANUAL, row.origin)
            assertEquals("share", row.sourceLabel)
            assertEquals(88, row.suspicionScore)
            assertEquals(NudgeTier.SCAM_ALERT, row.nudgeTier)
            assertEquals(row.id, result.historyRowId)
        }
    }

    @Test
    fun worksWhilePausedAndIsNotCancelledByStop() = runTest {
        val p = makePipeline()
        p.harness.dispatch(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        val pending = async { p.coordinator.analyzeManual(input()) }
        runCurrent()
        p.harness.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
        runCurrent()
        assertFalse(p.transport.manual[0].aborted)
        p.transport.resolveManual(0, scamRisk())
        assertEquals(ManualStatus.COMPLETED, pending.await().status)
        assertEquals(ExtractionMethod.PASTE, p.transport.manual[0].request.envelope.extraction.method)
    }

    @Test
    fun imageOcrTextUsesManualImageOcrAndTheRequestedLocale() = runTest {
        val p = makePipeline(state = PipelineState.PRIVATE)
        p.transport.autoRisk = scamRisk()
        val result = p.coordinator.analyzeManual(input(text = null, image = SCAM_TEXT, quality = 0.9, locale = UiLocale.ZH_CN))
        assertEquals(ManualStatus.COMPLETED, result.status)
        val req = p.transport.manual[0].request
        assertEquals(ExtractionMethod.MANUAL_IMAGE_OCR, req.envelope.extraction.method)
        assertEquals(UiLocale.ZH_CN, req.locale)
        assertEquals(formatAlert(result.risk, UiLocale.ZH_CN), result.display)
        assertTrue(result.display.title.contains("92/100"))
        assertEquals(listOf("要求付款或转账"), result.risk.reasons)
    }

    @Test
    fun sensitiveTooShortFailuresTimeoutsCancellation() = runTest {
        val p = makePipeline(state = PipelineState.PRIVATE)
        val sensitive = p.coordinator.analyzeManual(input(text = BANK_SCREEN_TEXT))
        assertEquals(ManualStatus.SKIPPED_SENSITIVE, sensitive.status)
        assertNull(sensitive.risk.suspicionScore)
        assertEquals(AbstainReason.SENSITIVE_SCREEN_SKIPPED, sensitive.risk.abstainReason)
        assertEquals("Not analyzed · Not fact-checked", sensitive.display.title)
        assertNotNull(sensitive.contentId)
        assertTrue(p.transport.manual.isEmpty())

        val short = p.coordinator.analyzeManual(input(text = "Wow so true"))
        assertEquals(ManualStatus.ABSTAINED, short.status)
        assertEquals(AbstainReason.INSUFFICIENT_TEXT, short.risk.abstainReason)
        assertNull(short.nudge)
        assertTrue(p.transport.manual.isEmpty())

        val f = makePipeline(state = PipelineState.PRIVATE)
        f.transport.failAll = true
        val failed = f.coordinator.analyzeManual(input())
        assertEquals(ManualStatus.UNAVAILABLE, failed.status)
        assertEquals(AbstainReason.MODEL_UNAVAILABLE, failed.risk.abstainReason)
        assertEquals("Analysis is unavailable right now", failed.display.body)

        val q = makePipeline(state = PipelineState.PRIVATE, config = ScanCoordinatorConfig(networkTimeoutMs = 1000))
        val pending = async { q.coordinator.analyzeManual(input()) }
        runCurrent()
        q.clock.advance(1000)
        q.timers.runDue()
        assertEquals(ManualStatus.UNAVAILABLE, pending.await().status)
        assertTrue(q.notifier.alerts.isEmpty())

        val c = makePipeline(state = PipelineState.PRIVATE)
        val ui = AbortSignal()
        val pc = async { c.coordinator.analyzeManual(input(signal = ui)) }
        runCurrent()
        ui.abort()
        assertEquals(ManualStatus.CANCELLED, pc.await().status)
        assertTrue(c.history.rows.isEmpty())
    }

    @Test
    fun historyOptOutAndInvalidInputs() = runTest {
        val p = makePipeline(state = PipelineState.PRIVATE, config = ScanCoordinatorConfig(history = HistoryPolicyConfig(AutomaticHistoryPolicy.ALERTS, recordManual = false)))
        p.transport.autoRisk = scamRisk()
        assertNull(p.coordinator.analyzeManual(input()).historyRowId)
        assertTrue(p.history.rows.isEmpty())

        val cases = listOf(
            Platform.ANDROID to input(source = ContentSource.IOS_SHARE),
            Platform.IOS to input(source = ContentSource.ANDROID_SHARE),
            Platform.ANDROID to input(image = SCAM_TEXT),
            Platform.ANDROID to input(text = "   "),
            Platform.ANDROID to input(source = ContentSource.ANDROID_ACCESSIBILITY),
        )
        for ((platform, i) in cases) {
            val q = makePipeline(platform = platform, state = PipelineState.PRIVATE)
            assertEquals(ManualStatus.INVALID_INPUT, q.coordinator.analyzeManual(i).status)
            assertTrue(q.transport.manual.isEmpty())
            assertTrue(q.history.rows.isEmpty())
        }
    }

    @Test
    fun manualAndAutomaticAreIndependentAndOnlyAutomaticNotifies() = runTest {
        val p = makePipeline()
        val auto = qualifyAndObserve(p) { p.text() }.second
        val manual = async { p.coordinator.analyzeManual(input(text = "$SCAM_TEXT ($CANARY)")) }
        runCurrent()
        assertEquals(1, p.transport.quick.size)
        assertEquals(1, p.transport.manual.size)
        p.transport.resolveManual(0, scamRisk())
        p.transport.resolveQuick(0, scamRisk())
        assertEquals(ManualStatus.COMPLETED, manual.await().status)
        assertTrue((auto.await() as AutomaticOutcome.Completed).notified)
        assertEquals(1, p.notifier.alerts.size)
    }

    /** v2.5: the card shows every tier the server suggested, no thresholds; never a nudge or overlay. */
    @Test
    fun manualCardsShowEveryTierAndRecordTheDigest() = runTest {
        val digest = DigestRecorder(clock = { T0_WALL })
        val p = makePipeline(state = PipelineState.PRIVATE, digest = digest)
        // At the default threshold (75), so the digest counts the manual nudge as a nudge (it keeps the source label).
        p.transport.autoRisk = nudgeV2Risk(DEFAULT_NUDGE_THRESHOLD)
        val nudge = p.coordinator.analyzeManual(input())
        assertEquals("Unverified · No source given", nudge.nudge?.headline)
        assertEquals("Where does this claim come from?", nudge.nudge?.selfQuestion)
        assertEquals(listOf("Where does this claim come from?", "What is this number compared with?"), nudge.risk.selfQuestions)
        assertFalse(nudge.risk.selfQuestions.any { it.contains(SERVER_QUESTION_CANARY) })
        assertTrue(p.nudgeSink.nudges.isEmpty())
        assertTrue(p.overlaySink.shown.isEmpty())
        p.transport.autoRisk = labelV2Risk(ContentKind.SATIRE_OR_PARODY)
        val label = p.coordinator.analyzeManual(input(text = "$SCAM_TEXT satire"))
        assertEquals("This looks like satire or parody", label.nudge?.headline)
        assertEquals(NudgeTier.OPINION_LABEL, p.history.rows[0].nudgeTier)
        assertEquals(2, digest.size)
        assertEquals("manual", digest.rows()[0].sourceLabel) // nudge rows keep the label (manual source)
        // A device-local abstention adds no digest row.
        p.coordinator.analyzeManual(input(text = "Wow so true"))
        assertEquals(2, digest.size)
    }
}

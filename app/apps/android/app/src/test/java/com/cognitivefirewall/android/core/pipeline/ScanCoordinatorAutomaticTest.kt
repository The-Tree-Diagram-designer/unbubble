package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ConsentProof
import com.cognitivefirewall.android.core.contracts.ConsentProofKind
import com.cognitivefirewall.android.core.contracts.ContentCoverage
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.ExtractionMethod
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.policy.AlertDecisionReason
import com.cognitivefirewall.android.core.policy.BudgetConfig
import com.cognitivefirewall.android.core.policy.DEFAULT_ALERT_THROTTLE
import com.cognitivefirewall.android.core.policy.LatencyStage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of packages/risk-core/src/pipeline/automatic.test.ts (step order, every drop / skip reason, the
 * alert policy). All transports / OCR / clocks are fakes (mocks); no device or network is involved.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanCoordinatorAutomaticTest {
    private fun AutomaticOutcome.completed() = this as AutomaticOutcome.Completed

    @Test
    fun androidGlobalQualifiesSendsAValidRedactedEnvelopeAndNotifiesOnce() = runTest {
        val p = makePipeline()
        val (first, second) = qualifyAndObserve(p) { p.text() }
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.NOT_ELIGIBLE, (first as AutomaticOutcome.Dropped).nextCheckAt), first)
        assertEquals(1, p.transport.quick.size)
        val request = p.transport.quick[0].request
        assertTrue(request.validate().isEmpty())
        val env = request.envelope
        assertEquals(ConsentProof(ConsentProofKind.GLOBAL_CAPTURE, "consent-2026-11-26.v7", FAKE_SESSION_ID), env.consentProof)
        assertEquals(FAKE_SESSION_ID, env.captureSessionId)
        assertNull(env.appId)
        assertEquals(ContentCoverage.VISIBLE_TEXT, env.contentCoverage)
        assertFalse(env.text.contains(FAKE_PHONE))
        assertTrue(env.text.contains("[PHONE]"))
        assertTrue(env.redactionCount >= 1)

        p.transport.resolveQuick(0, scamRisk(92))
        val outcome = second.await().completed()
        assertEquals(AlertDecisionReason.NOTIFY, outcome.reason)
        assertTrue(outcome.notified)
        assertEquals(env.contentId, outcome.contentId)
        assertEquals(1, p.notifier.alerts.size)
        assertEquals("Possible scam warning · Suspicion 92/100 · Not fact-checked", p.notifier.alerts[0].title)
        assertEquals("Asks for money or a transfer", p.notifier.alerts[0].body)
        val row = p.history.rows.single()
        assertEquals("android_global_screen", row.sourceLabel)
        assertEquals(92, row.suspicionScore)
        assertEquals(AlertKind.POSSIBLE_SCAM, row.alertKind)
        assertEquals(outcome.historyRowId, row.id)
    }

    @Test
    fun recordsEachLatencyStageSeparatelyAndNeverATotal() = runTest {
        val p = makePipeline()
        val (_, second) = qualifyAndObserve(p) { p.text() }
        p.clock.advance(400)
        p.transport.resolveQuick(0, scamRisk())
        second.await()
        val m = p.coordinator.metrics()
        assertEquals(1, m.automatic.getValue(LatencyStage.QUALIFY).samples)
        assertEquals(1500.0, m.automatic.getValue(LatencyStage.QUALIFY).p50)
        assertEquals(1, m.automatic.getValue(LatencyStage.EXTRACT).samples)
        assertEquals(400.0, m.automatic.getValue(LatencyStage.NETWORK).p50)
        assertEquals(1, m.automatic.getValue(LatencyStage.DISPATCH).samples)
        assertEquals(0, m.automatic.getValue(LatencyStage.PROXY).samples)
        assertEquals(setOf(LatencyStage.QUALIFY, LatencyStage.EXTRACT, LatencyStage.NETWORK, LatencyStage.DISPATCH), p.telemetry.latencies.map { it.second }.toSet())
    }

    @Test
    fun iosOcrRunsOnceAfterQualificationAndNeverForwardsAnAppId() = runTest {
        val p = makePipeline(platform = Platform.IOS)
        p.coordinator.observeAutomatic(p.frame(appIdVerified = "com.example.fabricated"))
        assertEquals(0, p.ocr.calls)
        p.clock.advance(1500)
        val pending = async { p.coordinator.observeAutomatic(p.frame(appIdVerified = "com.example.fabricated")) }
        runCurrent()
        assertEquals(1, p.ocr.calls)
        val env = p.transport.quick[0].request.envelope
        assertEquals(ContentSource.IOS_GLOBAL_OCR, env.source)
        assertNull(env.appId)
        assertEquals(ContentCoverage.PARTIAL_OCR, env.contentCoverage)
        p.transport.resolveQuick(0, scamRisk())
        pending.await()
        assertEquals("ios_global_screen", p.history.rows[0].sourceLabel)
        assertTrue(p.telemetry.total("ios_app_identity_ignored") > 0)
    }

    @Test
    fun captionFragmentsAreMergedIntoOneClaimAndSentOnce() = runTest {
        val p = makePipeline(config = ScanCoordinatorConfig(budget = null))
        fun caption(t: String) = p.text(rawText = t, kind = ObservationKind.CAPTION_FRAGMENT, itemKey = "fake-caption-surface")
        assertEquals(AutomaticDropReason.NOT_ELIGIBLE, (p.coordinator.observeAutomatic(caption("Doctors hate this one trick")) as AutomaticOutcome.Dropped).reason)
        p.clock.advance(1500)
        assertEquals(AutomaticOutcome.Buffered, p.coordinator.observeAutomatic(caption("Doctors hate this one trick that cures")))
        p.clock.advance(500)
        val pending = async { p.coordinator.observeAutomatic(caption("Doctors hate this one trick that cures diabetes in seven days.")) }
        runCurrent()
        assertEquals(1, p.transport.quick.size)
        val env = p.transport.quick[0].request.envelope
        assertEquals(ContentCoverage.SUBTITLE_FRAGMENT, env.contentCoverage)
        assertEquals(ExtractionMethod.CAPTION_TEXT, env.extraction.method)
        p.transport.resolveQuick(0, lowRisk(40))
        val out = pending.await().completed()
        assertEquals(AlertDecisionReason.BELOW_THRESHOLD, out.reason)
        assertFalse(out.notified)
    }

    @Test
    fun tickFinalizesAnUnpunctuatedLineAndDropsItWhenAuthorizationIsLost() = runTest {
        val p = makePipeline()
        p.transport.autoRisk = lowRisk(30)
        fun caption(t: String) = p.text(rawText = t, kind = ObservationKind.CAPTION_FRAGMENT, itemKey = "fake-caption-surface")
        p.coordinator.observeAutomatic(caption("Send the deposit to this account"))
        p.clock.advance(1500)
        assertEquals(AutomaticOutcome.Buffered, p.coordinator.observeAutomatic(caption("Send the deposit to this account right away")))
        assertNull(p.coordinator.tick())
        p.clock.advance(2600)
        assertEquals(AlertDecisionReason.BELOW_THRESHOLD, p.coordinator.tick()!!.completed().reason)
        assertEquals(1, p.transport.quick.size)

        val q = makePipeline()
        fun captionQ(t: String) = q.text(rawText = t, kind = ObservationKind.CAPTION_FRAGMENT, itemKey = "fake-caption-surface")
        q.coordinator.observeAutomatic(captionQ("Send the deposit to this account"))
        q.clock.advance(1500)
        q.coordinator.observeAutomatic(captionQ("Send the deposit to this account right away"))
        q.harness.deferEffects = true
        q.harness.dispatch(ProtectionEvent.AutoScanSet(false))
        q.clock.advance(2600)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.NOT_AUTHORIZED), q.coordinator.tick())
        q.harness.deferEffects = false
        q.harness.dispatch(ProtectionEvent.AutoScanSet(true))
        assertNull(q.coordinator.tick())
        assertEquals(0, q.transport.quick.size)
    }

    @Test
    fun withoutAuthorizationNothingIsReadAndNoOcrRuns() = runTest {
        for (state in listOf(PipelineState.UNSELECTED, PipelineState.PRIVATE, PipelineState.GLOBAL_INACTIVE)) {
            val p = makePipeline(state = state)
            val text = CountingText(SCAM_TEXT)
            val frame = FakeFrame()
            assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.NOT_AUTHORIZED), p.coordinator.observeAutomatic(p.text(supplier = text)))
            assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.NOT_AUTHORIZED), p.coordinator.observeAutomatic(p.frame(frame = frame)))
            assertEquals(0, text.reads)
            assertEquals(0, p.ocr.calls)
            assertEquals(1, frame.released)
            assertTrue(p.transport.quick.isEmpty())
            assertEquals(2L, p.telemetry.total("dropped_not_authorized"))
        }
    }

    @Test
    fun pauseAutoScanOffAndLockAreNotAuthorizedBeforeAnyRead() = runTest {
        for (event in listOf(
            ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP),
            ProtectionEvent.AutoScanSet(false),
            ProtectionEvent.ScreenChanged(interactive = false, locked = true),
        )) {
            val p = makePipeline()
            p.harness.dispatch(event)
            val text = CountingText(SCAM_TEXT)
            assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.NOT_AUTHORIZED), p.coordinator.observeAutomatic(p.text(supplier = text)))
            assertEquals(0, text.reads)
        }
    }

    /** Kotlin-local narrowing: an observation captured under another epoch is dropped unread. */
    @Test
    fun anObservationFromAnotherEpochIsDroppedUnread() = runTest {
        val p = makePipeline()
        val text = CountingText(SCAM_TEXT)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.NOT_AUTHORIZED), p.coordinator.observeAutomatic(p.text(supplier = text, epoch = p.epoch - 1)))
        assertEquals(0, text.reads)
    }

    @Test
    fun invalidObservationsAndForbiddenSources() = runTest {
        val p = makePipeline()
        assertEquals(AutomaticDropReason.INVALID_OBSERVATION, (p.coordinator.observeAutomatic(p.text(source = ContentSource.MANUAL_PASTE)) as AutomaticOutcome.Dropped).reason)
        assertEquals(AutomaticDropReason.INVALID_OBSERVATION, (p.coordinator.observeAutomatic(p.text(visibleFraction = 2.0)) as AutomaticOutcome.Dropped).reason)
        assertEquals(AutomaticDropReason.INVALID_OBSERVATION, (p.coordinator.observeAutomatic(p.text(itemKey = "")) as AutomaticOutcome.Dropped).reason)

        val s = makePipeline(selective = true)
        val frame = FakeFrame()
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.SOURCE_NOT_PERMITTED), s.coordinator.observeAutomatic(s.frame(frame = frame)))
        assertEquals(0, s.ocr.calls)
        assertEquals(1, frame.released)
        val ios = makePipeline(platform = Platform.IOS)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.SOURCE_NOT_PERMITTED), ios.coordinator.observeAutomatic(ios.text(source = ContentSource.ANDROID_ACCESSIBILITY)))
    }

    @Test
    fun notEligibleNeverOcrs() = runTest {
        val p = makePipeline()
        val cases = listOf(
            p.frame(),
            p.frame(visibleFraction = 0.3),
            p.frame(screen = VISIBLE_SCREEN.copy(secureOrBlackFrame = true)),
            p.frame(itemKey = null),
        )
        for (o in cases) assertEquals(AutomaticDropReason.NOT_ELIGIBLE, (p.coordinator.observeAutomatic(o) as AutomaticOutcome.Dropped).reason)
        assertEquals(0, p.ocr.calls)
        assertTrue(p.transport.quick.isEmpty())
    }

    @Test
    fun alreadyProcessedNoTextSensitivePreflightDuplicate() = runTest {
        val a = makePipeline()
        a.transport.autoRisk = lowRisk()
        qualifyAndObserve(a) { a.text() }.second.await()
        a.clock.advance(500)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.ALREADY_PROCESSED), a.coordinator.observeAutomatic(a.text()))
        assertEquals(1, a.transport.quick.size)

        val b = makePipeline()
        b.ocr.text = "   "
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.NO_TEXT), qualifyAndObserve(b) { b.frame() }.second.await())
        val b2 = makePipeline()
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.NO_TEXT), qualifyAndObserve(b2) { b2.text(rawText = null) }.second.await())

        val c = makePipeline()
        assertEquals(
            AutomaticOutcome.Skipped(AutomaticSkipReason.SENSITIVE_SCREEN, AbstainReason.SENSITIVE_SCREEN_SKIPPED),
            qualifyAndObserve(c) { c.text(rawText = BANK_SCREEN_TEXT) }.second.await(),
        )
        assertTrue(c.transport.quick.isEmpty())

        val d = makePipeline()
        assertEquals(AutomaticOutcome.Skipped(AutomaticSkipReason.PREFLIGHT_ABSTAIN, AbstainReason.INSUFFICIENT_TEXT), qualifyAndObserve(d) { d.text(rawText = "Wow so true") }.second.await())
        val e = makePipeline()
        e.ocr.quality = 0.2
        assertEquals(AutomaticOutcome.Skipped(AutomaticSkipReason.PREFLIGHT_ABSTAIN, AbstainReason.LOW_EXTRACTION_QUALITY), qualifyAndObserve(e) { e.frame() }.second.await())
        assertTrue(d.transport.quick.isEmpty() && e.transport.quick.isEmpty())

        val f = makePipeline()
        f.transport.autoRisk = lowRisk()
        qualifyAndObserve(f) { f.text(itemKey = "fake-item-a") }.second.await()
        assertEquals(AutomaticOutcome.Skipped(AutomaticSkipReason.DUPLICATE), qualifyAndObserve(f) { f.text(itemKey = "fake-item-b") }.second.await())
        assertEquals(1, f.transport.quick.size)
    }

    @Test
    fun budgetExhaustedBlocksBeforeOcrAndBadIdsNeverSend() = runTest {
        val p = makePipeline(config = ScanCoordinatorConfig(budget = BudgetConfig(maxRequestsPerDay = 0, maxUsdPerDay = null)))
        assertEquals(AutomaticOutcome.Skipped(AutomaticSkipReason.BUDGET_EXHAUSTED), qualifyAndObserve(p) { p.frame() }.second.await())
        assertEquals(0, p.ocr.calls)

        val q = makePipeline(ids = { "bad id!" })
        q.coordinator.observeAutomatic(q.text())
        q.clock.advance(1500)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.ENVELOPE_INVALID), q.coordinator.observeAutomatic(q.text()))
        assertTrue(q.transport.quick.isEmpty())
    }

    @Test
    fun networkFailureIsQuietThenBacksOff() = runTest {
        val p = makePipeline()
        p.transport.failAll = true
        assertEquals(AutomaticOutcome.Failed(AutomaticFailureReason.NETWORK_ERROR), qualifyAndObserve(p) { p.text() }.second.await())
        assertTrue(p.notifier.alerts.isEmpty())
        assertTrue(p.history.rows.isEmpty())
        p.clock.advance(100)
        assertEquals(AutomaticOutcome.Skipped(AutomaticSkipReason.BACKOFF), p.coordinator.observeAutomatic(p.text()))
        assertEquals(1, p.transport.quick.size)
    }

    @Test
    fun timeoutAbortsTheRequestQuietly() = runTest {
        val p = makePipeline(config = ScanCoordinatorConfig(networkTimeoutMs = 3000))
        val (_, second) = qualifyAndObserve(p) { p.text() }
        p.clock.advance(3000)
        p.timers.runDue()
        assertEquals(AutomaticOutcome.Failed(AutomaticFailureReason.TIMEOUT), second.await())
        runCurrent()
        assertTrue(p.transport.quick[0].aborted)
        assertTrue(p.notifier.alerts.isEmpty())
        // The relay's own timeout is reported the same way.
        val q = makePipeline()
        q.transport.failTimeout = true
        assertEquals(AutomaticOutcome.Failed(AutomaticFailureReason.TIMEOUT), qualifyAndObserve(q) { q.text() }.second.await())
    }

    @Test
    fun invalidResponsesAreTreatedAsUnavailable() = runTest {
        val p = makePipeline()
        val (_, second) = qualifyAndObserve(p) { p.text() }
        p.transport.resolveQuick(0, scamRisk()) { it.copy(clientRequestId = "someone-elses-id") }
        assertEquals(AutomaticOutcome.Failed(AutomaticFailureReason.INVALID_RESPONSE), second.await())
        val q = makePipeline()
        val (_, s2) = qualifyAndObserve(q) { q.text() }
        q.transport.resolveQuick(0, scamRisk()) { it.copy(captureSessionId = FAKE_SESSION_ID_B) }
        assertEquals(AutomaticOutcome.Failed(AutomaticFailureReason.INVALID_RESPONSE), s2.await())
        val r = makePipeline()
        val (_, s3) = qualifyAndObserve(r) { r.text() }
        r.transport.resolveQuick(0, scamRisk().copy(reasons = emptyList())) // reasons misaligned: contract-invalid
        assertEquals(AutomaticOutcome.Failed(AutomaticFailureReason.INVALID_RESPONSE), s3.await())
        assertTrue(p.notifier.alerts.isEmpty() && q.notifier.alerts.isEmpty() && r.notifier.alerts.isEmpty())
    }

    @Test
    fun belowThresholdAbstainedAndAlertsOffNeverNotify() = runTest {
        val p = makePipeline()
        val a = qualifyAndObserve(p) { p.text(itemKey = "fake-item-a") }.second
        p.transport.resolveQuick(0, lowRisk(79))
        assertEquals(AlertDecisionReason.BELOW_THRESHOLD, a.await().completed().reason)
        val b = qualifyAndObserve(p) { p.text(itemKey = "fake-item-b", rawText = OTHER_SCAM_TEXT) }.second
        p.transport.resolveQuick(1, abstainedRisk())
        assertEquals(AlertDecisionReason.ABSTAINED, b.await().completed().reason)
        p.harness.dispatch(ProtectionEvent.AutomaticAlertsSet(false))
        val c = qualifyAndObserve(p) { p.text(itemKey = "fake-item-c", rawText = "$SCAM_TEXT Again.") }.second
        p.transport.resolveQuick(2, scamRisk())
        assertEquals(AlertDecisionReason.AUTO_ALERT_NOT_PERMITTED, c.await().completed().reason)
        assertTrue(p.notifier.alerts.isEmpty())
    }

    @Test
    fun thresholdIsReadAtAlertTimeAndEqualNotifies() = runTest {
        val p = makePipeline()
        val (_, second) = qualifyAndObserve(p) { p.text() }
        p.harness.dispatch(ProtectionEvent.AlertThresholdSet(60))
        p.transport.resolveQuick(0, lowRisk(60))
        assertTrue(second.await().completed().notified)
        assertEquals("Potentially misleading claim · Suspicion 60/100 · Not fact-checked", p.notifier.alerts[0].title)
    }

    @Test
    fun rateLimitedAndAlreadyWarned() = runTest {
        val p = makePipeline()
        p.transport.autoRisk = scamRisk()
        assertEquals(AlertDecisionReason.NOTIFY, qualifyAndObserve(p) { p.text(itemKey = "fake-item-a") }.second.await().completed().reason)
        assertEquals(AlertDecisionReason.RATE_LIMITED, qualifyAndObserve(p) { p.text(itemKey = "fake-item-b", rawText = OTHER_SCAM_TEXT) }.second.await().completed().reason)
        assertEquals(1, p.notifier.alerts.size)

        val q = makePipeline(config = ScanCoordinatorConfig(scanDedupe = CacheConfig(1000, 16), alertThrottle = DEFAULT_ALERT_THROTTLE.copy(minIntervalMs = 0)))
        q.transport.autoRisk = scamRisk()
        assertEquals(AlertDecisionReason.NOTIFY, qualifyAndObserve(q) { q.text(itemKey = "fake-item-a") }.second.await().completed().reason)
        q.clock.advance(2000)
        assertEquals(AlertDecisionReason.ALREADY_WARNED, qualifyAndObserve(q) { q.text(itemKey = "fake-item-b") }.second.await().completed().reason)
        assertEquals(2, q.transport.quick.size)
        assertEquals(1, q.notifier.alerts.size)
    }

    @Test
    fun aFailingNotifierIsCountedAndNotChargedToTheLimiter() = runTest {
        val p = makePipeline()
        p.notifier.fail = true
        p.transport.autoRisk = scamRisk()
        val out = qualifyAndObserve(p) { p.text() }.second.await().completed()
        assertFalse(out.notified)
        assertEquals(1L, p.telemetry.total("alert_dispatch_failed"))
        assertEquals(0L, p.telemetry.total("alert_notify"))
    }

    @Test
    fun historyPolicySettledAndNone() = runTest {
        val p = makePipeline(config = ScanCoordinatorConfig(history = HistoryPolicyConfig(AutomaticHistoryPolicy.SETTLED, true)))
        p.transport.autoRisk = lowRisk(30)
        qualifyAndObserve(p) { p.text() }.second.await()
        assertEquals(30, p.history.rows.single().suspicionScore)
        assertNull(p.history.rows.single().alertKind)
        p.coordinator.setHistoryPolicy(recordAutomatic = AutomaticHistoryPolicy.NONE)
        p.transport.autoRisk = scamRisk()
        qualifyAndObserve(p) { p.text(itemKey = "fake-item-b", rawText = OTHER_SCAM_TEXT) }.second.await()
        assertEquals(1, p.notifier.alerts.size)
        assertEquals(1, p.history.rows.size)
    }

    @Test
    fun recordingModeAppChangeInvalidatesAndKeepsVerifiedLabels() = runTest {
        val p = makePipeline()
        p.transport.autoRisk = scamRisk()
        val out = qualifyAndObserve(p) { p.text(appIdVerified = SOCIAL_APP) }.second.await().completed()
        assertTrue(out.notified)
        assertEquals("android:$SOCIAL_APP", p.history.rows[0].sourceLabel)
        assertEquals(SOCIAL_APP, p.transport.quick[0].request.envelope.appId)
        // A different verified package resets eligibility (dwell restarts).
        assertEquals(AutomaticDropReason.NOT_ELIGIBLE, (p.coordinator.observeAutomatic(p.text(appIdVerified = NEWS_APP, itemKey = "fake-item-n")) as AutomaticOutcome.Dropped).reason)
        assertEquals(1L, p.telemetry.total("app_change_invalidations"))
    }

    @Test
    fun aStaleTextReadIsInvalidatedNotCompletedAndTheItemIsRetried() = runTest {
        // The platform reports that the screen is no longer the item that qualified (the app scrolled or
        // showed another screen between the sample and the read): nothing was read, nothing is sent, the item is not done.
        val p = makePipeline()
        p.transport.autoRisk = scamRisk()
        var reads = 0
        val stale = object : TextSupplier {
            override fun read(): String? = error("the coordinator calls readItem")

            override fun readItem(): TextRead {
                reads++
                return TextRead.Stale
            }
        }
        p.coordinator.observeAutomatic(p.text(supplier = stale))
        p.clock.advance(1500)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.INVALIDATED), p.coordinator.observeAutomatic(p.text(supplier = stale)))
        assertEquals(1, reads)
        assertTrue(p.transport.quick.isEmpty())
        // The same item, readable now, is retried (not ALREADY_PROCESSED) and scanned.
        p.clock.advance(300)
        assertTrue(p.coordinator.observeAutomatic(p.text()) is AutomaticOutcome.Completed)
        assertEquals(1, p.transport.quick.size)
        // A supplier without readItem (captions, older fakes) still reads through read().
        val q = makePipeline()
        val counting = CountingText(SCAM_TEXT)
        q.transport.autoRisk = scamRisk()
        qualifyAndObserve(q) { q.text(supplier = counting) }.second.await()
        assertEquals(1, counting.reads)
        assertEquals(1, q.transport.quick.size)
    }
}

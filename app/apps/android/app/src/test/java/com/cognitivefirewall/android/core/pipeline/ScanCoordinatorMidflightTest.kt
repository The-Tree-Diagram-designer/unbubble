package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.OsSessionEndCause
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.RejectionReason
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.StartTrigger
import com.cognitivefirewall.android.core.policy.AlertDecisionReason
import com.cognitivefirewall.android.core.policy.PendingSettleReason
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of packages/risk-core/src/pipeline/midflight.test.ts: no stale alerts. Anything that narrows permission or
 * changes the content while a quick scan is in flight aborts it, and a late response can never notify.
 * Fakes only; the real protection reducer produces the effects.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanCoordinatorMidflightTest {
    private suspend fun TestScope.inFlight(p: TestPipeline): Deferred<AutomaticOutcome> {
        val (_, second) = qualifyAndObserve(p) { p.text() }
        assertEquals(1, p.transport.quick.size)
        assertEquals(1, p.coordinator.pendingRequests)
        return second
    }

    private fun TestScope.expectNoAlertAfterLateResponse(p: TestPipeline) {
        // The transport ignores the abort and answers anyway: still nothing may surface.
        p.transport.resolveQuick(0, scamRisk(99))
        runCurrent()
        assertTrue(p.notifier.alerts.isEmpty())
        assertTrue(p.history.rows.isEmpty())
        assertEquals(0, p.coordinator.pendingRequests)
    }

    @Test
    fun everyNarrowingEventAbortsTheRequestAndNoLateAlertSurfaces() = runTest {
        val events = listOf(
            ProtectionEvent.StopRequested(ActionSource.USER_IN_APP),
            ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL),
            ProtectionEvent.PauseRequested(ActionSource.NOTIFICATION_ACTION),
            ProtectionEvent.ScreenChanged(interactive = false, locked = true),
            ProtectionEvent.AutoScanSet(false),
            ProtectionEvent.OsSessionEnded(OsSessionEndCause.PERMISSION_REVOKED),
            ProtectionEvent.DisclosureRevoked,
        )
        for (event in events) {
            val p = makePipeline()
            val pending = inFlight(p)
            p.harness.dispatch(event)
            runCurrent()
            assertTrue("$event aborts", p.transport.quick[0].aborted)
            assertEquals(AutomaticOutcome.Aborted, pending.await())
            expectNoAlertAfterLateResponse(p)
        }
    }

    @Test
    fun indicatorsFollowTheEffectsAndTheLocalLatch() = runTest {
        val p = makePipeline()
        assertEquals(IndicatorState(recording = true, analyzing = true), p.coordinator.indicators)
        p.harness.dispatch(ProtectionEvent.AutoScanSet(false))
        assertEquals(IndicatorState(recording = true, analyzing = false), p.coordinator.indicators)
        p.harness.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
        assertEquals(IndicatorState(recording = false, analyzing = false), p.coordinator.indicators)

        val q = makePipeline()
        val t = q.harness.dispatch(ProtectionEvent.OsConsentGranted(FAKE_SESSION_ID_B, SessionAuthorization.ANDROID_MEDIA_PROJECTION))
        assertEquals(RejectionReason.INVALID_TRANSITION, t.rejected)
        assertEquals(IndicatorState(recording = true, analyzing = false), q.coordinator.indicators)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.NOT_AUTHORIZED), qualifyAndObserve(q) { q.text() }.second.await())
        assertTrue(q.transport.quick.isEmpty())
    }

    @Test
    fun afterStopAndANewSessionTheSameContentIsAnalyzedAgain() = runTest {
        val p = makePipeline()
        p.transport.autoRisk = scamRisk()
        qualifyAndObserve(p) { p.text() }.second.await()
        p.harness.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
        p.harness.dispatch(ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION, SessionAuthorization.ANDROID_MEDIA_PROJECTION))
        p.harness.dispatch(ProtectionEvent.OsConsentGranted(FAKE_SESSION_ID_B, SessionAuthorization.ANDROID_MEDIA_PROJECTION))
        p.clock.advance(60_000)
        qualifyAndObserve(p) { p.text() }.second.await()
        assertEquals(2, p.transport.quick.size)
        assertEquals(FAKE_SESSION_ID_B, p.transport.quick[1].request.envelope.captureSessionId)
    }

    @Test
    fun platformLagIsCaughtByThePreAlertRecheck() = runTest {
        val p = makePipeline()
        val pending = inFlight(p)
        p.harness.deferEffects = true
        p.harness.dispatch(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        p.transport.resolveQuick(0, scamRisk())
        assertEquals(AutomaticOutcome.Stale(PendingSettleReason.STALE_EPOCH), pending.await())
        assertTrue(p.notifier.alerts.isEmpty())

        val q = makePipeline()
        val pq = inFlight(q)
        q.harness.dispatch(ProtectionEvent.AutomaticAlertsSet(false))
        q.transport.resolveQuick(0, scamRisk())
        val out = pq.await() as AutomaticOutcome.Completed
        assertEquals(AlertDecisionReason.AUTO_ALERT_NOT_PERMITTED, out.reason)
        assertTrue(q.notifier.alerts.isEmpty())
    }

    @Test
    fun aStrayGrantLatchesThePipelineClosed() = runTest {
        val p = makePipeline()
        val pending = inFlight(p)
        val t = p.harness.dispatch(ProtectionEvent.OsConsentGranted(FAKE_SESSION_ID_B, SessionAuthorization.ANDROID_MEDIA_PROJECTION))
        assertEquals(RejectionReason.INVALID_TRANSITION, t.rejected)
        assertEquals(AutomaticOutcome.Aborted, pending.await())
        p.clock.advance(100)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.NOT_AUTHORIZED), p.coordinator.observeAutomatic(p.text(itemKey = "fake-item-z")))
    }

    @Test
    fun contentChangesMidFlight() = runTest {
        // A different item replaces the visible one.
        val a = makePipeline()
        val pa = inFlight(a)
        a.clock.advance(200)
        a.coordinator.observeAutomatic(a.text(itemKey = "fake-item-next", rawText = OTHER_SCAM_TEXT))
        runCurrent()
        assertTrue(a.transport.quick[0].aborted)
        assertEquals(AutomaticOutcome.Aborted, pa.await())
        expectNoAlertAfterLateResponse(a)

        // The item scrolls mostly off screen.
        val b = makePipeline()
        val pb = inFlight(b)
        b.clock.advance(200)
        b.coordinator.observeAutomatic(b.text(visibleFraction = 0.2))
        assertEquals(AutomaticOutcome.Aborted, pb.await())

        // No fresh observation for longer than the content age: not shown.
        val c = makePipeline()
        val pc = inFlight(c)
        c.clock.advance(5000)
        c.transport.resolveQuick(0, scamRisk())
        val out = pc.await() as AutomaticOutcome.Completed
        assertEquals(AlertDecisionReason.CONTENT_NOT_VISIBLE, out.reason)
        assertTrue(c.notifier.alerts.isEmpty())
    }

    @Test
    fun reObservingKeepsTheItemCurrentAndAnAbortedItemIsRetried() = runTest {
        val p = makePipeline()
        val pending = inFlight(p)
        p.clock.advance(1000)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.ALREADY_PROCESSED), p.coordinator.observeAutomatic(p.text()))
        p.clock.advance(1000)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.ALREADY_PROCESSED), p.coordinator.observeAutomatic(p.text()))
        p.transport.resolveQuick(0, scamRisk())
        assertTrue((pending.await() as AutomaticOutcome.Completed).notified)
        assertEquals(1, p.transport.quick.size)

        val q = makePipeline()
        val pq = inFlight(q)
        q.clock.advance(200)
        q.coordinator.observeAutomatic(q.text(itemKey = "fake-item-next", visibleFraction = 0.1))
        pq.await()
        q.clock.advance(200)
        q.transport.autoRisk = scamRisk()
        // It met the dwell once (eligibility remembers it), so the retry needs no new dwell.
        assertEquals(AlertDecisionReason.NOTIFY, (q.coordinator.observeAutomatic(q.text()) as AutomaticOutcome.Completed).reason)
        assertEquals(2, q.transport.quick.size)
    }

    @Test
    fun ocrOutputIsDiscardedWhenProtectionNarrowsOrTheContentChangesDuringOcr() = runTest {
        val p = makePipeline()
        p.ocr.hold = true
        p.coordinator.observeAutomatic(p.frame())
        p.clock.advance(1500)
        val pending = async { p.coordinator.observeAutomatic(p.frame()) }
        runCurrent()
        assertEquals(1, p.ocr.calls)
        p.harness.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
        p.ocr.release()
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.INVALIDATED), pending.await())
        assertTrue(p.transport.quick.isEmpty())

        val q = makePipeline()
        q.ocr.hold = true
        q.coordinator.observeAutomatic(q.frame())
        q.clock.advance(1500)
        val pq = async { q.coordinator.observeAutomatic(q.frame()) }
        runCurrent()
        q.clock.advance(100)
        q.coordinator.observeAutomatic(q.frame(itemKey = "fake-frame-region-0002"))
        q.ocr.release()
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.INVALIDATED), pq.await())
        assertTrue(q.transport.quick.isEmpty())
    }

    @Test
    fun theCoordinatorReleasesEveryFrameOnEveryPath() = runTest {
        val p = makePipeline()
        val frames = List(4) { FakeFrame("fake-frame-$it") }
        p.coordinator.observeAutomatic(p.frame(frame = frames[0])) // not eligible yet
        p.clock.advance(1500)
        p.transport.autoRisk = lowRisk()
        p.coordinator.observeAutomatic(p.frame(frame = frames[1])) // OCR + send
        p.coordinator.observeAutomatic(p.frame(frame = frames[2])) // already processed
        p.harness.dispatch(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        p.coordinator.observeAutomatic(p.frame(frame = frames[3])) // not authorized
        assertEquals(listOf(1, 1, 1, 1), frames.map { it.released })
    }
}

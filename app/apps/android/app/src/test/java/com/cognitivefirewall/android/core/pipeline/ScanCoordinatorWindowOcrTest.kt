package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.ConsentProofKind
import com.cognitivefirewall.android.core.contracts.ContentCoverage
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_THRESHOLD
import com.cognitivefirewall.android.core.contracts.ExtractionMethod
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.gating.GrantAction
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.core.gating.GrantActionResult
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.applyGrantAction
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
 * Port of packages/risk-core/src/pipeline/window-ocr.test.ts: accessibility WINDOW screenshots. A frame
 * is accepted only with window provenance; the decision AND the window identity are re-checked before OCR, after
 * OCR, before the envelope, before send and at settle (five atomic currentWindow() reads in a successful run); any
 * change discards the frame / its result unseen. Fakes only (no pixels).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanCoordinatorWindowOcrTest {
    private val winId = 4242
    private val otherWin = 4243

    private class WindowState(var pkg: String, var id: Int) {
        var mode = "ok"
        var reads = 0
        var switchAt = Int.MAX_VALUE
        var switchedPkg: String? = null
        var switchedId: Int? = null
        var otherTypes: List<WindowType>? = null
    }

    private class W(val p: TestPipeline, val win: WindowState)

    private fun windowPipeline(selective: Boolean = true, allowedApps: List<String> = listOf(SOCIAL_APP), withAccessor: Boolean = true): W {
        val state = WindowState(SOCIAL_APP, winId)
        val holder = arrayOfNulls<TestPipeline>(1)
        val read: () -> ForegroundWindow? = {
            val p = holder[0]!!
            state.reads++
            when (state.mode) {
                "throw" -> throw IllegalStateException("fake getWindows failure")
                "null" -> null
                "malformed" -> ForegroundWindow(windowFor(p.clock, state.pkg), -1)
                else -> {
                    val switched = state.reads >= state.switchAt
                    val pkg = if (switched) state.switchedPkg ?: state.pkg else state.pkg
                    val id = if (switched) state.switchedId ?: state.id else state.id
                    ForegroundWindow(windowFor(p.clock, pkg, otherWindowTypes = state.otherTypes), id)
                }
            }
        }
        val p = makePipeline(selective = selective, authorization = SessionAuthorization.ANDROID_ACCESSIBILITY, allowedApps = allowedApps, currentWindow = if (withAccessor) read else null)
        holder[0] = p
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, p.harness.snapshot.session.authorization)
        return W(p, state)
    }

    private fun W.shot(pkg: String = SOCIAL_APP, windowId: Int? = winId, appIdVerified: String? = pkg, withWindowInfo: Boolean = true, frame: FrameHandle = FakeFrame(), kind: ObservationKind = ObservationKind.OCR_FRAME) =
        p.frame(appIdVerified = appIdVerified, windowInfo = if (withWindowInfo) windowFor(p.clock, pkg) else null, windowId = windowId, frame = frame, kind = kind)

    private suspend fun TestScope.dwellAndShoot(w: W, make: () -> AutomaticObservation = { w.shot() }): Deferred<AutomaticOutcome> {
        assertEquals(AutomaticDropReason.NOT_ELIGIBLE, (w.p.coordinator.observeAutomatic(make()) as AutomaticOutcome.Dropped).reason)
        assertEquals(0, w.win.reads)
        w.p.clock.advance(1500)
        val pending = async { w.p.coordinator.observeAutomatic(make()) }
        runCurrent()
        return pending
    }

    @Test
    fun anAllowedWindowIsOcrdOnceAndSentWithTheVerifiedAppId() = runTest {
        val w = windowPipeline()
        val pending = dwellAndShoot(w)
        assertEquals(1, w.p.ocr.calls)
        val env = w.p.transport.quick.single().request.envelope
        assertEquals(ContentSource.ANDROID_OCR, env.source)
        assertEquals(SOCIAL_APP, env.appId)
        assertEquals(ContentCoverage.PARTIAL_OCR, env.contentCoverage)
        assertEquals(ConsentProofKind.ANDROID_APP_ALLOWLIST, env.consentProof.kind)
        assertEquals(ExtractionMethod.OCR, env.extraction.method)
        assertTrue(env.text.contains("[PHONE]"))
        w.p.transport.resolveQuick(0, scamRisk())
        val out = pending.await() as AutomaticOutcome.Completed
        assertEquals(AlertDecisionReason.NOTIFY, out.reason)
        assertEquals("android:$SOCIAL_APP", w.p.history.rows[0].sourceLabel)
        assertEquals(0L, w.p.telemetry.total("window_ocr_discarded"))
        // Exactly five atomic window reads: before OCR, after OCR, before the envelope, before send, at settle.
        assertEquals(5, w.win.reads)
    }

    @Test
    fun allAppsExceptSensitiveUsesGlobalCaptureProofWithTheVerifiedAppId() = runTest {
        val w = windowPipeline(selective = false, allowedApps = emptyList())
        val pending = dwellAndShoot(w)
        val env = w.p.transport.quick.single().request.envelope
        assertEquals(SOCIAL_APP, env.appId)
        assertEquals(ConsentProofKind.GLOBAL_CAPTURE, env.consentProof.kind)
        w.p.transport.resolveQuick(0, nudgeV2Risk(DEFAULT_NUDGE_THRESHOLD))
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, (pending.await() as AutomaticOutcome.Completed).shownTier)
    }

    @Test
    fun framesWithoutProvenanceAreRefusedBeforeAnything() = runTest {
        val cases: List<Pair<Boolean, (W) -> AutomaticObservation>> = listOf(
            true to { w -> w.shot(windowId = null) },
            true to { w -> w.shot(appIdVerified = null) },
            false to { w -> w.shot(kind = ObservationKind.CAPTION_FRAGMENT) },
        )
        for ((counted, make) in cases) {
            val w = windowPipeline()
            repeat(4) {
                assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.SOURCE_NOT_PERMITTED), w.p.coordinator.observeAutomatic(make(w)))
                w.p.clock.advance(800)
            }
            assertEquals(0, w.p.ocr.calls)
            assertEquals(0, w.win.reads)
            assertEquals(if (counted) 4L else 0L, w.p.telemetry.total("window_ocr_unverified"))
        }
        val noAccessor = windowPipeline(withAccessor = false)
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.SOURCE_NOT_PERMITTED), noAccessor.p.coordinator.observeAutomatic(noAccessor.shot()))
        assertEquals(1L, noAccessor.p.telemetry.total("window_ocr_unverified"))
    }

    @Test
    fun theCaptureTimeDecisionMustBeScan() = runTest {
        val cases: List<(W) -> AutomaticObservation> = listOf(
            { w -> w.shot(pkg = BANK_APP) },
            { w -> w.shot(pkg = NEWS_APP) },
            { w -> w.shot(appIdVerified = BANK_APP) },
            { w -> w.p.frame(appIdVerified = SOCIAL_APP, windowInfo = windowFor(w.p.clock, SOCIAL_APP, verified = false), windowId = winId) },
            { w -> w.p.frame(appIdVerified = SOCIAL_APP, windowInfo = windowFor(w.p.clock, SOCIAL_APP, otherWindowTypes = listOf(WindowType.INPUT_METHOD)), windowId = winId) },
            { w -> w.p.frame(appIdVerified = SOCIAL_APP, windowInfo = windowFor(w.p.clock, SOCIAL_APP, multiWindow = true, otherVisiblePackages = listOf(BANK_APP)), windowId = winId) },
            { w -> w.p.frame(appIdVerified = SOCIAL_APP, windowInfo = windowFor(w.p.clock, SOCIAL_APP, observedAt = IsoTime.formatMillis(w.p.clock.wall - 5000)), windowId = winId) },
            { w -> w.shot(withWindowInfo = false) },
        )
        for (make in cases) {
            val w = windowPipeline()
            repeat(3) {
                assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.APP_NOT_ALLOWED), w.p.coordinator.observeAutomatic(make(w)))
                w.p.clock.advance(800)
            }
            assertEquals(0, w.p.ocr.calls)
            assertTrue(w.p.transport.quick.isEmpty())
        }
    }

    @Test
    fun malformedWindowIdsAreInvalidObservations() = runTest {
        val w = windowPipeline()
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.INVALID_OBSERVATION), w.p.coordinator.observeAutomatic(w.shot(windowId = -1)))
        assertEquals(0, w.p.ocr.calls)
    }

    @Test
    fun aChangeAfterTheScreenshotIsDiscardedBeforeOcr() = runTest {
        val changes: List<(WindowState) -> Unit> = listOf(
            { it.pkg = BANK_APP },
            { it.pkg = NEWS_APP },
            { it.id = otherWin },
            { it.otherTypes = listOf(WindowType.INPUT_METHOD) },
            { it.mode = "null" },
            { it.mode = "throw" },
            { it.mode = "malformed" },
        )
        for (change in changes) {
            val w = windowPipeline(allowedApps = listOf(SOCIAL_APP, NEWS_APP))
            w.p.coordinator.observeAutomatic(w.shot())
            w.p.clock.advance(1500)
            change(w.win)
            assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.INVALIDATED), w.p.coordinator.observeAutomatic(w.shot()))
            assertEquals(0, w.p.ocr.calls)
            assertTrue(w.p.transport.quick.isEmpty())
            assertEquals(1L, w.p.telemetry.total("window_ocr_discarded"))
        }
    }

    @Test
    fun aRevokedGrantIsCaughtByTheCaptureTimeGateAndADiscardedAttemptIsRetried() = runTest {
        val w = windowPipeline()
        w.p.coordinator.observeAutomatic(w.shot())
        w.p.clock.advance(1500)
        val r = applyGrantAction(w.p.grants, GrantActionRequest(SOCIAL_APP, GrantAction.DENY, AppGrantSource.EXPLICIT_USER_ACTION), w.p.clock.iso())
        w.p.grants = (r as GrantActionResult.Ok).grants
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.APP_NOT_ALLOWED), w.p.coordinator.observeAutomatic(w.shot()))
        assertEquals(0, w.p.ocr.calls)

        val v = windowPipeline()
        v.p.coordinator.observeAutomatic(v.shot())
        v.p.clock.advance(1500)
        v.win.id = otherWin
        assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.INVALIDATED), v.p.coordinator.observeAutomatic(v.shot()))
        v.win.id = winId
        v.p.transport.autoRisk = scamRisk()
        v.p.clock.advance(300)
        assertTrue((v.p.coordinator.observeAutomatic(v.shot()) as AutomaticOutcome.Completed).notified)
        assertEquals(1, v.p.ocr.calls)
    }

    @Test
    fun aChangeDuringOcrDiscardsItsOutputUnseen() = runTest {
        val changes: List<(WindowState) -> Unit> = listOf({ it.pkg = BANK_APP }, { it.id = otherWin }, { it.mode = "throw" })
        for (change in changes) {
            val w = windowPipeline()
            w.p.ocr.hold = true
            val pending = dwellAndShoot(w)
            assertEquals(1, w.p.ocr.calls)
            change(w.win)
            w.p.ocr.release()
            assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.INVALIDATED), pending.await())
            assertTrue(w.p.transport.quick.isEmpty())
        }
    }

    @Test
    fun aSwitchAtEachLaterWindowReadNeverPresentsAnything() = runTest {
        // Reads 3 (before the envelope) and 4 (before send) drop the item; read 5 (settle) makes the result stale.
        for (switchAt in 3..5) {
            for ((pkg, id) in listOf(BANK_APP to winId, SOCIAL_APP to otherWin)) {
                val w = windowPipeline()
                w.win.switchAt = switchAt
                w.win.switchedPkg = pkg
                w.win.switchedId = id
                w.p.transport.autoRisk = null
                val pending = dwellAndShoot(w)
                if (w.p.transport.quick.isNotEmpty()) w.p.transport.resolveQuick(0, scamRisk())
                val out = pending.await()
                assertTrue("switch at read $switchAt to $pkg/$id: $out", out !is AutomaticOutcome.Completed)
                assertTrue(w.p.notifier.alerts.isEmpty())
                if (switchAt == 5) {
                    val reason = (out as AutomaticOutcome.Stale).reason
                    assertTrue(reason == PendingSettleReason.APP_CHANGED || reason == PendingSettleReason.CONTENT_NOT_VISIBLE)
                } else {
                    assertEquals(AutomaticOutcome.Dropped(AutomaticDropReason.INVALIDATED), out)
                    assertTrue(w.p.transport.quick.isEmpty())
                }
            }
        }
    }

    @Test
    fun recordingModeFramesNeverReadTheWindow() = runTest {
        val w = windowPipeline()
        val r = makePipeline() // recording mode (MediaProjection)
        r.transport.autoRisk = scamRisk()
        assertTrue((qualifyAndObserve(r) { r.frame() }.second.await() as AutomaticOutcome.Completed).notified)
        assertEquals(0, w.win.reads)
    }
}

package com.cognitivefirewall.android.platform.capture

import com.cognitivefirewall.android.app.RecordingPipeline
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.gating.CaptureScope
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.captureScopeOf
import com.cognitivefirewall.android.core.gating.decideForegroundInScope
import com.cognitivefirewall.android.core.pipeline.OcrResult
import com.cognitivefirewall.android.core.session.protectionGates
import com.cognitivefirewall.android.platform.accessibility.ForegroundObservationBuilder
import com.cognitivefirewall.android.platform.accessibility.NOW_ISO
import com.cognitivefirewall.android.platform.accessibility.WindowSample
import com.cognitivefirewall.android.platform.accessibility.WindowsSample
import com.cognitivefirewall.android.platform.accessibility.allAppsActive
import com.cognitivefirewall.android.platform.accessibility.reduceAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The LAZY window screenshot (captured only when the ScanCoordinator invokes OCR) with fakes: images are plain
 * objects, no Android, no device. Every path releases the pixels; any change between plan, capture and OCR
 * discards them unread / drops the text.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WindowShotCaptureTest {
    private class Img {
        var released = 0
    }

    private val pkg = "com.example.video"
    private val bounds = IntRect(0, 0, 1080, 2400)
    private val region = IntRect(0, 400, 1080, 1000)
    private var snapshot: ProtectionSnapshot = allAppsActive()
    private var windows = listOf(app(pkg, 7, bounds), bar(1, IntRect(0, 0, 1080, 80)))
    private var nextShot: () -> ShotOutcome<Img> = { ShotOutcome.Captured(Img()) }
    private var ocrText: String? = "Doctors HATE this one trick"
    private val shots = mutableListOf<ShotPlan>()
    private val images = mutableListOf<Img>()
    private var ocrCalls = 0
    private var beforeOcrDone: (() -> Unit)? = null
    private var afterShot: (() -> Unit)? = null
    private var generation = 0L
    private var videoRequest = false
    private var observedRequest: ShotRequest? = null
    private var mono = 100_000L
    private val pipeline = RecordingPipeline(available = true, acceptFrames = true)

    private fun app(p: String, id: Int, b: IntRect) = WindowSample(WindowType.APPLICATION, true, true, false, p, systemBar = false, windowId = id, bounds = b)

    private fun bar(id: Int, b: IntRect) = WindowSample(WindowType.SYSTEM, false, false, false, null, systemBar = true, windowId = id, bounds = b)

    private fun sample() = WindowsSample(ForegroundObservationBuilder.build(null, windows, NOW_ISO), windows, bounds)

    private fun capture(sdk: Int = 34) = WindowShotCapture(
        sdkInt = sdk,
        featureEnabled = { true },
        snapshot = { snapshot },
        gates = { protectionGates(snapshot) },
        pipelineAcceptsFrames = { pipeline.wantsFrames() },
        freshSample = ::sample,
        decide = { o: ForegroundObservation -> decideForegroundInScope(captureScopeOf(snapshot) ?: CaptureScope.SELECTIVE_APPS, o, emptyMap(), emptyList(), NOW_ISO) },
        shots = object : ShotPort<Img> {
            override fun take(plan: ShotPlan, done: (ShotOutcome<Img>) -> Unit) {
                shots += plan
                val o = nextShot()
                if (o is ShotOutcome.Captured) images += o.image
                afterShot?.invoke()
                done(o)
            }
        },
        ocr = object : OcrPort<Img> {
            override fun recognize(image: Img, request: ShotRequest, done: (OcrResult?) -> Unit) {
                observedRequest = request
                recognize(image, done)
            }

            override fun recognize(image: Img, done: (OcrResult?) -> Unit) {
                ocrCalls++
                beforeOcrDone?.invoke()
                done(ocrText?.let { OcrResult(it, 0.9) })
            }
        },
        release = { it.released++ },
        monoNowMs = { mono },
        windowGeneration = { generation },
    )

    private fun request() = ShotRequest(pkg, 7, bounds, region, snapshot.session.epoch, video = videoRequest)

    @Test
    fun videoOcrReceivesMetadataAndStillDropsResultsOnSensitiveAppSwitch() {
        videoRequest = true
        val c = capture()
        beforeOcrDone = { windows = listOf(app("com.chase.sig.android", 7, bounds)) }
        assertNull(run(c))
        assertTrue(observedRequest!!.video)
        assertEquals(CaptureStep.CHANGED_AFTER_OCR, c.lastStep)
        assertEquals(listOf(1), images.map { it.released })
    }

    private fun run(c: WindowShotCapture<Img>, released: Boolean = false): OcrResult? {
        var out: OcrResult? = null
        var calls = 0
        c.capture(request(), { released }) {
            out = it
            calls++
        }
        assertEquals("done is called exactly once", 1, calls)
        return out
    }

    @Test
    fun capturesOnlyThatWindowOcrsItAndReleasesThePixels() {
        val c = capture()
        assertEquals("Doctors HATE this one trick", run(c)?.text)
        assertEquals(CaptureStep.TEXT, c.lastStep)
        val plan = shots.single() as ShotPlan.Window
        assertEquals(7, plan.windowId)
        assertEquals(region, plan.cropInScreen)
        assertEquals(1, ocrCalls)
        assertEquals(listOf(1), images.map { it.released })
        // The OS-level rate limit (>= 1 s): a second capture right away is refused before any pixels.
        assertNull(run(c))
        assertEquals(CaptureStep.PLAN_REFUSED, c.lastStep)
        mono += 1_000
        assertEquals("Doctors HATE this one trick", run(c)?.text)
    }

    @Test
    fun aReleasedFrameOrAStaleWindowIsNeverCaptured() {
        val c = capture()
        assertNull(run(c, released = true))
        assertEquals(CaptureStep.RELEASED, c.lastStep)
        windows = listOf(app(pkg, 8, bounds)) // another window of the same app
        assertNull(run(c))
        assertEquals(CaptureStep.STALE_WINDOW, c.lastStep)
        windows = listOf(app(pkg, 7, IntRect(0, 0, 1080, 2000))) // resized
        assertNull(run(c))
        windows = listOf(app("com.chase.sig.android", 7, bounds)) // a bank now
        assertNull(run(c))
        windows = listOf(app(pkg, 7, bounds))
        snapshot = reduceAll(snapshot, ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        assertNull(run(c))
        assertEquals(CaptureStep.PRECONDITION, c.lastStep)
        assertTrue(shots.isEmpty())
        assertEquals(0, ocrCalls)
    }

    @Test
    fun aWindowEventBetweenPlanAndPixelsDiscardsTheImageUnread() {
        val c = capture()
        afterShot = { generation++ }
        assertNull(run(c))
        assertEquals(CaptureStep.CHANGED_AFTER_CAPTURE, c.lastStep)
        assertEquals(0, ocrCalls)
        assertEquals(listOf(1), images.map { it.released })
    }

    @Test
    fun aChangeDuringOcrDropsTheTextButStillReleasesThePixels() {
        val c = capture()
        beforeOcrDone = { windows = listOf(app("com.example.other", 7, bounds)) }
        assertNull(run(c))
        assertEquals(CaptureStep.CHANGED_AFTER_OCR, c.lastStep)
        assertEquals(listOf(1), images.map { it.released })
        beforeOcrDone = null
        windows = listOf(app(pkg, 7, bounds))
        ocrText = "   "
        mono += 1_000
        assertNull(run(c))
        assertEquals(CaptureStep.OCR_EMPTY, c.lastStep)
    }

    @Test
    fun secureWindowsAreRememberedAndOsBackOffIsHonoured() {
        val c = capture()
        nextShot = { ShotOutcome.Failed(ShotError.SECURE_WINDOW) }
        assertNull(run(c))
        assertEquals(CaptureStep.SHOT_FAILED, c.lastStep)
        assertTrue(c.unscannable.isUnscannable(7, pkg))
        mono += 1_000
        nextShot = { ShotOutcome.Captured(Img()) }
        assertNull(run(c))
        assertEquals(CaptureStep.PLAN_REFUSED, c.lastStep) // WINDOW_UNSCANNABLE
        val d = capture()
        nextShot = { ShotOutcome.Failed(ShotError.INTERVAL_TIME_SHORT) }
        run(d)
        assertEquals(2_000L, d.limiter.currentIntervalMs)
    }

    @Test
    fun theLazyFrameHopsToTheMainThreadAndReleaseCancelsIt() = runTest {
        val posted = mutableListOf<() -> Unit>()
        val main = object : MainScheduler {
            override fun postDelayed(delayMs: Long, token: Any, block: () -> Unit) {
                posted += block
            }

            override fun cancel(token: Any) = Unit
        }
        val c = capture()
        val frame = WindowShotFrame("f1", request(), main, c::capture)
        val pending = async { frame.recognize() }
        runCurrent()
        assertTrue(shots.isEmpty()) // nothing captured until the main thread runs it
        posted.single().invoke()
        assertEquals("Doctors HATE this one trick", pending.await()?.text)

        val released = WindowShotFrame("f2", request(), main, c::capture)
        released.release()
        mono += 1_000
        val p2 = async { released.recognize() }
        runCurrent()
        posted.last().invoke()
        assertNull(p2.await())
        assertEquals(1, shots.size)
    }
}

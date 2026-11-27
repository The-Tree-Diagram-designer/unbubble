package com.cognitivefirewall.android.platform.capture

import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.pipeline.FrameHandle
import com.cognitivefirewall.android.core.pipeline.OcrResult
import com.cognitivefirewall.android.platform.accessibility.WindowSample
import com.cognitivefirewall.android.platform.accessibility.WindowsSample
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/*
 * Accessibility window screenshot → on-device OCR, executed LAZILY ("take the screenshot only when the pipeline
 * invokes OCR, of exactly windowId"). The reading companion
 * submits an `android_ocr` observation carrying a [WindowShotFrame]; nothing is captured until the ScanCoordinator
 * (after its dwell, its gates and its first atomic window re-check) invokes OCR on it. Then, on the accessibility
 * service's main thread:
 *   1. preconditions (feature, API 34+, ACTIVE accessibility session, gates, pipeline accepting frames);
 *   2. a FRESH getWindows() sample: a `scan` decision for the same package whose active window is still the same
 *      window id with the same bounds, same protection epoch;
 *   3. WindowShotPlanner.plan (target window, secure-window memory, crop, rate limit);
 *   4. capture; right after it: no accessibility window event since the plan (an app switch, keyboard, dialog or
 *      overlay between the decision and the pixels ⇒ the image is released unread) and the step-2 checks again;
 *   5. OCR; the image is released right after OCR whatever the result; the step-2 checks again — anything changed
 *      ⇒ the text is dropped (never returned).
 * The coordinator re-checks the window again after OCR, before the envelope, before the send and at settle.
 * Generic over the platform image type so the flow is JVM-tested with fakes (production: android.graphics.Bitmap).
 */

/** Executes a [ShotPlan]: screenshot, crop to the plan, deliver exactly once on the main thread. */
interface ShotPort<I> {
    fun take(plan: ShotPlan, done: (ShotOutcome<I>) -> Unit)
}

sealed interface ShotOutcome<out I> {
    /** The CROPPED image, in memory only. Ownership passes to the capture, which releases it. */
    class Captured<I>(val image: I) : ShotOutcome<I>

    data class Failed(val error: ShotError) : ShotOutcome<Nothing>
}

/** On-device OCR (the shared PP-OCR v6-tiny engine). Delivers exactly once on the main thread; never keeps the image. */
interface OcrPort<I> {
    fun recognize(image: I, done: (OcrResult?) -> Unit)

    fun recognize(image: I, request: ShotRequest, done: (OcrResult?) -> Unit) = recognize(image, done)
}

/** Main-thread scheduling (Handler in production, immediate fake in tests). */
interface MainScheduler {
    fun postDelayed(delayMs: Long, token: Any, block: () -> Unit)

    fun cancel(token: Any)
}

/** What a lazy window frame is bound to (metadata only). */
data class ShotRequest(val packageName: String, val windowId: Int, val windowBounds: IntRect, val region: IntRect, val epoch: Long, val video: Boolean = false, val uiBounds: List<IntRect> = emptyList())

/** Why a capture produced no text (tests / diagnostics; never logged with content). */
enum class CaptureStep {
    RELEASED,
    PRECONDITION,
    STALE_WINDOW,
    PLAN_REFUSED,
    BUSY,
    SHOT_FAILED,
    CHANGED_AFTER_CAPTURE,
    OCR_EMPTY,
    CHANGED_AFTER_OCR,
    TEXT,
}

class WindowShotCapture<I>(
    private val sdkInt: Int,
    private val featureEnabled: () -> Boolean,
    private val snapshot: () -> ProtectionSnapshot,
    private val gates: () -> ProtectionGates,
    private val pipelineAcceptsFrames: () -> Boolean,
    private val freshSample: () -> WindowsSample?,
    private val decide: (ForegroundObservation) -> ForegroundDecision,
    private val shots: ShotPort<I>,
    private val ocr: OcrPort<I>,
    private val release: (I) -> Unit,
    private val monoNowMs: () -> Long,
    private val windowGeneration: () -> Long,
    val limiter: ShotRateLimiter = ShotRateLimiter(),
    val unscannable: UnscannableWindows = UnscannableWindows(),
    private val allowDisplayCrop: Boolean = WindowShotPlanner.DISPLAY_CROP_DEFAULT,
) {
    private var inFlight = false

    /** Last step (tests / diagnostics). */
    var lastStep: CaptureStep? = null
        private set

    val busy: Boolean get() = inFlight

    fun precondition(): ShotRefusal? =
        WindowShotPlanner.preconditionRefusal(sdkInt, featureEnabled(), snapshot(), gates(), pipelineAcceptsFrames(), allowDisplayCrop)

    /** MAIN THREAD. [done] is called exactly once: OCR text, or null when nothing may be returned. */
    fun capture(request: ShotRequest, released: () -> Boolean, done: (OcrResult?) -> Unit) {
        fun finish(step: CaptureStep, result: OcrResult? = null) {
            lastStep = step
            done(result)
        }
        if (released()) return finish(CaptureStep.RELEASED)
        if (precondition() != null) return finish(CaptureStep.PRECONDITION)
        val ws = freshSample() ?: return finish(CaptureStep.STALE_WINDOW)
        unscannable.retainLive(ws.windows.map { it.windowId }.toSet())
        val d = decide(ws.observation)
        val target = targetWindow(ws.windows, request.packageName)
        if (d.action != ForegroundAction.SCAN || d.appId != request.packageName || target == null || target.windowId != request.windowId ||
            target.bounds != request.windowBounds || snapshot().session.epoch != request.epoch
        ) {
            return finish(CaptureStep.STALE_WINDOW)
        }
        val plan = WindowShotPlanner.plan(
            ShotInputs(
                sdkInt = sdkInt,
                featureEnabled = featureEnabled(),
                snapshot = snapshot(),
                gates = gates(),
                pipelineAcceptsFrames = pipelineAcceptsFrames(),
                decision = d,
                // A window with unknown bounds is treated as covering everything (fail closed on 30-33).
                windows = ws.windows.map { w -> ShotWindow(w.windowId, w.type, w.packageName, w.bounds ?: WindowShotPlanner.UNKNOWN_BOUNDS) },
                targetWindowId = request.windowId,
                region = request.region,
                dwellQualified = true, // the ScanCoordinator's eligibility qualified the item before invoking OCR
                unscannable = unscannable,
                limiter = limiter,
                monoNowMs = monoNowMs(),
                allowDisplayCrop = allowDisplayCrop,
            ),
        )
        val t = target(plan) ?: return finish(CaptureStep.PLAN_REFUSED)
        if (inFlight) return finish(CaptureStep.BUSY)
        inFlight = true
        val generation = windowGeneration()
        try {
            shots.take(plan) { outcome -> onShot(outcome, t, request.epoch, generation, request, ::finish) }
        } catch (_: RuntimeException) {
            inFlight = false
            finish(CaptureStep.SHOT_FAILED)
        }
    }

    private fun onShot(outcome: ShotOutcome<I>, t: ShotTarget, epoch: Long, generation: Long, request: ShotRequest, finish: (CaptureStep, OcrResult?) -> Unit) {
        when (outcome) {
            is ShotOutcome.Failed -> {
                inFlight = false
                ShotErrorPolicy.apply(outcome.error, t.windowId, t.packageName, monoNowMs(), unscannable, limiter)
                finish(CaptureStep.SHOT_FAILED, null)
            }
            is ShotOutcome.Captured -> {
                limiter.onSuccess()
                val image = outcome.image
                val valid = try {
                    stillValid(epoch, t, capturedGeneration = generation)
                } catch (_: RuntimeException) {
                    false
                }
                if (!valid) {
                    inFlight = false
                    release(image)
                    return finish(CaptureStep.CHANGED_AFTER_CAPTURE, null)
                }
                val released = AtomicBoolean(false)
                try {
                    ocr.recognize(image, request) { result ->
                        if (released.compareAndSet(false, true)) release(image) // pixels discarded right after OCR
                        inFlight = false
                        val text = result?.takeIf { it.text.isNotBlank() } ?: return@recognize finish(CaptureStep.OCR_EMPTY, null)
                        val still = try {
                            stillValid(epoch, t, capturedGeneration = null)
                        } catch (_: RuntimeException) {
                            false
                        }
                        if (!still) finish(CaptureStep.CHANGED_AFTER_OCR, null) else finish(CaptureStep.TEXT, text)
                    }
                } catch (_: RuntimeException) {
                    if (released.compareAndSet(false, true)) release(image)
                    inFlight = false
                    finish(CaptureStep.OCR_EMPTY, null)
                }
            }
        }
    }

    /**
     * Fresh re-check: gates, epoch, a fresh `scan` for the same package whose active window is still the target with
     * the same bounds, not marked secure. With [capturedGeneration] (right after capture) also: no window event since
     * the plan, and on the display-crop path no window overlapping the crop now.
     */
    private fun stillValid(epoch: Long, t: ShotTarget, capturedGeneration: Long?): Boolean {
        if (precondition() != null) return false
        if (snapshot().session.epoch != epoch) return false
        if (capturedGeneration != null && windowGeneration() != capturedGeneration) return false
        val ws = freshSample() ?: return false
        val d = decide(ws.observation)
        if (d.action != ForegroundAction.SCAN || d.appId != t.packageName) return false
        val w = targetWindow(ws.windows, t.packageName) ?: return false
        if (w.windowId != t.windowId || w.bounds != t.windowBounds || unscannable.isUnscannable(t.windowId, t.packageName)) return false
        if (capturedGeneration != null && t.displayCrop) {
            val fresh = ws.windows.map { ShotWindow(it.windowId, it.type, it.packageName, it.bounds ?: WindowShotPlanner.UNKNOWN_BOUNDS) }
            if (WindowShotPlanner.overlapped(fresh, t.windowId, t.cropInScreen)) return false
        }
        return true
    }

    private class ShotTarget(val windowId: Int, val packageName: String, val windowBounds: IntRect, val cropInScreen: IntRect, val displayCrop: Boolean)

    private fun target(plan: ShotPlan): ShotTarget? = when (plan) {
        is ShotPlan.Window -> ShotTarget(plan.windowId, plan.packageName, plan.windowBounds, plan.cropInScreen, displayCrop = false)
        is ShotPlan.DisplayCrop -> ShotTarget(plan.windowId, plan.packageName, plan.windowBounds, plan.cropInScreen, displayCrop = true)
        is ShotPlan.Refused -> null
    }

    fun clear() {
        unscannable.clear()
    }

    companion object {
        /** The foreground app's window: the ACTIVE (else focused) application window owned by [pkg]. */
        fun targetWindow(windows: List<WindowSample>, pkg: String): WindowSample? {
            val apps = windows.filter { it.type == WindowType.APPLICATION && it.packageName == pkg }
            return apps.firstOrNull { it.active } ?: apps.firstOrNull { it.focused }
        }
    }
}

/**
 * The lazy frame of one accessibility window screenshot. Holds NO pixels: [recognize] runs the capture + OCR on the
 * main thread through [WindowShotCapture] when (and only when) the pipeline invokes OCR. [release] makes any later
 * capture a no-op. Never stored, logged or uploaded.
 */
class WindowShotFrame(
    override val frameId: String,
    val request: ShotRequest,
    private val main: MainScheduler,
    private val run: (ShotRequest, () -> Boolean, (OcrResult?) -> Unit) -> Unit,
) : FrameHandle {
    private val released = AtomicBoolean(false)

    val isReleased: Boolean get() = released.get()

    override fun release() {
        released.set(true)
    }

    /** Called by the pipeline's OCR engine (any thread); hops to the main thread for the capture. */
    suspend fun recognize(): OcrResult? = suspendCancellableCoroutine { cont ->
        val token = Any()
        cont.invokeOnCancellation { main.cancel(token) }
        main.postDelayed(0, token) {
            run(request, { released.get() || !cont.isActive }) { result -> if (cont.isActive) cont.resume(result) }
        }
    }

    override fun toString(): String = "WindowShotFrame($frameId)"
}

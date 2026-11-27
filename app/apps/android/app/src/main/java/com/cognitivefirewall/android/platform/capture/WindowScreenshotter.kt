package com.cognitivefirewall.android.platform.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.annotation.RequiresApi
import com.cognitivefirewall.android.BuildConfig
import com.cognitivefirewall.android.core.pipeline.OcrResult
import com.cognitivefirewall.android.platform.ocr.SharedOcr
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/*
 * Android glue for accessibility window screenshots. It only EXECUTES a plan from
 * WindowShotPlanner (the coordinator decided everything): API 34+ takeScreenshotOfWindow(windowId) — only
 * that window's pixels; API 30-33 takeScreenshot(DEFAULT_DISPLAY) — disabled by default
 * (WindowShotPlanner.DISPLAY_CROP_DEFAULT); when enabled, the planner already refused crops that any listed
 * window overlaps. Requires android:canTakeScreenshot="true" (accessibility_service_config.xml).
 *
 * Pixels: the screenshot callback runs on a dedicated background thread, never the main thread: the
 * HardwareBuffer is wrapped (Bitmap.wrapHardwareBuffer), copied to a software bitmap, cropped to the dwelled
 * region, and every intermediate is recycled and the buffer closed before the outcome is posted to the main
 * thread. The cropped bitmap goes to OCR (the shared PP-OCR engine, platform/ocr/SharedOcr) and is recycled by the
 * coordinator right after. A callback that arrives after an outcome was already delivered (e.g. the call
 * threw after registering) never decodes its buffer, and undeliverable pixels are recycled unread. Nothing
 * is ever written to disk, logged or uploaded. Secure (FLAG_SECURE) windows are refused by the OS
 * (ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) and remembered as unscannable. UNVERIFIED on device: buffer sizes
 * vs. window bounds, color spaces, OEM behaviour, PP-OCR latency and quality on these crops.
 */
internal class WindowScreenshotter(
    private val service: AccessibilityService,
    /** The process's one OCR engine (AppGraph.ocr); not owned here, so [close] does not close it. */
    private val ocr: SharedOcr,
    private val scope: CoroutineScope,
) : ShotPort<Bitmap>, OcrPort<Bitmap>, AutoCloseable {
    private val main = Handler(Looper.getMainLooper())

    /** A video area goes through the subtitle filter only with the subtitle build switch on; otherwise whole-image text. */
    override fun recognize(image: Bitmap, request: ShotRequest, done: (OcrResult?) -> Unit) {
        if (!request.video || !BuildConfig.SUBTITLE_OCR_ENABLED) return recognize(image, done)
        val once = OnceCallback(done)
        // Map guarded screen bounds to the cropped bitmap. Output returns to WindowShotCapture for its
        // post-OCR checks, then ScanCoordinator performs on-device redaction and sensitivity checks.
        val sx = image.width.toDouble() / request.region.width
        val sy = image.height.toDouble() / request.region.height
        val ui = request.uiBounds.mapNotNull { it.intersect(request.region) }.map {
            IntRect(((it.left - request.region.left) * sx).toInt(), ((it.top - request.region.top) * sy).toInt(),
                ((it.right - request.region.left) * sx).toInt(), ((it.bottom - request.region.top) * sy).toInt())
        }
        val job = scope.launch {
            val result = ocr.recognizeSubtitles(image, ui)
            main.post { once.deliver(result) }
        }
        // If cancelled before starting, no native worker owns the image. Once started, recognize waits
        // for inference to finish before returning, so the capture never recycles a bitmap in use.
        job.invokeOnCompletion { cause -> if (cause != null) main.post { once.deliver(null) } }
    }

    override fun close() = Unit

    override fun take(plan: ShotPlan, done: (ShotOutcome<Bitmap>) -> Unit) {
        val once = OnceCallback(done)
        try {
            when (plan) {
                is ShotPlan.Window ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) takeWindow(plan, once) else deliver(once, ShotOutcome.Failed(ShotError.OTHER))
                is ShotPlan.DisplayCrop ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) takeDisplay(plan, once) else deliver(once, ShotOutcome.Failed(ShotError.OTHER))
                is ShotPlan.Refused -> deliver(once, ShotOutcome.Failed(ShotError.OTHER))
            }
        } catch (_: RuntimeException) {
            deliver(once, ShotOutcome.Failed(ShotError.INTERNAL))
        }
    }

    /** Posts [outcome] to the main thread; pixels that can no longer be delivered are recycled unread. */
    private fun deliver(once: OnceCallback<ShotOutcome<Bitmap>>, outcome: ShotOutcome<Bitmap>) {
        val posted = main.post {
            if (!once.deliver(outcome) && outcome is ShotOutcome.Captured) outcome.image.recycle()
        }
        if (!posted && outcome is ShotOutcome.Captured) outcome.image.recycle() // looper gone: never delivered
    }

    @RequiresApi(34)
    private fun takeWindow(plan: ShotPlan.Window, once: OnceCallback<ShotOutcome<Bitmap>>) {
        service.takeScreenshotOfWindow(plan.windowId, PIXELS, callback(once) { w, h -> WindowShotPlanner.cropInBuffer(plan.cropInScreen, plan.windowBounds, w, h) })
    }

    @RequiresApi(30)
    private fun takeDisplay(plan: ShotPlan.DisplayCrop, once: OnceCallback<ShotOutcome<Bitmap>>) {
        // The display buffer depicts the whole default display in display pixels.
        service.takeScreenshot(Display.DEFAULT_DISPLAY, PIXELS, callback(once) { w, h -> WindowShotPlanner.cropInBuffer(plan.cropInScreen, IntRect(0, 0, w, h), w, h) })
    }

    /** Runs on [PIXELS] (background), never on the main thread. */
    @RequiresApi(30)
    private fun callback(once: OnceCallback<ShotOutcome<Bitmap>>, crop: (Int, Int) -> IntRect?): AccessibilityService.TakeScreenshotCallback =
        object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val buffer: HardwareBuffer = result.hardwareBuffer
                val out = try {
                    if (once.delivered) null else cropped(buffer, result, crop) // a late duplicate is never decoded
                } catch (_: RuntimeException) {
                    null
                } finally {
                    try {
                        buffer.close()
                    } catch (_: RuntimeException) {
                    }
                }
                deliver(once, if (out != null) ShotOutcome.Captured(out) else ShotOutcome.Failed(ShotError.INTERNAL))
            }

            override fun onFailure(errorCode: Int) {
                deliver(once, ShotOutcome.Failed(mapError(errorCode)))
            }
        }

    @RequiresApi(30)
    private fun cropped(buffer: HardwareBuffer, result: AccessibilityService.ScreenshotResult, crop: (Int, Int) -> IntRect?): Bitmap? {
        val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return null
        val copy: Bitmap? = try {
            hw.copy(Bitmap.Config.ARGB_8888, false)
        } finally {
            hw.recycle()
        }
        val soft = copy ?: return null
        val r = crop(soft.width, soft.height)
        if (r == null) {
            soft.recycle()
            return null
        }
        return try {
            val c = Bitmap.createBitmap(soft, r.left, r.top, r.width, r.height)
            if (c !== soft) soft.recycle()
            c
        } catch (e: RuntimeException) {
            soft.recycle()
            null
        }
    }

    /** Whole-image OCR off the main thread (the engine's inference thread); the result is posted to the main thread. */
    override fun recognize(image: Bitmap, done: (OcrResult?) -> Unit) {
        val once = OnceCallback(done)
        val job = scope.launch {
            val result = try {
                ocr.recognizeBitmap(image)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
            main.post { once.deliver(result) }
        }
        // Cancelled before or while running: still deliver (null) so the coordinator releases the pixels.
        job.invokeOnCompletion { main.post { once.deliver(null) } }
    }

    /** Delivers at most one value; later values are reported as not delivered. */
    private class OnceCallback<T>(private val target: (T) -> Unit) {
        private val called = AtomicBoolean(false)

        val delivered: Boolean get() = called.get()

        fun deliver(value: T): Boolean {
            if (!called.compareAndSet(false, true)) return false
            target(value)
            return true
        }
    }

    companion object {
        /** One background thread for screenshot callbacks (HardwareBuffer → cropped software bitmap). */
        private val PIXELS: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "cf-window-shot").apply { isDaemon = true } }

        /** AccessibilityService.ERROR_TAKE_SCREENSHOT_* (constants inlined at compile time). */
        fun mapError(code: Int): ShotError = when (code) {
            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> ShotError.SECURE_WINDOW
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> ShotError.INTERVAL_TIME_SHORT
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> ShotError.INVALID_WINDOW
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> ShotError.INVALID_DISPLAY
            AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> ShotError.NO_ACCESSIBILITY_ACCESS
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> ShotError.INTERNAL
            else -> ShotError.OTHER
        }
    }
}

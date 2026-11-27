package com.cognitivefirewall.android.platform.ocr

import android.content.Context
import android.graphics.Bitmap
import com.cognitivefirewall.android.core.pipeline.FrameHandle
import com.cognitivefirewall.android.core.pipeline.OcrEngine
import com.cognitivefirewall.android.core.pipeline.OcrResult
import com.cognitivefirewall.android.platform.capture.BitmapFrame
import com.cognitivefirewall.android.platform.capture.IntRect
import com.cognitivefirewall.android.platform.capture.WindowShotFrame
import com.cognitivefirewall.android.platform.subtitle.Engine
import com.cognitivefirewall.android.platform.subtitle.OcrLine
import com.cognitivefirewall.android.platform.subtitle.PpOcrEngine
import com.cognitivefirewall.android.platform.subtitle.SubtitleBlocks
import com.cognitivefirewall.android.platform.subtitle.SubtitleLineFilter
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * The app's ONE on-device OCR engine: PP-OCR v6-tiny (bundled detection + recognition models) on ONNX
 * Runtime, CPU only, ORT telemetry off. Shared by every OCR path: accessibility window screenshots (WindowScreenshotter),
 * screen-recording frames (the ScanCoordinator through AppGraph), the manual image (AndroidImageTextExtractor) and the video
 * subtitle collector (ContinuousSubtitleCapture). Nothing loads until the first request; the models are freed after
 * [IDLE_UNLOAD_MS] without work and when the accessibility service disconnects ([unload]). When the engine is unavailable
 * (no ARM native library on this CPU, a model that fails to load) every path reports "OCR unavailable" (null / failure) and
 * the callers take no screenshot or frame for OCR ([available]); nothing throws. Pixels and text stay in memory only; nothing
 * is logged, stored or sent.
 */
internal class SharedOcr(private val context: Context) : OcrEngine, AutoCloseable {
    private val runtime: Boolean by lazy {
        try {
            Class.forName("ai.onnxruntime.OrtEnvironment", false, context.classLoader)
            true
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    private val holder = OcrEngineHolder(
        runtimePresent = { runtime },
        factory = { PpOcrEngine(Engine.V6_TINY, BundledOcrModels.prepare(context), Executor { it.run() }) },
        idleMs = IDLE_UNLOAD_MS,
        timer = IDLE_TIMER,
    )

    /** False when OCR cannot run here (then no screenshot or recording frame is taken for OCR). Never loads anything. */
    val available: Boolean get() = holder.available

    /** True while the models are loaded (diagnostics). */
    val loaded: Boolean get() = holder.loaded

    /** Subtitle lines (strict contract) for the continuous collector; [done] runs on the inference thread. */
    fun recognizeLines(bitmap: Bitmap, done: (Result<List<OcrLine>>) -> Unit) = holder.recognize(bitmap, wholeImage = false, done)

    /** Whole-image text in reading order; null when OCR is unavailable or failed. The caller owns [bitmap]. */
    suspend fun recognizeBitmap(bitmap: Bitmap): OcrResult? {
        val lines = lines(bitmap, wholeImage = true) ?: return null
        return OcrResult(OcrText.assemble(lines), OcrText.quality(lines))
    }

    /** A video area of a window screenshot: subtitle lines only (UI text and stray lines filtered), else null. */
    suspend fun recognizeSubtitles(bitmap: Bitmap, ui: List<IntRect>): OcrResult? {
        val lines = lines(bitmap, wholeImage = false) ?: return null
        val video = IntRect(0, 0, bitmap.width, bitmap.height)
        val kept = SubtitleBlocks.merge(SubtitleLineFilter.keep(lines, video, ui))
        return if (kept.isEmpty()) null else OcrResult(kept.joinToString("\n") { it.text }, kept.map { it.confidence.toDouble() }.average())
    }

    /**
     * The pipeline's port (ScanCoordinator step 4, manual image): a window-screenshot frame captures now and is recognized by
     * its own capture flow (WindowScreenshotter); a recording or manual frame is recognized here.
     */
    override suspend fun recognize(frame: FrameHandle): OcrResult? = when (frame) {
        is WindowShotFrame -> frame.recognize()
        is BitmapFrame -> frame.bitmap?.let { recognizeBitmap(it) }
        else -> null
    }

    /** Waits for native inference even on cancellation: the caller recycles the bitmap only after this returns. */
    private suspend fun lines(bitmap: Bitmap, wholeImage: Boolean): List<OcrLine>? = withContext(Dispatchers.Default + NonCancellable) {
        if (!available || bitmap.isRecycled) return@withContext null
        suspendCancellableCoroutine { continuation ->
            holder.recognize(bitmap, wholeImage) { continuation.resume(it.getOrNull()) }
        }
    }

    /** Frees the models now (inference in flight finishes first); the next request loads them again. */
    fun unload() = holder.unload()

    override fun close() = holder.close()

    companion object {
        /** Models are freed after this long without OCR work (a continuous 1 s subtitle stream keeps them loaded). */
        const val IDLE_UNLOAD_MS: Long = 60_000

        private val IDLE_TIMER: IdleTimer by lazy {
            val pool = ScheduledThreadPoolExecutor(1, ThreadFactory { r -> Thread(r, "cf-ocr-idle").apply { isDaemon = true } })
            pool.removeOnCancelPolicy = true
            IdleTimer { delayMs, action ->
                val future = pool.schedule(action, delayMs, TimeUnit.MILLISECONDS)
                val cancel: () -> Unit = { future.cancel(false) }
                cancel
            }
        }
    }
}

/**
 * The bundled PP-OCR v6-tiny models (assets/subtitle-ocr, sha256 in its manifest.json), copied once per process into
 * app-private no-backup storage, because ONNX Runtime opens models by path. Copies are atomic (temp file + rename) from the
 * trusted APK assets, so an interrupted copy is never opened as a model.
 */
internal object BundledOcrModels {
    private const val DIR = "ppocr-v6-tiny"
    private val FILES = listOf("det" to "inference.onnx", "rec" to "inference.onnx", "rec" to "inference.yml")

    @Volatile private var prepared: File? = null

    @Synchronized
    fun prepare(context: Context): File {
        prepared?.let { return it }
        val noBackup = context.noBackupFilesDir
        File(noBackup, "subtitle-models-v6-tiny").deleteRecursively() // an older copy location
        val root = File(noBackup, DIR)
        for ((dir, name) in FILES) {
            val relative = "PP-OCRv6_tiny_${dir}_onnx/$name"
            val target = File(root, relative)
            target.parentFile!!.mkdirs()
            val temp = File(target.parentFile, "$name.tmp")
            context.assets.open("subtitle-ocr/$relative").use { source -> temp.outputStream().use { source.copyTo(it) } }
            check(temp.renameTo(target)) { "model copy failed" }
        }
        return root.also { prepared = it }
    }
}

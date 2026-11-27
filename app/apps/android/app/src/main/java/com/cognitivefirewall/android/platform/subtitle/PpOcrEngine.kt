package com.cognitivefirewall.android.platform.subtitle

import android.graphics.Bitmap
import com.cognitivefirewall.android.platform.capture.IntRect
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Local CPU-only OCR engine (the product's only one: platform/ocr/SharedOcr). Single inference worker per engine;
 * close is queued behind inference, so stop / switching / idle unload cannot free a native session while it is running. All
 * output coordinates refer to the caller's input bitmap.
 */
internal class PpOcrEngine(private val config: Engine, root: File, private val callback: Executor) : SubtitleOcrEngine<Bitmap> {
    private val worker = Executors.newSingleThreadExecutor { job -> Thread(job, "cf-ocr-ort").apply { priority = Thread.MIN_PRIORITY } }
    private val ort: OrtBridge
    private val recognition: OrtBridge.Session
    private val detection: OrtBridge.Session?
    private val dictionary: List<String>
    private var closed = false

    init {
        var bridge: OrtBridge? = null
        var rec: OrtBridge.Session? = null
        var det: OrtBridge.Session? = null
        try {
            fun file(kind: String, name: String): File {
                val f = File(root, "${config.model}_${kind}_onnx/$name")
                require(f.isFile && f.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "missing or invalid model file" }
                return f
            }
            dictionary = PaddleDictionary.parse(file("rec", "inference.yml").readText(Charsets.UTF_8))
            bridge = OrtBridge()
            rec = bridge.Session(file("rec", "inference.onnx").path)
            if (!config.recognitionOnly) det = bridge.Session(file("det", "inference.onnx").path)
            ort = bridge; recognition = rec; detection = det
        } catch (e: Throwable) {
            runCatching { det?.close() }; runCatching { rec?.close() }; runCatching { bridge?.close() }
            worker.shutdown()
            throw e
        }
    }

    override fun recognize(input: Bitmap, done: (Result<List<OcrLine>>) -> Unit) = run(input, strict = true, done)

    /** Whole-image text: a line wider than the recognizer's bound is skipped (never squeezed), not fatal for the image. */
    override fun recognizeAll(input: Bitmap, done: (Result<List<OcrLine>>) -> Unit) = run(input, strict = false, done)

    private fun run(input: Bitmap, strict: Boolean, done: (Result<List<OcrLine>>) -> Unit) {
        check(!closed)
        worker.execute {
            val result = runCatching {
                val boxes = if (detection == null) {
                    val px = IntArray(input.width * input.height)
                    input.getPixels(px, 0, input.width, 0, 0, input.width, input.height)
                    PpOcrGeometry.strips(px, input.width, input.height)
                } else detect(input)
                boxes.mapNotNull { box ->
                    if (!strict && box.height > 0 && ceil(48.0 * box.width / box.height) > MAX_LINE_WIDTH) return@mapNotNull null
                    val text = read(input, box)
                    text.takeIf { it.text.isNotBlank() && it.confidence >= 0.5f }?.let { OcrLine(box, it.text, it.confidence, contrast = contrast(input, box)) }
                }
            }
            callback.execute { done(result) }
        }
    }

    /** Robust local luma range; alpha is already composited by the window screenshot. */
    private fun contrast(bitmap: Bitmap, box: IntRect): Int {
        val histogram = IntArray(256)
        var n = 0
        val step = maxOf(1, box.width / 80)
        for (y in box.top until box.bottom step maxOf(1, box.height / 24)) for (x in box.left until box.right step step) {
            val p = bitmap.getPixel(x, y)
            val l = (((p ushr 16) and 255) * 299 + ((p ushr 8) and 255) * 587 + (p and 255) * 114) / 1000
            histogram[l]++; n++
        }
        fun percentile(target: Int): Int {
            var sum = 0
            for (i in histogram.indices) { sum += histogram[i]; if (sum >= target) return i }
            return 255
        }
        return percentile(maxOf(1, n * 95 / 100)) - percentile(maxOf(1, n * 5 / 100))
    }

    private fun detect(bitmap: Bitmap): List<IntRect> {
        // v6 default DetResizeForTest: limit longest side to 960, round dimensions to multiples of 32.
        // v5's resize_long=960 always rescales its longest side, including upscaling small inputs.
        val longest = maxOf(bitmap.width, bitmap.height)
        val scale = if (config.model == "PP-OCRv5_mobile" || longest > 960) 960.0 / longest else 1.0
        val w = maxOf(32, (bitmap.width * scale / 32).roundToInt() * 32)
        val h = maxOf(32, (bitmap.height * scale / 32).roundToInt() * 32)
        val resized = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val tensor = try { detection!!.run(chw(resized, w, true), longArrayOf(1, 3, h.toLong(), w.toLong())) }
        finally { if (resized !== bitmap) resized.recycle() }
        require(tensor.shape.size == 4 && tensor.shape[0] == 1L && tensor.shape[1] == 1L) { "unexpected DB output shape" }
        val mh = tensor.shape[2].toInt(); val mw = tensor.shape[3].toInt()
        val v5 = config.model == "PP-OCRv5_mobile"
        val boxes = PpOcrGeometry.boxes(tensor.data, mw, mh, if (v5) 0.3f else 0.2f,
            if (v5) 0.6f else if (config.model == "PP-OCRv6_small") 0.45f else 0.4f,
            if (v5) 1.5f else 1.4f, if (v5) 1000 else 3000)
        return boxes.map { b -> IntRect(b.left * bitmap.width / mw, b.top * bitmap.height / mh,
            minOf(bitmap.width, ceil(b.right.toDouble() * bitmap.width / mw).toInt()),
            minOf(bitmap.height, ceil(b.bottom.toDouble() * bitmap.height / mh).toInt())) }.filter { !it.isEmpty }
    }

    private fun read(bitmap: Bitmap, box: IntRect): CtcText {
        val crop = Bitmap.createBitmap(bitmap, box.left, box.top, box.width, box.height)
        try {
            val w = ceil(48.0 * box.width / box.height).toInt().coerceAtLeast(1)
            // Never silently squeeze / truncate a long line. This prototype bounds the native allocation instead.
            require(w <= MAX_LINE_WIDTH) { "recognition line exceeds $MAX_LINE_WIDTH px" }
            val padded = maxOf(320, w)
            val resized = Bitmap.createScaledBitmap(crop, w, 48, true)
            val output = try { recognition.run(chw(resized, padded, false), longArrayOf(1, 3, 48, padded.toLong())) }
            finally { if (resized !== crop && resized !== bitmap) resized.recycle() }
            require(output.shape.size == 3 && output.shape[0] == 1L) { "unexpected CTC output shape" }
            return CtcDecoder.decode(output.data, output.shape[1].toInt(), PaddleDictionary.alphabet(dictionary, output.shape[2].toInt()))
        } finally { if (crop !== bitmap) crop.recycle() }
    }

    /** Paddle input is BGR, channel-first. Detector ImageNet normalization; rec [-1,1], normalized zero right padding. */
    private fun chw(bitmap: Bitmap, paddedWidth: Int, detector: Boolean): FloatArray {
        val w = bitmap.width; val h = bitmap.height
        val px = IntArray(w * h); bitmap.getPixels(px, 0, w, 0, 0, w, h)
        val out = FloatArray(3 * h * paddedWidth)
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for (c in 0..2) for (y in 0 until h) for (x in 0 until w) {
            val v = ((px[y * w + x] ushr (c * 8)) and 255) / 255f
            out[c * h * paddedWidth + y * paddedWidth + x] = if (detector) (v - mean[c]) / std[c] else (v - 0.5f) / 0.5f
        }
        return out
    }

    private companion object {
        /** Widest recognizer input (px at height 48); bounds the native allocation. */
        const val MAX_LINE_WIDTH = 3200
    }

    override fun close() {
        if (closed) return
        closed = true
        worker.execute {
            try { detection?.close() } finally { try { recognition.close() } finally { ort.close() } }
        }
        worker.shutdown()
    }
}

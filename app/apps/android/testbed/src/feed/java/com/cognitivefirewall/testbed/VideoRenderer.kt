package com.cognitivefirewall.testbed

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Surface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** Ground truth of one screen run: what was drawn, when (SystemClock.elapsedRealtime, shared by every process). */
class GroundTruthLog(dir: File, name: String) {
    private val out = OutputStreamWriter(FileOutputStream(File(dir.apply { mkdirs() }, "$name.jsonl"), true), Charsets.UTF_8)

    @Synchronized
    fun write(o: JSONObject) {
        try {
            out.write(o.toString())
            out.write("\n")
            out.flush()
        } catch (_: java.io.IOException) {
        }
    }

    @Synchronized
    fun close() {
        try {
            out.close()
        } catch (_: java.io.IOException) {
        }
    }

    companion object {
        fun rect(l: Float, t: Float, r: Float, b: Float): JSONArray = JSONArray().put(l.toInt()).put(t.toInt()).put(r.toInt()).put(b.toInt())
    }
}

/**
 * Draws one synthetic video into a Surface (SurfaceView or TextureView) at about 15 fps (emulator CPU budget): a moving gradient, drifting
 * translucent shapes and film-grain noise (so the "video" really moves), then a headline bar, a watermark, danmaku-like
 * moving comments and the burned-in subtitles. Every text that appears or disappears is logged with the time of the
 * frame that first (no longer) showed it, in SCREEN coordinates ([originX], [originY] = the view's position).
 */
class VideoRenderer(
    private val spec: ScreenSpec,
    private val surface: Surface,
    private val width: Int,
    private val height: Int,
    private val originX: Int,
    private val originY: Int,
    private val durationMs: Long,
    /** Slow motion: the video timeline runs [slow] times slower than the wall clock (emulator comparison). */
    private val slow: Int,
    private val gt: GroundTruthLog,
    private val onDone: () -> Unit,
) : Thread("testbed-video-${spec.id}") {
    @Volatile
    private var running = true

    private val cues = VideoScripts.cues(spec, durationMs)
    private val comments = VideoScripts.danmaku(spec, durationMs)
    private val noise: Bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888).apply {
        val r = Random(spec.seed)
        val px = IntArray(192 * 192) { val v = r.nextInt(256); Color.argb(34, v, v, v) }
        setPixels(px, 0, 192, 0, 0, 192, 192)
    }
    private val noiseShader = BitmapShader(noise, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    private val noisePaint = Paint().apply { shader = noiseShader }
    private val noiseMatrix = Matrix()
    private val bgPaint = Paint()
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val subFill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = spec.fontPx.toFloat()
        typeface = Typeface.DEFAULT_BOLD
    }
    private val subStroke = TextPaint(subFill).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = spec.fontPx * 0.14f
        strokeJoin = Paint.Join.ROUND
    }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(165, 0, 0, 0) }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xFF, 0xD5, 0x4F) }
    private val headText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x2B, 0x1B, 0x10)
        textSize = 44f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val markPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 255, 255, 255)
        textSize = 30f
        setShadowLayer(3f, 1f, 1f, Color.argb(160, 0, 0, 0))
    }
    private val danFill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 40f
    }
    private val danStroke = TextPaint(danFill).apply {
        color = Color.argb(200, 0, 0, 0)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val layouts = HashMap<String, StaticLayout>()
    private var subtitleWidth = (width * (if (spec.layout == VideoLayout.LANDSCAPE) 0.70f else 0.86f)).toInt()
    private var subtitleLeft = (width - subtitleWidth) / 2f
    private val strokeLayouts = HashMap<String, StaticLayout>()
    private var shown = HashMap<String, JSONObject>()
    private var frames = 0
    private var moved = false

    /** Check every scheduled subtitle, including both V6 positions, before any timeline starts. */
    fun validateSubtitles(ui: List<android.graphics.Rect>): Boolean {
        fun coordinates(r: android.graphics.Rect) = listOf(r.left, r.top, r.right, r.bottom)
        val video = listOf(originX, originY, originX + width, originY + height)
        val overlays = ui.map { coordinates(it) }
        if (spec.layout == VideoLayout.DOUYIN) {
            val available = VideoGeometry.subtitleRight(video, overlays) - originX
            subtitleWidth = (available * 0.86f).toInt()
            subtitleLeft = (available - subtitleWidth) / 2f
        }
        val maxW = subtitleWidth
        if (maxW <= 0) return false
        layouts.clear()
        for (cue in cues) {
            val layout = StaticLayout.Builder.obtain(cue.text, 0, cue.text.length, subFill, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
            layouts[cue.id] = layout
            for (fraction in listOfNotNull(spec.subtitleBottom, spec.movedTo)) {
                val bottom = height * fraction
                val left = subtitleLeft
                val rect = android.graphics.Rect(
                    (originX + left + (0 until layout.lineCount).minOf { layout.getLineLeft(it) } - 8).toInt(),
                    (originY + bottom - layout.height - 8).toInt(),
                    (originX + left + (0 until layout.lineCount).maxOf { layout.getLineRight(it) } + 8).toInt(),
                    (originY + bottom + 8).toInt())
                val subtitle = coordinates(rect)
                val failure = VideoGeometry.subtitleFailure(video, subtitle, overlays)
                if (failure != 0) {
                    val blockedBy = overlays.indexOfFirst { VideoGeometry.overlaps(it, subtitle) }
                    gt.write(JSONObject().put("ev", "subtitle_invalid").put("t", SystemClock.elapsedRealtime())
                        .put("reason", failure).put("cue", cues.indexOf(cue)).put("bottom", fraction)
                        .put("video", JSONArray(video)).put("subtitle", JSONArray(subtitle))
                        .put("uiIndex", blockedBy).put("ui", JSONArray(overlays.getOrNull(blockedBy) ?: emptyList<Int>())))
                    return false
                }
            }
        }
        return true
    }

    fun finish() {
        running = false
        if (state == State.NEW) noise.recycle()
    }

    override fun run() {
        // ~15 fps: on the 2-vCPU emulator 30 fps rendering + composition took ~1.2 CPUs and starved the OCR under test.
        val frameMs = 66L
        val t0 = SystemClock.elapsedRealtime()
        var lastFps = t0
        var framesAtLastFps = 0
        try {
            while (running) {
                val now = SystemClock.elapsedRealtime()
                val e = (now - t0) / slow
                if (e >= durationMs) break
                val canvas = try {
                    surface.lockHardwareCanvas()
                } catch (_: RuntimeException) {
                    gt.write(JSONObject().put("ev", "invalid").put("t", SystemClock.elapsedRealtime()).put("reason", 5))
                    break
                }
                var postedOk = false
                val visible = HashMap<String, JSONObject>()
                try {
                    draw(canvas, e, visible)
                } finally {
                    try {
                        surface.unlockCanvasAndPost(canvas)
                        postedOk = true
                    } catch (_: RuntimeException) {
                        running = false
                    }
                }
                if (!postedOk) {
                    gt.write(JSONObject().put("ev", "invalid").put("t", SystemClock.elapsedRealtime()).put("reason", 5))
                    break
                }
                val posted = SystemClock.elapsedRealtime()
                if (frames == 0) gt.write(JSONObject().put("ev", "start").put("t", posted))
                frames++
                diff(visible, posted)
                if (posted - lastFps >= 10_000) {
                    gt.write(JSONObject().put("ev", "fps").put("t", posted).put("fps", (frames - framesAtLastFps) * 1000.0 / (posted - lastFps)))
                    lastFps = posted
                    framesAtLastFps = frames
                }
                val sleep = frameMs - (SystemClock.elapsedRealtime() - now)
                if (sleep > 0) sleep(sleep)
            }
        } catch (_: InterruptedException) {
        } finally {
            // The logged off/end boundary is the removal of the pixels, not merely leaving the draw loop.
            runCatching {
                val blank = surface.lockHardwareCanvas()
                blank.drawColor(Color.BLACK)
                surface.unlockCanvasAndPost(blank)
            }.onFailure { gt.write(JSONObject().put("ev", "invalid").put("t", SystemClock.elapsedRealtime()).put("reason", 5)) }
            val end = SystemClock.elapsedRealtime()
            diff(HashMap(), end)
            gt.write(JSONObject().put("ev", "end").put("t", end).put("frames", frames))
            noise.recycle()
            onDone()
        }
    }

    private fun diff(visible: Map<String, JSONObject>, t: Long) {
        for ((id, o) in visible) if (id !in shown) gt.write(JSONObject(o.toString()).put("ev", "on").put("t", t).put("id", id))
        for ((id, o) in visible) if (id in shown && o.optJSONArray("rect")?.toString() != shown[id]?.optJSONArray("rect")?.toString())
            gt.write(JSONObject(o.toString()).put("ev", "move").put("t", t).put("id", id))
        for (id in shown.keys) if (id !in visible) gt.write(JSONObject().put("ev", "off").put("t", t).put("id", id))
        shown = HashMap(visible)
    }

    private fun draw(c: Canvas, e: Long, visible: MutableMap<String, JSONObject>) {
        val w = width.toFloat()
        val h = height.toFloat()
        // Moving "video": a drifting two-tone gradient, translucent blobs and grain.
        val phase = (e % 12_000) / 12_000.0 * 2 * Math.PI
        val c1 = Color.rgb(40 + (30 * sin(phase)).toInt(), 70 + (40 * cos(phase)).toInt(), 110)
        val c2 = Color.rgb(150 + (60 * cos(phase)).toInt(), 90, 60 + (40 * sin(phase)).toInt())
        bgPaint.shader = LinearGradient(0f, (h * (0.5 + 0.5 * sin(phase))).toFloat(), w, h, c1, c2, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, bgPaint)
        for (k in 0 until 5) {
            val a = phase + k * 1.3
            blobPaint.color = Color.argb(70, 255 - k * 30, 200 - k * 20, 120 + k * 25)
            c.drawCircle((w * (0.5 + 0.4 * sin(a * (k + 1) * 0.5))).toFloat(), (h * (0.5 + 0.4 * cos(a * 0.7 + k))).toFloat(), h * 0.07f + k * 12, blobPaint)
        }
        noiseMatrix.setTranslate(((e * 37) % 192).toFloat(), ((e * 53) % 192).toFloat())
        noiseShader.setLocalMatrix(noiseMatrix)
        c.drawRect(0f, 0f, w, h, noisePaint)

        // Headline bar (news-style 花字 bar), static for long stretches.
        val head = spec.headlines.lastOrNull { e >= it.fromFraction * durationMs }
        if (head != null) {
            val cy = h * (if (spec.layout == VideoLayout.WATCH) 0.13f else 0.085f)
            val tw = headText.measureText(head.text)
            val rect = RectF(w / 2 - tw / 2 - 28, cy - 38, w / 2 + tw / 2 + 28, cy + 38)
            c.drawRoundRect(rect, 14f, 14f, headPaint)
            c.drawText(head.text, w / 2, cy + 15, headText)
            visible["h" + spec.headlines.indexOf(head)] = item("headline", head.text, rect)
        }

        // Watermark / channel name.
        val mw = markPaint.measureText(spec.watermark)
        val mx = if (spec.layout == VideoLayout.LANDSCAPE) w * 0.04f else w * 0.95f - mw
        val my = h * (if (spec.layout == VideoLayout.DOUYIN) 0.045f else 0.10f)
        c.drawText(spec.watermark, mx, my, markPaint)
        visible["wm"] = item("watermark", spec.watermark, RectF(mx, my - 30, mx + mw, my + 8))

        // Danmaku-like comments moving right to left in three lanes.
        val speed = if (spec.layout == VideoLayout.LANDSCAPE) 0.36f else 0.26f // px per ms
        val lanes = when (spec.layout) {
            VideoLayout.DOUYIN -> floatArrayOf(0.17f, 0.25f, 0.33f)
            VideoLayout.WATCH -> floatArrayOf(0.30f, 0.45f, 0.60f)
            VideoLayout.LANDSCAPE -> floatArrayOf(0.14f, 0.24f, 0.34f)
        }
        for (d in comments) {
            if (e < d.startMs) continue
            val dw = danFill.measureText(d.text)
            val x = w - (e - d.startMs) * speed
            if (x + dw < 0) continue
            val y = h * lanes[d.lane]
            c.drawText(d.text, x, y, danStroke)
            c.drawText(d.text, x, y, danFill)
            if (x < w) visible[d.id] = item("danmaku", d.text, RectF(x, y - 40, x + dw, y + 10))
        }

        // Burned-in subtitles: bottom-anchored block, wrapped and centred.
        val cue = cues.firstOrNull { e >= it.startMs && e < it.endMs }
        val change = spec.regionChangeAt
        val bottomFraction = if (change != null && e >= change * durationMs) spec.movedTo ?: spec.subtitleBottom else spec.subtitleBottom
        if (change != null && e >= change * durationMs && !moved) {
            moved = true
            gt.write(JSONObject().put("ev", "region").put("t", SystemClock.elapsedRealtime()).put("bottom", bottomFraction))
        }
        if (cue != null) {
            val maxW = subtitleWidth
            val layout = layouts.getOrPut(cue.id) {
                StaticLayout.Builder.obtain(cue.text, 0, cue.text.length, subFill, maxW).setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
            }
            val blockH = layout.height.toFloat()
            val bottom = h * bottomFraction.toFloat()
            val top = bottom - blockH
            val left = subtitleLeft
            var minL = Float.MAX_VALUE
            var maxR = 0f
            for (line in 0 until layout.lineCount) {
                minL = minOf(minL, left + layout.getLineLeft(line))
                maxR = max(maxR, left + layout.getLineRight(line))
            }
            if (spec.box) {
                val pad = spec.fontPx * 0.25f
                for (line in 0 until layout.lineCount) {
                    val r = RectF(left + layout.getLineLeft(line) - pad, top + layout.getLineTop(line) - pad * 0.4f, left + layout.getLineRight(line) + pad, top + layout.getLineBottom(line) + pad * 0.4f)
                    c.drawRoundRect(r, 8f, 8f, boxPaint)
                }
            }
            c.save()
            c.translate(left, top)
            if (!spec.box) strokeLayout(cue.id, layout).draw(c) // black outline first, then the white fill
            layout.draw(c)
            c.restore()
            visible[cue.id] = item("subtitle", cue.text, RectF(minL, top, maxR, bottom))
        }
    }

    /** The outline pass of [layout] with the stroke paint (same text, width and so the same line breaks). */
    private fun strokeLayout(id: String, layout: StaticLayout): StaticLayout = strokeLayouts.getOrPut(id) {
        StaticLayout.Builder.obtain(layout.text, 0, layout.text.length, subStroke, layout.width).setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
    }

    private fun item(kind: String, text: String, r: RectF): JSONObject =
        JSONObject().put("kind", kind).put("text", text).put("lang", spec.lang).put("rect", GroundTruthLog.rect(r.left + originX, r.top + originY, r.right + originX, r.bottom + originY))
}

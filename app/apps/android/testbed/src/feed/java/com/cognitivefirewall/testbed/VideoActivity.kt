package com.cognitivefirewall.testbed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.File

/**
 * Synthetic video screens for the subtitle-OCR prototype (debug-only testbed, never shipped; FICTIONAL text only).
 *
 *   adb shell am start -n com.cognitivefirewall.testbed/.VideoActivity --es screen V1 --es run r1 [--ei dur 100] [--ei slow 1]
 *
 * `a11y 0` leaves the video view out of the accessibility tree (a plain SurfaceView / TextureView is pruned).
 * `slow` S stretches the whole timeline S times (slow motion) for comparing a slow emulator OCR at phone-like speed; the
 * ground truth keeps wall-clock times; `dur` is video seconds (the screen stays dur × S seconds).
 *
 * V1–V6 (VideoScripts.SCREENS): a Douyin-like full-screen video with an accessible text overlay at the bottom, a
 * YouTube-like watch page (16:9 video above accessible title / channel / description), and a landscape player with an
 * accessible, changing timecode. The video is drawn frame by frame (SurfaceView or TextureView, ~30 fps): moving
 * background, headline bar, watermark, danmaku-like comments and burned-in subtitles changing every 1.5–5 s (zh / en,
 * two font sizes, with or without a background box; V6 moves the subtitles mid-video). Ground truth (every text drawn,
 * with on / off times on SystemClock.elapsedRealtime and screen rectangles, plus the accessible UI texts) goes to
 * files/gt/<run>_<screen>.jsonl (export with run-as). The screen finishes itself after `dur` seconds.
 */
class VideoActivity : Activity() {
    private lateinit var spec: ScreenSpec
    private lateinit var gt: GroundTruthLog
    private var renderer: VideoRenderer? = null
    private var durationMs = 100_000L
    private var slow = 1
    private var videoTexture: SurfaceTexture? = null
    private var textureSurface: Surface? = null
    private val main = Handler(Looper.getMainLooper())
    private var timecode: TextView? = null
    private var started = false
    private var state = 0 // 0 layout pending, 1 ready, 2 playing, 3 ended, -1 invalid
    private var invalidReason = 0
    private var video: View? = null
    private var readySurface: Surface? = null
    private var readyWidth = 0
    private var readyHeight = 0
    private var runId = ""
    private var readyAt = 0L
    private var layoutRevision = 0
    private val control = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.getStringExtra("run") != runId || intent.getStringExtra("screen") != spec.id) return
            if (intent.getStringExtra("cmd") == "play" && state == 1) {
                if (!validGeometry()) invalidate(2) else play()
            }
            val root = window.decorView
            resultData = "video state=$state w=${root.width} h=${root.height} orientation=${resources.configuration.orientation} sw=$readyWidth sh=$readyHeight readyAt=$readyAt reason=$invalidReason"
        }
    }

    private fun invalidate(reason: Int) {
        state = -1
        invalidReason = reason
        gt.write(JSONObject().put("ev", "invalid").put("t", SystemClock.elapsedRealtime()).put("reason", reason)
            .put("w", window.decorView.width).put("h", window.decorView.height).put("orientation", resources.configuration.orientation))
        stopRenderer()
    }

    private fun validGeometry(): Boolean {
        val v = video ?: return false
        val visible = Rect()
        val root = window.decorView
        val landscape = spec.layout == VideoLayout.LANDSCAPE
        return VideoGeometry.orientationMatches(landscape, resources.configuration.orientation, root.width, root.height) &&
            v.width == readyWidth && v.height == readyHeight && v.getLocalVisibleRect(visible) &&
            visible == Rect(0, 0, readyWidth, readyHeight)
    }

    private fun updatePlaybackDescription() {
        fun visit(v: View) {
            if (v is SurfaceView || v is TextureView) v.contentDescription = if (state == 2) "Video playing" else "Video paused"
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
        }
        visit(window.decorView)
    }

    private fun play() {
        started = true
        state = 2
        updatePlaybackDescription()
        renderer?.start()
        if (timecode != null) tickTimecode(SystemClock.elapsedRealtime())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        spec = VideoScripts.SCREENS[intent.getStringExtra("screen") ?: "V1"] ?: VideoScripts.SCREENS.getValue("V1")
        if (intent.getBooleanExtra("acceptance_probe", false)) spec = spec.copy(acceptanceProbe = true, danmaku = false, headlines = emptyList())
        val run = (intent.getStringExtra("run") ?: "run").filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(40).ifEmpty { "run" }
        durationMs = intent.getIntExtra("dur", 100).coerceIn(10, 900) * 1000L
        slow = intent.getIntExtra("slow", 1).coerceIn(1, 10)
        gt = GroundTruthLog(File(filesDir, "gt"), "${run}_${spec.id}")
        runId = run
        requestedOrientation = if (spec.layout == VideoLayout.LANDSCAPE) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        registerDumpReceiver(control, "com.cognitivefirewall.testbed.VIDEO_CONTROL", main)
        main.postDelayed({ if (state == 0) invalidate(1) }, 15_000)
        setContentView(
            when (spec.layout) {
                VideoLayout.DOUYIN -> douyin()
                VideoLayout.WATCH -> watch()
                VideoLayout.LANDSCAPE -> landscape()
            },
        )
        gt.write(
            JSONObject().put("ev", "screen").put("t", SystemClock.elapsedRealtime()).put("id", spec.id).put("run", run).put("lang", spec.lang)
                .put("layout", spec.layout.name).put("surface", spec.surface.name).put("font", spec.fontPx).put("box", spec.box).put("dur", durationMs).put("slow", slow),
        )
    }

    /**
     * The video view is exposed to accessibility like a player that is focusable / described (YES, no text): the app's
     * service does not request not-important views, so a plain SurfaceView / TextureView would be pruned from its tree.
     */
    private fun videoView(): View = rawVideoView().apply {
        // `--ei a11y 0`: a plain, pruned SurfaceView / TextureView (tests the video-detection heuristic).
        if (intent.getIntExtra("a11y", 1) != 0) {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = if (started && state == 2) "Video playing" else "Video paused"
        }
    }

    private fun rawVideoView(): View = when (spec.surface) {
        SurfaceKind.SURFACE_VIEW -> SurfaceView(this).apply {
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) = Unit

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = startWhenReady(this@apply, holder.surface, width, height)

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    if (!isFinishing && state in 1..2) invalidate(3) else stopRenderer()
                }
            })
        }
        SurfaceKind.TEXTURE_VIEW -> TextureView(this).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                    videoTexture = st
                    val s = Surface(st)
                    textureSurface = s
                    startWhenReady(this@apply, s, width, height)
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                    textureSurface?.let { startWhenReady(this@apply, it, width, height) }
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    if (!isFinishing && state in 1..2) invalidate(3) else stopRenderer()
                    textureSurface?.release()
                    textureSurface = null
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
            }
        }
    }

    /** Starts the timeline once, on a surface of the final orientation. */
    private fun startWhenReady(view: View, surface: Surface, width: Int, height: Int) {
        if (width <= 0 || height <= 0 || state == -1) return
        if (started) {
            if (width != readyWidth || height != readyHeight || !validGeometry()) invalidate(3)
            return
        }
        stopRenderer()
        val revision = ++layoutRevision
        video = view
        readySurface = surface
        readyWidth = width
        readyHeight = height
        state = 0
        view.postDelayed({
            if (revision != layoutRevision || started || state == -1 || readySurface !== surface || width != readyWidth || height != readyHeight) return@postDelayed
            if (!validGeometry()) return@postDelayed // rotation/layout callback will retry; timeout fails closed
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            val r = VideoRenderer(spec, surface, width, height, loc[0], loc[1], durationMs, slow, gt) {
                main.post {
                    if (state != -1) state = 3
                    updatePlaybackDescription()
                }
            }
            if (!r.validateSubtitles(uiRects(window.decorView))) { r.finish(); invalidate(4); return@postDelayed }
            renderer = r
            state = 1
            readyAt = SystemClock.elapsedRealtime()
            gt.write(JSONObject().put("ev", "geometry").put("t", SystemClock.elapsedRealtime())
                .put("w", window.decorView.width).put("h", window.decorView.height).put("orientation", resources.configuration.orientation)
                .put("sw", width).put("sh", height).put("visible", 1))
            gt.write(JSONObject().put("ev", "video").put("t", SystemClock.elapsedRealtime()).put("rect", GroundTruthLog.rect(loc[0].toFloat(), loc[1].toFloat(), (loc[0] + width).toFloat(), (loc[1] + height).toFloat())))
            logUi(window.decorView)
            if (!intent.getBooleanExtra("await_start", false)) play()
        }, 300)
    }

    private fun uiRects(v: View): List<Rect> {
        val out = ArrayList<Rect>()
        if (v is TextView && v.text.isNotEmpty() && v.visibility == View.VISIBLE) {
            val r = Rect()
            if (v.getLocalVisibleRect(r)) {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                r.offset(loc[0], loc[1])
                out += r
            }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) out += uiRects(v.getChildAt(i))
        return out
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (started && !validGeometry()) invalidate(3)
    }

    private fun tickTimecode(t0: Long) {
        val tv = timecode ?: return
        val s = (SystemClock.elapsedRealtime() - t0) / 1000 + 83
        tv.text = String.format(java.util.Locale.ROOT, "%d:%02d / 4:56", s / 60, s % 60)
        if (!isFinishing) main.postDelayed({ tickTimecode(t0) }, 1000)
    }

    private fun logUi(v: View) {
        if (v is TextView && v.text.isNotEmpty() && v.visibility == View.VISIBLE) {
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            gt.write(
                JSONObject().put("ev", "ui").put("t", SystemClock.elapsedRealtime()).put("text", v.text.toString()).put("changing", v === timecode)
                    .put("rect", GroundTruthLog.rect(loc[0].toFloat(), loc[1].toFloat(), (loc[0] + v.width).toFloat(), (loc[1] + v.height).toFloat())),
            )
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) logUi(v.getChildAt(i))
    }

    private fun stopRenderer() {
        val r = renderer ?: return
        renderer = null
        r.finish()
        try {
            r.join(1_000)
        } catch (_: InterruptedException) {
        }
    }

    private fun sp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private fun label(text: String, size: Float, bold: Boolean = false, color: Int = Color.WHITE): TextView = TextView(this).apply {
        this.text = text
        setTextColor(color)
        textSize = size
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(4f, 1f, 1f, Color.argb(180, 0, 0, 0))
    }

    /** Full-screen video with a Douyin-like accessible overlay (author, caption, music marquee; counts on the right). */
    private fun douyin(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(videoView(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val t = VideoScripts.overlayTexts(spec.lang)
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 0, 220, 0)
            addView(label(t[0], 17f, bold = true), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(label(t[1], 15f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(label(t[2], 13f).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.MARQUEE; marqueeRepeatLimit = -1; isSelected = true })
        }
        root.addView(bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { bottomMargin = 190 })
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            for (s in t.subList(3, 6)) addView(label(s, 14f, bold = true).apply { setPadding(0, 36, 0, 36) })
        }
        root.addView(right, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP).apply {
            rightMargin = 36
            topMargin = (resources.displayMetrics.heightPixels * 0.46).toInt()
        })
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val margin = ((bottom - top) * 0.46).toInt()
            val params = right.layoutParams as FrameLayout.LayoutParams
            if (params.topMargin != margin) right.layoutParams = params.apply { topMargin = margin }
        }
        return root
    }

    /** YouTube-like watch page: a 16:9 video above accessible title, channel, counts, description and a comment preview. */
    private fun watch(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            fitsSystemWindows = true
        }
        val player = videoView()
        root.addView(player, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        root.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val availableWidth = (r - l - root.paddingLeft - root.paddingRight).coerceAtLeast(1)
            val availableHeight = (b - t - root.paddingTop - root.paddingBottom).coerceAtLeast(1)
            val height = minOf(availableWidth * 9 / 16, availableHeight).coerceAtLeast(1)
            if (player.layoutParams.height != height) {
                player.layoutParams = (player.layoutParams as LinearLayout.LayoutParams).apply { this.height = height }
            }
        }
        val t = VideoScripts.watchTexts(spec.lang)
        val dark = Color.rgb(0x20, 0x20, 0x20)
        val grey = Color.rgb(0x60, 0x60, 0x60)
        listOf(label(t[0], 18f, bold = true, color = dark), label(t[1], 14f, color = grey), label(t[2], 13f, color = grey), label(t[3], 14f, color = dark), label(t[4], 14f, color = dark))
            .forEach { tv ->
                tv.setShadowLayer(0f, 0f, 0f, 0)
                tv.setPadding(36, 18, 36, 18)
                root.addView(tv)
            }
        return root
    }

    /** Landscape full-screen player with an accessible, changing timecode over the video. */
    private fun landscape(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(videoView(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val tc = label("1:23 / 4:56", 13f)
        timecode = tc
        root.addView(tc, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = 60
            bottomMargin = 40
        })
        return root
    }

    override fun onDestroy() {
        unregisterReceiver(control)
        stopRenderer()
        main.removeCallbacksAndMessages(null)
        gt.close()
        super.onDestroy()
    }
}

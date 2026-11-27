package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.platform.accessibility.NodeCues
import com.cognitivefirewall.android.BuildConfig
import com.cognitivefirewall.android.platform.ocr.SharedOcr
import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.pipeline.VideoSubtitleInput
import com.cognitivefirewall.android.core.text.redactSensitive
import com.cognitivefirewall.android.platform.capture.IntRect
import com.cognitivefirewall.android.platform.capture.WindowShotCapture
import com.cognitivefirewall.android.platform.capture.WindowShotPlanner
import com.cognitivefirewall.android.platform.experiment.ServiceExperimentHost
import java.util.concurrent.Executor
import java.util.UUID

/** Fixed 1 s N-arm cadence, whole video only. All pixels and text are transient; no sender or image persistence. */
internal class ContinuousSubtitleCapture(
    private val host: ServiceExperimentHost,
    /** The process's one OCR engine (AppGraph.ocr); shared, so [close] never closes it. */
    private val ocr: SharedOcr,
    private val enabled: () -> Boolean,
    private val epoch: () -> Long,
    /** The explicitly selected app list, also when ordinary reading uses the wider scope. */
    private val selected: (String) -> Boolean,
    private val submit: (VideoSubtitleInput) -> Boolean,
    private val trace: (String, Map<String, Any?>) -> Unit = { _, _ -> },
    private val cancelPending: () -> Unit = {},
) : AutoCloseable {
    private val thread = HandlerThread("cf-video-subtitles", android.os.Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val tracker = TextLineTracker()
    private val segments = SegmentAssembler(VIDEO_PRODUCT_SEGMENT_CONFIG)
    private var reference: Thumb? = null
    private var gpu: GpuCrop? = null
    private var identity: String? = null
    private var session = ""
    private var app = ""
    private var windowId = -1
    private var sessionEpoch = -1L
    private var title = ""
    private var source = ContentSource.ANDROID_OCR
    private val outbox = LinkedHashMap<String, VideoSubtitleInput>()
    private var pending = false
    private var scheduled = false
    @Volatile private var closed = false
    @Volatile private var secureWindow: Pair<Int, Long>? = null
    private var generation = 0L
    private val ticker = Runnable { scheduled = false; tick() }

    fun boundary() { handler.post { reset(true); secureWindow = null; schedule() } }

    fun stop() { handler.post { handler.removeCallbacks(ticker); scheduled = false; reset(false) } }

    fun refresh() { handler.post { if (!ready()) reset(false) else schedule() } }
    // No models are loaded and no runtime is initialized with the default (disabled) build switch.
    private fun ready() = !closed && Build.VERSION.SDK_INT >= 34 && enabled() && BuildConfig.SUBTITLE_OCR_ENABLED && ocr.available && host.sessionReady()
    private fun schedule() {
        if (!scheduled && ready()) { scheduled = true; handler.postDelayed(ticker, 1_000) }
    }

    private fun tick() {
        if (!ready()) { reset(false); return }
        schedule()
        if (pending) return
        val waiting = outbox.values.toList()
        for (input in waiting) {
            if (!input.permitted()) { outbox.clear(); break }
            if (!submit(input)) { dbg("submit_refused"); return }
            dbg("submitted")
            outbox.remove(input.key)
        }
        val t0 = android.os.SystemClock.currentThreadTimeMillis()
        try { sample() } catch (_: RuntimeException) { reset(false) } catch (_: LinkageError) { reset(false) }
        dbg("sample_cpu_ms_" + (android.os.SystemClock.currentThreadTimeMillis() - t0) / 50 * 50)
    }

    /** Debug builds only: which step the 1 s sampler stopped at (no text, no pixels). */
    private var lastPosition: String? = null
    private var lastPlayingAt = 0L
    private val PLAYING_GRACE_MS = 2_500L
    private val SHOT_MAX_AGE_MS = 15_000L

    private fun dbg(step: String) = com.cognitivefirewall.android.platform.experiment.ServiceExperimentBinding.step(step)

    private fun sample() {
        dbg("tick")
        val ws = host.sampleWindows()
        val d = host.decide(ws.observation)
        val pkg = d.appId
        if (d.action != ForegroundAction.SCAN || pkg == null || !selected(pkg)) { dbg("not_scan_or_not_selected"); reset(false); return }
        val target = WindowShotCapture.targetWindow(ws.windows, pkg)
        val bounds = target?.bounds
        if (target == null || bounds == null || bounds.isEmpty) { dbg("no_target"); reset(false); return }
        if (secureWindow == (target.windowId to host.windowGeneration())) { dbg("secure"); reset(false); return }
        val structure = host.readStructure(pkg) ?: run { dbg("no_structure"); reset(false); return }
        val video = VideoSurfaces.find(structure.nodes, bounds)
        if (video == null || structure.webAreas.any { it.intersects(video) }) { dbg(if (video == null) "no_video_surface" else "web_video"); reset(true); return }
        val ui = host.readNodes(pkg) { NodeCues.readUi(it, bounds) } ?: run { reset(false); return }
        if (ui.sensitive || redactSensitive(ui.fallback.joinToString("\n") { it.text }).sensitiveScreenLikely) { dbg("sensitive"); reset(false); return }
        // No play / pause label (e.g. YouTube Shorts) -> a moving position label counts as playing.
        val labelled = host.readNodes(pkg, NodeCues::playback) == true
        val position = if (labelled) null else host.readNodes(pkg, NodeCues::progress)
        val moved = position != null && lastPosition != null && position != lastPosition
        lastPosition = position
        val playing = labelled || moved
        if (playing) lastPlayingAt = host.elapsedRealtimeMs()
        if (!playing) { dbg(if (position == null) "not_playing_no_position" else "not_playing_position_same"); reset(true); return } // no screenshot on pause/unknown, including unchanged paused videos
        val next = "$pkg:${target.windowId}:$video:${epoch()}:${ui.title.orEmpty().hashCode()}"
        if (identity != next) {
            reset(true)
            identity = next; session = UUID.randomUUID().toString(); app = pkg; windowId = target.windowId; sessionEpoch = epoch()
        }
        // Visible non-caption heading only; no author or off-screen expansion.
        title = ui.title.orEmpty()
        val captions = host.readNodes(pkg) { NodeCues.readCaptions(it, video) } ?: run { dbg("captions_null"); return }
        val at = host.elapsedRealtimeMs()
        if (captions.isNotEmpty()) {
            source = ContentSource.ANDROID_ACCESSIBILITY
            dbg("caption_nodes"); accept(at, video, CaptionNodes.lines(captions))
            return
        }
        source = ContentSource.ANDROID_OCR
        if (Build.VERSION.SDK_INT < 34) return
        val gen = generation
        val winGen = host.windowGeneration()
        pending = true
        trace(pkg, mapOf("r" to "frame", "t" to at, "shot" to 1)); dbg("shot")
        try {
            host.service.takeScreenshotOfWindow(target.windowId, executor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onFailure(errorCode: Int) {
                    trace(pkg, mapOf("r" to "capture_error", "t" to at, "code" to errorCode)); dbg("capture_error_" + errorCode)
                    pending = false
                    if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) {
                        secureWindow = target.windowId to winGen
                        reset(false)
                    }
                    if (closed) finishClose()
                }
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    var bmp: Bitmap? = null
                    var thumb: Thumb? = null
                    try {
                        if (!valid(gen, winGen, pkg, at)) { dbg("shot_invalid"); return }
                        val crop = WindowShotPlanner.cropInBuffer(video, bounds, buffer.width, buffer.height) ?: run { dbg("crop_null"); return }
                        val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return
                        try {
                            val g = gpu ?: GpuCrop().also { gpu = it }
                            val small = g.render(hw, crop, maxOf(1, crop.width / 4), maxOf(1, crop.height / 4)) ?: return
                            try {
                                val px = IntArray(small.width * small.height)
                                small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
                                SubtitlePixels.maskPixels(px, small.width, small.height, video, ui.masks)
                                thumb = StripChange.thumbOf(px, small.width, small.height, maxOf(8, small.height / 2))
                            } finally { small.recycle() }
                            if (!VideoFrameChange.compare(reference, thumb!!).changed) {
                                trace(pkg, mapOf("r" to "pass", "t" to at, "ocr" to false, "reason" to 12, "shot" to 1)); dbg("frame_unchanged")
                                reported(tracker.onUnchanged(at)); onTick(at); return
                            }
                            val raw = g.crop(hw, crop) ?: GpuCrop.cpuCrop(hw, crop) ?: return
                            bmp = SubtitlePixels.maskUi(raw, video, ui.masks)
                        } finally { hw.recycle() }
                    } catch (_: RuntimeException) {
                        bmp?.recycle(); bmp = null
                    } finally {
                        buffer.close()
                        if (bmp == null) { pending = false; if (closed) finishClose() }
                    }
                    val image = bmp ?: return
                    if (!valid(gen, winGen, pkg, at)) { dbg("pre_ocr_invalid"); image.recycle(); pending = false; return }
                    ocr.recognizeLines(image) { resultLines -> handler.post {
                        try {
                            if (!valid(gen, winGen, pkg, at)) { dbg("post_ocr_invalid"); return@post }
                            val lines = resultLines.getOrNull() ?: run { trace(pkg, mapOf("r" to "engine_error", "t" to at)); dbg("engine_error"); return@post }
                            trace(pkg, mapOf("r" to "pass", "t" to at, "ocr" to true, "shot" to 1, "lines" to lines.size, "kept" to lines.size)); dbg("ocr_lines_" + minOf(lines.size, 9))
                            val sx = video.width.toDouble() / image.width
                            val sy = video.height.toDouble() / image.height
                            val screen = lines.map { l -> OcrLine(IntRect(video.left + (l.box.left * sx).toInt(), video.top + (l.box.top * sy).toInt(),
                                video.left + (l.box.right * sx).toInt(), video.top + (l.box.bottom * sy).toInt()), l.text, l.confidence, contrast = l.contrast) }
                            reference = thumb
                            accept(at, video, SubtitleLineFilter.keep(ui.keep(screen), video))
                        } finally { image.recycle(); pending = false; if (closed) finishClose() }
                    } }
                }
            })
        } catch (_: RuntimeException) { pending = false }
    }

    private fun valid(gen: Long, winGen: Long, pkg: String, shotAt: Long): Boolean =
        gen == generation && host.windowGeneration() == winGen && permission(pkg, sessionEpoch, requirePlaying = true, shotAt = shotAt)

    private fun permission(pkg: String, expectedEpoch: Long, requirePlaying: Boolean, shotAt: Long? = null): Boolean {
        if (!ready() || epoch() != expectedEpoch || !selected(pkg)) return false
        val ws = host.sampleWindows()
        val d = host.decide(ws.observation)
        // A segment flush is permitted only while a safe selected foreground is available; sensitive pages fail closed.
        if (d.action != ForegroundAction.SCAN || d.appId == null) return false
        val current = d.appId!!
        val target = WindowShotCapture.targetWindow(ws.windows, current) ?: return false
        if (secureWindow == (target.windowId to host.windowGeneration())) return false
        val b = target.bounds ?: return false
        val ui = host.readNodes(current) { NodeCues.readUi(it, b) } ?: return false
        if (ui.sensitive || redactSensitive(ui.fallback.joinToString("\n") { it.text }).sensitiveScreenLikely) return false
        // "Playing" also when the sampler saw the position move within the last 2.5 s (players without
        // play / pause labels); a paused video stops moving and fails this within 2.5 s.
        // The sampler pauses while one OCR runs (1-3 s), so "recently playing" is judged at the SHOT: the video was seen
        // playing within PLAYING_GRACE_MS before the shot, and the shot is under SHOT_MAX_AGE_MS old. A paused video stops
        // moving, is not "playing" at its next shot and is not captured.
        val now = host.elapsedRealtimeMs()
        val playingAtShot = shotAt != null && lastPlayingAt > 0 && shotAt - lastPlayingAt < PLAYING_GRACE_MS && now - shotAt < SHOT_MAX_AGE_MS
        return !requirePlaying || (current == pkg && (host.readNodes(pkg, NodeCues::playback) == true || playingAtShot ||
            (lastPlayingAt > 0 && now - lastPlayingAt < PLAYING_GRACE_MS)))
    }

    private fun accept(at: Long, video: IntRect, lines: List<OcrLine>) {
        com.cognitivefirewall.android.platform.experiment.ServiceExperimentBinding.marker("ocr", lines.joinToString("\n") { it.text })
        val events = tracker.onFrame(at, video, lines)
        reported(events.reported)
        // On-screen text that does not change (a headline card over a looping Short) never pauses and rarely fills a
        // segment. The same confirmed lines on two passes in a row close the segment; changing subtitles bring new lines
        // each pass and keep the 2 s pause / size rules.
        val ids = tracker.activeLines.map { it.id }.toSet()
        if (ids.isNotEmpty() && ids == lastActiveIds && tracker.activeLines.all { it.reported } && !staticClosed) {
            segments.flush()?.let { emit(it, true) }
            staticClosed = true
        }
        if (ids != lastActiveIds) staticClosed = false
        lastActiveIds = ids
        onTick(at)
    }
    private var lastActiveIds: Set<Int> = emptySet()
    private var staticClosed = false
    private fun reported(lines: List<TrackedLine>) {
        for (line in lines.sortedWith(compareBy({ it.firstSeen }, { !it.captionLike }))) {
            val red = redactSensitive(line.text)
            if (red.sensitiveScreenLikely) { reset(false); return }
            if (!GarbleGate.check(red.text, line.confidence).pass) continue
            com.cognitivefirewall.android.platform.experiment.ServiceExperimentBinding.marker("line", red.text)
            trace(app, mapOf("r" to "line", "t" to host.elapsedRealtimeMs(), "shot" to line.firstSeen, "id" to line.id, "text" to red.text, "conf" to line.confidence, "caption" to line.captionLike, "rows" to line.lineCount, "blockVersion" to 1, "left" to line.box.left, "top" to line.box.top, "right" to line.box.right, "bottom" to line.box.bottom))
            trace(app, mapOf("r" to "final", "t" to host.elapsedRealtimeMs(), "first" to line.firstSeen, "last" to line.lastSeen, "id" to line.id, "text" to red.text, "conf" to line.confidence, "gate" to true, "caption" to line.captionLike, "rows" to line.lineCount, "blockVersion" to 1, "left" to line.box.left, "top" to line.box.top, "right" to line.box.right, "bottom" to line.box.bottom))
            segments.onLine(FinalLine(line.id, red.text, line.confidence, line.firstSeen, line.lastSeen, line.readings))?.let { emit(it, true) }
            segments.preview()?.let { emit(it, false) }
        }
    }
    private fun onTick(at: Long) {
        tracker.activeLines.forEach { segments.touch(it.id, it.lastSeen) }
        segments.onTick(at)?.let { emit(it, true) }
    }
    private fun emit(s: Segment, complete: Boolean) {
        val pkg = app; val ep = sessionEpoch; val stream = session
        val red = redactSensitive((listOf(title) + s.background).joinToString("\n"))
        if (red.sensitiveScreenLikely || pkg.isEmpty()) return
        val input = VideoSubtitleInput("$stream:${s.index}", pkg, windowId, ep, source, s.text, red.text.take(1000), s.meanConfidence, complete, s.end,
            permitted = { permission(pkg, ep, requirePlaying = false) },
            consumed = { handler.post { if (session == stream) segments.consume(s.index, s.lines)?.let { emit(it, false) } } })
        if (complete) com.cognitivefirewall.android.platform.experiment.ServiceExperimentBinding.marker("segment", s.text)
        if (!submit(input)) outbox[input.key] = input
        dbg(if (complete) "segment_complete" else "segment_partial"); if (complete) trace(app, mapOf("r" to "segment", "t" to host.elapsedRealtimeMs(), "index" to s.index))
    }
    private fun reset(flush: Boolean) {
        if (flush && identity != null && permission(app, sessionEpoch, false)) {
            tracker.activeLines.forEach { segments.touch(it.id, it.lastSeen) }
            reported(tracker.flush().first)
            segments.flush()?.let { emit(it, true) }
        }
        if (!flush) {
            if (identity != null || outbox.isNotEmpty()) cancelPending()
            outbox.clear()
        }
        generation++; identity = null; reference = null; title = ""
        tracker.reset(); segments.reset()
    }
    override fun close() { closed = true; handler.post { handler.removeCallbacks(ticker); reset(false); if (!pending) finishClose() } }
    private fun finishClose() { gpu?.close(); gpu = null; thread.quitSafely() }
}

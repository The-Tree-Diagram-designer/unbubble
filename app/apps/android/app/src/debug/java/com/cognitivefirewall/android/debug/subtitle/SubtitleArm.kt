package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import androidx.core.content.ContextCompat
import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import com.cognitivefirewall.android.BuildConfig
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.scoring.scoringPreflightAbstain
import com.cognitivefirewall.android.core.text.redactSensitive
import com.cognitivefirewall.android.platform.capture.IntRect
import com.cognitivefirewall.android.platform.capture.WindowShotCapture
import com.cognitivefirewall.android.platform.capture.WindowShotPlanner
import com.cognitivefirewall.android.platform.experiment.ServiceExperiment
import com.cognitivefirewall.android.platform.experiment.ServiceExperimentHost
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.concurrent.Executor

/**
 * DEBUG-ONLY subtitle-OCR experimental arm (video subtitles as the main video information source, captured with the
 * accessibility service's own window screenshots + on-device OCR, no MediaProjection). The arm is not part of the product, so:
 *  - this file exists only in debug builds (src/debug; release has no arm, ExperimentGatingTest);
 *  - it is idle until an adb shell broadcast starts it (DUMP permission; off by default; off again after 6 h, Stop, or
 *    the service disconnecting);
 *  - it reads ONLY [ALLOWED_PACKAGES] (the synthetic testbed), and only while the product's own
 *    gates hold: accessibility session ACTIVE, gates open (screen on, unlocked, not paused), a fresh `scan`
 *    decision for that app (it must also be selected in the app), a video surface on screen;
 *  - NOTHING goes to the pipeline (and the app has no network): redacted lines, gated lines and segments go only to an
 *    app-private debug log (no backup, not logcat), exported with `run-as` and deleted afterwards.
 * Screenshots: takeScreenshotOfWindow (API 34+) of exactly the app's window, copied region-only (GpuCrop), discarded
 * right after OCR; never stored.
 *
 * Method: (1) an accessible caption node (CaptionNodes) is read
 * as text and no pixel work is done; (2) otherwise the WHOLE video area is recognized (arm N: only when a cheap
 * downscaled frame diff of the video area changed), UI text is blacked out first, moving text is dropped, every other
 * line is kept and de-duplicated at the text level (TextLineTracker); a fixed bottom-band prior only tags lines
 * "caption-like" for ordering. No region is ever chosen by repetition rate or display duration.
 * Explicit PP-OCR *-rec configurations restrict recognition to fixed bottom-40% strips as a separate cost experiment.
 */
internal class SubtitleArm private constructor(private val host: ServiceExperimentHost) : ServiceExperiment {
    private val thread = HandlerThread("cf-subtitle-arm", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { r -> handler.post(r) }
    private var receiver: BroadcastReceiver? = null

    /** Arm thread only. Null = idle (the default). */
    private var run: Run? = null
    private val tickToken = Any()
    private var pendingOcr = false
    private var benchmarking = false
    private var cancelBench = false
    private var closing = false

    private class Metrics {
        var ticks = 0L
        var busySkips = 0L
        var notReady = 0L
        var notScan = 0L
        var noWindow = 0L
        var noStructure = 0L
        var noVideo = 0L
        var videoTicks = 0L
        var a11yCaptionTicks = 0L
        var shots = 0L
        var shotErrors = 0L
        var intervalTooShort = 0L
        var secureRefused = 0L
        var stale = 0L
        var cropFailures = 0L
        var gpuCrops = 0L
        var cpuCrops = 0L
        var cropMs = 0.0
        var diffSkips = 0L
        var blankFrames = 0L
        var ocrCalls = 0L
        var ocrMs = 0.0
        var ocrMsMax = 0.0
        var ocrPixels = 0L
        var linesReported = 0L
        var captionLines = 0L
        var linesFinal = 0L
        var gateFailed = 0L
        var segments = 0L
        var moving = 0L
        var outside = 0L
        var reactivated = 0L
        var dropUi = 0L
    }

    private inner class Run(val config: ArmConfig, val log: ArmLog) {
        val startedAt = host.elapsedRealtimeMs()
        val startedUptime = SystemClock.uptimeMillis()
        val tracker = TextLineTracker(TrackerConfig().scaled(config.timeScale))
        val segments = SegmentAssembler(SegmentConfig().scaled(config.timeScale))
        val m = Metrics()
        var identity: VideoIdentity? = null
        var ui = UiOcclusion()
        var screen = ""
        var epoch = 0L
        var hold = false
        var markEnded = false
        var gateReady = false
        var lastSuccessfulShot = 0L
        var lastSkipReason = 0

        /** Thumbnail of the video area at the last recognition (frame-diff reference). */
        var reference: Thumb? = null
        var inFlight = false
        var tickIndex = 0L
        var lastMetricsAt = 0L
        var recognizers: SubtitleOcrEngine<Bitmap>? = null

        /** Video heuristic state (when the video surface is not in the tree). */
        var verdict: VideoVerdict? = null
        var verdictAt: Long = 0
        var lastCheap: Thumb? = null
        var cheapWindow: Int = -1
        var gpu: GpuCrop? = null
        val cpuThreadStartNs = Debug.threadCpuTimeNanos()
        val cpuProcessStartMs = Process.getElapsedCpuTime()
    }

    /** A PP-OCR configuration. Models are pushed to app-private storage; v6-tiny falls back to the product's bundled copy
     * when none was pushed. */
    private fun createEngine(engine: Engine): SubtitleOcrEngine<Bitmap> {
        val pushed = File(host.service.noBackupFilesDir, "subtitle-ocr/models")
        val root = if (engine.model == Engine.V6_TINY.model && !File(pushed, "${engine.model}_rec_onnx/inference.onnx").isFile) {
            com.cognitivefirewall.android.platform.ocr.BundledOcrModels.prepare(host.service)
        } else pushed
        return PpOcrEngine(engine, root, executor)
    }

    private fun engineError(log: ArmLog, engine: Engine, error: Throwable) {
        // Do not log exception messages: they may contain file paths or model internals.
        log.write(Jsonl().put("r", "engine_error").put("t", now()).put("engine", engine.wire)
            .put("error", error.javaClass.simpleName).build())
        Log.w(TAG, "engine unavailable / failed: ${engine.wire} (${error.javaClass.simpleName})")
    }

    private fun register() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                val extras = HashMap<String, Any?>()
                for (k in listOf("cmd", "arm", "run", "engine", "pkg", "id", "phase", "interval_ms", "redetect_ms", "repeats", "timescale", "detect")) {
                    val s = intent.getStringExtra(k)
                    if (s != null) extras[k] = s else if (intent.hasExtra(k)) extras[k] = intent.getIntExtra(k, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
                }
                val command = ArmCommand.parse(extras, ALLOWED_PACKAGES)
                onCommand(command)
                // Ordered adb broadcasts can check this instance, without stale/global logcat scraping.
                if (command == ArmCommand.Status || command is ArmCommand.Start) resultData = status()
            }
        }
        val filter = IntentFilter(ACTION)
        // Only a sender holding DUMP (the adb shell, the system) can drive the arm.
        ContextCompat.registerReceiver(
            host.service, r, filter, Manifest.permission.DUMP, handler, ContextCompat.RECEIVER_EXPORTED,
        )
        receiver = r
    }

    private fun onCommand(cmd: ArmCommand) {
        when (cmd) {
            is ArmCommand.Start -> start(cmd.config)
            is ArmCommand.Warmup -> run?.let { r ->
                r.epoch++
                r.hold = false
                r.markEnded = false
                r.screen = cmd.id
                leaveVideo(r, now(), "warmup")
                r.lastSuccessfulShot = 0
            }
            is ArmCommand.Mark -> run?.let { r ->
                if (cmd.start) {
                    r.epoch++
                    r.hold = false
                    r.markEnded = false
                    flushVideo(r, now())
                    r.screen = cmd.id
                    writeMetrics(r, "mark")
                    r.log.write(Jsonl().put("r", "mark").put("t", now()).put("id", cmd.id).put("phase", "start").build())
                } else {
                    r.hold = true // no new samples; finish the request already in flight while this window stays foreground
                    endMarkWhenDrained(r, cmd.id)
                }
            }
            ArmCommand.Stop -> { cancelBench = true; stop("command") }
            ArmCommand.Wipe -> if (run == null && !benchmarking && !pendingOcr) logDir().deleteRecursively()
            is ArmCommand.Bench -> if (run == null && !benchmarking && !pendingOcr) bench(cmd)
            ArmCommand.Status -> Log.i(TAG, status())
            is ArmCommand.Invalid -> Log.w(TAG, "invalid command (${cmd.why})")
        }
    }

    private fun endMarkWhenDrained(r: Run, id: String) {
        if (run !== r || !r.hold || r.screen != id || r.markEnded) return
        if (r.inFlight) { handler.postDelayed({ endMarkWhenDrained(r, id) }, 25); return }
        flushVideo(r, now())
        writeMetrics(r, "mark")
        r.log.write(Jsonl().put("r", "mark").put("t", now()).put("id", id).put("phase", "end").build())
        r.markEnded = true
    }

    private fun status(): String = "status ready=${host.sessionReady()} run=${run?.config?.run} arm=${run?.config?.arm?.wire} engine=${run?.config?.engine?.wire} bench=$benchmarking pending=$pendingOcr scanReady=${run?.let { it.gateReady && it.lastSuccessfulShot > 0 && now() - it.lastSuccessfulShot < 30_000 && !it.inFlight && host.sessionReady() } ?: false} drained=${run?.let { it.hold && it.markEnded && !it.inFlight } ?: false} lastShot=${run?.lastSuccessfulShot ?: 0} ticks=${run?.m?.ticks} ocr=${run?.m?.ocrCalls} lines=${run?.m?.linesFinal} lastSkipReason=${run?.lastSkipReason ?: 0} inFlight=${run?.inFlight ?: false} notReady=${run?.m?.notReady ?: 0} notScan=${run?.m?.notScan ?: 0} shotErrors=${run?.m?.shotErrors ?: 0}"

    /**
     * All engines use the same bilingual synthetic images and the recognition contract,
     * written to the debug log as `bench` records: full portrait frame, 16:9 video, subtitle strip, half-scale strip.
     */
    private fun bench(cmd: ArmCommand.Bench) {
        val log = try {
            ArmLog(logDir())
        } catch (_: java.io.IOException) {
            return
        }
        val rec = try { createEngine(cmd.engine) } catch (e: Throwable) {
            engineError(log, cmd.engine, e); log.close(); return
        }
        benchmarking = true
        cancelBench = false
        val sizes = listOf(1080 to 2400, 1080 to 608, 1080 to 164, 540 to 82)
        val queue = ArrayDeque<Pair<Pair<Int, Int>, Int>>()
        for (s in sizes) for (i in 0 until cmd.repeats) queue.addLast(s to i)
        fun next() {
            val item = if (cancelBench) null else queue.removeFirstOrNull()
            if (item == null) {
                rec.close()
                log.close()
                benchmarking = false
                finishShutdown()
                Log.i(TAG, "bench done")
                return
            }
            val (w, h) = item.first
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            c.drawColor(android.graphics.Color.rgb(70, 90, 120))
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textSize = minOf(54f * w / 1080, h * 0.18f); textAlign = android.graphics.Paint.Align.CENTER }
            c.drawText("镇上一共挂了两千四百盏灯笼", w / 2f, h * 0.70f, p)
            c.drawText("The town has hung two thousand lanterns.", w / 2f, h * 0.92f, p)
            measureOcr(rec, bmp, System::nanoTime, Process::getElapsedCpuTime, Debug::threadCpuTimeNanos) { result, timing ->
                log.write(Jsonl().put("r", "bench").put("t", now()).put("w", w).put("h", h).put("i", item.second)
                    .put("ms", timing.ms).put("engine", cmd.engine.wire).put("recognitionOnly", cmd.engine.recognitionOnly)
                    .put("lines", result.getOrNull()?.size ?: -1).put("ok", result.isSuccess)
                    .put("cpuThreadMs", timing.callbackThreadCpuMs).put("procCpuMs", timing.procCpuMs).build())
                result.exceptionOrNull()?.let { engineError(log, cmd.engine, it) }
                bmp.recycle()
                handler.post { next() }
            }
        }
        next()
    }

    private fun logDir(): File = File(host.service.noBackupFilesDir, "subtitle-arm")

    private fun start(config: ArmConfig) {
        if (benchmarking || pendingOcr) {
            Log.w(TAG, "wait for pending OCR / bench before starting another run")
            return
        }
        if (run != null) stop("restart")
        val log = try {
            ArmLog(logDir())
        } catch (_: java.io.IOException) {
            Log.w(TAG, "cannot open the log")
            return
        }
        val r = Run(config, log)
        val loadStart = System.nanoTime()
        if (config.arm.ocr) {
            r.recognizers = try { createEngine(config.engine) } catch (e: Throwable) {
                engineError(log, config.engine, e); log.close(); return
            }
        }
        run = r
        log.write(
            Jsonl().put("r", "run").put("t", r.startedAt).put("run", config.run).put("arm", config.arm.wire).put("interval", config.intervalMs)
                .put("method", "text_tracker").put("engine", config.engine.wire).put("detect", config.detect.wire)
                .put("recognitionOnly", config.engine.recognitionOnly).put("engineLoadMs", (System.nanoTime() - loadStart) / 1e6)
                .put("pkg", config.packageName).put("timescale", config.timeScale).put("sdk", Build.VERSION.SDK_INT).put("device", Build.MODEL)
                .put("check", CHECK).build(),
        )
        Log.i(TAG, "started run=${config.run} arm=${config.arm.wire} interval=${config.intervalMs}")
        scheduleTick(r)
    }

    private fun stop(why: String) {
        val r = run ?: return
        handler.removeCallbacksAndMessages(tickToken)
        flushVideo(r, now())
        writeMetrics(r, "stop")
        r.log.write(Jsonl().put("r", "stop").put("t", now()).put("why", why).build())
        r.log.close()
        r.recognizers?.close()
        r.gpu?.close()
        run = null
        Log.i(TAG, "stopped ($why)")
    }

    private fun scheduleTick(r: Run) {
        r.tickIndex++
        handler.postAtTime({ tick(r) }, tickToken, r.startedUptime + r.tickIndex * r.config.tickMs)
    }

    private fun now(): Long = host.elapsedRealtimeMs()

    /** Numeric reason codes are documented beside the runner; no node text or pixels in diagnostics. */
    private fun frameSkip(r: Run, reason: Int, extra: Jsonl = Jsonl()) {
        r.lastSkipReason = reason
        r.log.write(extra.put("r", "frame").put("t", now()).put("req", now()).put("frame", r.m.ticks)
            .put("screen", r.screen).put("shot", 0).put("skipped", 1).put("reason", reason)
            .put("maskRatio", 0.0)
            .put("lines", -1).put("kept", -1).build())
    }

    private fun tick(r: Run) {
        if (run !== r) return
        scheduleTick(r)
        val now = now()
        if (now - r.startedAt > MAX_RUN_MS) return stop("max_duration")
        if (now - r.lastMetricsAt >= METRICS_EVERY_MS) writeMetrics(r, "periodic")
        r.m.ticks++
        if (r.hold) { frameSkip(r, 18); return }
        r.segments.onTick(now)?.let { logSegment(r, it) }
        if (r.inFlight) {
            frameSkip(r, 1)
            r.m.busySkips++
            return
        }
        r.gateReady = false
        if (!host.sessionReady()) {
            frameSkip(r, 2)
            r.m.notReady++
            return leaveVideo(r, now, "not_ready")
        }
        val ws = try {
            host.sampleWindows()
        } catch (_: RuntimeException) {
            frameSkip(r, 6)
            r.m.noWindow++
            return
        }
        val d = host.decide(ws.observation)
        val pkg = d.appId
        if (d.action != ForegroundAction.SCAN || pkg == null || pkg != r.config.packageName) {
            frameSkip(r, if (d.action != ForegroundAction.SCAN) 3 else if (pkg == null) 4 else 5,
                Jsonl().put("action", d.action.ordinal).put("decisionReason", d.reason.ordinal)
                    .put("appPresent", if (pkg == null) 0 else 1).put("focused", if (ws.windows.any { it.focused && it.packageName == r.config.packageName }) 1 else 0)
                    .put("active", if (ws.windows.any { it.active && it.packageName == r.config.packageName }) 1 else 0)
                    .put("appMatch", if (pkg == r.config.packageName) 1 else 0)
                    .put("verified", if (ws.observation.verified) 1 else 0).put("windowType", ws.observation.windowType.ordinal))
            r.m.notScan++
            return leaveVideo(r, now, "not_scan")
        }
        val target = WindowShotCapture.targetWindow(ws.windows, pkg)
        val windowBounds = target?.bounds
        if (target == null || windowBounds == null || windowBounds.isEmpty) {
            frameSkip(r, 6)
            r.m.noWindow++
            return
        }
        val structure = host.readStructure(pkg)
        if (structure == null) {
            frameSkip(r, 7)
            r.m.noStructure++
            return
        }
        var video = VideoSurfaces.find(structure.nodes, windowBounds)
        if (r.config.arm == Arm.DETECT) return detectTick(r, pkg, target.windowId, windowBounds, ws.display, video != null, now)
        if (video == null && r.config.detect == Detect.HEURISTIC) {
            val v = r.verdict
            val fresh = v != null && now - r.verdictAt <= VERDICT_FRESH_MS * r.config.timeScale && r.cheapWindow == target.windowId
            if (!fresh) return detectTick(r, pkg, target.windowId, windowBounds, ws.display, false, now)
            if (v?.video == true) video = windowBounds // the window is the video region; accessible UI text is masked anyway
        }
        if (video == null) {
            frameSkip(r, 8)
            r.m.noVideo++
            return leaveVideo(r, now, "no_video")
        }
        val id = VideoIdentity(pkg, target.windowId, windowBounds, video)
        if (!id.sameVideo(r.identity)) newVideo(r, now, id)
        r.ui = host.readNodes(pkg) { NodeCues.readUi(it, windowBounds) } ?: run { frameSkip(r, 7); return }
        r.gateReady = true
        r.m.videoTicks++
        val area: IntRect = video
        if (!r.config.arm.ocr) { frameSkip(r, 9); return } // baseline: the cost of the ticks alone
        // Step 1: the app exposes the caption as accessible text -> read it, no pixel work at all.
        val captions = host.readNodes(pkg) { NodeCues.readCaptions(it, area) } ?: run { r.gateReady = false; frameSkip(r, 7); return }
        CaptionNodes.readOrCapture(captions, consume = { lines ->
            frameSkip(r, 10)
            r.lastSuccessfulShot = now
            r.m.a11yCaptionTicks++
            r.reference = null // pixel state must be recognized afresh when accessible captions disappear
            onEvents(r, r.tracker.onFrame(now, area, lines), "a11y")
        }, capture = {
            if (Build.VERSION.SDK_INT >= 34) {
                r.inFlight = true
                shoot(r, target.windowId, windowBounds, area, host.windowGeneration(), now, r.m.ticks, r.screen, r.epoch, r.ui)
            } else frameSkip(r, 11)
        })
    }

    /**
     * Video-detection tick: structural cues through the product's guard, then one cheap thumbnail screenshot of the window
     * (1/10 scale, GPU-scaled copy) for the frame change since the previous one; the verdict is logged (counts and booleans
     * only) and remembered for [VERDICT_FRESH_MS].
     */
    private fun detectTick(r: Run, pkg: String, windowId: Int, window: IntRect, display: IntRect, videoNode: Boolean, now: Long) {
        val raw = host.readNodes(pkg) { NodeCues.read(it, window) } ?: run { frameSkip(r, 7); return }
        if (Build.VERSION.SDK_INT < 34) { frameSkip(r, 11); return }
        if (r.cheapWindow != windowId) {
            r.lastCheap = null
            r.cheapWindow = windowId
        }
        r.inFlight = true
        val generation = host.windowGeneration()
        val epoch = r.epoch
        val diagnostic = Jsonl().put("r", "frame").put("t", now).put("req", now).put("frame", r.m.ticks)
            .put("screen", r.screen).put("maskRatio", 0.0).put("lines", -1).put("kept", -1).put("skipped", 1)
        fun done(shot: Int, reason: Int) { r.log.write(diagnostic.put("shot", shot).put("reason", reason).build()) }
        try {
            host.service.takeScreenshotOfWindow(
                windowId,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        diagnostic.put("t", result.timestamp + (SystemClock.elapsedRealtime() - SystemClock.uptimeMillis())).put("callback", now())
                        var thumb: Thumb? = null
                        try {
                            if (run === r) {
                                r.m.shots++
                                val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                                if (hw != null) {
                                    try {
                                        val g = r.gpu ?: GpuCrop().also { r.gpu = it }
                                        val small = g.render(hw, IntRect(0, 0, buffer.width, buffer.height), maxOf(1, buffer.width / 10), maxOf(1, buffer.height / 10))
                                        if (small != null) {
                                            val px = IntArray(small.width * small.height)
                                            small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
                                            thumb = StripChange.thumbOf(px, small.width, small.height, targetHeight = small.height)
                                            small.recycle()
                                        }
                                    } finally {
                                        hw.recycle()
                                    }
                                }
                            }
                        } catch (_: RuntimeException) {
                        } finally {
                            runCatching { buffer.close() }
                        }
                        if (run !== r) return
                        r.inFlight = false
                        val t = thumb ?: run { done(1, 14); return }
                        if (!stillValid(generation) || r.epoch != epoch) {
                            done(1, 15)
                            r.m.stale++
                            return
                        }
                        done(1, 17)
                        val change = VideoHeuristic.frameChange(r.lastCheap, t)
                        r.lastCheap = t
                        val cues = ScreenCues(pkg, raw.videoClassNode, raw.videoDescription, raw.playbackControls, raw.largeImage, raw.textChars, window == display, change)
                        val v = VideoHeuristic.judge(cues)
                        r.verdict = v
                        r.verdictAt = now
                        r.log.write(
                            Jsonl().put("r", "detect").put("t", now).put("node", videoNode).put("videoClass", raw.videoClassNode).put("videoDesc", raw.videoDescription)
                                .put("controls", raw.playbackControls).put("largeImage", raw.largeImage).put("textChars", raw.textChars).put("fullScreen", window == display)
                                .put("change", change ?: -1.0).put("score", v.score).put("video", v.video).putStrings("reasons", v.reasons).build(),
                        )
                    }

                    override fun onFailure(errorCode: Int) {
                        if (run !== r) return
                        diagnostic.put("shotError", errorCode)
                        done(0, 13)
                        r.m.shotErrors++
                        r.inFlight = false
                    }
                },
            )
        } catch (_: RuntimeException) {
            done(0, 13)
            r.m.shotErrors++
            r.inFlight = false
        }
    }

    private fun newVideo(r: Run, now: Long, id: VideoIdentity) {
        val reason = id.changeReason(r.identity)
        flushVideo(r, now)
        r.identity = id
        r.lastSuccessfulShot = 0
        r.log.write(
            Jsonl().put("r", "video").put("t", now).put("why", reason).putRaw("window", Jsonl.rect(id.window)).putRaw("video", Jsonl.rect(id.video))
                .put("landscape", id.landscape).build(),
        )
    }

    private fun leaveVideo(r: Run, now: Long, why: String) {
        if (r.identity == null) return
        flushVideo(r, now)
        r.identity = null
        r.lastSuccessfulShot = 0
        r.gateReady = false
        r.log.write(Jsonl().put("r", "left").put("t", now).put("why", why).build())
    }

    /** Finishes every line on screen and the pending segment (video change, leaving, stop). */
    private fun flushVideo(r: Run, now: Long) {
        val (reported, finished) = r.tracker.flush()
        onEvents(r, TrackerEvents(reported, finished, 0, 0, 0), "flush")
        r.segments.flush()?.let { logSegment(r, it) }
        r.tracker.reset()
        r.segments.reset()
        r.reference = null
    }

    private fun stillValid(generation: Long): Boolean = host.sessionReady() && host.windowGeneration() == generation

    /**
     * One window screenshot. The video area is first rendered by the GPU at 1/4 scale and box-filtered to a small
     * thumbnail (accessible UI text blacked out): if it did not change since the last recognition (arm N), nothing else is
     * copied and nothing is recognized. Otherwise the whole video area is copied (GPU, region only), UI text is blacked out
     * and the selected PP-OCR engine recognizes it.
     */
    @RequiresApi(34)
    private fun shoot(r: Run, windowId: Int, windowBounds: IntRect, video: IntRect, generation: Long, requested: Long, frameId: Long, screenId: String, epoch: Long, ui: UiOcclusion) {
        val pass = Jsonl().put("r", "pass").put("t", requested).put("req", requested).put("frame", frameId).put("screen", screenId)
            .put("shot", 0).put("skipped", 1).put("reason", 0).put("lines", -1).put("kept", -1)
            .put("maskRatio", UiOcclusion.fraction(ui.masks, video))
        fun skipped(reason: Int) { r.log.write(pass.put("callback", now()).put("ocr", false).put("reason", reason).build()) }
        try {
            host.service.takeScreenshotOfWindow(
                windowId,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        if (run !== r) {
                            runCatching { buffer.close() }
                            return
                        }
                        val shotAt = result.timestamp + (SystemClock.elapsedRealtime() - SystemClock.uptimeMillis())
                        pass.put("t", shotAt).put("callback", now()).put("shot", 1)
                        r.m.shots++
                        val t0 = System.nanoTime()
                        var bitmap: Bitmap? = null
                        var gpuUsed = false
                        var thumb: Thumb? = null
                        var verdict: VideoFrameChange.Verdict? = null
                        try {
                            val inBuffer = WindowShotPlanner.cropInBuffer(video, windowBounds, buffer.width, buffer.height)
                            val hw = if (inBuffer == null) null else Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            if (hw != null && inBuffer != null) {
                                try {
                                    val g = r.gpu ?: GpuCrop().also { r.gpu = it }
                                    val small = g.render(hw, inBuffer, maxOf(1, inBuffer.width / 4), maxOf(1, inBuffer.height / 4))
                                    if (small != null) {
                                        val px = IntArray(small.width * small.height)
                                        small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
                                        SubtitlePixels.maskPixels(px, small.width, small.height, video, ui.masks)
                                        thumb = StripChange.thumbOf(px, small.width, small.height, targetHeight = maxOf(8, small.height / 2))
                                        small.recycle()
                                    }
                                    val th = thumb
                                    if (th != null) verdict = VideoFrameChange.compare(r.reference, th)
                                    val vv = verdict
                                    val skip = r.config.arm.skipUnchanged && vv != null && !vv.changed
                                    if (!skip) {
                                        bitmap = g.crop(hw, inBuffer)
                                        gpuUsed = bitmap != null
                                        if (bitmap == null) bitmap = GpuCrop.cpuCrop(hw, inBuffer)
                                    }
                                } finally {
                                    hw.recycle()
                                }
                            }
                        } catch (_: RuntimeException) {
                            bitmap?.recycle()
                            bitmap = null
                        } finally {
                            runCatching { buffer.close() }
                        }
                        val v = verdict
                        pass.put("dist", v?.distance ?: -1.0).put("changed", v?.changed ?: true)
                        if (r.config.arm.skipUnchanged && v != null && !v.changed) {
                            bitmap?.recycle()
                            r.inFlight = false
                            if (!stillValid(generation) || r.epoch != epoch) {
                                r.m.stale++
                                skipped(15)
                                return
                            }
                            r.m.diffSkips++
                            r.lastSuccessfulShot = shotAt // a fresh, valid screenshot also proves warm-up readiness
                            onEvents(r, TrackerEvents(r.tracker.onUnchanged(shotAt), emptyList(), 0, 0, 0), "unchanged")
                            r.log.write(pass.put("ocr", false).put("reason", 12).build())
                            return
                        }
                        val bmp0 = bitmap
                        if (bmp0 == null) {
                            skipped(14)
                            r.m.cropFailures++
                            r.inFlight = false
                            return
                        }
                        if (gpuUsed) r.m.gpuCrops++ else r.m.cpuCrops++
                        val bmp = SubtitlePixels.maskUi(bmp0, video, ui.masks)
                        if (bmp == null) {
                            skipped(14)
                            r.m.cropFailures++
                            r.inFlight = false
                            return
                        }
                        val cropMs = (System.nanoTime() - t0) / 1e6
                        r.m.cropMs += cropMs
                        if (!stillValid(generation) || r.epoch != epoch) {
                            bmp.recycle()
                            skipped(15)
                            r.m.stale++
                            r.inFlight = false
                            return
                        }
                        onPixels(r, bmp, video, generation, shotAt, thumb, epoch, ui, pass.put("cropMs", cropMs).put("w", bmp.width).put("h", bmp.height))
                    }

                    override fun onFailure(errorCode: Int) {
                        if (run !== r) return
                        pass.put("shotError", errorCode)
                        skipped(13)
                        r.m.shotErrors++
                        when (errorCode) {
                            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> r.m.intervalTooShort++
                            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> r.m.secureRefused++
                        }
                        r.inFlight = false
                    }
                },
            )
        } catch (_: RuntimeException) {
            skipped(13)
            r.m.shotErrors++
            r.inFlight = false
        }
    }

    private fun onPixels(r: Run, bmp: Bitmap, video: IntRect, generation: Long, shotAt: Long, thumb: Thumb?, epoch: Long, ui: UiOcclusion, pass: Jsonl) {
        recognize(r, bmp) { result, timing ->
            val lines = result.getOrNull()
            val ocrMs = timing.ms
            try {
                if (run !== r) return@recognize
                r.m.ocrCalls++
                r.m.ocrMs += ocrMs
                r.m.ocrMsMax = maxOf(r.m.ocrMsMax, ocrMs)
                r.m.ocrPixels += bmp.width.toLong() * bmp.height
                pass.put("ocr", true).put("ocrMs", ocrMs).put("lines", lines?.size ?: -1)
                    .put("engine", r.config.engine.wire).put("procCpuMs", timing.procCpuMs).put("cpuThreadMs", timing.callbackThreadCpuMs)
                result.exceptionOrNull()?.let { engineError(r.log, r.config.engine, it) }
                if (lines == null || !stillValid(generation) || r.epoch != epoch) {
                    r.m.stale++
                    r.log.write(pass.put("stale", true).put("reason", if (lines == null) 16 else 15).build())
                    return@recognize
                }
                val sx = video.width.toDouble() / bmp.width
                val sy = video.height.toDouble() / bmp.height
                val screen = lines.map { line ->
                    val (b, text, conf) = line
                    OcrLine(IntRect(video.left + (b.left * sx).toInt(), video.top + (b.top * sy).toInt(), video.left + (b.right * sx).toInt(), video.top + (b.bottom * sy).toInt()), text, conf, contrast = line.contrast)
                }
                r.reference = thumb // failed or stale OCR must not make the next identical frame skip recognition
                val withoutUi = ui.keep(screen)
                r.m.dropUi += screen.size - withoutUi.size
                val kept = SubtitleLineFilter.keep(withoutUi, video)
                r.lastSuccessfulShot = shotAt
                pass.put("kept", kept.size).put("skipped", 0)
                val ev = r.tracker.onFrame(shotAt, video, kept)
                onEvents(r, ev, "ocr")
                r.log.write(pass.put("reported", ev.reported.size).put("finished", ev.finished.size).put("moving", ev.moving).build())
            } finally {
                bmp.recycle()
                r.inFlight = false
            }
        }
    }

    private fun thumbOf(bmp: Bitmap, x: Int, y: Int, w: Int, h: Int): Thumb {
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, x, y, w, h)
        return StripChange.thumbOf(px, w, h)
    }

    private fun recognize(r: Run, bmp: Bitmap, done: (Result<List<OcrLine>>, OcrTiming) -> Unit) {
        pendingOcr = true
        measureOcr(checkNotNull(r.recognizers), bmp, System::nanoTime, Process::getElapsedCpuTime, Debug::threadCpuTimeNanos) { result, timing ->
            pendingOcr = false
            try { done(result, timing) } finally { finishShutdown() }
        }
    }

    /** Reports new lines (redacted, once each), finishes lines that left the screen (line gate, segments). */
    private fun onEvents(r: Run, ev: TrackerEvents, src: String) {
        r.m.moving += ev.moving
        r.m.outside += ev.outside
        r.m.reactivated += ev.reactivated
        for (l in ev.reported) {
            r.m.linesReported++
            if (l.captionLike) r.m.captionLines++
            val red = redactSensitive(l.text)
            r.log.write(
                Jsonl().put("r", "line").put("t", now()).put("shot", l.firstSeen).put("id", l.id).put("src", src).put("caption", l.captionLike)
                    .put("text", if (red.sensitiveScreenLikely) null else red.text).put("redactions", red.count).put("conf", l.confidence)
                    .put("rows", l.lineCount).put("blockVersion", 1)
                    .put("left", l.box.left).put("top", l.box.top).put("right", l.box.right).put("bottom", l.box.bottom).build(),
            )
        }
        // Segments in screen order: first sighting, caption-like lines first (the fixed prior only orders lines).
        for (l in ev.finished.sortedWith(compareBy({ it.firstSeen }, { !it.captionLike }))) onFinished(r, l)
    }

    private fun onFinished(r: Run, l: TrackedLine) {
        r.m.linesFinal++
        val f = l.toFinal()
        val red = redactSensitive(f.text)
        val gate = GarbleGate.check(red.text, f.confidence)
        if (!gate.pass) r.m.gateFailed++
        r.log.write(
            Jsonl().put("r", "final").put("t", now()).put("id", f.id).put("first", f.firstSeen).put("last", f.lastSeen).put("readings", f.readings)
                .put("caption", l.captionLike).put("text", if (red.sensitiveScreenLikely) null else red.text).put("conf", f.confidence).put("gate", gate.pass)
                .put("rows", l.lineCount).put("blockVersion", 1)
                .put("left", l.box.left).put("top", l.box.top).put("right", l.box.right).put("bottom", l.box.bottom)
                .putStrings("reasons", gate.reasons).build(),
        )
        if (!gate.pass || red.sensitiveScreenLikely) return
        r.segments.onLine(FinalLine(f.id, red.text, f.confidence, f.firstSeen, f.lastSeen, f.readings))?.let { logSegment(r, it) }
    }

    private fun logSegment(r: Run, s: Segment) {
        r.m.segments++
        val text = s.text
        val pre = scoringPreflightAbstain(text, s.meanConfidence)
        r.log.write(
            Jsonl().put("r", "segment").put("t", now()).put("idx", s.index).put("start", s.start).put("end", s.end).put("lines", s.lines.size)
                .put("chars", text.length).put("text", text).putStrings("background", s.background).put("preflight", pre?.name?.lowercase() ?: "ok")
                .put("sent", false).build(),
        )
    }

    private fun writeMetrics(r: Run, why: String) {
        val m = r.m
        r.lastMetricsAt = now()
        val rt = Runtime.getRuntime()
        val j = Jsonl().put("r", "metrics").put("t", r.lastMetricsAt).put("why", why).put("ticks", m.ticks).put("busy", m.busySkips).put("notReady", m.notReady)
            .put("notScan", m.notScan).put("noWindow", m.noWindow).put("noStructure", m.noStructure).put("noVideo", m.noVideo).put("videoTicks", m.videoTicks)
            .put("shots", m.shots).put("shotErrors", m.shotErrors).put("intervalShort", m.intervalTooShort).put("secure", m.secureRefused).put("stale", m.stale)
            .put("cropFail", m.cropFailures).put("gpuCrops", m.gpuCrops).put("cpuCrops", m.cpuCrops).put("cropMs", m.cropMs)
            .put("a11yCaptionTicks", m.a11yCaptionTicks).put("full", m.ocrCalls).put("changeSkips", m.diffSkips).put("blankSkips", m.blankFrames)
            .put("ocr", m.ocrCalls).put("ocrMs", m.ocrMs).put("ocrMsMax", m.ocrMsMax).put("ocrPx", m.ocrPixels)
            .put("linesStarted", m.linesReported).put("captionLines", m.captionLines).put("linesFinal", m.linesFinal).put("gateFailed", m.gateFailed)
            .put("dropUi", m.dropUi).put("segments", m.segments).put("dupSuppressed", m.reactivated).put("dropMoving", m.moving).put("dropOutside", m.outside)
            .put("armCpuMs", (Debug.threadCpuTimeNanos() - r.cpuThreadStartNs) / 1_000_000)
            .put("procCpuMs", Process.getElapsedCpuTime() - r.cpuProcessStartMs).put("procCpuTotalMs", Process.getElapsedCpuTime())
            .put("heapKb", (rt.totalMemory() - rt.freeMemory()) / 1024).put("nativeKb", Debug.getNativeHeapAllocatedSize() / 1024)
        if (why != "periodic" || (r.lastMetricsAt - r.startedAt) % PSS_EVERY_MS < METRICS_EVERY_MS) j.put("pssKb", Debug.getPss())
        r.log.write(j.build())
    }

    override fun onGatesClosed() {
        handler.post { run?.let { leaveVideo(it, now(), "gates_closed") } }
    }

    override fun close() {
        handler.post {
            closing = true
            cancelBench = true
            stop("disconnect")
            receiver?.let { runCatching { host.service.unregisterReceiver(it) } }
            receiver = null
            finishShutdown()
        }
    }

    private fun finishShutdown() {
        if (closing && !pendingOcr && !benchmarking) thread.quitSafely()
    }

    /** The app-private, size-capped JSON-lines log (no backup: noBackupFilesDir; never logcat). */
    private class ArmLog(dir: File) {
        private val out: BufferedWriter
        private var bytes: Long
        private var capped = false

        init {
            if (!dir.isDirectory && !dir.mkdirs()) throw java.io.IOException("mkdirs")
            val f = File(dir, "log.jsonl")
            bytes = if (f.isFile) f.length() else 0L
            out = BufferedWriter(OutputStreamWriter(FileOutputStream(f, true), Charsets.UTF_8))
        }

        fun write(line: String) {
            if (capped) return
            try {
                val n = line.toByteArray(Charsets.UTF_8).size + 1L
                if (bytes + n > CAP_BYTES) {
                    capped = true
                    out.write("{\"r\":\"cap\"}\n")
                    out.flush()
                    return
                }
                out.write(line)
                out.write("\n")
                out.flush()
                bytes += n
            } catch (_: java.io.IOException) {
                capped = true
            }
        }

        fun close() {
            runCatching { out.close() }
        }

        companion object {
            const val CAP_BYTES: Long = 8L * 1024 * 1024
        }
    }

    companion object {
        const val ACTION: String = BuildConfig.APPLICATION_ID + ".debug.SUBTITLE_ARM"

        /** Testbed content only. Any other app needs a code change here. */
        val ALLOWED_PACKAGES: Set<String> = setOf("com.cognitivefirewall.testbed")
        private const val TAG = "CfSubtitleArm"
        private const val MAX_RUN_MS: Long = 6L * 60 * 60 * 1000
        private const val METRICS_EVERY_MS: Long = 10_000
        private const val PSS_EVERY_MS: Long = 30_000
        private const val VERDICT_FRESH_MS: Long = 5_000

        /** Simplified, traditional, English and an emoji: the exporter checks the bytes decode to exactly this. */
        const val CHECK: String = "简体 繁體 English 😀"

        fun attach(host: ServiceExperimentHost): SubtitleArm = SubtitleArm(host).also { it.register() }
    }
}

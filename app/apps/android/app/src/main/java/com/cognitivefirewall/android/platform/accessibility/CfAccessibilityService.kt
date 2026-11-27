package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.app.videoSubtitlesConsented
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.platform.subtitle.ContinuousSubtitleCapture
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.cognitivefirewall.android.CfApplication
import com.cognitivefirewall.android.app.AppGraph
import com.cognitivefirewall.android.app.OverlayRelay
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.pipeline.ForegroundWindow
import com.cognitivefirewall.android.core.pipeline.OverlayLabelEvent
import com.cognitivefirewall.android.core.pipeline.ReadingEvent
import com.cognitivefirewall.android.core.pipeline.TextRead
import com.cognitivefirewall.android.core.pipeline.TextSupplier
import com.cognitivefirewall.android.data.SecureIds
import com.cognitivefirewall.android.platform.capture.FrameForeground
import com.cognitivefirewall.android.platform.capture.FrameSettle
import com.cognitivefirewall.android.platform.capture.MainScheduler
import com.cognitivefirewall.android.platform.capture.ShotApi
import com.cognitivefirewall.android.platform.capture.ShotRequest
import com.cognitivefirewall.android.platform.capture.WindowScreenshotter
import com.cognitivefirewall.android.platform.capture.WindowShotCapture
import com.cognitivefirewall.android.platform.capture.WindowShotFrame
import com.cognitivefirewall.android.platform.capture.WindowShotPlanner
import com.cognitivefirewall.android.platform.notifications.KeepAlive
import com.cognitivefirewall.android.platform.experiment.ServiceExperiment
import com.cognitivefirewall.android.platform.experiment.ReadingTraceBinding
import com.cognitivefirewall.android.platform.experiment.ServiceExperimentBinding
import com.cognitivefirewall.android.platform.experiment.ServiceExperimentHost
import com.cognitivefirewall.android.platform.overlay.AccessibilityOverlayChip
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Accessibility service ("Reading companion"; NOT an accessibility tool:
 * isAccessibilityTool=false, Play policy). Primary Global A channel on Android; also the foreground-app
 * wake signal and the recording-mode frame gate.
 *
 * Per event it uses ONLY metadata: the event type, AccessibilityEvent.getPackageName() and getWindows()
 * (window types, bounds, multi-window, other visible packages, IME). It never calls getSource() and never
 * reads event text. Content is reached only through guards, only when the scope-aware foreground decision
 * says `scan` for that verified package at that instant, inside an ACTIVE accessibility session, and only
 * when the ScanCoordinator invokes the lazy accessor of an observation it qualified:
 * - node text and node structure: [NodeReadGuard] (AccessibilityNodeAccess.kt), via [ReadingCompanion];
 * - window screenshots for OCR: [WindowShotFrame] / [WindowShotCapture] (only the permitted app's window, API
 *   34+, captured when OCR is invoked; secure windows stay unscanned; any window event between the decision
 *   and the pixels discards them);
 * - live captions (experiment, off by default; never during calls): [CaptionReadGuard].
 * In Private Mode or with no mode selected every event is ignored, and so is every event nothing could use
 * right now ([ForegroundMetadataPolicy]). Below API 33 no window root is fetched at all ([RootFetchPolicy]).
 *
 * Battery / perf: node-structure reads are EVENT-DRIVEN and run on a background
 * reader thread, scheduled by [ReadCadence]. Nothing is read unless a permitted app is in front with the gates open;
 * content-changed / scrolled events are subscribed at runtime only while it is ([ContentEventSubscription]) and count
 * only when their OS-provided package is that app; a burst is debounced into one read, a new item gets dwell-aligned
 * follow-ups, and then reads stop until something changes (a keep-fresh read only while the pipeline still processes
 * the item). The fixed 1 s tick remains only for the off-by-default live-caption experiment. Screen off / lock,
 * Pause, Stop or any other closed gate cancel everything at once.
 *
 * Always-on: connecting reports ACCESSIBILITY_SERVICE_AVAILABLE with a fresh id (the reducer decides
 * whether the reading companion resumes); unbind / destroy reports it lost. No ongoing notification.
 */
class CfAccessibilityService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var monitor: ForegroundMonitor? = null

    @Volatile
    private var sampler: WindowSampler? = null

    @Volatile
    private var guard: NodeReadGuard? = null

    @Volatile
    private var nodes: ServiceNodeAccess? = null
    private var captionAccess: ServiceCaptionNodeAccess? = null
    private var captionGuard: CaptionReadGuard? = null

    @Volatile
    private var reading: ReadingCompanion? = null
    private var shotCapture: WindowShotCapture<Bitmap>? = null
    private var screenshotter: WindowScreenshotter? = null
    private var captions: LiveCaptionCoordinator? = null
    private var videoSubtitles: ContinuousSubtitleCapture? = null
    private var videoSettingsJob: Job? = null
    private var overlay: AccessibilityOverlayChip? = null

    /** Debug builds only (ServiceExperimentBinding in src/debug); always null in release builds. */
    private var experiment: ServiceExperiment? = null
    private var ticking = false
    private val tick = Runnable { onTick() }

    // Event-driven reading: this state is main-thread only; the reads themselves run on [reader].
    private val cadence = ReadCadence(ReadCadence.Config(requireScrollSettle = true))
    private var readerThread: HandlerThread? = null
    private var reader: Handler? = null
    private var readInFlight = false
    private var readGeneration = 0
    private var companionDirty = false
    private var contentSubscribed = false
    /**
     * Video players (e.g. YouTube) draw on a SurfaceView marked not important for accessibility,
     * so the minimal tree has no video node and the video-subtitle capture never found the video. While that feature is
     * consented AND a permitted app is in front, the service also asks for not-important views (runtime only); otherwise the
     * minimal tree is kept.
     */
    private var mediaViewsIncluded = false
    private var gatesJob: Job? = null
    private val readTimer = Runnable { onReadTimer() }
    private val foregroundRetry = ForegroundRetry()
    private val foregroundRetryTimer = Runnable {
        if (readingReady()) {
            ReadingTraceBinding.diagnostic(18, foregroundRetry.attempts.toLong())
            sampleForeground(null, null)
        } else {
            cancelForegroundRetry()
        }
    }

    /** Window events seen (metadata only: a counter and a monotonic time; never content). */
    private val windowEvents = WindowEventClock(SystemClock::elapsedRealtime)

    private val mainScheduler = object : MainScheduler {
        override fun postDelayed(delayMs: Long, token: Any, block: () -> Unit) {
            main.postAtTime(Runnable { block() }, token, SystemClock.uptimeMillis() + delayMs)
        }

        override fun cancel(token: Any) {
            main.removeCallbacksAndMessages(token)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val graph = (application as? CfApplication)?.graph ?: return
        val chipHolder = arrayOfNulls<AccessibilityOverlayChip>(1)
        val windowSampler = WindowSampler(this, ownOverlay = { chipHolder[0]?.shownBounds })
        val foreground = graph.newForegroundMonitor()
        sampler = windowSampler
        monitor = foreground
        nodes = ServiceNodeAccess(this)
        captionAccess = ServiceCaptionNodeAccess(this)
        val nodeGuard = NodeReadGuard(
            snapshot = { graph.controller.snapshot },
            gates = { graph.controller.gates() },
            freshObservation = { windowSampler.observe(null, null, nowIso()) },
            decide = foreground::decide,
        )
        guard = nodeGuard
        val salt = SecureIds.base64Url(32) // per-connection, memory only: item identities never leave the process
        val keys = ItemKeys { salt }
        val captionCoordinator = LiveCaptionCoordinator(
            sdkInt = Build.VERSION.SDK_INT,
            enabled = { graph.captureFeatures.value.liveCaptions },
            snapshot = { graph.controller.snapshot },
            gates = { graph.controller.gates() },
            pipeline = graph.pipeline,
            decide = foreground::decide,
            readCaption = ::guardedCaptionRead,
            monoNowMs = SystemClock::elapsedRealtime,
            inCall = { CallState.inCallOrVoip(this) },
            itemKeyFor = keys::caption,
            // The caption experiment runs on the legacy engine only (the reading flow does not take caption fragments).
            engineAvailable = { graph.legacyAnalysisAvailable },
        )
        captions = captionCoordinator
        captionGuard = CaptionReadGuard(
            snapshot = { graph.controller.snapshot },
            plan = {
                val ws = windowSampler.sample(null, null, nowIso(), withOwners = true)
                captionCoordinator.planFor(ws, null)
            },
        )
        val capture = if (ShotApi.of(Build.VERSION.SDK_INT) != ShotApi.NONE) {
            val screenshotter = WindowScreenshotter(this, ocr = graph.ocr, scope = graph.appScope).also { this.screenshotter = it }
            WindowShotCapture(
                sdkInt = Build.VERSION.SDK_INT,
                featureEnabled = { graph.captureFeatures.value.windowScreenshots },
                snapshot = { graph.controller.snapshot },
                gates = { graph.controller.gates() },
                // No screenshot is taken when it could not be read (OCR unavailable on this device).
                pipelineAcceptsFrames = { graph.pipeline.wantsFrames() && graph.ocr.available },
                freshSample = { windowSampler.sample(null, null, nowIso(), withOwners = false) },
                decide = foreground::decide,
                shots = screenshotter,
                ocr = screenshotter,
                release = { it.recycle() },
                monoNowMs = SystemClock::elapsedRealtime,
                windowGeneration = windowEvents::generation,
            )
        } else {
            null
        }
        shotCapture = capture
        val thread = HandlerThread("cf-reader", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
        readerThread = thread
        reader = Handler(thread.looper)
        val companion = ReadingCompanion(
            sdkInt = Build.VERSION.SDK_INT,
            windowShotsEnabled = { graph.captureFeatures.value.windowScreenshots },
            snapshot = { graph.controller.snapshot },
            gates = { graph.controller.gates() },
            pipeline = graph.pipeline,
            decide = foreground::decide,
            readStructure = { pkg -> guardedStructureRead(pkg) },
            textFor = { item -> guardedTextSupplier(item, keys) },
            keys = keys,
            frameFor = capture?.let { c -> { request: ShotRequest -> WindowShotFrame(SecureIds.opaqueId(), request, mainScheduler, c::capture) } },
            monoNowMs = SystemClock::elapsedRealtime,
            // ReadCadence owns the read rate (min interval, debounce, dwell follow-ups); this is only a backstop.
            continuousVideoEnabled = { graph.captureFeatures.value.videoSubtitlesConsented },
            minSampleIntervalMs = COMPANION_BACKSTOP_MS,
        )
        reading = companion
        val chip = AccessibilityOverlayChip(
            service = this,
            anchors = { key -> companion.anchorFor(key) },
            stillAllowed = { graph.settingsStore.nudgePreferences.value.overlayLabels && graph.controller.gates().canAutoAlert },
            currentItem = { companion.currentItemKey },
            textLocale = graph.textLocale,
        )
        chipHolder[0] = chip
        overlay = chip
        graph.overlayRelay.target = object : OverlayRelay.Target {
            override fun show(event: OverlayLabelEvent) = chip.show(event)

            override fun clear() = chip.clear()
        }
        graph.currentForegroundSource = { windowSampler.observe(null, null, nowIso()) }
        graph.currentWindowSource = { activeWindow(windowSampler) }
        graph.frameForegroundSource = ::recordingFrameForeground
        graph.accessibilityState.setConnected(true)
        graph.controller.onAccessibilityServiceConnected()
        ReadingTraceBinding.diagnostic(19, 1)
        // The binding keeps the process active again; scam alerts held minimal may come back in full.
        graph.notifications.onKeepAliveGained(KeepAlive.ACCESSIBILITY)
        // Screen off / lock, Pause, Stop, an outdated disclosure: the gates close without any window event; stop at once.
        gatesJob = graph.appScope.launch {
            graph.controller.state.map { it.gates.canAutoAnalyze }.distinctUntilChanged().collect { open ->
                if (!open) {
                    main.post {
                        resetCapture()
                        experiment?.onGatesClosed()
                    }
                }
            }
        }
        videoSubtitles = ContinuousSubtitleCapture(
            experimentHost(graph, windowSampler, foreground),
            ocr = graph.ocr,
            // The reading flow takes video subtitles (ScanCoordinator.observeVideoSubtitle); the legacy engine is only the
            // fallback when no reading flow runs.
            enabled = { graph.captureFeatures.value.videoSubtitlesConsented && (graph.pipeline.automaticAnalysisAvailable || graph.legacyAnalysisAvailable) },
            epoch = { graph.controller.snapshot.session.epoch },
            selected = { pkg -> com.cognitivefirewall.android.core.gating.lookupGrant(graph.grantStore.grants.value, pkg)?.status == AppGrantStatus.ALLOWED },
            submit = graph.pipeline::submitVideoSubtitle,
            trace = ServiceExperimentBinding::captureRecord,
            cancelPending = graph.pipeline::stopVideoSubtitles,
        )
        videoSettingsJob = graph.appScope.launch {
            graph.captureFeatures.collect { features -> main.post {
                if (!features.videoSubtitlesConsented) {
                    graph.pipeline.stopVideoSubtitles()
                    videoSubtitles?.stop()
                } else videoSubtitles?.refresh()
                updateSubscription()
            } }
        }
        videoSubtitles?.refresh()
        // Debug-only experiments (release: the binding returns null and the host is never built). Never fatal.
        experiment = try {
            ServiceExperimentBinding.create { experimentHost(graph, windowSampler, foreground) }
        } catch (_: RuntimeException) {
            null
        }
    }

    /** The guarded reads an experiment may use (the same guards as the product's reads); metadata in, nothing sent. */
    private fun experimentHost(graph: AppGraph, windowSampler: WindowSampler, foreground: ForegroundMonitor): ServiceExperimentHost =
        object : ServiceExperimentHost {
            override val service: AccessibilityService get() = this@CfAccessibilityService

            override fun sampleWindows(): WindowsSample = windowSampler.sample(null, null, nowIso(), withOwners = false)

            override fun decide(observation: ForegroundObservation): ForegroundDecision = foreground.decide(observation)

            override fun readStructure(expectedPackage: String): StructureRead? = guardedStructureRead(expectedPackage)

            override fun <T> readNodes(expectedPackage: String, read: (AccessibilityNodeInfo) -> T?): T? {
                val g = guard ?: return null
                val access = nodes ?: return null
                return g.readIfPermitted(expectedPackage, access, read).valueOrNull()
            }

            override fun sessionReady(): Boolean =
                WindowShotPlanner.isAccessibilitySession(graph.controller.snapshot) && graph.controller.gates().canAutoAnalyze

            override fun windowGeneration(): Long = windowEvents.generation()

            override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
        }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val type = event.eventType
        ReadingTraceBinding.diagnostic(13, type.toLong())
        // Content / scroll events (subscribed only while a permitted app is in front): the OS-provided package only,
        // no window read here; they merely (re)schedule the debounced read.
        if (ContentEventSubscription.isContentEvent(type)) {
            onContentEvent(event.packageName?.toString(), type == AccessibilityEvent.TYPE_VIEW_SCROLLED)
            return
        }
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        // First, before any policy: pending screenshots / recording frames compare against this (no content).
        windowEvents.onWindowEvent()
        // A new window of the permitted app restarts the reading flow's 1.5 s. Package metadata only.
        val active = cadence.activePackage
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && active != null && event.packageName?.toString() == active) {
            readingEvent(ReadingEvent.WINDOW)
        }
        cancelForegroundRetry()
        // TYPE_WINDOWS_CHANGED is system-dispatched: its package says nothing about the foreground app.
        val stateChanged = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        sampleForeground(if (stateChanged) event.packageName?.toString() else null, if (stateChanged) event.windowId else null)
    }

    /** Window events and bounded retries share the same privacy gates and fresh metadata path. */
    private fun sampleForeground(eventPackage: String?, eventWindowId: Int?) {
        videoSubtitles?.refresh()
        val graph = (application as? CfApplication)?.graph ?: return
        val windowSampler = sampler ?: return
        val foreground = monitor ?: return
        // Private B / no mode / nothing that could use it right now: no getWindows(), no root lookup.
        val sampleAllowed = ForegroundMetadataPolicy.shouldSample(graph.controller.snapshot, graph.controller.gates(), graph.settingsStore.wakeApps.value.isNotEmpty())
        ReadingTraceBinding.diagnostic(14, if (sampleAllowed) 1 else 0)
        if (!sampleAllowed) {
            foreground.reset()
            resetCapture()
            return
        }
        val ws = windowSampler.sample(eventPackage, eventWindowId, nowIso(), withOwners = graph.captureFeatures.value.liveCaptions)
        val outcome = foreground.onObservation(ws.observation)
        ReadingTraceBinding.diagnostic(2, outcome.decision?.reason?.ordinal?.toLong() ?: -1)
        ReadingTraceBinding.diagnostic(3, ws.observation.otherWindowTypes.orEmpty().fold(0L) { mask, type -> mask or (1L shl type.ordinal) })
        ReadingTraceBinding.diagnostic(15, ForegroundObservationBuilder.diagnosticFlags(eventPackage, ws.windows))
        ReadingTraceBinding.diagnostic(16, ws.windows.count { it.type == WindowType.APPLICATION }.toLong())
        ReadingTraceBinding.diagnostic(17, ws.windows.count { it.type == WindowType.SYSTEM && !it.systemBar }.toLong())
        onWindows(ws, eventPackage, outcome.decision)
        foregroundRetry.nextDelayMs(outcome.decision?.reason, readingReady())?.let { delay ->
            main.postDelayed(foregroundRetryTimer, delay)
        }
    }

    private fun cancelForegroundRetry() {
        main.removeCallbacks(foregroundRetryTimer)
        foregroundRetry.reset()
    }

    /** 1 s ticks for the live-caption experiment only (off by default); reading is scheduled by [ReadCadence]. */
    private fun onTick() {
        ticking = false
        val graph = (application as? CfApplication)?.graph ?: return
        val windowSampler = sampler ?: return
        if (!ForegroundMetadataPolicy.shouldSample(graph.controller.snapshot, graph.controller.gates(), false)) {
            resetCapture()
            return
        }
        val ws = windowSampler.sample(null, null, nowIso(), withOwners = graph.captureFeatures.value.liveCaptions)
        captions?.onSample(ws, null)
        updateTicker()
    }

    private fun updateTicker() {
        val want = captions?.wantsTicks == true
        if (want && !ticking) {
            ticking = true
            main.postDelayed(tick, TICK_MS)
        } else if (!want && ticking) {
            ticking = false
            main.removeCallbacks(tick)
        }
    }

    /** One window event's sample: the monitor's fresh scope-aware decision says whether a permitted app is in front. */
    private fun onWindows(ws: WindowsSample, eventPackage: String?, decision: ForegroundDecision?) {
        val pkg = decision?.appId
        val permitted = decision != null && decision.action == ForegroundAction.SCAN && pkg != null && readingReady()
        if (permitted && pkg != null) {
            cadence.onPermittedForeground(pkg, SystemClock.elapsedRealtime())
        } else {
            leaveReading()
        }
        // The companion's own reset runs on the reader thread: a chip must go now, not after that.
        overlay?.onCurrentItem(if (permitted) reading?.currentItemKey else null)
        captions?.onSample(ws, eventPackage)
        updateSubscription()
        scheduleRead()
        updateTicker()
    }

    /** Cheap preconditions (no binder call): Global A, an ACTIVE accessibility session, open gates, an engine. */
    private fun readingReady(): Boolean {
        val graph = (application as? CfApplication)?.graph ?: return false
        return WindowShotPlanner.isAccessibilitySession(graph.controller.snapshot) && graph.controller.gates().canAutoAnalyze &&
            graph.pipeline.automaticAnalysisAvailable
    }

    private fun onContentEvent(eventPackage: String?, scroll: Boolean) {
        if (scroll) videoSubtitles?.boundary() else videoSubtitles?.refresh()
        val now = SystemClock.elapsedRealtime()
        if (!cadence.onContentEvent(eventPackage, scroll, now)) return
        // A scroll of the permitted app (the cadence checked the OS-provided package) restarts the reading flow's dwell.
        if (scroll) readingEvent(ReadingEvent.SCROLL, now)
        scheduleRead()
    }

    /** Hands a scroll / window / leave event to the reading flow (queued on the pipeline thread; metadata only). */
    private fun readingEvent(event: ReadingEvent, at: Long = SystemClock.elapsedRealtime()) {
        try {
            (application as? CfApplication)?.graph?.onReadingEvent(event, at)
        } catch (_: RuntimeException) {
        }
    }

    private fun scheduleRead() {
        main.removeCallbacks(readTimer)
        if (readInFlight) return // rescheduled when the read in flight reports back
        val at = cadence.nextAt() ?: return
        main.postDelayed(readTimer, (at - SystemClock.elapsedRealtime()).coerceAtLeast(0))
    }

    /** Main thread: decide whether a read is due; the read itself runs on the reader thread, never on this one. */
    private fun onReadTimer() {
        val reason = cadence.reasonAt(SystemClock.elapsedRealtime())
        if (reason == null) {
            scheduleRead()
            return
        }
        val graph = (application as? CfApplication)?.graph ?: return
        if (!ForegroundMetadataPolicy.shouldSample(graph.controller.snapshot, graph.controller.gates(), false) || !readingReady()) {
            resetCapture()
            return
        }
        if (reason == ReadCadence.Reason.KEEP_FRESH && !graph.pipeline.processingAutomatic) {
            cadence.onPipelineIdle() // the item is done: no more reads until the next event
            scheduleRead()
            return
        }
        val r = reader ?: return
        val generation = readGeneration
        readInFlight = true
        companionDirty = true
        if (!r.post { readOnReaderThread(generation) }) readInFlight = false
    }

    /** Reader thread: one fresh window sample, then the companion's guarded, bounded structure read. */
    private fun readOnReaderThread(generation: Int) {
        val graph = (application as? CfApplication)?.graph
        val windowSampler = sampler
        val companion = reading
        val at = SystemClock.elapsedRealtime()
        var step: ReadingStep? = null
        var key: String? = null
        if (graph != null && windowSampler != null && companion != null &&
            ForegroundMetadataPolicy.shouldSample(graph.controller.snapshot, graph.controller.gates(), false)
        ) {
            val ws = windowSampler.sample(null, null, nowIso(), withOwners = false)
            val result = companion.onSample(ws)
            step = result
            ReadingTraceBinding.diagnostic(4, result.ordinal.toLong())
            key = companion.currentItemKey
        }
        main.post { onReadDone(generation, at, step, key) }
    }

    private fun onReadDone(generation: Int, at: Long, step: ReadingStep?, key: String?) {
        readInFlight = false
        if (generation != readGeneration) {
            scheduleRead() // the foreground changed meanwhile: this result is stale
            return
        }
        val left = step == null || step == ReadingStep.PRECONDITION || step == ReadingStep.NOT_SCAN
        when {
            left -> leaveReading()
            step == ReadingStep.THROTTLED -> Unit
            else -> cadence.onRead(at, key)
        }
        overlay?.onCurrentItem(if (left) null else key)
        updateSubscription()
        scheduleRead()
    }

    /** Nothing in front may be read: cancel the timer, drop a read in flight and forget the companion's per-app state. */
    private fun leaveReading() {
        // Screen off / lock, another or a blocked app, Pause / Stop: the reading flow forgets its dwell and session.
        if (cadence.activePackage != null) readingEvent(ReadingEvent.LEAVE)
        if (cadence.activePackage != null || readInFlight) readGeneration++
        cadence.leave()
        main.removeCallbacks(readTimer)
        if (companionDirty) {
            companionDirty = false
            val companion = reading
            reader?.post { companion?.reset() }
        }
    }

    /** Content / scroll events only while a permitted app is in front (one setServiceInfo per transition). */
    private fun updateSubscription() {
        val want = cadence.wantsContentEvents
        val wantMedia = want && ((application as? CfApplication)?.graph?.captureFeatures?.value?.videoSubtitlesConsented == true)
        if (want == contentSubscribed && wantMedia == mediaViewsIncluded) return
        val info = try {
            serviceInfo
        } catch (_: RuntimeException) {
            null
        } ?: return
        info.eventTypes = ContentEventSubscription.eventTypes(info.eventTypes, want)
        val notImportant = android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        info.flags = if (wantMedia) info.flags or notImportant else info.flags and notImportant.inv()
        try {
            serviceInfo = info
            contentSubscribed = want
            mediaViewsIncluded = wantMedia
        } catch (_: RuntimeException) {
            // Keep the old subscription: content events of any other package are ignored by the cadence anyway.
        }
    }

    private fun resetCapture() {
        videoSubtitles?.refresh()
        cancelForegroundRetry()
        leaveReading()
        overlay?.removeNow()
        captions?.clear()
        updateSubscription()
        updateTicker()
    }

    /** The active application window right now, one getWindows() pass (metadata only). Any thread. */
    private fun activeWindow(windowSampler: WindowSampler): ForegroundWindow? {
        val ws = windowSampler.sample(null, null, nowIso(), withOwners = false)
        val pkg = ws.observation.packageName ?: return null
        val target = WindowShotCapture.targetWindow(ws.windows, pkg) ?: return null
        // The decision itself is made by the coordinator on this one atomic read; an unknown id is never valid.
        return if (target.windowId >= 0) ForegroundWindow(ws.observation, target.windowId) else null
    }

    /**
     * The pipeline may invoke this at most once, after its own gates; the guard re-checks everything, and inside the same
     * guarded read the screen must still be [item] (same window, same item key), else nothing is read.
     */
    private fun guardedTextSupplier(item: TextItemRef, keys: ItemKeys): TextSupplier = object : TextSupplier {
        override fun read(): String? = (readItem() as? TextRead.Text)?.value

        override fun readItem(): TextRead {
            val g = guard
            val access = nodes
            if (g == null || access == null) return TextRead.Text(null)
            val result = g.readIfPermitted(item.packageName, access) { root -> VisibleTextExtractor.extract(root, item, keys) }
            ReadingTraceBinding.diagnostic(5, (result as? GuardedRead.Refused)?.why?.ordinal?.toLong() ?: -1)
            return result.valueOrNull() ?: TextRead.Text(null)
        }
    }

    private fun guardedStructureRead(expectedPackage: String): StructureRead? {
        val g = guard ?: return null
        val access = nodes ?: return null
        val result = g.readIfPermitted(expectedPackage, access, RegionNodeExtractor::extract)
        ReadingTraceBinding.diagnostic(6, (result as? GuardedRead.Refused)?.why?.ordinal?.toLong() ?: -1)
        return result.valueOrNull()
    }

    private fun guardedCaptionRead(captionWindowId: Int, expectedApp: String): String? {
        val g = captionGuard ?: return null
        val access = captionAccess ?: return null
        return g.readIfPermitted(captionWindowId, expectedApp, access, CaptionTextExtractor::extract)
    }

    /**
     * Recording-mode frame gate (called from the frame thread, only after the frame sampler's own gates):
     * a fresh getWindows() sample and the scope-aware decision. Anything but `scan` blocks the frame, and so
     * does any window event in the last [FrameSettle.SETTLE_MS].
     */
    private fun recordingFrameForeground(): FrameForeground {
        val windowSampler = sampler ?: return FrameForeground.NOT_CONNECTED
        val foreground = monitor ?: return FrameForeground.NOT_CONNECTED
        if (!FrameSettle.settled(windowEvents.lastEventAt(), SystemClock.elapsedRealtime())) return FrameForeground.BLOCKED
        val d = foreground.decide(windowSampler.observe(null, null, nowIso()))
        return if (d.action == ForegroundAction.SCAN) FrameForeground.ALLOWED else FrameForeground.BLOCKED
    }

    private fun nowIso(): String = IsoTime.formatMillis(System.currentTimeMillis())

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        // The system's binding kept the process active; without it the process may become cached and miss the next
        // SCREEN_OFF, so the current nudge is removed now (after disconnect(): the gates are closed first) and the scam
        // alerts stay minimal until a keep-alive is back.
        (application as? CfApplication)?.graph?.notifications?.onKeepAliveLost(KeepAlive.ACCESSIBILITY)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    private fun disconnect() {
        cancelForegroundRetry()
        videoSettingsJob?.cancel()
        videoSettingsJob = null
        videoSubtitles?.close()
        videoSubtitles = null
        ReadingTraceBinding.diagnostic(19, 0)
        experiment?.let { e -> runCatching { e.close() } }
        experiment = null
        main.removeCallbacks(tick)
        ticking = false
        gatesJob?.cancel()
        gatesJob = null
        main.removeCallbacks(readTimer)
        readingEvent(ReadingEvent.LEAVE)
        cadence.leave()
        readGeneration++
        readInFlight = false
        companionDirty = false
        contentSubscribed = false
        overlay?.removeNow()
        overlay = null
        monitor?.reset()
        monitor = null
        sampler?.clear()
        sampler = null
        guard = null
        nodes = null
        captionGuard = null
        captionAccess = null
        val companion = reading
        reading = null
        val r = reader
        if (r == null || !r.post { companion?.clear() }) companion?.clear()
        readerThread?.quitSafely() // runs the clear above first; a read in flight reports to a stale generation
        readerThread = null
        reader = null
        shotCapture?.clear()
        shotCapture = null
        screenshotter?.close()
        screenshotter = null
        captions?.clear()
        captions = null
        val graph: AppGraph = (application as? CfApplication)?.graph ?: return
        // Free the OCR models (inference in flight finishes first); recording mode or a manual image loads them again.
        graph.ocr.unload()
        graph.overlayRelay.target = null
        graph.currentForegroundSource = null
        graph.currentWindowSource = null
        graph.frameForegroundSource = null
        graph.pipeline.stopVideoSubtitles()
        graph.accessibilityState.setConnected(false)
        graph.controller.onAccessibilityServiceDisconnected()
    }

    private companion object {
        const val TICK_MS = 1_000L
        const val COMPANION_BACKSTOP_MS = 250L
    }
}

/** AudioManager.getMode() (no permission needed) → [CallModes]. Unknown or failing ⇒ "in a call" (fail closed). */
internal object CallState {
    fun inCallOrVoip(context: android.content.Context): Boolean = try {
        val am = context.getSystemService(android.media.AudioManager::class.java)
        am == null || CallModes.inCall(am.mode)
    } catch (_: RuntimeException) {
        true
    }
}

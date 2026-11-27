package com.cognitivefirewall.android.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.inputmethod.InputMethodManager
import com.cognitivefirewall.android.BuildConfig
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.PromptRecord
import com.cognitivefirewall.android.core.gating.SelectiveAppsConfig
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.digest.DigestRecorder
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.pipeline.AlertNotifier
import com.cognitivefirewall.android.core.pipeline.CoordinatorPipeline
import com.cognitivefirewall.android.core.pipeline.AutomaticOutcome
import com.cognitivefirewall.android.platform.experiment.ReadingTraceBinding
import com.cognitivefirewall.android.core.pipeline.ForegroundWindow
import com.cognitivefirewall.android.core.pipeline.FrameHandle
import com.cognitivefirewall.android.core.pipeline.HistoryExcerptRecorder
import com.cognitivefirewall.android.core.pipeline.NudgeSink
import com.cognitivefirewall.android.core.pipeline.OcrEngine
import com.cognitivefirewall.android.core.pipeline.OcrResult
import com.cognitivefirewall.android.core.pipeline.OverlayLabelEvent
import com.cognitivefirewall.android.core.pipeline.OverlaySink
import com.cognitivefirewall.android.core.pipeline.PipelineClock
import com.cognitivefirewall.android.core.pipeline.ScanCoordinator
import com.cognitivefirewall.android.core.pipeline.ScanCoordinatorConfig
import com.cognitivefirewall.android.core.pipeline.ScanCoordinatorDeps
import com.cognitivefirewall.android.core.pipeline.ScanPipeline
import com.cognitivefirewall.android.core.pipeline.SelectiveAppsAccess
import com.cognitivefirewall.android.data.DataStoreDigestPersistence
import com.cognitivefirewall.android.platform.ondevice.FreeTierBinding
import com.cognitivefirewall.android.freetier.OnDeviceScanTransport
import com.cognitivefirewall.android.freetier.TierSwitchTransport
import com.cognitivefirewall.android.ui.uiLocaleOf
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.asCoroutineDispatcher
import com.cognitivefirewall.android.data.DataStoreGrantPersistence
import com.cognitivefirewall.android.data.DataStoreExcerptPersistence
import com.cognitivefirewall.android.data.DataStoreHistoryPersistence
import com.cognitivefirewall.android.data.HistoryExcerptStore
import com.cognitivefirewall.android.data.KeystoreExcerptCipher
import com.cognitivefirewall.android.data.GrantStore
import com.cognitivefirewall.android.data.HistoryStore
import com.cognitivefirewall.android.data.InstallIdentityStore
import com.cognitivefirewall.android.data.ProtectionSettingsStore
import com.cognitivefirewall.android.data.SecureIds
import com.cognitivefirewall.android.platform.accessibility.AccessibilityServiceState
import com.cognitivefirewall.android.platform.apps.AndroidInstalledApps
import com.cognitivefirewall.android.platform.apps.AppLabels
import com.cognitivefirewall.android.platform.apps.InstalledAppsBinding
import com.cognitivefirewall.android.platform.apps.ReadingApps
import com.cognitivefirewall.android.ui.model.InstalledAppsPort
import com.cognitivefirewall.android.ui.reminder.ReadingPost
import com.cognitivefirewall.android.ui.reminder.ReadingReminderCollector
import com.cognitivefirewall.android.platform.accessibility.ForegroundMonitor
import com.cognitivefirewall.android.platform.accessibility.GrantSource
import com.cognitivefirewall.android.platform.capture.AndroidCapabilityProbe
import com.cognitivefirewall.android.platform.capture.AndroidCapturePort
import com.cognitivefirewall.android.platform.ocr.SharedOcr
import com.cognitivefirewall.android.platform.manual.AndroidImageTextExtractor
import com.cognitivefirewall.android.platform.capture.FrameForeground
import com.cognitivefirewall.android.platform.history.AndroidExcerptExpiryAlarm
import com.cognitivefirewall.android.platform.history.androidBootClock
import com.cognitivefirewall.android.platform.locale.appLanguageLocale
import com.cognitivefirewall.android.platform.notifications.ChannelRoutedNudgeSink
import com.cognitivefirewall.android.platform.notifications.ProtectionNotifications
import com.cognitivefirewall.android.platform.notifications.SensitiveConfirmTokens
import com.cognitivefirewall.android.platform.wake.AndroidScreenProbe
import com.cognitivefirewall.android.platform.wake.ScreenStateReceiver
import com.cognitivefirewall.android.ui.model.ControllerProtectionPort
import com.cognitivefirewall.android.ui.model.ImageTextExtractor
import com.cognitivefirewall.android.ui.model.PlatformStatus
import com.cognitivefirewall.android.ui.model.ProtectionPort
import com.cognitivefirewall.android.ui.model.WakeAppsPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Process-wide object graph (manual DI). Created once in CfApplication.onCreate. Nothing here starts
 * capture: the controller boots into a session-less state and only a user tap can request consent.
 */
class AppGraph(context: Context) {
    private val app: Context = context.applicationContext

    /**
     * The language of the scan coordinator's texts (nudge and label copy), fixed at process start: the app's language,
     * also when Android started this process for the accessibility service (whose configuration still has the phone's
     * language until an Activity runs; platform/locale AppLanguage). The overlay chip's app name is resolved in this same
     * language, so a chip never shows two languages ("戳泡泡 · <English label>").
     */
    val textLocale: UiLocale = uiLocaleOf(appLanguageLocale(app))

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settingsStore = ProtectionSettingsStore(app, appScope)

    /**
     * Installed launcher apps for the app picker (`<queries>` LAUNCHER; labels and ids only). Debug builds may add invented demo
     * rows on a shell command (InstalledAppsBinding in src/debug); release builds list the real apps only.
     */
    val installedApps: InstalledAppsPort = InstalledAppsBinding.wrap(AndroidInstalledApps(app, appScope), appScope)
    val identityStore = InstallIdentityStore(app)
    /**
     * The excerpt a shown nudge, label or scam alert displayed, AES-GCM encrypted with its own Keystore key,
     * deleted after 24 hours (in-process timer + an inexact wake-up alarm, platform/history) and with its row ("Delete all
     * local data", "Delete local history"); never uploaded.
     */
    val historyExcerpts = HistoryExcerptStore(
        DataStoreExcerptPersistence(app),
        KeystoreExcerptCipher(),
        clock = excerptClock(app),
        scope = appScope,
        bootClock = androidBootClock(app),
        alarm = AndroidExcerptExpiryAlarm(app),
    )
    val historyStore = HistoryStore(DataStoreHistoryPersistence(app), appScope, excerpts = historyExcerpts)

    /** OS app names for notifications and History (launcher apps via `<queries>` only). */
    val appLabels = AppLabels(app)

    @Volatile
    private var selectiveConfig: SelectiveAppsConfig = runtimeSelectiveConfig(readingNeverScan())

    /** Current Selective Apps config: our own ids + the default HOME app and enabled IMEs never scanned. */
    fun selectiveConfig(): SelectiveAppsConfig = selectiveConfig

    /**
     * Re-resolve HOME/IME packages (they only ever narrow what may be scanned) and the app language; called for every new
     * foreground monitor, i.e. each time the accessibility service connects, and when the app picker opens.
     */
    fun refreshSelectiveConfig() {
        selectiveConfig = runtimeSelectiveConfig(runtimeNeverScan() + readingNeverScan())
    }

    /**
     * Never-selectable surfaces: every listed reading / literature app, by package id and, among the installed apps,
     * by OS label (ReadingApps.blockedPackagesAmong), is a never-scan surface, so the picker's classifyAppSensitivity and the
     * grant store treat it as BLOCKED too. The foreground gates (ForegroundMonitor, ScanCoordinator) add the same list on their
     * own and fail closed when it cannot be read; here a read failure adds nothing.
     */
    private fun readingNeverScan(): List<String> = try {
        ReadingApps.blockedPackagesAmong(installedApps.apps.value.orEmpty().map { it.packageName to it.label }).filter(::isWellFormedPackageName)
    } catch (_: RuntimeException) {
        emptyList()
    }

    init {
        // Apps listed only by their OS label join the never-scan list as soon as the installed apps are known.
        appScope.launch { installedApps.apps.collect { if (it != null) refreshSelectiveConfig() } }
    }

    /**
     * The runtime config. Its locale (decision.promptText, core/gating buildPromptText, the cross-platform contract) is the
     * app's language at the last refresh. The Android notification does not use it:
     * ProtectionNotifications.showAppPrompt builds the title and the Allow / Not Now / Never Ask Again buttons at post time
     * from the same resources as the body, since this snapshot keeps an old language while the service stays connected.
     * DEFAULT_SELECTIVE_APPS_CONFIG itself stays EN_US (pinned in selective-apps.v1.json).
     */
    private fun runtimeSelectiveConfig(extraNeverScan: List<String>): SelectiveAppsConfig =
        DEFAULT_SELECTIVE_APPS_CONFIG.withRuntimeSurfaces(ownPackageNames(), extraNeverScan).copy(locale = uiLocaleOf(appLanguageLocale(app)))

    val grantStore = GrantStore(DataStoreGrantPersistence(app), appScope) { selectiveConfig() }

    /**
     * The device scan pipeline: the ScanCoordinator port (core/pipeline) behind a holder that stays fail-closed until
     * [startPipeline] read the install salt. The coordinator is confined to [pipelineDispatcher] (one thread).
     */
    private val pipelineHolder = PipelineHolder()
    val pipeline: ScanPipeline get() = pipelineHolder
    private val pipelineDispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "cf-pipeline").apply { isDaemon = true } }.asCoroutineDispatcher()

    /**
     * Free tier: the on-device path (pre-split -> mmBERT student -> doubt layer -> law program; nothing leaves the
     * phone). Its model is not shipped: release builds have none (FreeTierBinding), debug builds use one a developer pushed
     * into app-private storage.
     */
    private val onDeviceTransport = OnDeviceScanTransport({ FreeTierBinding.installed(app) }, { FreeTierBinding.analyzer(app) }, power = { FreeTierBinding.power(app) })

    /**
     * The LEGACY engine (single-claim tiers). No relay and no remote inference, and the app has no network
     * permission. NONE = [NoAnalysisEngine]; ON_DEVICE = the old STUDENT-02 free tier above (debug builds only, `cmd tier`).
     * It serves only the caption and video-subtitle experiments (both off by default, each behind its own
     * consent) and manual analysis while the reading flow has no model. Release builds: always NONE.
     */
    private val legacyEngine: com.cognitivefirewall.android.core.pipeline.ScanTransport =
        TierSwitchTransport(none = NoAnalysisEngine, onDevice = onDeviceTransport) { FreeTierBinding.tier(app) }

    /** Whether the legacy engine can run (the caption / video-subtitle experiments start only then). */
    val legacyAnalysisAvailable: Boolean get() = legacyEngine.available

    /**
     * The coordinator's engine: manual analysis on the reading flow's analyzer when a model is ready (else the legacy engine,
     * i.e. an honest "Not analyzed" in release builds without a model); the legacy automatic calls on the legacy engine.
     */
    val analysisEngine: com.cognitivefirewall.android.core.pipeline.ScanTransport =
        com.cognitivefirewall.android.platform.ondevice.ReadingManualTransport(legacyEngine, analyzer = { readingAnalyzer()?.let(manualVerdicts::wrap) })

    /**
     * The law program's per-claim verdicts of the last manual analysis (memory only, taken once by the manual
     * ViewModel), so the result card shows them the way a reminder does (ui/manual ManualVerdicts).
     */
    val manualVerdicts = com.cognitivefirewall.android.ui.manual.ManualVerdictCapture()

    // ---------------------------------------------------------------------------------------------
    // The reading flow on the real read path (core/pipeline ReadingFlow, core/reading ReadingPipeline). Debug AND
    // release build it; without a model ([FreeTierBinding.readingModelReady] false) it reads nothing and the app says
    // "model not ready" (status_analysis_unavailable / analysis_engine_unavailable).
    // ---------------------------------------------------------------------------------------------

    /** The install salt, set by [startPipeline]; the flow is built only after it is known. */
    @Volatile private var readingSalt: String? = null

    /** One analyzer per process (the model loads once); rebuilt after [invalidateReadingModel]. Coordinator thread. */
    @Volatile private var cachedReadingAnalyzer: com.cognitivefirewall.android.core.reading.UnitAnalyzer? = null

    private fun readingAnalyzer(): com.cognitivefirewall.android.core.reading.UnitAnalyzer? {
        if (!FreeTierBinding.readingModelReady(app)) return null
        cachedReadingAnalyzer?.let { return it }
        return FreeTierBinding.readingAnalyzer(app)?.also { cachedReadingAnalyzer = it }
    }

    /** Debug model switch: the next read rebuilds the analyzer and the flow (its text-free memory carries over). */
    fun invalidateReadingModel() {
        cachedReadingAnalyzer = null
        readingFlow.invalidate()
    }

    /** Model state for status lines (layers shown truthfully). */
    fun readingModelStatus(): com.cognitivefirewall.android.platform.ondevice.StudentRuntimeStatus = FreeTierBinding.readingModelStatus(app)

    /** The reading flow's sink: each drain after a read groups what became showable into posts (ui/reminder ReadingReminders). */
    private val readingCollector: ReadingReminderCollector by lazy { newReadingReminderCollector() }

    private val readingDelivery = object : com.cognitivefirewall.android.core.pipeline.ReadingDelivery {
        override fun afterRead(holdMs: Long) {
            val posts = readingCollector.drain()
            if (posts.isNotEmpty()) appScope.launch { deliverReadingPosts(posts, holdMs) }
        }

        override fun releaseHeld() = releaseHeldReminders()

        override fun dropHeld() = reminderHolds.clear()
    }

    /**
     * The reading flow's text-free state (cf_reading_state: seen digests, sentence keys, held notification ids; never backed up,
     * deleted with local data and on consent withdrawal). Restored by [startPipeline].
     */
    val readingState = com.cognitivefirewall.android.data.ReadingStateStore(com.cognitivefirewall.android.data.DataStoreReadingStatePersistence(app), appScope)

    val readingFlow = com.cognitivefirewall.android.core.pipeline.ReadingFlowHost(
        modelReady = { FreeTierBinding.readingModelReady(app) },
        open = { ports ->
            val salt = readingSalt
            val analyzer = if (salt == null) null else readingAnalyzer()
            if (salt == null || analyzer == null) null else com.cognitivefirewall.android.core.reading.ReadingPipeline(
                ports = ports, analyzer = analyzer, sink = readingCollector, salt = salt,
                // Line A's splitter = the student's sentences.mjs port after the fullwidth ! ? are put back
                // next to CJK (cf-model-input-1), so the buffer's sentences are the ones the model is trained on.
                splitter = com.cognitivefirewall.android.freetier.text.ModelInput::splitSentences,
                // A sentence the user marked "Not right" is never reminded again on this phone.
                suppressedSentence = readingState.wrong::contains,
            )
        },
        delivery = readingDelivery,
        mono = SystemClock::elapsedRealtime,
        power = { com.cognitivefirewall.android.platform.ondevice.DevicePower.hint(app) },
        memory = readingState.memory,
    )

    /**
     * "Not right" (local only): the sentence's salted key (the sentence key under the install salt) goes into the
     * reading state's text-free marks, which the reading flow checks before any reminder. Nothing is stored as text, nothing
     * leaves the phone; "Delete all local data" and consent withdrawal clear it with the rest of the reading memory.
     */
    val wrongMarks: com.cognitivefirewall.android.data.WrongMarkPort =
        com.cognitivefirewall.android.data.SaltedWrongMarks(readingState) { identityStore.identity().hmacSalt }

    /** The installed coordinator pipeline (reading events and clears go straight to it); null until [startPipeline]. */
    @Volatile private var coordinatorPipeline: CoordinatorPipeline? = null

    /** A scroll / window / leave event of the permitted app (CfAccessibilityService; metadata only, any thread). */
    fun onReadingEvent(event: com.cognitivefirewall.android.core.pipeline.ReadingEvent, at: Long) {
        coordinatorPipeline?.onReadingEvent(event, at)
    }

    private val digestPersistence = DataStoreDigestPersistence(app, appScope)

    /** Fresh foreground / active-window metadata from the connected accessibility service (null while disconnected). */
    @Volatile
    var currentForegroundSource: (() -> ForegroundObservation?)? = null

    @Volatile
    var currentWindowSource: (() -> ForegroundWindow?)? = null

    /** Forwards overlay chips to the connected service (TYPE_ACCESSIBILITY_OVERLAY needs its context). */
    val overlayRelay = OverlayRelay()

    val capturePort = AndroidCapturePort(app)
    val notifications = ProtectionNotifications(app, appLabels)
    val accessibilityState = AccessibilityServiceState()
    val confirmTokens = SensitiveConfirmTokens()
    val screenProbe = AndroidScreenProbe(app)

    private val alertSlots = AtomicInteger(0)

    /**
     * Scam alerts: NORMAL notifications, template copy plus which item. Throws when nothing was posted (counted,
     * never retried).
     */
    private val alertNotifier = AlertNotifier { alert ->
        val posted = notifications.showRiskAlert(alert, alertSlots.incrementAndGet(), currentGates = { controller.gates() })
        check(posted) { "alert not posted" }
    }

    /**
     * Instant light nudges: a pop-up (heads-up) notification without sound or vibration, or a quiet one when
     * the user turned "Pop-up nudges" off; read at post time. Every source (text, window OCR, captions) follows it.
     */
    // The pop-up mode setting (not a "Pop-up nudges" switch) decides; the current NudgeEvent has no level, so only ALL pops up.
    private val nudgeSink: NudgeSink = ChannelRoutedNudgeSink(
        popUp = { com.cognitivefirewall.android.ui.reminder.ReminderDeliveryPolicy.legacyPopUp(reminderSettings.settings.value.deliveryMode) },
    ) { nudge, channelId ->
        notifications.showNudge(nudge, channelId, currentGates = { controller.gates() })
    }

    /**
     * Builds and installs the real pipeline (idempotent). Reads the install salt (app-private store, never
     * uploaded) and the stored digest first.
     */
    suspend fun startPipeline() {
        if (pipelineHolder.installed) return
        val identity = identityStore.identity()
        readingSalt = identity.hmacSalt
        // Copy the bundled model layers this phone will run out of the APK now (first start after install
        // or update; sha256-checked), off the coordinator's thread, so the first read does not wait for it. No model is loaded
        // here; nothing happens when the APK carries no model (or the packaging placeholder).
        appScope.launch(Dispatchers.IO) {
            runCatching { com.cognitivefirewall.android.platform.ondevice.BundledStudentRuntime.get(app).prepareFiles() }
        }
        // The reading flow's memory and held notifications from the last process (text-free; restored before any read).
        val state = try { readingState.load() } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
        readingFlow.restoreFrom(state?.memory)
        reminderRecords.load()
        state?.held?.let { reminderHolds.restore(it) }
        val digest = DigestRecorder(clock = System::currentTimeMillis, persistence = digestPersistence)
        digest.restore(digestPersistence.load())
        val videoResultMemory = com.cognitivefirewall.android.data.VideoResultStore(app, appScope)
        videoResultMemory.restore()
        val coordinator = ScanCoordinator(
            ScanCoordinatorDeps(
                platform = Platform.ANDROID,
                videoResultMemory = videoResultMemory,
                installSalt = identity.hmacSalt,
                clock = AndroidPipelineClock,
                ids = { SecureIds.opaqueId() },
                getSnapshot = { controller.snapshot },
                transport = analysisEngine,
                readingTrace = ReadingTraceBinding::record,
                notifier = alertNotifier,
                // The shared engine outlives any pipeline: closing the coordinator never closes it.
                ocr = object : OcrEngine {
                    override suspend fun recognize(frame: FrameHandle): OcrResult? = ocr.recognize(frame)

                    override fun close() = Unit
                },
                selectiveApps = SelectiveAppsAccess(
                    grants = { grantStore.grants.value },
                    promptHistory = { grantStore.promptHistory.value },
                    currentForeground = { currentForegroundSource?.invoke() },
                    currentWindow = { currentWindowSource?.invoke() },
                    config = { selectiveConfig() },
                ),
                history = historyStore,
                // Saved under the history lock: a delete can never land between the row and its excerpt.
                excerpts = HistoryExcerptRecorder(historyStore::saveExcerpt),
                nudgeSink = nudgeSink,
                overlaySink = overlayRelay,
                // Overlay labels are not in v1 (no entry anywhere); the pipeline never sees them on.
                nudgePreferences = { settingsStore.nudgePreferences.value.copy(overlayLabels = false) },
                digest = digest,
                // The app's language at process start ([textLocale]; the overlay chip's app name uses the same).
                config = ScanCoordinatorConfig(locale = textLocale),
                readingFlow = readingFlow,
            ),
        )
        val installed = CoordinatorPipeline(coordinator, pipelineDispatcher,
            // The platform reads only when something can use it: the reading flow's model or the legacy engine.
            transportAvailable = { readingFlow.available || legacyEngine.available },
            onOutcome = { outcome ->
                val code = when (outcome) {
                    is AutomaticOutcome.Dropped -> outcome.reason.ordinal
                    is AutomaticOutcome.Skipped -> 100 + outcome.reason.ordinal
                    is AutomaticOutcome.Failed -> 200 + outcome.reason.ordinal
                    is AutomaticOutcome.Stale -> 300 + outcome.reason.ordinal
                    AutomaticOutcome.Buffered -> 400
                    AutomaticOutcome.Aborted -> 401
                    is AutomaticOutcome.Completed -> 402
                }
                ReadingTraceBinding.diagnostic(11, code.toLong())
            })
        coordinatorPipeline = installed
        pipelineHolder.install(installed)
    }

    /** Settings: "Delete reading digest" (also when the user turns the digest off). Local only. */
    fun deleteDigest() = pipelineHolder.deleteDigest()

    /**
     * Settings' "Delete all local data" (SettingsViewModel.confirmDeleteAllData; one entry instead of the screen
     * calling each store). The order and what stays are in [LocalDataEraser]. Returns the steps that failed (names only).
     */
    fun deleteAllLocalData(): List<LocalDataEraser.Step> = localDataEraser.eraseAll()

    private val localDataEraser: LocalDataEraser by lazy {
        LocalDataEraser(
            listOf(
                LocalDataEraser.Step.HELD_REMINDERS to { reminderHolds.clear() },
                LocalDataEraser.Step.REMINDER_RECORD to ::clearReminderRecord,
                LocalDataEraser.Step.READING_MEMORY to ::clearReadingMemory,
                LocalDataEraser.Step.VIDEO_RESULTS to {
                    if (pipelineHolder.installed) pipelineHolder.clearVideoResults()
                    else appScope.launch { com.cognitivefirewall.android.data.clearStoredVideoResults(app) }
                },
                LocalDataEraser.Step.HISTORY to historyStore::clear,
                LocalDataEraser.Step.POSTED_ALERTS to notifications::cancelReadingNotifications,
                LocalDataEraser.Step.DIGEST to {
                    if (pipelineHolder.installed) pipelineHolder.deleteDigest() else digestPersistence.save(emptyList())
                },
                LocalDataEraser.Step.MANUAL_JUDGMENT to manualVerdicts::clear,
            ),
        )
    }

    /** The reading flow's memory (coordinator thread when the pipeline runs; the store directly otherwise). */
    fun clearReadingMemory() {
        val p = coordinatorPipeline
        if (p != null) p.clearReading() else readingFlow.clear()
        readingState.clearAll() // also when the flow was never built (nothing in memory, maybe something stored)
    }

    /** The local reading digest (null until the pipeline started). */
    val readingDigest: DigestRecorder? get() = pipelineHolder.digest

    val controller = ProtectionController(
        store = settingsStore,
        pipeline = pipeline,
        capture = capturePort,
        notifier = notifications,
        accessibility = accessibilityState,
        screen = screenProbe,
        capability = AndroidCapabilityProbe(app),
        ids = { SecureIds.opaqueId() },
        scope = appScope,
    )

    /** Screen broadcasts: the controller's screen state and the nudge's lock-screen form. */
    val screenReceiver = ScreenStateReceiver(controller, screenProbe, onTransition = { t ->
        notifications.onScreenTransition(t)
        // Reminder notifications show only their count while the screen is off or locked.
        reminderNotifier.onScreenTransition(t)
    })

    // ---------------------------------------------------------------------------------------------
    // UI ports (step 3). Thin adapters only; the rules live in the JVM-tested ViewModels.
    // ---------------------------------------------------------------------------------------------

    val protectionPort: ProtectionPort = ControllerProtectionPort(controller)

    /** Permission/service state for the UI; refreshed by the visible Activity (process-scoped so ViewModels never hold a dead Activity's flow). */
    val platformStatus: MutableStateFlow<PlatformStatus> = MutableStateFlow(PlatformStatus())

    val wakeAppsPort: WakeAppsPort = object : WakeAppsPort {
        override val wakeApps: StateFlow<Set<String>> get() = settingsStore.wakeApps

        override suspend fun setWakeApp(packageName: String, enabled: Boolean): Boolean = settingsStore.setWakeApp(packageName, enabled)
    }

    /** Capture method, window screenshots, live-caption experiment (persisted locally). */
    val captureFeatures: StateFlow<CaptureFeatures> get() = settingsStore.features
    val captureFeaturesPort: CaptureFeaturesPort get() = settingsStore

    /**
     * The app's one on-device OCR engine (PP-OCR v6-tiny on ONNX Runtime, P2): window screenshots, recording frames, the
     * manual image and video subtitles. Its models load on the first OCR request and are freed when idle (platform/ocr).
     */
    internal val ocr: SharedOcr = SharedOcr(app)

    /** Set by the connected accessibility service; null while it is not connected. */
    @Volatile
    var frameForegroundSource: (() -> FrameForeground)? = null

    /** Recording-mode frame gate: the connected service's fresh scope-aware decision, else NOT_CONNECTED. */
    fun recordingFrameForeground(): FrameForeground = frameForegroundSource?.invoke() ?: FrameForeground.NOT_CONNECTED

    val imageTextExtractor: ImageTextExtractor by lazy { AndroidImageTextExtractor(app, ocr = { ocr }, ocrAvailable = { ocr.available }) }

    private val grantSource = object : GrantSource {
        override val isLoaded: Boolean get() = grantStore.loaded.value

        override fun grants(): GrantMap = grantStore.grants.value

        override fun promptHistory(): List<PromptRecord> = grantStore.promptHistory.value

        override fun recordPromptShown(appId: String, now: String) = grantStore.recordPromptShown(appId, now)
    }

    fun newForegroundMonitor(): ForegroundMonitor {
        refreshSelectiveConfig()
        return ForegroundMonitor(
            snapshot = { controller.snapshot },
            gates = { controller.gates() },
            dispatch = { controller.dispatch(it) },
            grants = grantSource,
            wakeApps = { settingsStore.wakeApps.value },
            prompts = { appId, appLabel, sensitiveNow ->
                notifications.showAppPrompt(appId, appLabel, sensitiveNow) {
                    confirmTokens.issue(appId, System.currentTimeMillis(), SecureIds.opaqueId())
                }
            },
            pipeline = pipeline,
            config = { selectiveConfig() },
            wallNowMs = System::currentTimeMillis,
            monoNowMs = SystemClock::elapsedRealtime,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Reminder screens: the reminder record and the device-only reminder settings. The core layer does
    // not emit per-claim results yet; debug builds deliver SAMPLE posts (debug/reminder). See ui/reminder.
    // ---------------------------------------------------------------------------------------------

    /** The reminder record ("提醒记录"): marked sentences, app, time, reason keys; app-private, deletable, never backed up. */
    val reminderRecords = com.cognitivefirewall.android.data.ReminderRecordStore(com.cognitivefirewall.android.data.DataStoreReminderRecordPersistence(app))

    /** Pop-up mode, per-item to-check notifications, digest notification, search engine. */
    val reminderSettings = com.cognitivefirewall.android.data.ReminderSettingsStore(app)

    /** Reminder notifications (N1 / N2 / N4 / N5 / DG; channels CH3 / CH4). */
    val reminderNotifier = com.cognitivefirewall.android.platform.notifications.ReminderNotifier(app, lockedNow = {
        try {
            screenProbe.current().let { !it.interactive || it.locked }
        } catch (_: RuntimeException) {
            true
        }
    })

    private val digestAlarm = com.cognitivefirewall.android.platform.reminder.DailyDigestAlarm(app)

    /**
     * Delivers one post as the core will once it emits per-claim results (today: debug SAMPLE posts only): keeps it in the
     * record, then notifies as ReminderDeliveryPolicy says (the one place delivery is decided). Returns a text-free outcome.
     */
    suspend fun deliverReminder(post: com.cognitivefirewall.android.ui.reminder.ReminderPostUi, holdMs: Long = 0L): String {
        reminderRecords.add(post)
        // The reading flow may hold the notification while the user scrolls fast (at most ~30 s); the record has it already.
        if (holdMs > 0L) {
            reminderHolds.hold(post.id, holdMs)
            return "held"
        }
        return notifyReminder(post)
    }

    /** The reading flow says the user stopped scrolling or left the app: send what was held. */
    fun releaseHeldReminders() = reminderHolds.releaseAll()

    /** Held notifications: post ids only; the post itself is looked up in the record (a deleted post is never notified). */
    val reminderHolds: com.cognitivefirewall.android.platform.notifications.HeldReminders by lazy {
        com.cognitivefirewall.android.platform.notifications.HeldReminders(appScope, store = readingState.holds) { id ->
            reminderRecords.posts.value.firstOrNull { it.id == id }?.let { notifyReminder(it) }
        }
    }

    private fun notifyReminder(full: com.cognitivefirewall.android.ui.reminder.ReminderPostUi): String {
        // Items marked "Not right" are never notified (a held post may have been marked meanwhile).
        val post = full.withoutWrong() ?: return "all_marked_wrong"
        val settings = reminderSettings.settings.value
        val route = com.cognitivefirewall.android.ui.reminder.ReminderDeliveryPolicy.forPost(post, settings)
        val nudge = route.nudges?.let { reminderNotifier.notifyNudges(post, it) } ?: false
        val toCheck = com.cognitivefirewall.android.ui.reminder.ReminderDeliveryPolicy.notifiedToCheck(post, settings)
        val checked = toCheck.isNotEmpty() && reminderNotifier.notifyToCheck(post, toCheck)
        return "nudges=${route.nudges} posted=$nudge toCheck=${route.toCheck} posted=$checked"
    }

    /**
     * A collector for the reading flow's verdicts (core/reading ReadingPipeline -> ui/reminder posts). The real read path uses
     * [readingCollector] (drained after every read by [readingDelivery]); the debug fake_read command builds its own.
     */
    fun newReadingReminderCollector(): ReadingReminderCollector =
        ReadingReminderCollector(appLabel = { appLabels.label(it) }, sessionPrefix = readingSessionPrefix)

    /**
     * Keeps and notifies every post the reading flow produced: reminder posts into the record and the reminder notifications
     * (held for [holdMs] while the user scrolls), scam warnings on the scam alert channel (template copy, no score).
     * Text-free outcomes.
     */
    suspend fun deliverReadingPosts(posts: List<ReadingPost>, holdMs: Long = 0L): List<String> {
        val out = ArrayList<String>(posts.size)
        for (p in posts) {
            if (p.scamWarning) {
                out += "scam_warning posted=" + notifications.showScamWarning(p.appId.takeIf(::isWellFormedPackageName), alertSlots.incrementAndGet(), p.fake) { controller.gates() }
            }
            p.post?.let { out += deliverReminder(it, holdMs) }
        }
        return out
    }

    /** Keeps reading-session ids of different processes apart (the reading flow counts sessions from 1 per process). */
    private val readingSessionPrefix: String = "p" + java.lang.Long.toString(System.currentTimeMillis(), 36) + "s"

    /** Posts today's digest notification now when the setting is on and there is anything to count. */
    suspend fun postDailyDigestNow(): Boolean {
        reminderRecords.load()
        // Retention (90 days): the daily alarm also drops expired entries and their notifications.
        reminderRecords.prune().forEach { reminderNotifier.cancelPost(it) }
        val settings = reminderSettings.settings.value
        val today = com.cognitivefirewall.android.ui.reminder.ReminderDeliveryPolicy.todayPosts(
            reminderRecords.posts.value, System.currentTimeMillis(), java.time.ZoneId.systemDefault(),
        ).mapNotNull { it.withoutWrong() } // Items marked "Not right" are not counted
        val counts = com.cognitivefirewall.android.ui.reminder.ReminderDeliveryPolicy.digestCounts(today, settings)
        return com.cognitivefirewall.android.ui.reminder.ReminderDeliveryPolicy.sendDigest(counts, settings) && reminderNotifier.notifyDigest(counts)
    }

    /** "Delete local history" / "Delete all local data": empties the reminder record and removes its notifications. */
    fun clearReminderRecord() {
        // Held notifications first: none may pop up after the delete with a deleted sentence in it.
        reminderHolds.clear()
        val posts = reminderRecords.posts.value
        posts.forEach { reminderNotifier.cancelPost(it.id) }
        appScope.launch { reminderRecords.clear() }
    }

    /**
     * One item of [post] was deleted (the post is still in the record). Its notifications still in the shade show
     * what is left (silently, no new pop-up); one with nothing left goes. Never brings back a swiped or never-posted one.
     */
    fun refreshReminderNotifications(post: com.cognitivefirewall.android.ui.reminder.ReminderPostUi) {
        val settings = reminderSettings.settings.value
        reminderNotifier.refreshPost(post, post.nudges, com.cognitivefirewall.android.ui.reminder.ReminderDeliveryPolicy.notifiedToCheck(post, settings))
    }

    /** (Re)schedules the evening digest alarm, or cancels it when the digest notification is off. */
    fun scheduleDailyDigest() = digestAlarm.update(reminderSettings.settings.value.digestNotification)

    private fun ownPackageNames(): List<String> = listOf(BuildConfig.APPLICATION_ID, app.packageName).distinct()

    /** Default HOME (via the narrow <queries> HOME intent) and enabled IMEs. No QUERY_ALL_PACKAGES. */
    private fun runtimeNeverScan(): List<String> {
        val out = ArrayList<String>()
        try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            app.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.let(out::add)
        } catch (_: RuntimeException) {
        }
        try {
            app.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList?.forEach { out += it.packageName }
        } catch (_: RuntimeException) {
        }
        return out.filter(::isWellFormedPackageName).distinct()
    }
}

/** SystemClock.elapsedRealtime (monotonic) + System.currentTimeMillis (wall). */
object AndroidPipelineClock : PipelineClock {
    override fun now(): Long = System.currentTimeMillis()

    override fun monotonic(): Long = SystemClock.elapsedRealtime()
}

/** Overlay sink forwarding to the connected service's chip; with no service, [show] fails (counted, nothing shown). */
class OverlayRelay : OverlaySink {
    interface Target {
        fun show(event: OverlayLabelEvent)

        fun clear()
    }

    @Volatile
    var target: Target? = null

    override fun show(event: OverlayLabelEvent) {
        (target ?: error("no overlay host")).show(event)
    }

    override fun clear() {
        target?.clear()
    }
}

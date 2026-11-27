package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.AnalyzeResponse
import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CONTRACT_VERSION
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.ManualAnalyzeRequest
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.ProtectionTransition
import com.cognitivefirewall.android.core.contracts.QuickScanRequest
import com.cognitivefirewall.android.core.contracts.RUBRIC_VERSION
import com.cognitivefirewall.android.core.contracts.ReasonCode
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.StartTrigger
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.UsageMeter
import com.cognitivefirewall.android.core.digest.DigestRecorder
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.UnitCompleteness
import com.cognitivefirewall.android.core.gating.ForegroundSource
import com.cognitivefirewall.android.core.gating.GrantAction
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.core.gating.GrantActionResult
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.PromptRecord
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.applyGrantAction
import com.cognitivefirewall.android.core.policy.LatencyStage
import com.cognitivefirewall.android.core.session.expectedAuthorization
import com.cognitivefirewall.android.core.session.initialProtectionSnapshot
import com.cognitivefirewall.android.core.session.reduceProtection
import com.cognitivefirewall.android.core.text.TextLanguage
import com.cognitivefirewall.android.data.HistoryRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent

/*
 * Kotlin port of packages/risk-core/src/pipeline/testkit.ts. Test-only fakes (MOCKS — no device, no network):
 * manual clocks, manual timers, transports whose responses the test releases explicitly. All values are fake.
 */

const val FAKE_SALT = "fake-install-salt-0000-not-a-secret"
const val FAKE_SESSION_ID = "fake-capture-session-a"
const val FAKE_SESSION_ID_B = "fake-capture-session-b"
val T0_WALL: Long = IsoTime.parseMillis("2026-10-15T08:00:00.000Z")!!

/** Canary marker: must never appear in history, telemetry, outcomes or notifications. */
const val CANARY = "CANARYQUOKKA"
const val FAKE_PHONE = "+1 202 555 0143"
const val SCAM_TEXT = "URGENT notice from the parcel desk: pay a 50 USD release fee with gift cards today or the parcel will be destroyed. Call $FAKE_PHONE now. Ref $CANARY."
const val OTHER_SCAM_TEXT = "Your account will be closed tonight unless you transfer 300 USD to the safe account our agent gives you."
const val BANK_SCREEN_TEXT = "Available balance: \$12,345.67\nAccount number 000123456789\nCard 4111 1111 1111 1111"

const val SOCIAL_APP = "com.example.videofeed"
const val NEWS_APP = "com.example.newsreader"
const val BANK_APP = "com.example.bankapp"

/** Server-side self-question strings the device must never display (it re-renders from codes). */
const val SERVER_QUESTION_CANARY = "CANARYSERVERQUESTION"

class FakeClock : PipelineClock {
    var wall: Long = T0_WALL
    var mono: Long = 50_000

    override fun now(): Long = wall

    override fun monotonic(): Long = mono

    fun advance(ms: Long) {
        wall += ms
        mono += ms
    }

    fun iso(): String = IsoTime.formatMillis(wall)
}

class FakeTimers(private val clock: FakeClock) : PipelineTimers {
    private var nextId = 1
    val tasks = LinkedHashMap<Int, Pair<Long, () -> Unit>>()

    override fun setTimeout(ms: Long, fn: () -> Unit): Any {
        val id = nextId++
        tasks[id] = (clock.monotonic() + ms) to fn
        return id
    }

    override fun clearTimeout(handle: Any) {
        tasks.remove(handle as Int)
    }

    fun runDue() {
        for ((id, task) in tasks.entries.toList()) {
            if (task.first <= clock.monotonic()) {
                tasks.remove(id)
                task.second()
            }
        }
    }
}

fun responseFor(clientRequestId: String, contentId: String, captureSessionId: String?, risk: PreliminaryRisk): AnalyzeResponse = AnalyzeResponse(
    requestId = "srv-$clientRequestId",
    clientRequestId = clientRequestId,
    contentId = contentId,
    captureSessionId = captureSessionId,
    risk = risk,
    usage = UsageMeter(120, 0, 0.00000504, "fake-test-price"),
    contractVersion = CONTRACT_VERSION,
)

fun responseFor(request: QuickScanRequest, risk: PreliminaryRisk) =
    responseFor(request.clientRequestId, request.envelope.contentId, request.envelope.captureSessionId, risk)

fun responseFor(request: ManualAnalyzeRequest, risk: PreliminaryRisk) =
    responseFor(request.clientRequestId, request.envelope.contentId, request.envelope.captureSessionId, risk)

class RecordedCall<R>(val request: R) {
    val reply = CompletableDeferred<AnalyzeResponse>()

    /** The awaiting call was cancelled (the coordinator aborted it). */
    var aborted = false
}

/** Records every request; responses are released by the test (or immediately via [autoRisk]). */
class FakeTransport : ScanTransport {
    val readingCalls = mutableListOf<Pair<ReadingRequestKind, RecordedCall<QuickScanRequest>>>()
    var readingReply: ((QuickScanRequest, ReadingRequestKind) -> AnalyzeResponse)? = null
    override suspend fun reading(request: QuickScanRequest, kind: ReadingRequestKind): AnalyzeResponse {
        val call = RecordedCall(request)
        readingCalls += kind to call
        readingReply?.let { return it(request, kind) }
        return awaitReply(call)
    }
    val quick = mutableListOf<RecordedCall<QuickScanRequest>>()
    val manual = mutableListOf<RecordedCall<ManualAnalyzeRequest>>()
    var autoRisk: PreliminaryRisk? = null
    var failAll = false
    var failTimeout = false
    var isAvailable = true

    override val available: Boolean get() = isAvailable

    override suspend fun quickScan(request: QuickScanRequest): AnalyzeResponse {
        val call = RecordedCall(request)
        quick += call
        if (failTimeout) throw TransportException(timeout = true)
        if (failAll) throw TransportException()
        autoRisk?.let { return responseFor(request, it) }
        return awaitReply(call)
    }

    override suspend fun manualAnalyze(request: ManualAnalyzeRequest): AnalyzeResponse {
        val call = RecordedCall(request)
        manual += call
        if (failAll) throw TransportException()
        autoRisk?.let { return responseFor(request, it) }
        return awaitReply(call)
    }

    private suspend fun awaitReply(call: RecordedCall<*>): AnalyzeResponse = try {
        call.reply.await()
    } catch (e: CancellationException) {
        call.aborted = true
        throw e
    }

    fun resolveQuick(index: Int, risk: PreliminaryRisk, edit: (AnalyzeResponse) -> AnalyzeResponse = { it }) {
        val call = quick[index]
        call.reply.complete(edit(responseFor(call.request, risk)))
    }

    fun rejectQuick(index: Int) {
        quick[index].reply.completeExceptionally(TransportException())
    }

    fun resolveManual(index: Int, risk: PreliminaryRisk) {
        val call = manual[index]
        call.reply.complete(responseFor(call.request, risk))
    }
}

class FakeNotifier : AlertNotifier {
    val alerts = mutableListOf<NotifierAlert>()
    var fail = false

    override fun notify(alert: NotifierAlert) {
        if (fail) throw IllegalStateException("fake notifier down")
        alerts += alert
    }
}

class FakeNudgeSink : NudgeSink {
    val nudges = mutableListOf<NudgeEvent>()
    var fail = false

    override fun nudge(event: NudgeEvent) {
        if (fail) throw IllegalStateException("fake nudge sink down")
        nudges += event
    }
}

class FakeOverlaySink : OverlaySink {
    val shown = mutableListOf<OverlayLabelEvent>()
    var clears = 0
    var fail = false

    override fun show(event: OverlayLabelEvent) {
        if (fail) throw IllegalStateException("fake overlay host down")
        shown += event
    }

    override fun clear() {
        clears++
    }
}

/** Stub prefilter (MOCK): a sentence is claim-like iff it has a digit or a cue word. Records what it was given. */
class StubClaimPrefilter : ClaimPrefilter {
    val seen = mutableListOf<String>()
    var throwOnCall = false
    private val cue = Regex("[0-9]|because|always|never|studies show|据说|导致|研究表明", RegexOption.IGNORE_CASE)

    override fun claimLikeness(text: String, lang: TextLanguage): ClaimLikenessVerdict {
        if (throwOnCall) throw IllegalStateException("stub prefilter failure")
        seen += text
        val likely = cue.containsMatchIn(text)
        return ClaimLikenessVerdict(if (likely) 0.5 else 0.0, likely)
    }

    override fun selectClaimSentences(text: String, lang: TextLanguage, max: Int): List<String> =
        text.split(Regex("(?<=[.!?。！？])\\s+|\\n")).map { it.trim() }.filter { it.isNotEmpty() && cue.containsMatchIn(it) }.take(max)
}

/** A frame handle (MOCK): pixels are never modelled; only release is counted. */
class FakeFrame(override val frameId: String = "fake-frame-1") : FrameHandle {
    var released = 0

    override fun release() {
        released++
    }
}

/** OCR spy: counts invocations; [hold] makes the next calls wait for [release]. */
class FakeOcr : OcrEngine {
    var calls = 0
    var text: String = SCAM_TEXT
    var quality = 0.95
    var hold = false
    var throwOnCall = false
    private val waiting = mutableListOf<CompletableDeferred<OcrResult>>()

    override suspend fun recognize(frame: FrameHandle): OcrResult? {
        calls++
        if (throwOnCall) throw IllegalStateException("fake OCR failure")
        if (!hold) return OcrResult(text, quality)
        val d = CompletableDeferred<OcrResult>()
        waiting += d
        return d.await()
    }

    fun release() {
        val all = waiting.toList()
        waiting.clear()
        all.forEach { it.complete(OcrResult(text, quality)) }
    }

    override fun close() = Unit
}

class TelemetryRecorder : TelemetrySink {
    val counters = mutableListOf<Pair<String, Long>>()
    val latencies = mutableListOf<Triple<LatencyOrigin, LatencyStage, Long>>()

    override fun counter(name: String, increment: Long) {
        counters += name to increment
    }

    override fun latency(origin: LatencyOrigin, stage: LatencyStage, durationMs: Long) {
        latencies += Triple(origin, stage, durationMs)
    }

    fun total(name: String): Long = counters.filter { it.first == name }.sumOf { it.second }
}

/** Counts every content read (to prove the order of the gates). */
class CountingText(private val text: String?) : TextSupplier {
    var reads = 0

    override fun read(): String? {
        reads++
        return text
    }
}

/** The excerpts the coordinator handed to the (encrypted, 24-hour) store, keyed by history row id. Fake. */
class MemoryExcerpts : HistoryExcerptRecorder {
    val saved = LinkedHashMap<String, Pair<String, Long>>()
    var accept = true
    var throwOnSave: Exception? = null

    override fun save(rowId: String, excerpt: String, createdAtMs: Long): Boolean {
        throwOnSave?.let { throw it }
        if (!accept) return false
        saved[rowId] = excerpt to createdAtMs
        return true
    }
}

class MemoryHistory : HistoryRecorder {
    val rows = mutableListOf<HistoryRow>()

    override fun record(row: HistoryRow): Boolean {
        if (row.validate().isNotEmpty() || rows.any { it.id == row.id }) return false
        rows.add(0, row)
        return true
    }
}

/** Real protection reducer driving the coordinator exactly like a platform would. */
class ProtectionHarness(val platform: Platform) {
    var snapshot: ProtectionSnapshot = initialProtectionSnapshot(
        platform,
        if (platform == Platform.IOS) GlobalCaptureCapability.EXPERIMENTAL else GlobalCaptureCapability.SUPPORTED,
    )
    var coordinator: ScanCoordinator? = null

    /** Simulates a platform that updated its snapshot but has not applied the effects yet. */
    var deferEffects = false

    fun dispatch(event: ProtectionEvent): ProtectionTransition {
        val t = reduceProtection(snapshot, event)
        snapshot = t.snapshot
        if (!deferEffects) coordinator?.applyEffects(t.effects)
        return t
    }

    fun goLive(selective: Boolean = false, captureSessionId: String = FAKE_SESSION_ID, androidAuthorization: SessionAuthorization? = null) {
        dispatch(ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION))
        dispatch(ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION))
        if (snapshot.selectiveApps != selective) dispatch(ProtectionEvent.SelectiveAppsSet(selective))
        // Contract 2.5.0: non-selective Android Global A starts in recording mode unless the test names accessibility.
        val requested = if (platform != Platform.ANDROID) null else androidAuthorization ?: if (selective) null else SessionAuthorization.ANDROID_MEDIA_PROJECTION
        dispatch(ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION, requested))
        val authorization = expectedAuthorization(snapshot) ?: error("no authorization expected")
        val t = dispatch(ProtectionEvent.OsConsentGranted(captureSessionId, authorization))
        check(t.rejected == null) { "goLive rejected: ${t.rejected}" }
    }
}

val VISIBLE_SCREEN = ScreenFlags(interactive = true, locked = false, foregroundStable = true, offscreenPreload = false, secureOrBlackFrame = false, overlayOrShadeVisible = false)

enum class PipelineState { LIVE, UNSELECTED, PRIVATE, GLOBAL_INACTIVE }

class ForegroundWindowRef(var value: (() -> ForegroundWindow?)? = null)

class TestPipeline(
    val clock: FakeClock,
    val timers: FakeTimers,
    val transport: FakeTransport,
    val notifier: FakeNotifier,
    val ocr: FakeOcr,
    val telemetry: TelemetryRecorder,
    val harness: ProtectionHarness,
    val history: MemoryHistory,
    val prompts: MutableList<AppPromptEvent>,
    val promptHistory: MutableList<PromptRecord>,
    var grants: GrantMap,
    val ids: MutableList<String>,
    val nudgeSink: FakeNudgeSink,
    val overlaySink: FakeOverlaySink,
    /** The preferences the coordinator reads at every decision (null = unreadable). */
    var nudgePrefs: NudgePreferences?,
    val excerpts: MemoryExcerpts = MemoryExcerpts(),
) {
    lateinit var coordinator: ScanCoordinator
    var currentForeground: ForegroundObservation? = null
    val epoch: Long get() = harness.snapshot.session.epoch
}

fun grantsAllowing(apps: List<String>, nowIso: String): GrantMap {
    var grants: GrantMap = emptyMap()
    for (appId in apps) {
        val r = applyGrantAction(grants, GrantActionRequest(appId, GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION), nowIso)
        check(r is GrantActionResult.Ok) { "cannot allow $appId" }
        grants = r.grants
    }
    return grants
}

fun makePipeline(
    platform: Platform = Platform.ANDROID,
    state: PipelineState = PipelineState.LIVE,
    selective: Boolean = false,
    config: ScanCoordinatorConfig = ScanCoordinatorConfig(),
    allowedApps: List<String> = emptyList(),
    withOcr: Boolean = true,
    useCurrentForeground: Boolean = false,
    currentWindow: (() -> ForegroundWindow?)? = null,
    authorization: SessionAuthorization? = null,
    random: () -> Double = { 1.0 },
    nudgePreferences: NudgePreferences = DEFAULT_NUDGE_PREFERENCES,
    /** Default pass-through (null) so the v2.4-shaped tests keep their exact behaviour; pass a prefilter to test it. */
    claimPrefilter: ClaimPrefilter? = null,
    nudgeSinks: Boolean = true,
    ids: (() -> String)? = null,
    digest: DigestRecorder? = null,
    /** Replaces the recording [FakeNudgeSink] (e.g. with the platform's channel-routing sink). */
    nudgeSink: NudgeSink? = null,
    readingTrace: (Long, Int, Long, Long) -> Unit = { _, _, _, _ -> },
    videoResultMemory: VideoResultMemory? = null,
    /** The reading flow (null = the legacy per-screen path these tests were written for). */
    readingFlow: ReadingFlow? = null,
): TestPipeline {
    val clock = FakeClock()
    val harness = ProtectionHarness(platform)
    val p = TestPipeline(
        clock, FakeTimers(clock), FakeTransport(), FakeNotifier(), FakeOcr(), TelemetryRecorder(), harness, MemoryHistory(),
        mutableListOf(), mutableListOf(), grantsAllowing(allowedApps, clock.iso()), mutableListOf(), FakeNudgeSink(), FakeOverlaySink(), nudgePreferences,
    )
    when (state) {
        PipelineState.LIVE -> harness.goLive(selective, FAKE_SESSION_ID, authorization)
        PipelineState.PRIVATE -> harness.dispatch(ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL))
        PipelineState.GLOBAL_INACTIVE -> {
            harness.dispatch(ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION))
            harness.dispatch(ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION))
        }
        PipelineState.UNSELECTED -> Unit
    }
    var n = 0
    p.coordinator = ScanCoordinator(
        ScanCoordinatorDeps(
            platform = platform,
            installSalt = FAKE_SALT,
            clock = clock,
            ids = ids ?: {
                val id = "fake-id-" + (++n).toString().padStart(4, '0')
                p.ids += id
                id
            },
            getSnapshot = { harness.snapshot },
            transport = p.transport,
            notifier = p.notifier,
            ocr = if (withOcr) p.ocr else null,
            selectiveApps = SelectiveAppsAccess(
                grants = { p.grants },
                promptHistory = { p.promptHistory },
                currentForeground = if (useCurrentForeground) ({ p.currentForeground }) else null,
                currentWindow = currentWindow,
            ),
            promptSink = PromptSink { p.prompts += it },
            history = p.history,
            excerpts = p.excerpts,
            nudgeSink = if (nudgeSinks) (nudgeSink ?: p.nudgeSink) else null,
            overlaySink = if (nudgeSinks) p.overlaySink else null,
            nudgePreferences = { p.nudgePrefs },
            digest = digest,
            claimPrefilter = claimPrefilter,
            telemetry = p.telemetry,
            readingTrace = readingTrace,
            videoResultMemory = videoResultMemory,
            readingFlow = readingFlow,
            timers = p.timers,
            random = random,
            config = config,
        ),
    )
    harness.coordinator = p.coordinator
    return p
}

fun windowFor(
    clock: FakeClock,
    packageName: String,
    verified: Boolean = true,
    otherWindowTypes: List<WindowType>? = null,
    multiWindow: Boolean = false,
    otherVisiblePackages: List<String> = emptyList(),
    observedAt: String = clock.iso(),
): ForegroundObservation = ForegroundObservation(
    platform = Platform.ANDROID,
    packageName = packageName,
    verified = verified,
    windowType = WindowType.APPLICATION,
    multiWindow = multiWindow,
    otherVisiblePackages = otherVisiblePackages,
    otherWindowTypes = otherWindowTypes,
    source = ForegroundSource.ACCESSIBILITY_EVENT,
    observedAt = observedAt,
)

/** Accessibility-text observation stamped with the current monotonic time and epoch. */
fun TestPipeline.text(
    rawText: String? = SCAM_TEXT,
    itemKey: String? = "fake-item-key-0001",
    visibleFraction: Double = 0.9,
    screen: ScreenFlags = VISIBLE_SCREEN,
    kind: ObservationKind = ObservationKind.ACCESSIBILITY_TEXT,
    source: ContentSource = ContentSource.ANDROID_ACCESSIBILITY,
    appIdVerified: String? = null,
    windowInfo: ForegroundObservation? = null,
    supplier: TextSupplier? = null,
    epoch: Long = this.epoch,
    completeness: UnitCompleteness? = null,
): AutomaticObservation = AutomaticObservation(
    kind = kind,
    source = source,
    appIdVerified = appIdVerified,
    windowInfo = windowInfo,
    itemKey = itemKey,
    visibleFraction = visibleFraction,
    screen = screen,
    text = supplier ?: TextSupplier { rawText },
    epoch = epoch,
    at = clock.monotonic(),
    completeness = completeness,
)

/** OCR frame observation (recording mode / iOS / window screenshot). */
fun TestPipeline.frame(
    itemKey: String? = "fake-frame-region-0001",
    visibleFraction: Double = 0.9,
    screen: ScreenFlags = VISIBLE_SCREEN,
    kind: ObservationKind = ObservationKind.OCR_FRAME,
    source: ContentSource = if (harness.platform == Platform.IOS) ContentSource.IOS_GLOBAL_OCR else ContentSource.ANDROID_OCR,
    appIdVerified: String? = null,
    windowInfo: ForegroundObservation? = null,
    windowId: Int? = null,
    frame: FrameHandle? = FakeFrame(),
): AutomaticObservation = AutomaticObservation(
    kind = kind,
    source = source,
    appIdVerified = appIdVerified,
    windowInfo = windowInfo,
    windowId = windowId,
    itemKey = itemKey,
    visibleFraction = visibleFraction,
    screen = screen,
    frame = frame,
    epoch = epoch,
    at = clock.monotonic(),
)

/** Observe at t, advance the dwell, observe again (async): the second call qualifies and sends. */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun TestScope.qualifyAndObserve(p: TestPipeline, dwellMs: Long = 1500, make: () -> AutomaticObservation): Pair<AutomaticOutcome, Deferred<AutomaticOutcome>> {
    val first = p.coordinator.observeAutomatic(make())
    p.clock.advance(dwellMs)
    val second = async { p.coordinator.observeAutomatic(make()) }
    runCurrent()
    return first to second
}

fun scamRisk(score: Int = 92): PreliminaryRisk = PreliminaryRisk(
    suspicionScore = score,
    possibleHarmScore = 67,
    categories = listOf(RiskCategory.PAYMENT_OR_TRANSFER_REQUEST),
    reasonCodes = listOf(ReasonCode.ASKS_FOR_MONEY_OR_TRANSFER),
    reasons = listOf("Asks for money or a transfer"),
    abstained = false,
    abstainReason = null,
    alertKind = AlertKind.POSSIBLE_SCAM,
    modelId = "mock-jev-test",
    rubricVersion = RUBRIC_VERSION,
    modelConfidence = 0.9,
    levelProbabilities = null,
    elapsedMs = 140,
    contentKind = null,
    evidenceGapScore = null,
    signals = emptyList(),
    selfQuestions = emptyList(),
    topic = null,
    nudgeTier = NudgeTier.SCAM_ALERT,
)

fun lowRisk(score: Int = 25): PreliminaryRisk = scamRisk(score).copy(
    categories = listOf(RiskCategory.MISSING_CONTEXT),
    reasonCodes = listOf(ReasonCode.CONTEXT_APPEARS_MISSING),
    reasons = listOf("Important context may be missing"),
    alertKind = AlertKind.POTENTIALLY_MISLEADING,
    nudgeTier = NudgeTier.NONE,
)

fun abstainedRisk(): PreliminaryRisk = PreliminaryRisk(
    suspicionScore = null,
    possibleHarmScore = null,
    categories = emptyList(),
    reasonCodes = listOf(ReasonCode.OPINION_NOT_RATED),
    reasons = listOf("Opinion or viewpoint, not rated"),
    abstained = true,
    abstainReason = com.cognitivefirewall.android.core.contracts.AbstainReason.OPINION_OR_VIEWPOINT_ONLY,
    alertKind = null,
    modelId = "mock-jev-test",
    rubricVersion = RUBRIC_VERSION,
    modelConfidence = 0.8,
    levelProbabilities = null,
    elapsedMs = 120,
    contentKind = null,
    evidenceGapScore = null,
    signals = emptyList(),
    selfQuestions = emptyList(),
    topic = null,
    nudgeTier = NudgeTier.NONE,
)

fun nudgeV2Risk(gap: Int = 72, signals: List<EpistemicSignal> = listOf(EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.NUMBERS_WITHOUT_CONTEXT)): PreliminaryRisk =
    scamRisk(14).copy(
        categories = emptyList(),
        reasonCodes = emptyList(),
        reasons = emptyList(),
        alertKind = null,
        contentKind = ContentKind.FACTUAL_CLAIM,
        evidenceGapScore = gap,
        signals = signals,
        selfQuestions = signals.indices.map { "$SERVER_QUESTION_CANARY $it" },
        topic = Topic.HEALTH_MEDICINE,
        nudgeTier = NudgeTier.EPISTEMIC_NUDGE,
    )

fun labelV2Risk(kind: ContentKind = ContentKind.OPINION_OR_COMMENTARY): PreliminaryRisk = scamRisk(5).copy(
    categories = emptyList(),
    reasonCodes = emptyList(),
    reasons = emptyList(),
    alertKind = null,
    contentKind = kind,
    evidenceGapScore = null,
    signals = emptyList(),
    selfQuestions = emptyList(),
    topic = Topic.POLITICS_GOVERNMENT,
    nudgeTier = NudgeTier.OPINION_LABEL,
)

fun scamV2Risk(score: Int = 92): PreliminaryRisk = scamRisk(score).copy(
    contentKind = ContentKind.MIXED,
    evidenceGapScore = 40,
    signals = listOf(EpistemicSignal.UNVERIFIABLE_SOURCE),
    selfQuestions = listOf(SERVER_QUESTION_CANARY),
    topic = Topic.ECONOMY_FINANCE,
)

/** A v2 nudge-tier result that also carries the legacy non-scam headline and a high suspicion score. */
fun misleadingV2Risk(): PreliminaryRisk = nudgeV2Risk(85).copy(
    suspicionScore = 90,
    alertKind = AlertKind.POTENTIALLY_MISLEADING,
    categories = listOf(RiskCategory.MISSING_CONTEXT),
    reasonCodes = listOf(ReasonCode.CONTEXT_APPEARS_MISSING),
    reasons = listOf("x"),
)

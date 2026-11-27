package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.requestBudgetVersion
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.QuickScanRequest
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.isTopicEnabled
import com.cognitivefirewall.android.core.contracts.isValidClientRequestId
import com.cognitivefirewall.android.core.contracts.nudgePreferencesForPlatform
import com.cognitivefirewall.android.core.contracts.wireName
import com.cognitivefirewall.android.core.digest.DigestRecorder
import com.cognitivefirewall.android.core.digest.DigestRiskCodes
import com.cognitivefirewall.android.core.gating.CaptureScope
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.gating.EligibilityStateKind
import com.cognitivefirewall.android.core.gating.FictionBlocklist
import com.cognitivefirewall.android.core.gating.EligibilityTracker
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.ForegroundReason
import com.cognitivefirewall.android.core.gating.ForegroundSource
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.PromptRecord
import com.cognitivefirewall.android.core.gating.PromptText
import com.cognitivefirewall.android.core.gating.SelectiveAppsConfig
import com.cognitivefirewall.android.core.gating.VisibilityObservation
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.allExceptSensitiveGrants
import com.cognitivefirewall.android.core.gating.decideForegroundInScope
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName
import com.cognitivefirewall.android.core.gating.resolveGrantStatus
import com.cognitivefirewall.android.core.gating.transitionInvalidates
import com.cognitivefirewall.android.core.policy.AlertDecisionInput
import com.cognitivefirewall.android.core.policy.AlertOrigin
import com.cognitivefirewall.android.core.policy.AlertRateLimiter
import com.cognitivefirewall.android.core.policy.CurrentApp
import com.cognitivefirewall.android.core.policy.DailyBudget
import com.cognitivefirewall.android.core.policy.LatencyStage
import com.cognitivefirewall.android.core.policy.NudgeDecision
import com.cognitivefirewall.android.core.policy.NudgeDecisionInput
import com.cognitivefirewall.android.core.policy.NudgeRateLimiter
import com.cognitivefirewall.android.core.policy.PendingRequestTracker
import com.cognitivefirewall.android.core.policy.SelectiveAppsAlertContext
import com.cognitivefirewall.android.core.policy.TierThresholds
import com.cognitivefirewall.android.core.policy.classifyNudgeTier
import com.cognitivefirewall.android.core.policy.computeBackoffMs
import com.cognitivefirewall.android.core.policy.decideAlert
import com.cognitivefirewall.android.core.policy.decideNudge
import com.cognitivefirewall.android.core.policy.filteredByTopic
import com.cognitivefirewall.android.core.policy.formatAlert
import com.cognitivefirewall.android.core.policy.formatInstantNudge
import com.cognitivefirewall.android.core.scoring.scoringPreflightAbstain
import com.cognitivefirewall.android.core.scoring.applyIncompleteUnitPolicy
import com.cognitivefirewall.android.core.gating.UnitCompleteness
import com.cognitivefirewall.android.core.gating.incompleteUnitCue
import com.cognitivefirewall.android.core.gating.shouldAbstainIncompleteUnit
import com.cognitivefirewall.android.core.scoring.withTemplateReasons
import com.cognitivefirewall.android.core.session.protectionGates
import com.cognitivefirewall.android.core.text.CaptionAssembler
import com.cognitivefirewall.android.core.text.CaptionFragment
import com.cognitivefirewall.android.core.text.MIN_INSTALL_SALT_CHARS
import com.cognitivefirewall.android.core.text.TextLanguage
import com.cognitivefirewall.android.core.text.TtlDedupeCache
import com.cognitivefirewall.android.core.text.contentIdFor
import com.cognitivefirewall.android.core.text.dedupeKey
import com.cognitivefirewall.android.core.text.itemExcerptOf
import com.cognitivefirewall.android.core.text.jsTrim
import com.cognitivefirewall.android.data.HistoryOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import com.cognitivefirewall.android.core.text.redactSensitive
import com.cognitivefirewall.android.core.text.detectLanguage
import com.cognitivefirewall.android.core.gating.matchSensitivePackage

/*
 * Port of the TypeScript reference scan coordinator. The step order is
 * privacy-critical: authorization and app identity are checked before anything about the content is touched, and
 * permissions are re-read from the CURRENT snapshot before the envelope is built, immediately before the network
 * call and immediately before any presentation (alert, nudge, overlay, digest, history).
 *
 * Threading: NOT thread-safe. Like the single-threaded TS reference, every call must come from ONE thread (the
 * platform host confines it to a single-thread dispatcher); suspension points interleave exactly like `await`s.
 */

/** Wall + monotonic clocks (TS PipelineClock). `observation.at` is monotonic. */
interface PipelineClock {
    fun now(): Long

    fun monotonic(): Long
}

/** The active application window, read atomically: foreground metadata + its OS window id (>= 0). */
data class ForegroundWindow(val foreground: ForegroundObservation, val windowId: Int)

/** Android foreground-gate accessors (both accessibility scopes); grants and prompt history are platform-persisted. */
class SelectiveAppsAccess(
    val grants: () -> GrantMap,
    val promptHistory: () -> List<PromptRecord> = { emptyList() },
    /** Fresh foreground metadata now; absent ⇒ the last window seen is re-evaluated (goes stale ⇒ closed). */
    val currentForeground: (() -> ForegroundObservation?)? = null,
    /** Fresh active window now, ONE atomic read; REQUIRED for window-screenshot OCR. */
    val currentWindow: (() -> ForegroundWindow?)? = null,
    val config: () -> SelectiveAppsConfig = { DEFAULT_SELECTIVE_APPS_CONFIG },
)

/** "Allow Unbubble to scan visible content in X?" — metadata only, nothing was read. */
data class AppPromptEvent(val appId: String, val reason: ForegroundReason, val promptText: PromptText)

fun interface PromptSink {
    fun prompt(event: AppPromptEvent)
}

class ScanCoordinatorDeps(
    val platform: Platform,
    /** Per-install secret (>= 16 chars) from the Keystore-backed store; never uploaded. Keys contentId / dedupe HMACs. */
    val installSalt: String,
    val clock: PipelineClock,
    /** Unique opaque ids matching ClientRequestId (`[A-Za-z0-9_-]{8,64}`): request ids and history row ids. */
    val ids: () -> String,
    /** The CURRENT protection snapshot; read again at every re-check. Null / throwing ⇒ closed. */
    val getSnapshot: () -> ProtectionSnapshot?,
    val transport: ScanTransport,
    val notifier: AlertNotifier,
    val ocr: OcrEngine? = null,
    val selectiveApps: SelectiveAppsAccess? = null,
    val promptSink: PromptSink? = null,
    val history: HistoryRecorder? = null,
    /**
     * The encrypted 24-hour excerpt of every SHOWN nudge, label or scam alert, keyed by its history row id
     * (never a field of the row). Null ⇒ no excerpt is kept anywhere.
     */
    val excerpts: HistoryExcerptRecorder? = null,
    val nudgeSink: NudgeSink? = null,
    val overlaySink: OverlaySink? = null,
    /** CURRENT nudge preferences, read at every decision; null result / throwing ⇒ unreadable (nothing presented). */
    val nudgePreferences: (() -> NudgePreferences?)? = null,
    val digest: DigestRecorder? = null,
    /** Default core/text prefilter; null ⇒ pass-through (counted). */
    val claimPrefilter: ClaimPrefilter? = TextClaimPrefilter,
    val telemetry: TelemetrySink? = null,
    /** Debug-only numeric trace: session sequence, event code, elapsedRealtime, duration. */
    val readingTrace: (Long, Int, Long, Long) -> Unit = { _, _, _, _ -> },
    val timers: PipelineTimers = DefaultPipelineTimers,
    /** Backoff jitter in [0,1]; default deterministic 1 (full ceiling). */
    val random: () -> Double = { 1.0 },
    val config: ScanCoordinatorConfig = DEFAULT_SCAN_COORDINATOR_CONFIG,
    val videoResultMemory: VideoResultMemory? = null,
    /**
     * The reading flow (core/pipeline ReadingFlow). When present and [ReadingFlow.available], automatic
     * accessibility text and OCR frames go to it (ReadingFlow.kt explains the steps); null = the legacy per-screen path
     * ([scanText] over [transport]), which tests and the caption experiment still use.
     */
    val readingFlow: ReadingFlow? = null,
)

private val AUTOMATIC_SOURCES = setOf(ContentSource.ANDROID_ACCESSIBILITY, ContentSource.ANDROID_OCR, ContentSource.IOS_GLOBAL_OCR)
private val CLOSED_GATES = ProtectionGates(isRecording = false, canAutoAnalyze = false, canAutoAlert = false, canManualAnalyze = true)
private val UNVERIFIED = ForegroundDecision(ForegroundAction.BLOCK, AppGrantStatus.UNIDENTIFIED, ForegroundReason.PACKAGE_UNVERIFIED, null)

/** The reading flow's app id for a recording-mode frame without a verified owning app (never a package name; never authorized per app). */
internal const val RECORDING_READ_APP: String = "screen-recording"

private val CHAT_CATEGORIES = setOf(
    com.cognitivefirewall.android.core.gating.SensitiveCategory.MESSENGER,
    com.cognitivefirewall.android.core.gating.SensitiveCategory.SMS,
    com.cognitivefirewall.android.core.gating.SensitiveCategory.EMAIL,
)

/** Foreground-gate scope: the allowlist, or (accessibility sessions only) all apps except sensitive. */
private fun gatedScope(s: ProtectionSnapshot): CaptureScope? = when {
    s.platform != Platform.ANDROID -> null
    s.selectiveApps -> CaptureScope.SELECTIVE_APPS
    s.session.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY -> CaptureScope.ALL_EXCEPT_SENSITIVE
    else -> null
}

class ScanCoordinator(private val deps: ScanCoordinatorDeps) {
    val platform: Platform = deps.platform
    val config: ScanCoordinatorConfig = deps.config
    private val telemetry = PipelineTelemetry(deps.telemetry)
    private val mono: () -> Long = { deps.clock.monotonic() }
    private val wall: () -> Long = { deps.clock.now() }
    private val eligibility = EligibilityTracker(config.eligibility)
    private val captions = CaptionAssembler(mono, config.captions.silenceGapMs, config.captions.maxClaimChars, config.captions.jitterRatio)
    private val tracker = PendingRequestTracker()
    private val scanDedupe = TtlDedupeCache(config.scanDedupe.maxEntries, config.scanDedupe.ttlMs, mono)
    private val warned = TtlDedupeCache(config.warnDedupe.maxEntries, config.warnDedupe.ttlMs, mono)
    private val labeled = TtlDedupeCache(config.labelDedupe.maxEntries, config.labelDedupe.ttlMs, mono)
    private val alertLimiter = AlertRateLimiter(wall, config.alertThrottle)
    private val nudgeLimiter = NudgeRateLimiter(wall, config.nudgeThrottle)

    /** On-device reading digest (local-only, counts-only, deletable). */
    val digest: DigestRecorder = deps.digest ?: DigestRecorder(clock = wall)
    private val budget: DailyBudget? = config.budget?.let { DailyBudget(wall, it) }

    private class ItemContext(
        val key: String,
        val kind: ObservationKind,
        val source: ContentSource,
        val appId: String?,
        val scope: CaptureScope?,
        val windowId: Int?,
        val epoch: Long,
        val captureSessionId: String?,
        val authorization: SessionAuthorization?,
        var completeness: UnitCompleteness?,
    ) {
        var alive: Boolean = true
        val contentIds: MutableSet<String> = LinkedHashSet()
        val signals: MutableSet<AbortSignal> = LinkedHashSet()
    }

    private class InFlight(val item: ItemContext, val signal: AbortSignal, val scanKey: String)

    private class FreshForeground(val decision: ForegroundDecision, val windowMatches: Boolean)

    private class Extracted(val text: String, val quality: Double, val article: ArticleScreen? = null)

    private var readingScope: CoroutineScope? = null
    fun attachReadingScope(scope: CoroutineScope) { readingScope = scope }
    private class ReadingSession(val item: ItemContext, val window: Int?, val container: String,
        val buffer: ArticleBuffer, val number: Long) {
        lateinit var flow: ArticleReadingFlow
        var left = false
        var valid = true
        var bodyEndAt: Long? = null
        var lastScreenKey: String? = null
        var positions = 0
        var folded = false
        var video: VideoSubtitleInput? = null
        var videoPosition: ReadingPosition? = null
        var videoSealed = false
        var videoComplete = false
        var videoDone: (() -> Unit)? = null
    }
    private var readingNumber = 0L
    private val readingSessions = LinkedHashSet<ReadingSession>()
    @Volatile private var readingBusy = false
    val hasReadingWork: Boolean get() = readingBusy

    private fun trace(a: ReadingSession, event: Int, duration: Long = 0, at: Long = mono()) {
        try { deps.readingTrace(a.number, event, at, duration) } catch (_: RuntimeException) { }
    }

    private fun readingAuthorized(a: ReadingSession): Boolean {
        val snapshot = readSnapshot() ?: return false
        val item = a.item
        if (a.video?.let { !runCatching { it.permitted() }.getOrDefault(false) } == true) return false
        if (!a.valid || !gatesFor(snapshot).canAutoAnalyze || snapshot.session.epoch != item.epoch ||
            snapshot.session.captureSessionId != item.captureSessionId || snapshot.session.authorization != item.authorization ||
            gatedScope(snapshot) != item.scope || !deps.transport.available) return false
        val scope = item.scope ?: return false
        if (item.appId == null || grantStatus(scope, item.appId) != AppGrantStatus.ALLOWED) return false
        val window = try { deps.selectiveApps?.currentWindow?.invoke() } catch (_: RuntimeException) { null } ?: return false
        if (window.foreground.validate().isNotEmpty() || !window.foreground.verified || window.foreground.windowType != WindowType.APPLICATION || window.foreground.multiWindow ||
            !window.foreground.otherWindowTypes.isNullOrEmpty()) return false
        if (a.left) return true // Judged once at leave; still requires an unobscured application window and current source permission.
        val decision = decideForegroundIn(scope, window.foreground)
        return decision.action == ForegroundAction.SCAN && decision.appId == item.appId && window.windowId == a.window
    }

    private var videoReading: ReadingSession? = null
    // Across video/capture sessions: bounded device-only results, keyed by salted normalized text+context fingerprints.
    // No raw text is retained. Formatting, punctuation, case and width differences reuse the same result.
    private val videoResults = LinkedHashMap<String, Pair<Long, PreliminaryRisk>>()
    private val videoPositions = LinkedHashMap<String, ReadingPosition>()
    init {
        deps.videoResultMemory?.snapshot()?.forEach {
            videoResults[it.key] = it.at to it.risk
            videoPositions[it.key] = it.position
        }
    }
    private fun videoResultKey(context: ReadingContext, background: String): String = contentIdFor(
        "video-v1 ${com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION} " +
            contentIdFor(context.text, deps.installSalt) + " " + contentIdFor(background, deps.installSalt), deps.installSalt)
    private fun persistVideoResults() {
        try { deps.videoResultMemory?.save(videoResults.map { (key, value) ->
            VideoResultEntry(key, value.first, value.second, videoPositions[key] ?: ReadingPosition.ASSERTION) }) }
        catch (_: RuntimeException) { }
    }

    fun clearVideoResults() { videoResults.clear(); videoPositions.clear(); persistVideoResults() }

    fun stopVideoSubtitles() { videoReading?.let(::finishVideo) }

    private fun cachedVideo(context: ReadingContext, background: String): PreliminaryRisk? {
        val now = wall()
        val cutoff = now - 24 * 60 * 60 * 1000L
        videoResults.entries.removeAll { it.value.first < cutoff || it.value.first > now }
        videoPositions.keys.retainAll(videoResults.keys)
        return videoResults[videoResultKey(context, background)]?.second
    }


    private fun clearArticles() {
        videoReading = null
        readingSessions.toList().forEach {
            it.valid = false; it.flow.clear(); it.buffer.clear(); trace(it, 8)
            val done = it.videoDone; it.videoDone = null; it.video = null; done?.invoke()
        }
        readingSessions.clear()
    }

    private suspend fun readingRequest(a: ReadingSession, context: ReadingContext, kind: ReadingRequestKind): com.cognitivefirewall.android.core.contracts.AnalyzeResponse {
        if (!readingAuthorized(a) || costBlocker() != null) throw TransportException()
        val snapshot = readSnapshot() ?: throw TransportException()
        val id = nextRequestId() ?: throw TransportException()
        if (a.video != null && scoringPreflightAbstain(context.text, a.video!!.quality) != null) throw TransportException()
        val contentId = contentIdFor(context.text, deps.installSalt)
        val text = MinimizedText(context.text, 0, false, detectLanguage(context.text))
        val envelope = (buildAutomaticEnvelope(snapshot, a.item.kind, a.item.source, a.item.appId, contentId, text, 1.0, isoNow(), isoNow())
            ?: throw TransportException()).copy(background = a.video?.background?.takeIf { it.isNotBlank() })
        val request = QuickScanRequest(id, config.locale, envelope, contractVersion = requestBudgetVersion(envelope))
        if (request.validate().isNotEmpty() || !readingAuthorized(a)) throw TransportException()
        trace(a, when (kind) { ReadingRequestKind.POSITION -> 3; ReadingRequestKind.SCAM -> 4; ReadingRequestKind.SCORE -> 5 })
        val result = try {
            withTimeout(config.networkTimeoutMs) { deps.transport.reading(request, kind) }
        } catch (e: CancellationException) { trace(a, 9); throw e }
          catch (_: Exception) { trace(a, 9); throw TransportException() }
        if (!readingAuthorized(a) || result.validate().isNotEmpty() || result.clientRequestId != id ||
            result.contentId != contentId || result.captureSessionId != a.item.captureSessionId) throw TransportException()
        budget?.recordUsage(result.usage)
        return result
    }

    private fun presentReading(a: ReadingSession, risk: PreliminaryRisk): Boolean {
        if (!readingAuthorized(a)) return false
        val contentId = contentIdFor(a.video?.text?.let { com.cognitivefirewall.android.core.text.normalizeForKey(it) } ?: a.item.key, deps.installSalt)
        val key = if (a.video != null) contentId else a.item.key
        val result = settleAndPresent(a.item, "", contentId, key, withTemplateReasons(risk, config.locale),
            a.video?.text?.let { itemExcerptOf(it) }, a) as? AutomaticOutcome.Completed
        val delivered = result?.let { it.notified || it.nudge.delivered } == true
        if (delivered) trace(a, 7, duration = if (risk.alertKind == AlertKind.POSSIBLE_SCAM) 1 else 0)
        return delivered
    }

    fun observeVideoSubtitle(input: VideoSubtitleInput, done: () -> Unit) {
        val snapshot = readSnapshot()
        val scope = snapshot?.let(::gatedScope)
        if (snapshot == null || scope == null || !input.permitted() || !gatesFor(snapshot).canAutoAnalyze ||
            snapshot.session.epoch != input.epoch || snapshot.session.authorization != SessionAuthorization.ANDROID_ACCESSIBILITY ||
            grantStatus(scope, input.appId) != AppGrantStatus.ALLOWED) {
            videoReading?.takeIf { it.item.key == input.key }?.let(::finishVideo)
            done(); return
        }
        val red = redactSensitive(input.text)
        val bg = redactSensitive(input.background)
        if (red.sensitiveScreenLikely || bg.sensitiveScreenLikely || red.text.isBlank()) { done(); return }
        // The video-subtitle capture (OCR of the playing video, segmented by the
        // existing SegmentAssembler) feeds the on-device reading flow, like the window-screenshot OCR does (ocrForFlow): each
        // segment is one dwelled read of its own container; the segment is closed at once so later lines form a new one.
        // The legacy single-claim path below runs only without a reading flow (as before).
        deps.readingFlow?.takeIf { it.available }?.let { flow ->
            // Only a finished segment is a read: partial previews would feed fragments of one sentence as separate reads. A
            // partial stays the queue's active item (no done()): VideoSubtitleQueue replaces it with the finished segment of
            // the same key and drops any key already finished.
            if (!input.complete) return
            val read = RedactedRead.redact(input.appId, null, input.text, mono(), container = "vsub:" + input.key, chat = isChatApp(input.appId))
            if (read == null) { telemetry.count("reading_sensitive_skipped"); done(); return }
            telemetry.count("video_subtitle_reads")
            flow.onDwelledRead(read, readingAuthorizer(snapshot))
            try { input.consumed() } catch (_: RuntimeException) { }
            done(); return
        }
        val safeInput = VideoSubtitleInput(input.key, input.appId, input.windowId, input.epoch, input.source,
            red.text, bg.text, input.quality, input.complete, input.endedAt, input.permitted, input.consumed)
        var a = videoReading
        if (a == null || a.item.key != input.key) {
            val hostScope = readingScope ?: run { done(); return }
            val item = ItemContext(input.key, if (input.source == ContentSource.ANDROID_OCR) ObservationKind.OCR_FRAME else ObservationKind.ACCESSIBILITY_TEXT, input.source, input.appId, scope,
                input.windowId, input.epoch, snapshot.session.captureSessionId, snapshot.session.authorization, null)
            val opened = ReadingSession(item, input.windowId, input.key, ArticleBuffer(""), ++readingNumber)
            opened.video = safeInput
            opened.videoDone = done
            opened.left = true // The final segment may finish after leaving; fresh safety/consent remains mandatory.
            opened.flow = ArticleReadingFlow(hostScope, object : ArticleReadingPorts {
                override fun authorized() = readingAuthorized(opened)
                override suspend fun position(context: ReadingContext): ReadingPosition? {
                    if (cachedVideo(context, opened.video?.background.orEmpty()) != null) {
                        return videoPositions[videoResultKey(context, opened.video?.background.orEmpty())] ?: ReadingPosition.ASSERTION
                    }
                    val r = readingRequest(opened, context, ReadingRequestKind.POSITION)
                    if (r.modelStatus !in setOf(com.cognitivefirewall.android.core.contracts.ModelStatus.OK,
                            com.cognitivefirewall.android.core.contracts.ModelStatus.MOCK)) return null
                    return ReadingPosition.entries.firstOrNull { it.name.lowercase() == r.readingPosition }.also { opened.videoPosition = it }
                }
                override suspend fun scam(context: ReadingContext): PreliminaryRisk =
                    cachedVideo(context, opened.video?.background.orEmpty()) ?: readingRequest(opened, context, ReadingRequestKind.SCAM).risk
                override suspend fun score(context: ReadingContext): PreliminaryRisk {
                    val background = opened.video?.background.orEmpty()
                    cachedVideo(context, background)?.let { return it }
                    val risk = readingRequest(opened, context, ReadingRequestKind.SCORE).risk
                    if (!risk.abstained) {
                        videoResults[videoResultKey(context, background)] = wall() to withTemplateReasons(risk, config.locale)
                        videoPositions[videoResultKey(context, background)] = opened.videoPosition ?: ReadingPosition.ASSERTION
                        while (videoResults.size > 128) videoResults.remove(videoResults.keys.first())
                        videoPositions.keys.retainAll(videoResults.keys)
                        persistVideoResults()
                    }
                    return risk
                }
                override fun presentScam(risk: PreliminaryRisk) = presentReading(opened, scamOnlyRisk(risk))
                override fun presentNudge(risk: PreliminaryRisk, silent: Boolean) = presentReading(opened, risk)
                override fun now() = mono()
            }, onPendingChanged = {
                readingBusy = readingSessions.any { it.flow.hasPending }
                hostScope.launch {
                    if ((opened.videoComplete || opened.videoSealed) && !opened.flow.hasPending) finishVideo(opened)
                }
            }, onJudgmentStarted = {
                opened.videoSealed = true
                opened.video?.consumed?.invoke()
            })
            a = opened; videoReading = opened; readingSessions += opened
            trace(opened, 0)
        }
        if (a.videoSealed) return
        val unchangedText = a.video?.text == red.text
        a.video = safeInput
        a.videoComplete = input.complete
        if (input.complete) { a.bodyEndAt = input.endedAt; trace(a, 1, at = input.endedAt) }
        if (input.complete && unchangedText && a.flow.hasContext) a.flow.confirmSegmentEnd()
        else {
            a.flow.update(ReadingContext(red.text, dangling = false, hasMore = !input.complete))
            if (input.complete) a.flow.end()
        }
        val current = a
        readingScope?.launch { if (current.videoComplete && !current.flow.hasPending) finishVideo(current) }
    }

    private fun finishVideo(a: ReadingSession) {
        if (videoReading === a) videoReading = null
        readingSessions.remove(a)
        a.valid = false
        a.flow.clear()
        val done = a.videoDone; a.videoDone = null; a.video = null
        done?.invoke()
    }

    private val inFlight = LinkedHashMap<String, InFlight>()

    /** Item keys whose processing reached a final decision; LRU, memory only. */
    private val completedItems = LinkedHashMap<String, Boolean>()
    private var activeItem: ItemContext? = null
    private var lastForeground: ForegroundDecision? = null
    private var lastWindow: ForegroundObservation? = null
    private var lastAndroidAppId: String? = null
    private var suspended = false

    /** Set by STOP_OS_CAPTURE (holds the session id then tracked); cleared by RESUME_ANALYSIS or another session. */
    private var stopLatch: Latch? = null
    private class Latch(val sessionId: String?)

    private var indicatorState: IndicatorState
    private var consecutiveFailures = 0
    private var sendBlockedUntil = Long.MIN_VALUE
    private var historyPolicy: HistoryPolicyConfig = config.history

    init {
        require(deps.installSalt.length >= MIN_INSTALL_SALT_CHARS) { "installSalt must be at least $MIN_INSTALL_SALT_CHARS characters" }
        val g = gatesFor(readSnapshot())
        indicatorState = IndicatorState(g.isRecording, g.canAutoAnalyze)
    }

    // -----------------------------------------------------------------------------------------
    // Protection effects
    // -----------------------------------------------------------------------------------------

    fun applyEffects(effects: List<ProtectionEffect>) {
        var clearOverlays = false
        for (effect in effects) {
            telemetry.count("effects_applied")
            when (effect) {
                ProtectionEffect.StopOsCapture -> {
                    stopLatch = Latch(readSnapshot()?.session?.captureSessionId)
                    abortAll()
                    forgetSession()
                    clearOverlays = true
                }
                ProtectionEffect.SuspendAnalysis -> {
                    suspended = true
                    abortAll()
                    clearBuffers()
                    clearOverlays = true
                }
                ProtectionEffect.ClearFrameBuffers -> {
                    clearBuffers()
                    clearOverlays = true
                }
                is ProtectionEffect.InvalidatePending -> {
                    clearArticles()
                    val dropped = tracker.invalidateBelow(effect.epoch)
                    telemetry.count("requests_invalidated", dropped.size.toLong())
                    abortRequests(dropped)
                    activeItem?.let { if (it.epoch < effect.epoch) dropItem(it) }
                    clearOverlays = true
                }
                ProtectionEffect.DiscardQueuedContent -> {
                    forgetSession()
                    clearOverlays = true
                }
                ProtectionEffect.ResumeAnalysis -> {
                    suspended = false
                    stopLatch = null
                }
                is ProtectionEffect.UpdateIndicators -> indicatorState = IndicatorState(effect.recording, effect.analyzing)
                is ProtectionEffect.RequestOsConsent, ProtectionEffect.ShowStartProtectionAction, ProtectionEffect.ShowReconsentPrompt,
                ProtectionEffect.PersistSettings,
                -> Unit
            }
        }
        if (clearOverlays) clearOverlays()
        // Any stop / pause / invalidation ends the reading flow's dwell and session; withdrawn consent (the
        // disclosure is no longer accepted when the content is discarded) also deletes its memory.
        val flow = deps.readingFlow
        if (flow != null && effects.any { it.endsReading }) {
            val revoked = effects.any { it == ProtectionEffect.DiscardQueuedContent } && readSnapshot()?.disclosureAcceptedVersion == null
            if (revoked) clearReading() else readingLeave()
        }
    }

    private val ProtectionEffect.endsReading: Boolean get() = when (this) {
        ProtectionEffect.StopOsCapture, ProtectionEffect.SuspendAnalysis, ProtectionEffect.ClearFrameBuffers,
        ProtectionEffect.DiscardQueuedContent, is ProtectionEffect.InvalidatePending -> true
        else -> false
    }

    /** Last UPDATE_INDICATORS, `analyzing` narrowed by the local SUSPEND/STOP latch. */
    val indicators: IndicatorState
        get() = if (!indicatorState.analyzing || !locallyClosed(readSnapshot())) indicatorState else indicatorState.copy(analyzing = false)

    val pendingRequests: Int get() = inFlight.size + if (hasReadingWork) 1 else 0

    /** True while the local SUSPEND/STOP latch is closed. */
    val closedLocally: Boolean get() = locallyClosed(readSnapshot())

    fun metrics(): PipelineMetrics = telemetry.snapshot()

    fun counters(): Map<String, Long> = telemetry.counterSnapshot()

    fun setHistoryPolicy(recordAutomatic: AutomaticHistoryPolicy? = null, recordManual: Boolean? = null) {
        historyPolicy = historyPolicy.copy(
            recordAutomatic = recordAutomatic ?: historyPolicy.recordAutomatic,
            recordManual = recordManual ?: historyPolicy.recordManual,
        )
    }

    /** Foreground app/window change reported by the platform. */
    fun onAppChanged() = invalidateForAppChange()

    /** Capture geometry changed: frame-derived work is meaningless now. */
    fun onFrameSourceChanged() {
        activeItem?.let { if (it.kind != ObservationKind.ACCESSIBILITY_TEXT) dropItem(it) }
        eligibility.reset()
    }

    // -----------------------------------------------------------------------------------------
    // Manual analysis
    // -----------------------------------------------------------------------------------------

    suspend fun analyzeManual(input: ManualAnalysisInput): ManualAnalysisResult = runManualAnalysis(
        ManualRuntime(
            platform = platform,
            installSalt = deps.installSalt,
            locale = config.locale,
            clock = deps.clock,
            ids = deps.ids,
            transport = deps.transport,
            timers = deps.timers,
            timeoutMs = config.networkTimeoutMs,
            scoringThresholds = config.scoringThresholds,
            telemetry = telemetry,
            history = deps.history,
            recordManualHistory = { historyPolicy.recordManual },
            budget = budget,
            recordDigest = { risk, label -> recordDigest(risk, label, readSnapshot(), readNudgePreferences()) },
            // CURRENT topic choice; unreadable preferences enable nothing (the topic is then marked off).
            topicEnabled = { topic -> isTopicEnabled(readNudgePreferences(), topic) },
        ),
        input,
    )

    // -----------------------------------------------------------------------------------------
    // Automatic observations — steps (1)..(11)
    // -----------------------------------------------------------------------------------------

    /** The frame (if any) is released when this returns, on every path. */
    suspend fun observeAutomatic(observation: AutomaticObservation): AutomaticOutcome = try {
        observe(observation)
    } finally {
        try {
            observation.frame?.release()
        } catch (_: RuntimeException) {
            // platform-owned; best effort
        }
    }

    private suspend fun observe(observation: AutomaticObservation): AutomaticOutcome {
        telemetry.count("observations")
        // (1) Mode / session / permission gates first: when they fail nothing about the content is read.
        val snapshot = readSnapshot()
        if (snapshot == null || !gatesFor(snapshot).canAutoAnalyze) return drop(AutomaticDropReason.NOT_AUTHORIZED)
        // Kotlin-local narrowing: captured under another epoch (async platform hand-off) ⇒ that authorization is gone.
        if (observation.epoch != snapshot.session.epoch) return drop(AutomaticDropReason.NOT_AUTHORIZED)
        if (!metadataValid(observation) || observation.source !in AUTOMATIC_SOURCES) return drop(AutomaticDropReason.INVALID_OBSERVATION)
        val authorization = snapshot.session.authorization
        if (!sourcePermitted(authorization, observation.kind, observation.source)) return drop(AutomaticDropReason.SOURCE_NOT_PERMITTED)
        // (1b) Window screenshot: only a frame that names its window + verified package, with an atomic window re-read.
        if (requiresWindowScreenshot(authorization, observation.source) && !hasWindowProvenance(observation)) {
            telemetry.count("window_ocr_unverified")
            return drop(AutomaticDropReason.SOURCE_NOT_PERMITTED)
        }

        // (2) App identity (verified + allowed BEFORE any read).
        val app = resolveApp(snapshot, observation) ?: return drop(AutomaticDropReason.APP_NOT_ALLOWED)

        // Caption fragments only feed the legacy engine; without it nothing of the caption is read.
        if (observation.kind == ObservationKind.CAPTION_FRAGMENT && deps.readingFlow != null && !deps.transport.available) {
            return drop(AutomaticDropReason.SOURCE_NOT_PERMITTED)
        }
        // Accessibility text goes to the reading flow on EVERY read (its own 1.5 s dwell), skipping (3) here.
        val flow = deps.readingFlow?.takeIf { observation.kind != ObservationKind.CAPTION_FRAGMENT && it.available }
        if (flow != null && observation.kind == ObservationKind.ACCESSIBILITY_TEXT) return readForFlow(flow, snapshot, observation, app.appId)

        // (3) Visible-content eligibility (dwell / visibility / stability; no gaze inference).
        val item = when (val q = qualify(snapshot, observation, app.appId)) {
            is Qualified.Ok -> q.item
            is Qualified.No -> return q.outcome
        }
        // The cost / backoff gates belong to the legacy engine; the on-device reading flow has neither.
        if (flow == null) costBlocker()?.let {
            finishItem(item, false)
            return skip(it)
        }

        // (4) Extraction: the first touch of the text supplier / frame. OCR runs only now.
        val extractStart = mono()
        val extracted = when (val x = extract(item, observation)) {
            is ExtractResult.Ok -> x.value
            is ExtractResult.Out -> return x.outcome
        }

        // Window-screenshot / recording-mode OCR text -> the reading flow, once, after the eligibility dwell above.
        if (flow != null && observation.kind == ObservationKind.OCR_FRAME) return ocrForFlow(flow, snapshot, observation, item, app.appId, extracted)

        // (5a) Captions: merge fragments into claims before redaction.
        if (observation.kind == ObservationKind.CAPTION_FRAGMENT) {
            val claims = captions.push(CaptionFragment(extracted.text, observation.at, extracted.quality))
            val claim = claims.lastOrNull() ?: run {
                telemetry.count("caption_buffered")
                return AutomaticOutcome.Buffered
            }
            if (claims.size > 1) telemetry.count("caption_claims_superseded", (claims.size - 1).toLong())
            return scanText(item, claim.text, claim.qualitySignal, extractStart)
        }
        return scanText(item, extracted.text, extracted.quality, extractStart)
    }

    /** Finalizes a caption line after the silence gap (call on a timer). Null when there is nothing to do. */
    suspend fun tick(): AutomaticOutcome? {
        val item = activeItem ?: return null
        if (item.kind != ObservationKind.CAPTION_FRAGMENT || !captions.hasPending) return null
        val snapshot = readSnapshot()
        if (snapshot == null || !gatesFor(snapshot).canAutoAnalyze) {
            captions.reset() // unredacted pending text must not outlive the authorization
            return drop(AutomaticDropReason.NOT_AUTHORIZED)
        }
        val claim = captions.tick().lastOrNull() ?: return null
        if (!stillCurrent(item, snapshot)) return drop(AutomaticDropReason.INVALIDATED)
        return scanText(item, claim.text, claim.qualitySignal, mono())
    }

    // -----------------------------------------------------------------------------------------
    // The reading flow (core/pipeline ReadingFlow)
    // -----------------------------------------------------------------------------------------

    /**
     * One accessibility text read for the reading flow: the screen flags, the guarded text read (it re-checks the item key on
     * the same root: another screen is never read as this one), redaction, then [ReadingFlow.onRead] with an authorizer bound
     * to this read's epoch, capture session and authorization. Nothing here keeps text.
     */
    private fun readForFlow(flow: ReadingFlow, snapshot: ProtectionSnapshot, o: AutomaticObservation, appId: String?): AutomaticOutcome {
        val app = appId ?: return drop(AutomaticDropReason.APP_NOT_ALLOWED)
        if (!o.screen.interactive || o.screen.locked) {
            flow.onEvent(ReadingEvent.LEAVE, o.at)
            return drop(AutomaticDropReason.NOT_ELIGIBLE)
        }
        if (o.screen.overlayOrShadeVisible || o.screen.offscreenPreload || o.screen.secureOrBlackFrame) {
            flow.onEvent(ReadingEvent.WINDOW, o.at) // the shade or an overlay covers the app: the 1.5 s restart
            return drop(AutomaticDropReason.NOT_ELIGIBLE)
        }
        val reading = try {
            o.text?.readItem()
        } catch (_: RuntimeException) {
            null
        }
        when (reading) {
            // Private / incognito surface or a literature site (address bar): forget the session, read nothing of it.
            TextRead.Blocked -> {
                flow.onEvent(ReadingEvent.LEAVE, o.at)
                return drop(AutomaticDropReason.NOT_AUTHORIZED)
            }
            TextRead.Stale -> return drop(AutomaticDropReason.INVALIDATED)
            else -> Unit
        }
        val text = (reading as? TextRead.Text)?.value
        if (text == null || text.jsTrim().isEmpty()) return drop(AutomaticDropReason.NO_TEXT)
        val article = (reading as? TextRead.Text)?.article
        val redacted = RedactedRead.redact(
            appId = app,
            title = article?.title,
            text = text,
            at = o.at,
            container = "w" + (o.windowId ?: -1) + ":" + (article?.container ?: ""),
            chat = isChatApp(app),
            host = article?.host,
        )
        if (redacted == null) {
            telemetry.count("reading_sensitive_skipped")
            flow.onEvent(ReadingEvent.LEAVE, o.at)
            return skip(AutomaticSkipReason.SENSITIVE_SCREEN)
        }
        telemetry.count("reading_reads")
        flow.onRead(redacted, readingAuthorizer(snapshot))
        return AutomaticOutcome.Buffered
    }

    /** OCR text of a qualified frame item -> the reading flow as a dwelled single screen (no title, its own container). */
    private fun ocrForFlow(flow: ReadingFlow, snapshot: ProtectionSnapshot, o: AutomaticObservation, item: ItemContext, appId: String?, extracted: Extracted): AutomaticOutcome {
        finishItem(item, true) // one OCR run per qualified region: the same item is not read again
        if (!(extracted.quality.isFinite() && extracted.quality >= config.scoringThresholds.minExtractionQuality)) {
            return skip(AutomaticSkipReason.PREFLIGHT_ABSTAIN, AbstainReason.LOW_EXTRACTION_QUALITY)
        }
        val app = appId ?: RECORDING_READ_APP
        val redacted = RedactedRead.redact(app, null, extracted.text, o.at, container = "ocr:" + item.key, chat = appId != null && isChatApp(appId))
        if (redacted == null) {
            telemetry.count("reading_sensitive_skipped")
            return skip(AutomaticSkipReason.SENSITIVE_SCREEN)
        }
        telemetry.count("reading_ocr_reads")
        flow.onDwelledRead(redacted, readingAuthorizer(snapshot))
        return AutomaticOutcome.Buffered
    }

    /**
     * The reading flow's ReadingPorts.authorized for reads of this snapshot: the gates still open, the same epoch, capture
     * session and authorization, and (accessibility scopes) the app's grant ALLOWED and a fresh `scan` decision for exactly
     * that app. No side effects (it runs inside the flow: it never invalidates or reaches back into the flow).
     */
    private fun readingAuthorizer(at: ProtectionSnapshot): (String) -> Boolean {
        val epoch = at.session.epoch
        val captureSessionId = at.session.captureSessionId
        val authorization = at.session.authorization
        return { appId -> readingAuthorizedNow(appId, epoch, captureSessionId, authorization) }
    }

    private fun readingAuthorizedNow(appId: String, epoch: Long, captureSessionId: String?, authorization: SessionAuthorization?): Boolean {
        val snapshot = readSnapshot() ?: return false
        if (!gatesFor(snapshot).canAutoAnalyze) return false
        val s = snapshot.session
        if (s.epoch != epoch || s.captureSessionId != captureSessionId || s.authorization != authorization) return false
        val scope = gatedScope(snapshot)
            // Recording mode (full-display frames): no per-app gate; the read's own app id is a placeholder or the frame's owning app.
            ?: return s.authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION && snapshot.platform == Platform.ANDROID
        if (appId == RECORDING_READ_APP || grantStatus(scope, appId) != AppGrantStatus.ALLOWED) return false
        val observation = try {
            deps.selectiveApps?.currentForeground?.invoke()?.takeIf { it.validate().isEmpty() } ?: lastWindow
        } catch (_: RuntimeException) {
            null
        } ?: return false
        val decision = try {
            decideForegroundIn(scope, observation)
        } catch (_: RuntimeException) {
            UNVERIFIED
        }
        return decision.action == ForegroundAction.SCAN && decision.appId == appId
    }

    /** Messengers, SMS and email never form a reading session: their title is a contact's name. */
    private fun isChatApp(appId: String): Boolean = when (val m = matchSensitivePackage(appId)) {
        is com.cognitivefirewall.android.core.gating.SensitiveMatch.Curated -> m.category in CHAT_CATEGORIES
        is com.cognitivefirewall.android.core.gating.SensitiveMatch.Token -> m.category in CHAT_CATEGORIES
        else -> false
    }

    private fun readingLeave() {
        try { deps.readingFlow?.onEvent(ReadingEvent.LEAVE, mono()) } catch (_: RuntimeException) { }
    }

    /** Any thread (it touches no coordinator state): the flow notes the event's time before the event is queued. */
    fun noteReadingEvent(event: ReadingEvent, at: Long) {
        try { deps.readingFlow?.noteEvent(event, at) } catch (_: RuntimeException) { }
    }

    /** A scroll / window / leave event of the accessibility layer (coordinator thread). Metadata only. */
    fun onReadingEvent(event: ReadingEvent, at: Long) {
        try { deps.readingFlow?.onEvent(event, at) } catch (_: RuntimeException) { }
    }

    /** "Delete all local data": the reading flow's session, seen memory and sentence keys (memory and store). */
    fun clearReading() {
        telemetry.count("reading_flow_cleared")
        try { deps.readingFlow?.clear() } catch (_: RuntimeException) { }
    }

    /** Whether an item is open and alive (platform ticks keep it fresh while a request is in flight). */
    val hasActiveItem: Boolean get() = activeItem?.alive == true

    // (5b)..(11)
    private suspend fun scanText(item: ItemContext, text: String, quality: Double, extractStart: Long): AutomaticOutcome {
        // (5b) normalize -> redact -> segment; a likely bank/OTP/password screen is never uploaded.
        val minimized = minimizeText(text)
        if (minimized.sensitiveScreenLikely) {
            finishItem(item, true)
            return skip(AutomaticSkipReason.SENSITIVE_SCREEN, AbstainReason.SENSITIVE_SCREEN_SKIPPED)
        }
        val incomplete = incompleteUnitCue(text, item.completeness) != null
        if (shouldAbstainIncompleteUnit(text, item.completeness)) {
            finishItem(item, true)
            return skip(AutomaticSkipReason.PREFLIGHT_ABSTAIN, AbstainReason.INCOMPLETE_UNIT)
        }
        if (minimized.text.isEmpty()) {
            finishItem(item, true)
            return drop(AutomaticDropReason.NO_TEXT)
        }

        // (5c') No literary work is analysed (novels, poetry, prose). Scored on the extracted text with
        // its own line breaks (chapter headings and verse lines are lines of their own; segmentation would merge them).
        if (com.cognitivefirewall.android.core.text.literatureLikeness(text).literature) {
            telemetry.count("claim_prefilter_literature")
            finishItem(item, true)
            return skip(AutomaticSkipReason.NO_CLAIM, AbstainReason.NO_CLAIM)
        }

        // (5c) Claim prefilter on the redacted text.
        val selection = selectClaims(deps.claimPrefilter, minimized.text, minimized.language ?: TextLanguage.UND, config.claimMaxSentences)
        val claimsText = when (selection) {
            is ClaimSelection.Passthrough -> {
                telemetry.count("claim_prefilter_unavailable")
                selection.text
            }
            is ClaimSelection.Selected -> selection.text
            ClaimSelection.Failed -> {
                telemetry.count("claim_prefilter_failed")
                finishItem(item, true)
                return skip(AutomaticSkipReason.NO_CLAIM)
            }
            ClaimSelection.NoClaim -> {
                finishItem(item, true)
                return skip(AutomaticSkipReason.NO_CLAIM, AbstainReason.NO_CLAIM)
            }
            ClaimSelection.Literature -> {
                telemetry.count("claim_prefilter_literature")
                finishItem(item, true)
                return skip(AutomaticSkipReason.NO_CLAIM, AbstainReason.NO_CLAIM)
            }
        }
        val claims = MinimizedText(claimsText, minimized.redactionCount, false, minimized.language)
        telemetry.latency(LatencyOrigin.AUTOMATIC, LatencyStage.EXTRACT, mono() - extractStart)
        // Which item a notification is about, from the REDACTED claim text that is sent (never logged, never sent
        // on its own, never in a history row): shown in the private notification and kept only by [deps.excerpts].
        val excerpt = itemExcerptOf(claims.text)

        // (6) Input-quality abstentions cost nothing and send nothing.
        scoringPreflightAbstain(claims.text, quality, config.scoringThresholds)?.let {
            finishItem(item, true)
            return skip(AutomaticSkipReason.PREFLIGHT_ABSTAIN, it)
        }

        // (7) Non-reversible id + local dedupe (claim + app + session).
        val salt = deps.installSalt
        val contentId = contentIdFor(claims.text, salt)
        val scanKey = dedupeKey(claims.text, item.appId, item.captureSessionId, salt)
        if (tracker.hasPendingContent(contentId)) return skip(AutomaticSkipReason.IN_FLIGHT)
        if (scanDedupe.has(scanKey)) {
            finishItem(item, true)
            return skip(AutomaticSkipReason.DUPLICATE)
        }

        // (8) Re-check against the CURRENT snapshot, then build + validate the envelope from it.
        val snapshot = readSnapshot()
        if (snapshot == null || !stillCurrent(item, snapshot)) {
            finishItem(item, false)
            return drop(AutomaticDropReason.INVALIDATED)
        }
        val requestId = nextRequestId()
        val nowIso = isoNow()
        val envelope = buildAutomaticEnvelope(snapshot, item.kind, item.source, item.appId, contentId, claims, quality, nowIso, nowIso)
        val request = if (requestId != null && envelope != null) QuickScanRequest(requestId, config.locale, envelope, contractVersion = requestBudgetVersion(envelope)) else null
        if (requestId == null || request == null || request.validate().isNotEmpty()) {
            finishItem(item, false)
            return drop(AutomaticDropReason.ENVELOPE_INVALID)
        }

        // (9) Register: max 1 in flight per view; the previous request of the view is superseded.
        if (item.kind == ObservationKind.CAPTION_FRAGMENT) item.contentIds.clear()
        item.contentIds += contentId
        val superseded = try {
            tracker.register(requestId, contentId, item.epoch, item.appId)
        } catch (_: IllegalArgumentException) {
            finishItem(item, false)
            return drop(AutomaticDropReason.ENVELOPE_INVALID) // reused request id: never risk mixing up responses
        }
        abortRequests(superseded.filter { it != requestId })
        if (requestId in superseded) {
            finishItem(item, false)
            return drop(AutomaticDropReason.INVALIDATED)
        }

        // (10) Final re-check immediately before the network call.
        costBlocker()?.let {
            tracker.abort(requestId)
            finishItem(item, false)
            return skip(it)
        }
        if (!stillCurrent(item, readSnapshot())) {
            tracker.abort(requestId)
            finishItem(item, false)
            return drop(AutomaticDropReason.INVALIDATED)
        }
        return send(item, requestId, request, contentId, scanKey, excerpt, incomplete || incompleteUnitCue(claims.text) != null)
    }

    private suspend fun send(item: ItemContext, requestId: String, request: QuickScanRequest, contentId: String, scanKey: String, excerpt: String?, incomplete: Boolean): AutomaticOutcome {
        val signal = AbortSignal()
        inFlight[requestId] = InFlight(item, signal, scanKey)
        scanDedupe.add(scanKey)
        finishItem(item, true)
        val disarm = armTimeout(deps.timers, signal, config.networkTimeoutMs)
        val sentAt = mono()
        telemetry.count("quick_scan_sent")
        val response = try {
            raceAbort(signal) { deps.transport.quickScan(request) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val timedOut = (signal.aborted && signal.reason == TIMEOUT_REASON) || (!signal.aborted && e is TransportException && e.timeout)
            // Aborted by Stop / Pause / app or content change: whoever aborted already cleaned up.
            if (signal.aborted && !timedOut) return AutomaticOutcome.Aborted
            failRequest(requestId)
            telemetry.count(if (timedOut) "quick_scan_timeout" else "quick_scan_failed")
            return AutomaticOutcome.Failed(if (timedOut) AutomaticFailureReason.TIMEOUT else AutomaticFailureReason.NETWORK_ERROR)
        } finally {
            disarm()
        }
        if (signal.aborted) return AutomaticOutcome.Aborted

        val valid = response.validate().isEmpty() &&
            response.clientRequestId == requestId &&
            response.contentId == contentId &&
            (response.captureSessionId == null || response.captureSessionId == item.captureSessionId)
        if (!valid) {
            failRequest(requestId)
            telemetry.count("quick_scan_invalid_response")
            return AutomaticOutcome.Failed(AutomaticFailureReason.INVALID_RESPONSE)
        }
        inFlight.remove(requestId)
        telemetry.latency(LatencyOrigin.AUTOMATIC, LatencyStage.NETWORK, mono() - sentAt)
        consecutiveFailures = 0
        sendBlockedUntil = Long.MIN_VALUE
        budget?.recordUsage(response.usage)
        return settleAndPresent(item, requestId, contentId, scanKey,
            applyIncompleteUnitPolicy(withTemplateReasons(response.risk, config.locale), incomplete, config.locale), excerpt)
    }

    // (11) Settle with state read NOW, then decide every presentation with gates / prefs read NOW.
    private fun settleAndPresent(item: ItemContext, requestId: String, contentId: String, scanKey: String, risk: PreliminaryRisk, excerpt: String?, reading: ReadingSession? = null): AutomaticOutcome {
        val dispatchStart = mono()
        val snapshot = readSnapshot()
        val scope = item.scope
        val fresh = if (reading == null) scope?.let { freshForegroundFor(item, it) } else null
        val currentApp: CurrentApp = when {
            item.appId == null -> CurrentApp.NotChecked
            fresh != null -> CurrentApp.Is(if (fresh.decision.action == ForegroundAction.SCAN) fresh.decision.appId else null)
            else -> CurrentApp.Is(lastAndroidAppId)
        }
        // A window screenshot's content is gone once its window is no longer the active one (same app or not).
        val visible: Set<String> = if (item.alive && activeItem === item && (fresh?.windowMatches ?: true)) item.contentIds else emptySet()
        val currentEpoch = snapshot?.session?.epoch ?: -1L
        if (reading == null) {
            val settled = tracker.settle(requestId, currentEpoch, visible, currentApp)
            if (!settled.accepted) {
                telemetry.count("result_${settled.reason.wireName()}")
                return AutomaticOutcome.Stale(settled.reason)
            }
        } else if (!readingAuthorized(reading)) return drop(AutomaticDropReason.NOT_AUTHORIZED)

        // Shared, freshly read state: the alert and the nudge use the SAME staleness rules.
        if (risk.abstainReason == AbstainReason.INCOMPLETE_UNIT) return skip(AutomaticSkipReason.PREFLIGHT_ABSTAIN, AbstainReason.INCOMPLETE_UNIT)
        val gates = gatesFor(snapshot)
        // Article acceptance includes the explicit leave event; per-screen results retain the original rule.
        val contentStillVisible = if (reading != null) readingAuthorized(reading) else contentId in visible && eligibility.isStillQualified(item.key, mono())
        val selective = if (scope != null) {
            SelectiveAppsAlertContext(
                required = true,
                sourceAppAllowed = item.appId != null && grantStatus(scope, item.appId) == AppGrantStatus.ALLOWED,
                sourceAppStillForeground = if (reading != null) readingAuthorized(reading) else fresh != null && fresh.decision.action == ForegroundAction.SCAN && fresh.decision.appId == item.appId && fresh.windowMatches,
            )
        } else {
            null
        }
        val prefs = readNudgePreferences()

        // (11a) Scam / legacy alert channel.
        val decision = decideAlert(
            AlertDecisionInput(
                risk = risk,
                threshold = snapshot?.settings?.alertThreshold ?: -1,
                gates = gates,
                resultEpoch = item.epoch,
                currentEpoch = currentEpoch,
                contentStillVisible = contentStillVisible,
                alreadyWarnedForKey = warned.has(scanKey),
                rateLimitAllows = alertLimiter.check().allowed,
                selectiveApps = selective,
                origin = AlertOrigin.AUTOMATIC,
            ),
        )
        val onPosted: ((Long) -> Unit)? = reading?.let { a -> { at: Long ->
            trace(a, 6, a.bodyEndAt?.let { at - it } ?: -1, at)
        } }
        var notified = false
        if (decision.notify) {
            val text = formatAlert(risk, config.locale)
            try {
                deps.notifier.notify(NotifierAlert(text.title, text.body, contentId, risk, item.appId, excerpt, onPosted = onPosted))
                notified = true
                alertLimiter.record()
                warned.add(scanKey)
                telemetry.latency(LatencyOrigin.AUTOMATIC, LatencyStage.DISPATCH, mono() - dispatchStart)
            } catch (_: RuntimeException) {
                telemetry.count("alert_dispatch_failed")
            }
        }
        if (notified || !decision.notify) telemetry.count("alert_${decision.reason.wireName()}")

        // (11b) Nudge channel (instant nudge + overlay label) with the same fresh state.
        val nudgeDecision = decideNudge(
            NudgeDecisionInput(
                risk = risk,
                preferences = prefs?.let { deliverablePreferences(it) },
                platform = platform,
                locale = config.locale,
                gates = gates,
                resultEpoch = item.epoch,
                currentEpoch = currentEpoch,
                contentStillVisible = contentStillVisible,
                selectiveApps = selective,
                alreadyNudgedForKey = nudgeLimiter.hasNudged(scanKey),
                rateLimitAllows = nudgeLimiter.check().allowed,
                alreadyLabeledForKey = labeled.has(scanKey),
                anchorContentId = contentId,
                origin = AlertOrigin.AUTOMATIC,
            ),
        )
        val nudged = !notified && deliverNudge(nudgeDecision, risk, contentId, scanKey, item.appId, excerpt, silent = reading != null, onPosted = onPosted)
        val shown = reading == null && !notified && showOverlay(nudgeDecision, item.key, scanKey)
        val shownTier = when {
            notified -> if (risk.alertKind == AlertKind.POSSIBLE_SCAM) NudgeTier.SCAM_ALERT else NudgeTier.NONE
            nudged -> NudgeTier.EPISTEMIC_NUDGE
            shown && nudgeDecision.overlay.label != null -> nudgeDecision.overlay.label.tier
            else -> NudgeTier.NONE
        }

        // (11c) Reading digest: every accepted result, counts only, when the user enabled it.
        val sourceLabel = automaticSourceLabel(platform, item.appId)
        val digestRecorded = if (gates.canAutoAnalyze) recordDigest(risk, sourceLabel, snapshot, prefs) else false

        // (11d) History: ALERTS = results presented to the user (a notification, an instant nudge, or an overlay
        // label / chip, so every shown item has a row for its excerpt); SETTLED = every accepted
        // result.
        // A result on a topic the user turned off (or with unreadable preferences) is not recorded unless it was
        // notified or counts as a scam alert (filteredByTopic: scam alerts are topic-independent, also when rate-limited
        // or with automatic alerts off); a kept row never stores a disabled topic code.
        val policy = historyPolicy.recordAutomatic
        val topicOn = isTopicEnabled(prefs, risk.topic)
        val wanted = policy == AutomaticHistoryPolicy.SETTLED || (policy == AutomaticHistoryPolicy.ALERTS && (notified || nudged || shown))
        val storedTier = classifyNudgeTier(risk, TierThresholds(snapshot?.settings?.alertThreshold ?: -1, prefs?.nudgeThreshold ?: -1))
        val topicFiltered = !notified && filteredByTopic(storedTier, risk, prefs)
        if (wanted && topicFiltered) telemetry.count("history_topic_disabled")
        val historyRowId = if (wanted && !topicFiltered) {
            val stored = if (topicOn) risk else risk.copy(topic = null)
            recordHistory(deps.history, telemetry, deps.ids) { id ->
                historyRowFor(id, isoNow(), HistoryOrigin.AUTOMATIC, contentId, sourceLabel, stored, if (notified) risk.alertKind else null, shownTier)
            }
        } else {
            null
        }
        // (11e) The row of a SHOWN nudge, label or alert keeps the excerpt that was shown, in the encrypted
        // 24-hour store only. Analyzed-but-not-shown rows keep nothing.
        if (historyRowId != null && excerpt != null && (notified || shownTier != NudgeTier.NONE)) saveExcerpt(historyRowId, excerpt)
        return AutomaticOutcome.Completed(
            reason = decision.reason,
            notified = notified,
            nudge = NudgeOutcome(nudgeDecision.reason, nudged),
            overlay = OverlayOutcome(nudgeDecision.overlay.reason, shown),
            shownTier = shownTier,
            digestRecorded = digestRecorded,
            contentId = contentId,
            risk = risk,
            historyRowId = historyRowId,
        )
    }

    /** Best effort: a failing store keeps nothing (never thrown into the scan path, never retried, nothing logged). */
    private fun saveExcerpt(rowId: String, excerpt: String) {
        val store = deps.excerpts ?: return
        try {
            store.save(rowId, excerpt, wall())
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }

    private fun deliverNudge(decision: NudgeDecision, risk: PreliminaryRisk, contentId: String, scanKey: String, appId: String?, excerpt: String?, silent: Boolean = false, onPosted: ((Long) -> Unit)? = null): Boolean {
        val sink = deps.nudgeSink
        var delivered = false
        if (decision.instant && sink != null) {
            val copy = formatInstantNudge(risk, config.locale)
            val question = copy.selfQuestion
            if (question != null) {
                try {
                    sink.nudge(NudgeEvent(copy.title, question, copy.body, contentId, risk.signals.toList(), risk, appId, excerpt, silent = silent, onPosted = onPosted))
                    delivered = true
                    nudgeLimiter.record(scanKey)
                } catch (_: RuntimeException) {
                    telemetry.count("nudge_dispatch_failed")
                }
            } else {
                telemetry.count("nudge_dispatch_failed") // no template for the signal: nothing to show
            }
        }
        if (delivered || !decision.instant) telemetry.count("nudge_${decision.reason.wireName()}")
        return delivered
    }

    private fun showOverlay(decision: NudgeDecision, itemKey: String, scanKey: String): Boolean {
        val sink = deps.overlaySink
        val label = decision.overlay.label
        var shown = false
        if (decision.overlay.show && label != null && sink != null) {
            try {
                sink.show(OverlayLabelEvent(label, itemKey))
                shown = true
                labeled.add(scanKey)
            } catch (_: RuntimeException) {
                telemetry.count("overlay_dispatch_failed")
            }
        }
        if (shown || !decision.overlay.show) telemetry.count("overlay_${decision.overlay.reason.wireName()}")
        return shown
    }

    // -----------------------------------------------------------------------------------------
    // Nudge preferences and the reading digest
    // -----------------------------------------------------------------------------------------

    private fun readNudgePreferences(): NudgePreferences? = try {
        val raw = deps.nudgePreferences?.let { it() ?: return null } ?: DEFAULT_NUDGE_PREFERENCES
        if (raw.validate().isEmpty()) nudgePreferencesForPlatform(raw, platform) else null
    } catch (_: RuntimeException) {
        null
    }

    /** A delivery form without a platform sink cannot be delivered: decide it as switched off. */
    private fun deliverablePreferences(p: NudgePreferences): NudgePreferences =
        p.copy(instantNudges = p.instantNudges && deps.nudgeSink != null, overlayLabels = p.overlayLabels && deps.overlaySink != null)

    private fun recordDigest(risk: PreliminaryRisk, sourceLabel: String, snapshot: ProtectionSnapshot?, prefs: NudgePreferences?): Boolean {
        if (prefs == null) return false
        if (!prefs.readingDigest) {
            val removed = if (digest.size > 0) digest.deleteAll() else 0
            if (removed > 0) telemetry.count("digest_deleted")
            return false
        }
        val tier = classifyNudgeTier(risk, TierThresholds(snapshot?.settings?.alertThreshold ?: -1, prefs.nudgeThreshold))
        // The user opted out of judgments on this topic, so nothing is counted for it (automatic and manual
        // alike). Scam alerts are topic-independent, and a scam row stores no topic anyway.
        if (filteredByTopic(tier, risk, prefs)) {
            telemetry.count("digest_topic_disabled")
            return false
        }
        return try {
            val row = digest.record(wall(), tier, DigestRiskCodes.of(risk), sourceLabel)
            telemetry.count(if (row != null) "digest_recorded" else "digest_rejected")
            row != null
        } catch (_: RuntimeException) {
            telemetry.count("digest_rejected")
            false
        }
    }

    private fun clearOverlays() {
        val sink = deps.overlaySink ?: return
        try {
            sink.clear()
            telemetry.count("overlay_cleared")
        } catch (_: RuntimeException) {
            // Best effort; the platform also removes chips whose anchor left the screen.
        }
    }

    // -----------------------------------------------------------------------------------------
    // Steps (1)-(4) helpers
    // -----------------------------------------------------------------------------------------

    /** ObservationMetaSchema (metadata only; the text supplier and the frame are never touched here). */
    private fun metadataValid(o: AutomaticObservation): Boolean {
        val app = o.appIdVerified
        if (app != null && app.length !in 1..256) return false
        if (o.windowInfo != null && o.windowInfo.validate().isNotEmpty()) return false
        if (o.windowId != null && o.windowId < 0) return false
        val key = o.itemKey
        if (key != null && key.length !in 1..256) return false
        if (!(o.visibleFraction >= 0.0 && o.visibleFraction <= 1.0)) return false
        val q = o.quality
        if (q != null && !(q >= 0.0 && q <= 1.0)) return false
        return o.at >= 0
    }

    private fun hasWindowProvenance(o: AutomaticObservation): Boolean =
        o.kind == ObservationKind.OCR_FRAME && o.windowId != null && o.appIdVerified != null && deps.selectiveApps?.currentWindow != null

    private class AppIdentity(val appId: String?)

    private fun resolveApp(snapshot: ProtectionSnapshot, o: AutomaticObservation): AppIdentity? {
        if (snapshot.platform == Platform.IOS) {
            // iOS has no third-party app identity: whatever was passed is ignored, never forwarded.
            if (o.appIdVerified != null) telemetry.count("ios_app_identity_ignored")
            return AppIdentity(null)
        }
        val scope = gatedScope(snapshot)
        if (scope == null) {
            // Recording mode (full-display frames): no per-app gate; the sensitive-screen check still applies.
            val appId = o.appIdVerified?.takeIf { isWellFormedPackageName(it) }
            if (appId != null && lastAndroidAppId != null && appId != lastAndroidAppId) invalidateForAppChange()
            if (appId != null) lastAndroidAppId = appId
            return AppIdentity(appId)
        }
        var decision = UNVERIFIED
        val window = o.windowInfo
        if (window != null) {
            decision = try {
                decideForegroundIn(scope, window)
            } catch (_: RuntimeException) {
                UNVERIFIED
            }
        }
        // Content attributed to a package other than the one verified to own the window is ambiguous: fail closed.
        if (o.appIdVerified != null && o.appIdVerified != decision.appId) decision = UNVERIFIED
        val previous = lastForeground
        if (transitionInvalidates(previous, decision)) invalidateForAppChange()
        lastForeground = decision
        lastWindow = window
        if (decision.action == ForegroundAction.PROMPT && !(previous?.action == ForegroundAction.PROMPT && previous.appId == decision.appId)) {
            emitPrompt(decision)
        }
        return if (decision.action == ForegroundAction.SCAN && decision.appId != null) AppIdentity(decision.appId) else null
    }

    /**
     * The selective-apps config with every blocked reading / novel app added to the never-scan surfaces (novels
     * are never analysed; core/gating FictionBlocklist). Null when the bundled list cannot be read: fail closed.
     */
    private fun selectiveConfig(): SelectiveAppsConfig? {
        val base = deps.selectiveApps?.config?.invoke() ?: DEFAULT_SELECTIVE_APPS_CONFIG
        return try { FictionBlocklist.bundled.applyTo(base) } catch (_: RuntimeException) { null }
    }

    /** decideForeground for the session's scope (Scope.kt: the TS rule + the Kotlin-local narrowing). */
    private fun decideForegroundIn(scope: CaptureScope, observation: ForegroundObservation): ForegroundDecision {
        val access = deps.selectiveApps
        val config = selectiveConfig() ?: return UNVERIFIED
        // A listed reading / literature app whose package id is unknown is recognised by its OS label.
        val byLabel = try { FictionBlocklist.bundled.listedByLabel(observation.appLabel) != null } catch (_: RuntimeException) { true }
        if (byLabel) return ForegroundDecision(ForegroundAction.BLOCK, AppGrantStatus.UNIDENTIFIED, ForegroundReason.SYSTEM_SURFACE, observation.packageName)
        if (scope == CaptureScope.SELECTIVE_APPS) {
            access ?: return UNVERIFIED
            return decideForegroundInScope(scope, observation, access.grants(), access.promptHistory(), isoNow(), config)
        }
        return decideForegroundInScope(scope, observation, access?.grants() ?: emptyMap(), emptyList(), isoNow(), config)
    }

    private fun grantStatus(scope: CaptureScope, appId: String): AppGrantStatus = try {
        val access = deps.selectiveApps
        val config = selectiveConfig() ?: return AppGrantStatus.UNIDENTIFIED
        val stored = access?.grants() ?: emptyMap()
        val grants = if (scope == CaptureScope.SELECTIVE_APPS) {
            stored
        } else {
            val probe = ForegroundObservation(Platform.ANDROID, appId, true, WindowType.APPLICATION, false, emptyList(), null, ForegroundSource.ACCESSIBILITY_EVENT, isoNow())
            allExceptSensitiveGrants(probe, stored, isoNow(), config)
        }
        resolveGrantStatus(appId, grants, wall(), config).status
    } catch (_: RuntimeException) {
        AppGrantStatus.UNIDENTIFIED
    }

    private fun emitPrompt(decision: ForegroundDecision) {
        val sink = deps.promptSink ?: return
        val appId = decision.appId ?: return
        val text = decision.promptText ?: return
        try {
            val reason = if (decision.reason == ForegroundReason.PROMPT_NOT_NOW_EXPIRED) ForegroundReason.PROMPT_NOT_NOW_EXPIRED else ForegroundReason.PROMPT_NEW_APP
            sink.prompt(AppPromptEvent(appId, reason, text))
            telemetry.count("prompt_emitted")
        } catch (_: RuntimeException) {
            // A failed invitation changes nothing: the app stays unscanned.
        }
    }

    private sealed interface Qualified {
        class Ok(val item: ItemContext) : Qualified

        class No(val outcome: AutomaticOutcome) : Qualified
    }

    private fun qualify(snapshot: ProtectionSnapshot, o: AutomaticObservation, appId: String?): Qualified {
        val result = eligibility.observe(
            VisibilityObservation(
                contentKey = o.itemKey,
                visibleFraction = o.visibleFraction,
                screenInteractive = o.screen.interactive,
                screenLocked = o.screen.locked,
                foregroundStable = o.screen.foregroundStable,
                offscreenPreload = o.screen.offscreenPreload,
                secureOrBlackFrame = o.screen.secureOrBlackFrame,
                overlayOrShadeVisible = o.screen.overlayOrShadeVisible,
                at = o.at,
            ),
        )
        val shown = result.state == EligibilityStateKind.QUALIFIED || result.state == EligibilityStateKind.ALREADY_EMITTED
        val active = activeItem
        val sameActive = active != null && active.alive && shown && active.key == result.contentKey && active.kind == o.kind && active.source == o.source
        // Unknown observations cannot erase known source flags; explicit fresh false values can update them.
        if (sameActive && active != null && o.completeness != null) {
            val old = active.completeness
            val fresh = o.completeness
            active.completeness = UnitCompleteness(
                truncated = fresh.truncated ?: old?.truncated,
                expandable = fresh.expandable ?: old?.expandable,
                hasMore = fresh.hasMore ?: old?.hasMore,
                canScrollForward = fresh.canScrollForward ?: old?.canScrollForward,
                endOfArticle = fresh.endOfArticle ?: old?.endOfArticle,
            )
        }
        // Content changed or left the screen: its pending scan / presentation is meaningless now.
        if (active != null && !sameActive) dropItem(active)

        val key = result.contentKey
        if (result.state == EligibilityStateKind.QUALIFIED && key != null) {
            result.timeToQualifyMs?.let { telemetry.latency(LatencyOrigin.AUTOMATIC, LatencyStage.QUALIFY, it) }
            return Qualified.Ok(openItem(snapshot, o, appId, key))
        }
        if (result.state == EligibilityStateKind.ALREADY_EMITTED && key != null) {
            if (sameActive && active != null) {
                // A caption surface keeps streaming fragments; any other item is done once processed.
                return if (o.kind == ObservationKind.CAPTION_FRAGMENT) Qualified.Ok(active) else Qualified.No(drop(AutomaticDropReason.ALREADY_PROCESSED))
            }
            if (key in completedItems) return Qualified.No(drop(AutomaticDropReason.ALREADY_PROCESSED))
            // An earlier attempt never finished (aborted / failed / backoff): retry; dedupe still guards the network.
            return Qualified.Ok(openItem(snapshot, o, appId, key))
        }
        return Qualified.No(drop(AutomaticDropReason.NOT_ELIGIBLE, result.nextCheckAt))
    }

    private fun openItem(snapshot: ProtectionSnapshot, o: AutomaticObservation, appId: String?, key: String): ItemContext {
        val s = snapshot.session
        val item = ItemContext(
            key = key,
            kind = o.kind,
            source = o.source,
            appId = appId,
            scope = gatedScope(snapshot),
            windowId = if (requiresWindowScreenshot(s.authorization, o.source)) o.windowId else null,
            epoch = s.epoch,
            captureSessionId = s.captureSessionId,
            authorization = s.authorization,
            completeness = o.completeness,
        )
        activeItem = item
        return item
    }

    private sealed interface ExtractResult {
        class Ok(val value: Extracted) : ExtractResult

        class Out(val outcome: AutomaticOutcome) : ExtractResult
    }

    private suspend fun extract(item: ItemContext, o: AutomaticObservation): ExtractResult {
        if (!isOcrSource(o.source)) {
            val reading = try {
                o.text?.readItem()
            } catch (_: RuntimeException) {
                null
            }
            // The screen is not the item that qualified any more (scrolled, another screen of the same app): nothing was
            // read; that screen qualifies with its own dwell, and this item may be retried.
            if (reading is TextRead.Blocked) {
                clearArticles()
                finishItem(item, false)
                return ExtractResult.Out(drop(AutomaticDropReason.NOT_AUTHORIZED))
            }
            if (reading is TextRead.Stale) {
                finishItem(item, false)
                return ExtractResult.Out(drop(AutomaticDropReason.INVALIDATED))
            }
            val text = (reading as? TextRead.Text)?.value ?: ""
            // Empty caption readings still matter: they let the assembler close a line on silence.
            if (text.jsTrim().isEmpty() && o.kind != ObservationKind.CAPTION_FRAGMENT) {
                finishItem(item, true)
                return ExtractResult.Out(drop(AutomaticDropReason.NO_TEXT))
            }
            return ExtractResult.Ok(Extracted(text, o.quality ?: 1.0, (reading as? TextRead.Text)?.article))
        }
        // Window screenshot: re-check the decision and the window identity immediately before the frame is touched.
        if (item.windowId != null && !stillCurrent(item, readSnapshot())) {
            finishItem(item, false)
            return ExtractResult.Out(drop(AutomaticDropReason.INVALIDATED))
        }
        val frame = o.frame
        val ocr = deps.ocr
        if (frame == null || ocr == null) {
            finishItem(item, false)
            return ExtractResult.Out(drop(AutomaticDropReason.NO_TEXT))
        }
        return when (val r = runOcr(item, frame, ocr)) {
            OcrRun.Invalidated -> ExtractResult.Out(drop(AutomaticDropReason.INVALIDATED))
            OcrRun.Failed -> {
                finishItem(item, false)
                ExtractResult.Out(drop(AutomaticDropReason.NO_TEXT))
            }
            is OcrRun.Ok -> if (r.value.text.jsTrim().isEmpty() && o.kind != ObservationKind.CAPTION_FRAGMENT) {
                finishItem(item, true)
                ExtractResult.Out(drop(AutomaticDropReason.NO_TEXT))
            } else {
                ExtractResult.Ok(r.value)
            }
        }
    }

    private sealed interface OcrRun {
        class Ok(val value: Extracted) : OcrRun

        data object Invalidated : OcrRun

        data object Failed : OcrRun
    }

    private suspend fun runOcr(item: ItemContext, frame: FrameHandle, ocr: OcrEngine): OcrRun {
        val signal = AbortSignal()
        item.signals += signal
        telemetry.count("ocr_invocations")
        return try {
            val result = raceAbort(signal) { ocr.recognize(frame) }
            // Stop / pause / content change may have happened while OCR ran: drop its output unseen.
            if (!stillCurrent(item, readSnapshot())) return OcrRun.Invalidated
            if (result == null) {
                telemetry.count("ocr_failed")
                return OcrRun.Failed
            }
            OcrRun.Ok(Extracted(result.text, if (result.quality.isFinite()) result.quality else 0.0))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (signal.aborted || !stillCurrent(item, readSnapshot())) {
                OcrRun.Invalidated
            } else {
                telemetry.count("ocr_failed")
                OcrRun.Failed
            }
        } finally {
            item.signals -= signal
        }
    }

    // -----------------------------------------------------------------------------------------
    // Re-checks
    // -----------------------------------------------------------------------------------------

    private fun gatesFor(snapshot: ProtectionSnapshot?): ProtectionGates {
        if (snapshot == null || snapshot.platform != platform) return CLOSED_GATES
        val gates = protectionGates(snapshot)
        return if (locallyClosed(snapshot)) gates.copy(canAutoAnalyze = false, canAutoAlert = false) else gates
    }

    private fun locallyClosed(snapshot: ProtectionSnapshot?): Boolean {
        val own = snapshot != null && snapshot.platform == platform
        val latch = stopLatch
        if (latch != null && own && snapshot!!.session.captureSessionId != latch.sessionId) stopLatch = null
        return suspended || stopLatch != null
    }

    private fun stillCurrent(item: ItemContext, snapshot: ProtectionSnapshot?): Boolean {
        val current = isStillCurrent(item, snapshot)
        if (!current && item.windowId != null) telemetry.count("window_ocr_discarded")
        return current
    }

    private fun isStillCurrent(item: ItemContext, snapshot: ProtectionSnapshot?): Boolean {
        if (!item.alive || activeItem !== item || snapshot == null) return false
        if (!gatesFor(snapshot).canAutoAnalyze) return false
        val s = snapshot.session
        if (s.epoch != item.epoch || s.captureSessionId != item.captureSessionId || s.authorization != item.authorization) return false
        if (gatedScope(snapshot) != item.scope) return false
        val scope = item.scope
        if (scope != null) {
            val fresh = freshForegroundFor(item, scope)
            if (fresh.decision.action != ForegroundAction.SCAN || fresh.decision.appId != item.appId || !fresh.windowMatches || !item.alive) return false
        }
        return eligibility.isStillQualified(item.key, mono())
    }

    /** Text items: fresh accessor else the last window. Window items: ONE atomic currentWindow() read, no fallback. */
    private fun freshForegroundFor(item: ItemContext, scope: CaptureScope): FreshForeground {
        val itemWindow = item.windowId ?: return FreshForeground(freshForeground(scope), true)
        var decision = UNVERIFIED
        var windowId: Int? = null
        try {
            val w = deps.selectiveApps?.currentWindow?.invoke()
            if (w != null && w.windowId >= 0 && w.foreground.validate().isEmpty()) {
                decision = decideForegroundIn(scope, w.foreground)
                windowId = w.windowId
                lastWindow = w.foreground
            }
        } catch (_: RuntimeException) {
            decision = UNVERIFIED
            windowId = null
        }
        if (transitionInvalidates(lastForeground, decision)) invalidateForAppChange()
        lastForeground = decision
        return FreshForeground(decision, windowId != null && windowId == itemWindow)
    }

    private fun freshForeground(scope: CaptureScope): ForegroundDecision {
        val access = deps.selectiveApps
        var decision = UNVERIFIED
        try {
            var observation = lastWindow
            val current = access?.currentForeground
            if (current != null) observation = current()?.takeIf { it.validate().isEmpty() }
            if (observation != null) {
                decision = decideForegroundIn(scope, observation)
                lastWindow = observation
            }
        } catch (_: RuntimeException) {
            decision = UNVERIFIED
        }
        if (transitionInvalidates(lastForeground, decision)) invalidateForAppChange()
        lastForeground = decision
        return decision
    }

    private fun costBlocker(): AutomaticSkipReason? {
        if (budget != null && budget.check().exhausted) return AutomaticSkipReason.BUDGET_EXHAUSTED
        if (mono() < sendBlockedUntil) return AutomaticSkipReason.BACKOFF
        return null
    }

    // -----------------------------------------------------------------------------------------
    // Invalidation / bookkeeping
    // -----------------------------------------------------------------------------------------

    private fun invalidateForAppChange() {
        readingLeave()
        telemetry.count("app_change_invalidations")
        abortRequests(tracker.onAppChanged())
        activeItem?.let { dropItem(it) }
        eligibility.reset()
        captions.reset()
        clearOverlays()
    }

    private fun dropItem(item: ItemContext) {
        if (activeItem === item) activeItem = null
        if (!item.alive) return
        item.alive = false
        item.signals.toList().forEach { it.abort(INVALIDATED_REASON) }
        item.signals.clear()
        val ids = ArrayList<String>()
        for (contentId in item.contentIds) ids += tracker.onContentChanged(contentId)
        for ((id, f) in inFlight) {
            if (f.item === item && id !in ids) {
                tracker.abort(id)
                ids += id
            }
        }
        abortRequests(ids)
        if (item.kind == ObservationKind.CAPTION_FRAGMENT) captions.reset()
    }

    private fun abortRequests(ids: List<String>) {
        for (id in ids) {
            val f = inFlight.remove(id) ?: continue
            // Never analyzed: allow a later re-scan once it is legitimately visible again.
            scanDedupe.delete(f.scanKey)
            completedItems.remove(f.item.key)
            f.signal.abort(INVALIDATED_REASON)
            telemetry.count("quick_scan_aborted")
        }
    }

    private fun abortAll() {
        val ids = inFlight.keys.toList()
        ids.forEach { tracker.abort(it) }
        abortRequests(ids)
    }

    /** Network error / timeout / invalid response: abstain quietly and back off. */
    private fun failRequest(requestId: String) {
        val f = inFlight.remove(requestId)
        tracker.abort(requestId)
        if (f != null) {
            scanDedupe.delete(f.scanKey)
            completedItems.remove(f.item.key)
            if (f.item.kind != ObservationKind.CAPTION_FRAGMENT) retireItem(f.item)
        }
        consecutiveFailures++
        sendBlockedUntil = mono() + computeBackoffMs(consecutiveFailures - 1, config.backoff.baseMs, config.backoff.maxMs, deps.random)
    }

    private fun finishItem(item: ItemContext, terminal: Boolean) {
        if (item.kind == ObservationKind.CAPTION_FRAGMENT) return // a caption surface lives as long as it is shown
        if (terminal) {
            completedItems.remove(item.key)
            completedItems[item.key] = true
            while (completedItems.size > config.completedItemMemory) completedItems.remove(completedItems.keys.first())
        } else {
            retireItem(item)
        }
    }

    private fun retireItem(item: ItemContext) {
        item.alive = false
        if (activeItem === item) activeItem = null
    }

    private fun clearBuffers() {
        clearArticles()
        activeItem?.let { dropItem(it) }
        captions.reset()
        eligibility.reset()
        lastWindow = null
        lastForeground = null
    }

    private fun forgetSession() {
        clearBuffers()
        eligibility.clear()
        scanDedupe.clear()
        warned.clear()
        labeled.clear()
        nudgeLimiter.forgetItems()
        completedItems.clear()
        lastAndroidAppId = null
    }

    // -----------------------------------------------------------------------------------------

    private fun drop(reason: AutomaticDropReason, nextCheckAt: Long? = null): AutomaticOutcome {
        telemetry.count("dropped_${reason.wireName()}")
        return AutomaticOutcome.Dropped(reason, nextCheckAt)
    }

    private fun skip(reason: AutomaticSkipReason, abstainReason: AbstainReason? = null): AutomaticOutcome {
        telemetry.count("skipped_${reason.wireName()}")
        return AutomaticOutcome.Skipped(reason, abstainReason)
    }

    private fun readSnapshot(): ProtectionSnapshot? = try {
        deps.getSnapshot()
    } catch (_: RuntimeException) {
        null
    }

    private fun nextRequestId(): String? = try {
        deps.ids().takeIf { isValidClientRequestId(it) }
    } catch (_: RuntimeException) {
        null
    }

    private fun isoNow(): String = IsoTime.formatMillis(wall())
}

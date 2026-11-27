package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.UnitCompleteness
import com.cognitivefirewall.android.core.policy.AlertDecisionReason
import com.cognitivefirewall.android.core.policy.FormattedAlert
import com.cognitivefirewall.android.core.policy.NudgeDecisionReason
import com.cognitivefirewall.android.core.policy.OverlayDecisionReason
import com.cognitivefirewall.android.core.policy.OverlayLabel
import com.cognitivefirewall.android.core.policy.PendingSettleReason
import com.cognitivefirewall.android.core.scoring.FormattedNudge
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Port of the TypeScript reference pipeline types: the data shapes of the device scan pipeline (ScanCoordinator).
 * Everything here is metadata, opaque handles or already-redacted text; nothing in an
 * outcome, telemetry event or history row can carry captured content.
 *
 * Content is reachable only through lazy accessors ([TextSupplier], [FrameHandle]) that the coordinator touches
 * only at step 4, after its own mode / session / app / eligibility gates passed at that instant. Nothing here may
 * log, persist or upload raw text or pixels.
 */

/** OBSERVATION_KINDS. */
@Serializable
enum class ObservationKind {
    @SerialName("accessibility_text") ACCESSIBILITY_TEXT,
    @SerialName("ocr_frame") OCR_FRAME,
    @SerialName("caption_fragment") CAPTION_FRAGMENT,
}

/** ScreenFlags reported by the platform with each observation. */
data class ScreenFlags(
    val interactive: Boolean,
    val locked: Boolean,
    val foregroundStable: Boolean,
    val offscreenPreload: Boolean,
    val secureOrBlackFrame: Boolean,
    val overlayOrShadeVisible: Boolean,
)

/**
 * Lazy access to accessibility text (TS `rawText` getter). Invoking it performs the (guarded) node read; it
 * returns null when the guard refuses. Called at most once, only at step 4 (the coordinator calls [readItem]).
 */
fun interface TextSupplier {
    fun read(): String?

    /**
     * Like [read], but the platform may report that the screen is no longer the item that qualified ([TextRead.Stale]:
     * the app scrolled or opened another screen since the observation's sample), so another screen's text is never
     * judged without its own dwell. Default: [read], never stale.
     */
    fun readItem(): TextRead = TextRead.Text(read())
}

/** What a [TextSupplier.readItem] found. */
sealed interface TextRead {
    /** The text, null when nothing readable or the guard refused. UNREDACTED: straight into the redaction step. */
    class Text(val value: String?, val article: ArticleScreen? = null) : TextRead {
        override fun toString(): String = "Text(${value?.length ?: -1} chars)"
    }

    /** The screen changed since the item qualified: nothing was read; the item is invalidated, not completed. */
    data object Stale : TextRead

    /** Private/incognito or sensitive surface: destroy any article session, and read nothing further. */
    data object Blocked : TextRead
}

/**
 * Opaque handle to a platform-owned frame (TS `frameRef`). A recording-mode frame already holds pixels; an
 * accessibility window screenshot is LAZY: the platform takes the screenshot of exactly `windowId` only when the
 * coordinator invokes OCR on it. Ownership passes to the pipeline; it calls [release] exactly when done
 * (including when dropping). Idempotent; nothing is written to disk.
 */
interface FrameHandle {
    val frameId: String

    fun release()
}

/** Extraction quality 0..1 (recognizer confidence), never truth confidence. Never logged. */
class OcrResult(val text: String, val quality: Double) {
    override fun toString(): String = "OcrResult(length=${text.length}, quality=$quality)"
}

/**
 * On-device OCR (PP-OCR v6-tiny, platform/ocr). Called only at step 4 for a frame of an item that passed every gate. Coroutine
 * cancellation is the abort signal; a late result after cancellation is ignored by the coordinator anyway.
 */
interface OcrEngine {
    suspend fun recognize(frame: FrameHandle): OcrResult?

    fun close()
}

/** One automatic observation (TS AutomaticObservation). Carries no text itself. */
class AutomaticObservation(
    val kind: ObservationKind,
    /** Automatic sources only: android_accessibility or android_ocr. */
    val source: ContentSource,
    /** OS-verified package (AccessibilityEvent / active window root). Never guessed. */
    val appIdVerified: String? = null,
    /** Fresh foreground metadata, checked BEFORE any content read. */
    val windowInfo: ForegroundObservation? = null,
    /**
     * Accessibility window screenshot: `AccessibilityWindowInfo.getId()` of the window the frame is
     * of. Required (with [appIdVerified] and [windowInfo]) for every `android_ocr` frame of an `android_accessibility`
     * session; ignored otherwise.
     */
    val windowId: Int? = null,
    /** Stable non-reversible identity of the visible item; null = unknown (never eligible). Never text. */
    val itemKey: String?,
    val visibleFraction: Double,
    val screen: ScreenFlags,
    val text: TextSupplier? = null,
    val frame: FrameHandle? = null,
    /** Extraction quality for accessibility / caption text (default 1). */
    val quality: Double? = null,
    /** Protection epoch current when this was captured (Kotlin-local narrowing: a different epoch drops it). */
    val epoch: Long,
    /** Monotonic ms (SystemClock.elapsedRealtime). */
    val at: Long,
    /** Local source completeness; never serialized into the upload envelope. */
    val completeness: UnitCompleteness? = null,
) {
    override fun toString(): String = "AutomaticObservation(kind=$kind, source=$source, epoch=$epoch)"
}

@Serializable
enum class AutomaticDropReason {
    @SerialName("not_authorized") NOT_AUTHORIZED,
    @SerialName("invalid_observation") INVALID_OBSERVATION,
    @SerialName("source_not_permitted") SOURCE_NOT_PERMITTED,
    @SerialName("app_not_allowed") APP_NOT_ALLOWED,
    @SerialName("not_eligible") NOT_ELIGIBLE,
    @SerialName("already_processed") ALREADY_PROCESSED,
    @SerialName("no_text") NO_TEXT,
    @SerialName("invalidated") INVALIDATED,
    @SerialName("envelope_invalid") ENVELOPE_INVALID,
}

@Serializable
enum class AutomaticSkipReason {
    @SerialName("sensitive_screen") SENSITIVE_SCREEN,
    @SerialName("preflight_abstain") PREFLIGHT_ABSTAIN,
    @SerialName("no_claim") NO_CLAIM,
    @SerialName("duplicate") DUPLICATE,
    @SerialName("in_flight") IN_FLIGHT,
    @SerialName("budget_exhausted") BUDGET_EXHAUSTED,
    @SerialName("backoff") BACKOFF,
}

@Serializable
enum class AutomaticFailureReason {
    @SerialName("network_error") NETWORK_ERROR,
    @SerialName("timeout") TIMEOUT,
    @SerialName("invalid_response") INVALID_RESPONSE,
}

/** Result of one observation (or caption tick). Holds no text: ids, finite reasons and the (template) risk only. */
sealed interface AutomaticOutcome {
    data class Dropped(val reason: AutomaticDropReason, val nextCheckAt: Long? = null) : AutomaticOutcome

    data class Skipped(val reason: AutomaticSkipReason, val abstainReason: AbstainReason? = null) : AutomaticOutcome

    /** status 'buffered', reason 'caption_pending'. */
    data object Buffered : AutomaticOutcome

    /** status 'aborted', reason 'aborted'. */
    data object Aborted : AutomaticOutcome

    data class Failed(val reason: AutomaticFailureReason) : AutomaticOutcome

    data class Stale(val reason: PendingSettleReason) : AutomaticOutcome

    data class Completed(
        /** decideAlert (scam / legacy notification channel). */
        val reason: AlertDecisionReason,
        val notified: Boolean,
        val nudge: NudgeOutcome,
        val overlay: OverlayOutcome,
        /** Tier actually presented: scam_alert (notified), epistemic_nudge, opinion_label (overlay) or none. */
        val shownTier: NudgeTier,
        val digestRecorded: Boolean,
        val contentId: String,
        val risk: PreliminaryRisk,
        val historyRowId: String?,
    ) : AutomaticOutcome
}

data class NudgeOutcome(val reason: NudgeDecisionReason, val delivered: Boolean)

data class OverlayOutcome(val reason: OverlayDecisionReason, val shown: Boolean)

/** Manual sources available on Android (TS MANUAL_SOURCES ∩ Android). */
val ANDROID_MANUAL_SOURCES: Set<ContentSource> = setOf(ContentSource.MANUAL_PASTE, ContentSource.ANDROID_SHARE)

/** TS MANUAL_SOURCES (every platform). */
val MANUAL_SOURCES: Set<ContentSource> = setOf(ContentSource.MANUAL_PASTE, ContentSource.IOS_SHARE, ContentSource.ANDROID_SHARE, ContentSource.IOS_MANUAL_OCR)

/** Explicit, per-item user submission. Exactly one of [text] / [imageOcrText]. */
class ManualAnalysisInput(
    val text: String?,
    val imageOcrText: String?,
    val ocrQuality: Double?,
    val source: ContentSource,
    /** null = the coordinator's configured locale. */
    val locale: UiLocale? = null,
    /** UI cancellation (the user left the screen): the result is CANCELLED and not recorded. */
    val signal: AbortSignal? = null,
    val completeness: UnitCompleteness? = null,
) {
    /** Never print user content. */
    override fun toString(): String = "ManualAnalysisInput(source=$source, locale=$locale)"
}

@Serializable
enum class ManualStatus {
    @SerialName("completed") COMPLETED,
    @SerialName("abstained") ABSTAINED,
    @SerialName("skipped_sensitive") SKIPPED_SENSITIVE,
    @SerialName("unavailable") UNAVAILABLE,
    @SerialName("invalid_input") INVALID_INPUT,
    @SerialName("cancelled") CANCELLED,
}

/** In-app result card. Never a system notification; never claims a fact-check. */
data class ManualAnalysisResult(
    val status: ManualStatus,
    /** Always present; abstained (null score, never 0) unless status is COMPLETED. */
    val risk: PreliminaryRisk,
    /** Template-only card text, e.g. "Possible scam warning · Suspicion 88/100 · Not fact-checked". */
    val display: FormattedAlert,
    /** Template-only card for the server-suggested tier (every tier, no thresholds); null for none / abstentions. */
    val nudge: FormattedNudge?,
    val contentId: String?,
    val historyRowId: String?,
    /**
     * Topic marker for the card (null for abstentions). Manual results are never filtered by topic — the
     * user asked about this item — so `enabled = false` only says the topic is off for automatic prompts.
     */
    val topic: ManualTopicMark? = null,
) {
    val showInApp: Boolean get() = true
    val notFactChecked: Boolean get() = true
}

/** The topic a manual result is filed under (null topic → OTHER), its localized name, and the user's switch. */
data class ManualTopicMark(
    val code: Topic,
    /** scoring localizeTopic (finite template). */
    val label: String,
    /** In the CURRENT NudgePreferences.enabledTopics (unreadable preferences → false). */
    val enabled: Boolean,
)

data class IndicatorState(val recording: Boolean, val analyzing: Boolean)

// ---------------------------------------------------------------------------------------------
// Platform sinks (TS AlertNotifier / NudgeSink / OverlaySink / PromptSink)
// ---------------------------------------------------------------------------------------------

/**
 * A system notification built from templates (policy formatAlert) plus which item it is about: [appId] (the
 * OS-verified package, named by the platform) and [excerpt] (core/text itemExcerptOf: the first ~30 characters of the
 * REDACTED text that was analyzed). The excerpt is shown only in the full notification (never on the lock screen:
 * LockScreenAlertGuard shows only the app name and "Scam risk alert" there while locked), is never logged and
 * never uploaded; [toString] prints neither.
 */
class NotifierAlert(
    val title: String,
    val body: String,
    val contentId: String,
    val risk: PreliminaryRisk,
    val appId: String? = null,
    val excerpt: String? = null,
    val onPosted: ((Long) -> Unit)? = null,
) {
    override fun toString(): String = "NotifierAlert(contentId=$contentId)"
}

fun interface AlertNotifier {
    fun notify(alert: NotifierAlert)
}

/**
 * Instant light nudge: `title` / `selfQuestion` / `body` only from policy formatInstantNudge, plus which item it is
 * about ([appId], [excerpt]: see [NotifierAlert]). [toString] never prints the excerpt.
 */
class NudgeEvent(
    val title: String,
    val selfQuestion: String,
    val body: String,
    val contentId: String,
    val signals: List<EpistemicSignal>,
    val risk: PreliminaryRisk,
    val appId: String? = null,
    val excerpt: String? = null,
    /** Article judgment: quiet channel regardless of the general pop-up preference. */
    val silent: Boolean = false,
    val onPosted: ((Long) -> Unit)? = null,
) {
    override fun toString(): String = "NudgeEvent(contentId=$contentId, signals=$signals)"
}

fun interface NudgeSink {
    fun nudge(event: NudgeEvent)
}

/** Overlay chip near the content (Android only, experimental), anchored by opaque ids only. */
data class OverlayLabelEvent(val label: OverlayLabel, val anchorItemKey: String)

interface OverlaySink {
    fun show(event: OverlayLabelEvent)

    /** Remove every chip (Stop / Pause / buffers cleared / epoch invalidated / app change). */
    fun clear()
}

/** One history row writer (data.HistoryStore in production). Returns false for a rejected row. */
fun interface HistoryRecorder {
    fun record(row: com.cognitivefirewall.android.data.HistoryRow): Boolean
}

/**
 * Keeps the excerpt a shown nudge, label or scam alert displayed, keyed by its history row id, in a SEPARATE
 * store (data.HistoryExcerptStore: AES-GCM with an Android Keystore key, deleted 24 hours after [createdAtMs], never
 * uploaded, never in backups). The history row itself stays text-free. Returns false when nothing was stored.
 */
fun interface HistoryExcerptRecorder {
    fun save(rowId: String, excerpt: String, createdAtMs: Long): Boolean
}

/**
 * The platform-facing pipeline (implemented by [CoordinatorPipeline] over the [ScanCoordinator] port). Thread-safe:
 * every call may come from any thread; the coordinator itself runs confined to one thread.
 */
interface ScanPipeline {
    /** False while the pipeline cannot analyze anything automatically (e.g. no analysis engine in this build). */
    val automaticAnalysisAvailable: Boolean

    /**
     * Whether automatic observations are still being processed (an item in OCR or awaiting the engine). The reading
     * companion keeps the item fresh with occasional reads only while this is true ([ReadCadence] keep-fresh probe).
     * Metadata only; never content.
     */
    val processingAutomatic: Boolean get() = false

    /** Apply one protection effect, in the reducer's canonical order. Idempotent. */
    fun applyEffect(effect: ProtectionEffect)

    /** Whether the capture layer may read pixels of a frame right now (pipeline-side state only). */
    fun wantsFrames(): Boolean

    /** Automatic observation; processed asynchronously. Ownership of [AutomaticObservation.frame] passes here. */
    fun submitAutomatic(observation: AutomaticObservation)

    fun submitVideoSubtitle(input: VideoSubtitleInput): Boolean = false

    fun stopVideoSubtitles() {}

    /** Foreground app/window changed in a way that invalidates pending work. */
    fun onForegroundChanged()

    /** Capture geometry changed (resize/rotation): drop buffered frame-derived work. */
    fun onFrameSourceChanged()

    /** Explicit manual analysis (allowed in every mode). Never a notification. */
    suspend fun analyzeManual(input: ManualAnalysisInput): ManualAnalysisResult

    fun counters(): Map<String, Long>
}

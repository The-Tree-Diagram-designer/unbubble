package com.cognitivefirewall.android.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.core.policy.ProblemCategory
import com.cognitivefirewall.android.core.policy.shownProblemCategories
import com.cognitivefirewall.android.data.HISTORY_EXCERPT_TTL_MS
import com.cognitivefirewall.android.data.HistoryLabels
import com.cognitivefirewall.android.data.HistoryOrigin
import com.cognitivefirewall.android.data.HistoryRow
import com.cognitivefirewall.android.data.HistoryStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where a row came from, as a closed vocabulary ("source label where authorized"). */
sealed interface SourceLabelUi {
    data object Manual : SourceLabelUi

    data object Shared : SourceLabelUi

    data object AndroidGlobalScreen : SourceLabelUi

    data object IosGlobalScreen : SourceLabelUi

    /** An OS-verified package (Selective Apps). */
    data class AndroidApp(val packageName: String) : SourceLabelUi

    data object Unknown : SourceLabelUi
}

/**
 * What a History card says a row was. The score shown follows the kind: a nudge shows its "存疑" /
 * "Unverified" evidence-gap score and the problems found, NEVER the scam score; only a scam alert (or an older-style alert of
 * an unassessed result) shows the scam / suspicion score and its risk categories.
 */
enum class HistoryKind {
    /** An instant nudge / nudge chip (or a manual result whose tier was a nudge). */
    NUDGE,
    SCAM_ALERT,
    /** An older-style alert of a result without an epistemic assessment. */
    ALERT,
    /** An opinion / satire / quotation label. */
    LABEL,
    /** Analyzed; nothing was shown. */
    ANALYZED,
    /** Abstained ("Not rated"). */
    NOT_RATED,
}

/**
 * One history row as shown: what it was, the score that belongs to that kind, the problems or categories, the source,
 * model version and the excerpt. The row type itself cannot hold text (HistoryRow schema); the
 * ONLY text here is [excerpt], read from the encrypted 24-hour store (data.HistoryExcerptStore), never from the row.
 */
data class HistoryRowUi(
    val id: String,
    /** Epoch ms, or null if the stored timestamp is unparsable. */
    val atMs: Long?,
    val origin: HistoryOrigin,
    val kind: HistoryKind,
    /** The scam / suspicion score: [HistoryKind.SCAM_ALERT] and [HistoryKind.ALERT] only. */
    val suspicionScore: Int?,
    /** The "存疑" evidence-gap score: [HistoryKind.NUDGE] and [HistoryKind.ANALYZED] only (null for older rows without one). */
    val unverifiedScore: Int?,
    /** Scam / alert risk categories: alerts only. */
    val categories: List<RiskCategory>,
    /** Problem categories (core/policy ProblemCategories), at most 3, strongest first: nudges and analyzed claims. */
    val problems: List<ProblemCategory>,
    /** The label shown, for [HistoryKind.LABEL]. */
    val labelKind: ContentKind?,
    val source: SourceLabelUi,
    /** OS app name of an [SourceLabelUi.AndroidApp] source (package id when unknown). */
    val appLabel: String?,
    val modelId: String,
    val rubricVersion: String,
    /** The excerpt the notification showed (decrypted; at most 24 hours old), else null. */
    val excerpt: String?,
    /**
     * A shown automatic row older than 24 hours from a build that keeps excerpts (it has an evidence-gap score, or it is a
     * scam alert): the card says there is no excerpt because excerpts are kept 24 hours only. Older rows without a score never
     * had one and get no note (the note must be true for every row it appears on).
     */
    val excerptExpired: Boolean,
) {
    override fun toString(): String = "HistoryRowUi(id=$id, kind=$kind)"
}

fun sourceLabelUiOf(label: String): SourceLabelUi = when {
    label == "manual" -> SourceLabelUi.Manual
    label == "share" -> SourceLabelUi.Shared
    label == "android_global_screen" -> SourceLabelUi.AndroidGlobalScreen
    label == "ios_global_screen" -> SourceLabelUi.IosGlobalScreen
    label.startsWith(HistoryLabels.ANDROID_PREFIX) && HistoryLabels.isSourceLabel(label) ->
        SourceLabelUi.AndroidApp(label.removePrefix(HistoryLabels.ANDROID_PREFIX))
    else -> SourceLabelUi.Unknown
}

/** The kind a stored row is shown as (the tier that was presented, codes only). */
fun historyKindOf(row: HistoryRow): HistoryKind = when {
    row.abstainReason != null || row.suspicionScore == null -> HistoryKind.NOT_RATED
    row.nudgeTier == NudgeTier.SCAM_ALERT -> HistoryKind.SCAM_ALERT
    row.nudgeTier == NudgeTier.EPISTEMIC_NUDGE -> HistoryKind.NUDGE
    row.nudgeTier == NudgeTier.OPINION_LABEL -> HistoryKind.LABEL
    row.alertKind != null && row.contentKind == null -> HistoryKind.ALERT
    else -> HistoryKind.ANALYZED
}

private val SHOWN_KINDS = setOf(HistoryKind.NUDGE, HistoryKind.SCAM_ALERT, HistoryKind.ALERT, HistoryKind.LABEL)

/**
 * Pure: the card of [row]. [excerpt] comes only from the excerpt store; [nowMs] (the store's clock) decides whether a shown
 * row is past the 24-hour rule.
 */
fun historyRowUiOf(row: HistoryRow, excerpt: String? = null, appLabel: String? = null, nowMs: Long? = null): HistoryRowUi {
    val kind = historyKindOf(row)
    val alert = kind == HistoryKind.SCAM_ALERT || kind == HistoryKind.ALERT
    val claim = kind == HistoryKind.NUDGE || kind == HistoryKind.ANALYZED
    val source = sourceLabelUiOf(row.sourceLabel)
    val atMs = IsoTime.parseMillis(row.at)
    val shownExcerpt = excerpt?.takeIf { kind in SHOWN_KINDS }
    return HistoryRowUi(
        id = row.id,
        atMs = atMs,
        origin = row.origin,
        kind = kind,
        suspicionScore = if (alert) row.suspicionScore else null,
        unverifiedScore = if (claim) row.evidenceGapScore else null,
        categories = if (alert) row.categories else emptyList(),
        problems = if (claim) shownProblemCategories(row.signals) else emptyList(),
        labelKind = if (kind == HistoryKind.LABEL) row.contentKind else null,
        source = source,
        appLabel = (source as? SourceLabelUi.AndroidApp)?.let { appLabel ?: it.packageName },
        modelId = row.modelId,
        rubricVersion = row.rubricVersion,
        excerpt = shownExcerpt,
        excerptExpired = shownExcerpt == null && kind in SHOWN_KINDS && row.origin == HistoryOrigin.AUTOMATIC &&
            (row.evidenceGapScore != null || row.nudgeTier == NudgeTier.SCAM_ALERT) &&
            nowMs != null && atMs != null && nowMs - atMs >= HISTORY_EXCERPT_TTL_MS,
    )
}

/** How often an open History screen re-applies the 24-hour rule. */
const val HISTORY_EXCERPT_RECHECK_MS: Long = 60_000L

/**
 * Minimal local history: newest first (no feedback buttons). Content text appears only as the excerpt from the
 * encrypted 24-hour store, decrypted off the main thread ([work]); the 24-hour rule is re-applied every
 * [expiryRecheckMs] while the screen is open (null: never, for tests).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModel(
    private val history: HistoryStore,
    scope: CoroutineScope,
    private val appLabel: (String) -> String? = { null },
    private val work: CoroutineDispatcher = Dispatchers.Default,
    expiryRecheckMs: Long? = HISTORY_EXCERPT_RECHECK_MS,
) : ViewModel(scope) {
    private val tick = MutableStateFlow(0L)

    val rows: StateFlow<List<HistoryRowUi>> = combine(history.rows, history.excerpts?.version ?: flowOf(0L), tick) { rows, _, _ -> rows }
        .mapLatest { list -> withContext(work) { build(list) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, history.rows.value.map { historyRowUiOf(it) })

    init {
        if (expiryRecheckMs != null) {
            require(expiryRecheckMs > 0)
            viewModelScope.launch {
                while (isActive) {
                    delay(expiryRecheckMs)
                    history.excerpts?.purgeExpired()
                    tick.value = tick.value + 1
                }
            }
        }
    }

    private fun build(list: List<HistoryRow>): List<HistoryRowUi> {
        val store = history.excerpts
        val now = store?.now() ?: System.currentTimeMillis()
        val excerpts = store?.readAll(list.map { it.id }) ?: emptyMap()
        return list.map { row ->
            val pkg = (sourceLabelUiOf(row.sourceLabel) as? SourceLabelUi.AndroidApp)?.packageName
            historyRowUiOf(row, excerpts[row.id], pkg?.let(appLabel), now)
        }
    }
}

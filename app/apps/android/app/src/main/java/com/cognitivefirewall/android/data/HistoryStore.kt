@file:OptIn(ExperimentalSerializationApi::class)

package com.cognitivefirewall.android.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.ContractIssue
import com.cognitivefirewall.android.core.contracts.EVIDENCE_GAP_CONTENT_KINDS
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.OPINION_LABEL_CONTENT_KINDS
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.IssueCollector
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/*
 * Minimal local history. Port of the TypeScript HistoryRowSchema:
 * a row can NEVER hold raw text, screenshots, tokens or contact details — every string is an opaque id,
 * a timestamp, a version id or a closed vocabulary, and [HistoryRow.validate] rejects anything else.
 * History v2 (contract 2.5.0, [HISTORY_ROW_VERSION]) adds closed-vocabulary codes only: content kind, signal
 * CODES (never the self-question text), topic (never a stance) and the nudge tier actually presented. Reasons and
 * self-questions are never stored. v1 rows decode with the v2 defaults.
 *
 * Android only (not in the TS HistoryRowSchema): the row also keeps the integer
 * evidence-gap score ([HistoryRow.evidenceGapScore], factual / mixed claims only), because the History card of a nudge
 * shows its "存疑" score and never the scam score. The short excerpt a shown nudge, label or scam alert displayed is NOT
 * a row field: it lives in [HistoryExcerptStore] (encrypted, 24 hours) keyed by the row id, and [HistoryStore.clear] and
 * eviction delete it with the row. The TS store's optional user-saved excerpt slot is a different
 * design and is not ported.
 */

/** Row format generation (history/schema.ts HISTORY_ROW_VERSION). */
const val HISTORY_ROW_VERSION: Int = 2

@Serializable
enum class HistoryOrigin {
    @SerialName("automatic") AUTOMATIC,
    @SerialName("manual") MANUAL,
}

@Serializable
enum class UserFeedback {
    @SerialName("helpful") HELPFUL,
    @SerialName("not_helpful") NOT_HELPFUL,
    @SerialName("wrong") WRONG,
}

object HistoryLabels {
    val FIXED: List<String> = listOf("ios_global_screen", "android_global_screen", "manual", "share")
    const val ANDROID_PREFIX: String = "android:"
    private val MANUAL = setOf("manual", "share")

    fun isSourceLabel(label: String): Boolean =
        label in FIXED || (label.startsWith(ANDROID_PREFIX) && isWellFormedPackageName(label.removePrefix(ANDROID_PREFIX)))

    fun isManual(label: String): Boolean = label in MANUAL

    /** Label for an OS-verified package. Throws on a malformed id (never label a guess). */
    fun android(verifiedPackage: String): String {
        require(isWellFormedPackageName(verifiedPackage)) { "androidSourceLabel needs a well-formed verified package" }
        return ANDROID_PREFIX + verifiedPackage
    }
}

@Serializable
data class HistoryRow(
    val id: String,
    val at: String,
    val origin: HistoryOrigin,
    val contentId: String,
    val sourceLabel: String,
    val suspicionScore: Int?,
    val categories: List<RiskCategory>,
    val alertKind: AlertKind?,
    val abstainReason: AbstainReason?,
    val modelId: String,
    val rubricVersion: String,
    val userFeedback: UserFeedback?,
    // --- v2 (contract 2.5.0). Closed vocabularies only; the defaults migrate v1 rows. ---
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val contentKind: ContentKind? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val signals: List<EpistemicSignal> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val topic: Topic? = null,
    /** Tier actually presented: scam_alert (notified), epistemic_nudge (nudge or chip), opinion_label, manual in-app tier, none. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val nudgeTier: NudgeTier = NudgeTier.NONE,
    /** The evidence-gap score (0..100) of an assessed factual / mixed claim; null otherwise and for older rows. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val evidenceGapScore: Int? = null,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        matches(id, ROW_ID, "id", "must match ^[A-Za-z0-9_-]{8,64}$")
        isoDateTime(at, "at")
        matches(contentId, CONTENT_ID, "contentId", "must match ^[A-Za-z0-9_-]{16,128}$")
        check(sourceLabel.length <= HistoryLabels.ANDROID_PREFIX.length + 256 && HistoryLabels.isSourceLabel(sourceLabel), "sourceLabel", "unknown source label")
        intRange(suspicionScore?.toLong(), "suspicionScore", min = 0, max = 100)
        check(categories.size <= 9, "categories", "too many (max 9)")
        matches(modelId, VERSION_ID, "modelId", "not a version id")
        matches(rubricVersion, VERSION_ID, "rubricVersion", "not a version id")
        val manualLabel = HistoryLabels.isManual(sourceLabel)
        if (origin == HistoryOrigin.MANUAL && !manualLabel) add("sourceLabel", "manual rows use manual/share labels")
        if (origin == HistoryOrigin.AUTOMATIC && manualLabel) add("sourceLabel", "automatic rows need a capture source label")
        if ((suspicionScore == null) != (abstainReason != null)) add("abstainReason", "null score iff abstainReason is set")
        if (abstainReason != null && (alertKind != null || categories.isNotEmpty())) add("alertKind", "abstained rows carry no alert or categories")
        check(signals.size <= EpistemicSignal.entries.size, "signals", "too many")
        if (abstainReason != null && (contentKind != null || signals.isNotEmpty() || topic != null || nudgeTier != NudgeTier.NONE)) {
            add("nudgeTier", "abstained rows carry no epistemic fields")
        }
        if (signals.toSet().size != signals.size) add("signals", "signals must be unique")
        if (nudgeTier == NudgeTier.EPISTEMIC_NUDGE && signals.isEmpty()) add("nudgeTier", "an epistemic nudge row needs at least one signal")
        if (nudgeTier == NudgeTier.OPINION_LABEL && contentKind !in OPINION_LABEL_CONTENT_KINDS) {
            add("nudgeTier", "an opinion label row needs an opinion, satire or quotation content kind")
        }
        if (nudgeTier == NudgeTier.SCAM_ALERT && alertKind != AlertKind.POSSIBLE_SCAM) add("nudgeTier", "a scam_alert row must have shown alertKind 'possible_scam'")
        intRange(evidenceGapScore?.toLong(), "evidenceGapScore", min = 0, max = 100)
        if (evidenceGapScore != null && (abstainReason != null || contentKind !in EVIDENCE_GAP_CONTENT_KINDS)) {
            add("evidenceGapScore", "only an assessed factual or mixed claim has an evidence-gap score")
        }
    }.result()
}

private val ROW_ID = Regex("[A-Za-z0-9_-]{8,64}")
private val CONTENT_ID = Regex("[A-Za-z0-9_-]{16,128}")

/** Version identifiers only: no spaces, so no sentence can be smuggled in. */
private val VERSION_ID = Regex("[A-Za-z0-9._:-]{1,64}")

interface HistoryPersistence {
    suspend fun load(): List<HistoryRow>

    suspend fun save(rows: List<HistoryRow>)
}

class DataStoreHistoryPersistence(private val context: Context) : HistoryPersistence {
    private val key = stringPreferencesKey("history_rows_v1")
    private val serializer = ListSerializer(HistoryRow.serializer())

    override suspend fun load(): List<HistoryRow> {
        val text = context.historyPrefs.current()[key] ?: return emptyList()
        return try {
            ContractJson.json.decodeFromString(serializer, text).filter { it.validate().isEmpty() }
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    override suspend fun save(rows: List<HistoryRow>) {
        val text = ContractJson.json.encodeToString(serializer, rows)
        context.historyPrefs.edit { it[key] = text }
    }
}

/**
 * Bounded, newest-first history of text-free rows; "delete local history" (and "Delete all local data") clears
 * everything, the excerpts in [excerpts] included; an evicted row takes its excerpt with it.
 */
class HistoryStore(
    private val persistence: HistoryPersistence,
    scope: CoroutineScope,
    private val maxRows: Int = DEFAULT_MAX_HISTORY_ROWS,
    /** The separate encrypted 24-hour excerpt store keyed by row id (null: no excerpts at all). */
    val excerpts: HistoryExcerptStore? = null,
) : com.cognitivefirewall.android.core.pipeline.HistoryRecorder {
    private val lock = Any()
    private val _rows = MutableStateFlow<List<HistoryRow>>(emptyList())
    private val writes = MutableStateFlow<List<HistoryRow>?>(null)
    val rows: StateFlow<List<HistoryRow>> = _rows.asStateFlow()

    init {
        require(maxRows in 1..10_000)
        scope.launch {
            writes.filterNotNull().collect {
                try {
                    persistence.save(it)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }
        }
    }

    suspend fun load() {
        val loaded = try {
            persistence.load()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        }
        synchronized(lock) { _rows.value = loaded.take(maxRows) }
        // Process start: the excerpts load (expired ones purged at once), and one whose row is gone is deleted.
        excerpts?.let { x ->
            x.load()
            x.retainOnly(synchronized(lock) { _rows.value.map { it.id }.toSet() })
        }
    }

    /** Returns false (stores nothing) for a row that fails the schema. */
    override fun record(row: HistoryRow): Boolean = synchronized(lock) {
        if (row.validate().isNotEmpty() || _rows.value.any { it.id == row.id }) return false
        val all = listOf(row) + _rows.value
        val next = all.take(maxRows)
        _rows.value = next
        writes.value = next
        if (all.size > next.size) excerpts?.remove(all.drop(maxRows).map { it.id })
        true
    }

    fun setFeedback(id: String, feedback: UserFeedback?): Boolean = synchronized(lock) {
        if (_rows.value.none { it.id == id }) return false
        val next = _rows.value.map { if (it.id == id) it.copy(userFeedback = feedback) else it }
        _rows.value = next
        writes.value = next
        true
    }

    /**
     * Keeps the excerpt of the shown item of row [rowId] in [excerpts], under this store's lock, so a delete
     * ([clear]) can never land between "the row is there" and "its excerpt is stored": false (nothing kept) when the row
     * is gone (deleted or evicted), when there is no excerpt store, or when the excerpt store refused it.
     */
    fun saveExcerpt(rowId: String, excerpt: String, createdAtMs: Long): Boolean = synchronized(lock) {
        val store = excerpts ?: return false
        if (_rows.value.none { it.id == rowId }) return false
        store.save(rowId, excerpt, createdAtMs)
    }

    /** Every row, its feedback and every excerpt (with the excerpt key), now; atomically with [saveExcerpt]. */
    fun clear() {
        synchronized(lock) {
            _rows.value = emptyList()
            writes.value = emptyList()
            excerpts?.clear()
        }
    }

    companion object {
        const val DEFAULT_MAX_HISTORY_ROWS: Int = 500
    }
}

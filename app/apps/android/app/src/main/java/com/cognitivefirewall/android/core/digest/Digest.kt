package com.cognitivefirewall.android.core.digest

import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.ContractIssue
import com.cognitivefirewall.android.core.contracts.DigestSourceLabel
import com.cognitivefirewall.android.core.contracts.DigestSummary
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.IssueCollector
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.isTopicEnabled
import com.cognitivefirewall.android.core.contracts.requireValid
import kotlinx.serialization.Serializable

/*
 * Port of the TypeScript reference digest (schema, recorder, compute): the on-device
 * reading digest. LOCAL-ONLY (no API accepts it, no telemetry carries it), COUNTS-ONLY (every field is
 * a timestamp or a closed vocabulary: no text, URL, self-question, score, content id or model id), MINIMIZED
 * (signals / topic / source label only for nudge rows; `at` floored to 15 min), DELETABLE and BOUNDED.
 * Neutral: a topic is a coarse subject for the user's own overview; nothing infers or stores a stance.
 */

/** Row timestamps are floored to this (every UTC offset is a multiple of 15 min). */
const val DIGEST_TIME_GRANULARITY_MS: Long = 15 * 60 * 1000L

private const val DAY_MS = 24 * 60 * 60 * 1000L

/** Retention: five weeks covers "this week vs last week". A starting parameter. */
const val DEFAULT_DIGEST_RETENTION_MS: Long = 35 * DAY_MS
const val DEFAULT_MAX_DIGEST_ROWS: Int = 5000

/** DigestSummarySchema allows at most this many source labels. */
const val MAX_DIGEST_SOURCE_LABELS: Int = 256

/** DigestRowSchema (strict): one counts-only trace of one analyzed item. */
@Serializable
data class DigestRow(
    val at: String,
    val tier: NudgeTier,
    val contentKind: ContentKind?,
    val signals: List<EpistemicSignal>,
    val topic: Topic?,
    val sourceLabel: String?,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        isoDateTime(at, "at")
        check(signals.size <= EpistemicSignal.entries.size, "signals", "too many")
        sourceLabel?.let { check(DigestSourceLabel.isValid(it), "sourceLabel", "invalid source label") }
        val ms = IsoTime.parseMillis(at)
        if (ms == null || Math.floorMod(ms, DIGEST_TIME_GRANULARITY_MS) != 0L) add("at", "at must be floored to the digest granularity")
        if (signals.toSet().size != signals.size) add("signals", "signals must be unique")
        if (tier == NudgeTier.EPISTEMIC_NUDGE) {
            if (signals.isEmpty()) add("signals", "a nudge row needs a signal")
            if (sourceLabel == null) add("sourceLabel", "a nudge row needs a source label")
        } else if (signals.isNotEmpty() || topic != null || sourceLabel != null) {
            add("tier", "only nudge rows keep signals, topic and source label")
        }
    }.result()

    fun isValid(): Boolean = validate().isEmpty()
}

/** floor(ms / granularity) * granularity as a UTC ISO string (JS toISOString for years 0000-9999), else null. */
fun digestTimestamp(epochMs: Long): String? {
    val floored = Math.floorDiv(epochMs, DIGEST_TIME_GRANULARITY_MS) * DIGEST_TIME_GRANULARITY_MS
    return try {
        IsoTime.formatMillis(floored).takeIf { IsoTime.parseMillis(it) == floored }
    } catch (_: RuntimeException) {
        null
    }
}

/** What a row may copy from a risk: only these closed-vocabulary fields are read. */
data class DigestRiskCodes(val abstained: Boolean, val contentKind: ContentKind?, val signals: List<EpistemicSignal>, val topic: Topic?) {
    companion object {
        fun of(risk: PreliminaryRisk) = DigestRiskCodes(risk.abstained, risk.contentKind, risk.signals, risk.topic)
    }
}

/** Minimized row for one analyzed item, or null when the input cannot make a valid row. */
fun digestRowFor(atMs: Long, tier: NudgeTier, risk: DigestRiskCodes, sourceLabel: String): DigestRow? {
    val at = digestTimestamp(atMs) ?: return null
    val effective = if (risk.abstained) NudgeTier.NONE else tier
    val nudge = effective == NudgeTier.EPISTEMIC_NUDGE
    val row = DigestRow(
        at = at,
        tier = effective,
        contentKind = if (risk.abstained) null else risk.contentKind,
        signals = if (nudge) risk.signals.toList() else emptyList(),
        topic = if (nudge) risk.topic else null,
        sourceLabel = if (nudge) sourceLabel else null,
    )
    return row.takeIf { it.isValid() }
}

/**
 * Topic display rule (TS `digestRowCounted`, `DigestRecorder.summarize(period, preferences)`):
 * a nudge row whose topic the user has turned off since it was recorded is not counted while that topic
 * stays off. The row is kept (turning the topic back on counts it again; "Delete reading digest" removes it). Only
 * nudge rows keep a topic (a null topic follows OTHER); scam-alert, label and none rows are always counted.
 */
fun digestRowCounted(row: DigestRow, preferences: NudgePreferences?): Boolean =
    row.tier != NudgeTier.EPISTEMIC_NUDGE || isTopicEnabled(preferences, row.topic)

/** Optional persistence hook (DataStore in production). Rows are counts-only; never uploaded. */
interface DigestPersistence {
    fun save(rows: List<DigestRow>)
}

/**
 * On-device reading-digest store. Thread-safe (every method is synchronized). [initial] rows are re-validated
 * (an invalid stored row is dropped, never counted).
 */
class DigestRecorder(
    private val clock: () -> Long,
    val retentionMs: Long = DEFAULT_DIGEST_RETENTION_MS,
    val maxRows: Int = DEFAULT_MAX_DIGEST_ROWS,
    initial: List<DigestRow> = emptyList(),
    private val persistence: DigestPersistence? = null,
) {
    private var rowsList: List<DigestRow> = initial.filter { it.isValid() }.takeLast(maxRows)

    init {
        require(retentionMs >= 1) { "retentionMs must be a positive integer" }
        require(maxRows >= 1) { "maxRows must be a positive integer" }
    }

    /** Merges rows loaded from storage (older) in front of anything recorded meanwhile; invalid rows are dropped. */
    @Synchronized
    fun restore(stored: List<DigestRow>) {
        rowsList = (stored.filter { it.isValid() } + rowsList).takeLast(maxRows)
        pruneLocked()
    }

    /** Stores one row; null (nothing stored) when invalid. Old rows are pruned first. */
    @Synchronized
    fun record(atMs: Long, tier: NudgeTier, risk: DigestRiskCodes, sourceLabel: String): DigestRow? {
        val row = digestRowFor(atMs, tier, risk, sourceLabel) ?: return null
        pruneLocked()
        rowsList = (rowsList + row).takeLast(maxRows)
        persist()
        return row
    }

    /** Oldest first. */
    @Synchronized
    fun rows(): List<DigestRow> {
        if (pruneLocked() > 0) persist()
        return rowsList.toList()
    }

    @get:Synchronized
    val size: Int get() = rowsList.size

    fun summarize(start: String, end: String): DigestSummary = computeDigest(rows(), start, end)

    /** [summarize] over the rows [digestRowCounted] keeps under the CURRENT [preferences] (topic display rule). */
    fun summarize(start: String, end: String, preferences: NudgePreferences?): DigestSummary =
        computeDigest(rows().filter { digestRowCounted(it, preferences) }, start, end)

    @Synchronized
    fun prune(): Int = pruneLocked().also { if (it > 0) persist() }

    /** Removes rows strictly before [iso]; 0 for an invalid timestamp. */
    @Synchronized
    fun deleteBefore(iso: String): Int {
        val t = IsoTime.parseMillis(iso) ?: return 0
        val before = rowsList.size
        rowsList = rowsList.filter { (IsoTime.parseMillis(it.at) ?: Long.MIN_VALUE) >= t }
        val removed = before - rowsList.size
        if (removed > 0) persist()
        return removed
    }

    /** Settings → "Delete reading digest" (and turning the digest off). */
    @Synchronized
    fun deleteAll(): Int {
        val n = rowsList.size
        rowsList = emptyList()
        persist()
        return n
    }

    private fun pruneLocked(): Int {
        val cutoff = clock() - retentionMs
        val before = rowsList.size
        rowsList = rowsList.filter { (IsoTime.parseMillis(it.at) ?: Long.MIN_VALUE) > cutoff }
        return before - rowsList.size
    }

    private fun persist() {
        try {
            persistence?.save(rowsList)
        } catch (_: RuntimeException) {
            // Best effort: the in-memory digest stays authoritative for this process.
        }
    }
}

/**
 * Summary for the half-open period [start, end) (compute.ts). Rows failing the schema are skipped. Zero counts are
 * omitted; keys follow the contract enum order; source labels by count, then name, capped at 256.
 * @throws IllegalArgumentException for an invalid period (TS RangeError).
 */
fun computeDigest(rows: Iterable<DigestRow>, start: String, end: String): DigestSummary {
    val s = if (IsoTime.isDateTimeWithOffset(start)) IsoTime.parseMillis(start) else null
    val e = if (IsoTime.isDateTimeWithOffset(end)) IsoTime.parseMillis(end) else null
    require(s != null && e != null && e > s) { "invalid digest period" }

    var items = 0L
    var nudges = 0L
    var scams = 0L
    var labels = 0L
    val signals = HashMap<EpistemicSignal, Long>()
    val topics = HashMap<Topic, Long>()
    val sources = HashMap<String, Long>()
    val kinds = HashMap<ContentKind, Long>()
    for (row in rows) {
        if (!row.isValid()) continue
        val at = IsoTime.parseMillis(row.at) ?: continue
        if (!(at >= s && at < e)) continue
        items++
        row.contentKind?.let { kinds.merge(it, 1L, Long::plus) }
        when (row.tier) {
            NudgeTier.SCAM_ALERT -> scams++
            NudgeTier.OPINION_LABEL -> labels++
            NudgeTier.EPISTEMIC_NUDGE -> {
                nudges++
                row.signals.forEach { signals.merge(it, 1L, Long::plus) }
                row.topic?.let { topics.merge(it, 1L, Long::plus) }
                row.sourceLabel?.let { sources.merge(it, 1L, Long::plus) }
            }
            NudgeTier.NONE -> Unit
        }
    }
    fun <K> ordered(order: List<K>, m: Map<K, Long>): Map<K, Long> = LinkedHashMap<K, Long>().apply {
        for (k in order) m[k]?.takeIf { it > 0 }?.let { put(k, it) }
    }
    val topSources = sources.entries
        .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenComparator { a, b -> utf16Compare(a.key, b.key) })
        .take(MAX_DIGEST_SOURCE_LABELS)
        .associateTo(LinkedHashMap()) { it.key to it.value }
    val summary = DigestSummary(
        periodStart = start,
        periodEnd = end,
        itemsAnalyzed = items,
        nudges = nudges,
        scamAlerts = scams,
        opinionLabels = labels,
        bySignal = ordered(EpistemicSignal.entries, signals),
        byTopic = ordered(Topic.entries, topics),
        bySourceLabel = topSources,
        contentKindCounts = ordered(ContentKind.entries, kinds),
    )
    requireValid(summary.validate())
    return summary
}

/** JS `<` on strings: UTF-16 code unit order (String.compareTo is the same). */
private fun utf16Compare(a: String, b: String): Int = a.compareTo(b)

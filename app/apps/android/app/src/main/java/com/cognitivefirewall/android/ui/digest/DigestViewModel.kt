package com.cognitivefirewall.android.ui.digest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.DigestSummary
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.ui.history.SourceLabelUi
import com.cognitivefirewall.android.ui.history.sourceLabelUiOf
import com.cognitivefirewall.android.ui.model.DigestPort
import com.cognitivefirewall.android.ui.model.InstalledApp
import com.cognitivefirewall.android.ui.topics.TopicsSummary
import com.cognitivefirewall.android.ui.topics.topicsSummaryOf
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/*
 * The reading digest screen: today / this week, nudges by signal, topic
 * and app, and the opinion-versus-fact ratio. Counts only, computed on the device from counts-only rows; nothing here
 * is uploaded. Deleting removes every digest row. Topics are coarse subjects, never a stance.
 *
 * Only topics the user has on are counted. The pipeline records nothing for a topic that is off, and the
 * summary is computed under the CURRENT topic choice (core digest `digestRowCounted`), so a nudge recorded before its
 * topic was turned off is not counted while it stays off. Scam warnings are always counted.
 */

enum class DigestPeriod { TODAY, THIS_WEEK }

/** [start, end) in epoch ms for [period] in [zone]; the week starts on [firstDayOfWeek] (locale-dependent). */
fun digestPeriodBounds(period: DigestPeriod, nowMs: Long, zone: ZoneId, firstDayOfWeek: DayOfWeek): Pair<Long, Long> {
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val startDay = when (period) {
        DigestPeriod.TODAY -> today
        DigestPeriod.THIS_WEEK -> today.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
    }
    return startDay.atStartOfDay(zone).toInstant().toEpochMilli() to end
}

data class AppCountUi(val source: SourceLabelUi, val appLabel: String?, val count: Long)

data class DigestUiState(
    /** The user turned the digest on (Settings / onboarding). Off = nothing recorded, and the digest was deleted. */
    val enabled: Boolean,
    val period: DigestPeriod,
    /** null: not available yet (the pipeline has not started) or an error. */
    val summary: DigestSummary?,
    val bySignal: List<Pair<EpistemicSignal, Long>>,
    val byTopic: List<Pair<Topic, Long>>,
    val byApp: List<AppCountUi>,
    val contentKinds: List<Pair<ContentKind, Long>>,
    val opinionCount: Long,
    val factCount: Long,
    /** Opinion share of (opinion + factual claims), 0..100; null when both are 0. */
    val opinionPercent: Int?,
    val confirmDelete: Boolean,
    val deleted: Boolean,
    /** The topics counted (names of at most MAX_TOPIC_LABELS). */
    val topics: TopicsSummary = topicsSummaryOf(DEFAULT_NUDGE_PREFERENCES.enabledTopics),
) {
    val empty: Boolean get() = (summary?.itemsAnalyzed ?: 0L) == 0L
}

class DigestViewModel(
    private val digest: DigestPort?,
    private val nudgePreferences: StateFlow<NudgePreferences> = MutableStateFlow(DEFAULT_NUDGE_PREFERENCES),
    private val installedApps: StateFlow<List<InstalledApp>?> = MutableStateFlow(null),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val firstDayOfWeek: () -> DayOfWeek = { DayOfWeek.MONDAY },
    scope: CoroutineScope,
) : ViewModel(scope) {
    private data class Local(
        val period: DigestPeriod = DigestPeriod.TODAY,
        val summary: DigestSummary? = null,
        val confirmDelete: Boolean = false,
        val deleted: Boolean = false,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<DigestUiState> = combine(local, nudgePreferences, installedApps, ::compose)
        .stateIn(viewModelScope, SharingStarted.Eagerly, compose(local.value, nudgePreferences.value, installedApps.value))

    private fun compose(l: Local, prefs: NudgePreferences, apps: List<InstalledApp>?): DigestUiState {
        val s = l.summary.takeIf { prefs.readingDigest }
        val labels = apps.orEmpty().associate { it.packageName to it.label }
        val kinds = s?.contentKindCounts.orEmpty()
        val opinion = kinds[ContentKind.OPINION_OR_COMMENTARY] ?: 0L
        val fact = kinds[ContentKind.FACTUAL_CLAIM] ?: 0L
        return DigestUiState(
            enabled = prefs.readingDigest,
            period = l.period,
            summary = s,
            bySignal = s?.bySignal.orEmpty().entries.sortedByDescending { it.value }.map { it.key to it.value },
            byTopic = s?.byTopic.orEmpty().entries.sortedByDescending { it.value }.map { it.key to it.value },
            byApp = s?.bySourceLabel.orEmpty().entries.map { (label, count) ->
                val source = sourceLabelUiOf(label)
                AppCountUi(source, (source as? SourceLabelUi.AndroidApp)?.packageName?.let { labels[it] ?: it }, count)
            },
            contentKinds = kinds.entries.map { it.key to it.value },
            opinionCount = opinion,
            factCount = fact,
            opinionPercent = if (opinion + fact > 0) ((opinion * 100.0) / (opinion + fact)).let { Math.round(it).toInt() } else null,
            confirmDelete = l.confirmDelete,
            deleted = l.deleted,
            topics = topicsSummaryOf(prefs.enabledTopics),
        )
    }

    init {
        // A changed topic choice changes what is counted: re-read the summary (the first value is the open's own refresh).
        viewModelScope.launch { nudgePreferences.map { it.enabledTopics.toSet() }.distinctUntilChanged().drop(1).collect { refresh() } }
    }

    /** Re-reads the summary of the selected period (on open, on period change, after a delete). */
    fun refresh() {
        val period = local.value.period
        val (start, end) = digestPeriodBounds(period, nowMs(), zone(), firstDayOfWeek())
        val summary = try {
            digest?.summaryFor(IsoTime.formatMillis(start), IsoTime.formatMillis(end), nudgePreferences.value)
        } catch (_: RuntimeException) {
            null
        }
        local.update { if (it.period == period) it.copy(summary = summary) else it }
    }

    fun selectPeriod(period: DigestPeriod) {
        if (local.value.period == period) return
        local.update { it.copy(period = period, summary = null, deleted = false) }
        refresh()
    }

    fun requestDelete() {
        local.update { it.copy(confirmDelete = true) }
    }

    fun dismissDelete() {
        local.update { it.copy(confirmDelete = false) }
    }

    /** Deletes every digest row on this device (both periods). */
    fun confirmDelete() {
        if (!local.value.confirmDelete) return
        try {
            digest?.deleteAll()
        } catch (_: RuntimeException) {
        }
        local.update { it.copy(confirmDelete = false, deleted = true, summary = null) }
        refresh()
    }

    fun dismissDeleted() {
        local.update { it.copy(deleted = false) }
    }
}

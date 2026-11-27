package com.cognitivefirewall.android.ui.digest

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.scoring.localizeSignalLabel
import com.cognitivefirewall.android.ui.components.BodyText
import com.cognitivefirewall.android.ui.components.ConfirmDialog
import com.cognitivefirewall.android.ui.components.MessageCard
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.NoticeCard
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.Section
import com.cognitivefirewall.android.ui.components.spokenAs
import com.cognitivefirewall.android.ui.history.SourceLabelUi
import com.cognitivefirewall.android.ui.text.contentKindLabel
import com.cognitivefirewall.android.ui.topics.topicNames
import com.cognitivefirewall.android.ui.uiLocaleOf

private val FullWidth = Modifier
    .fillMaxWidth()
    .heightIn(min = MinTouch)

/** The local reading digest: today / this week, by signal, topic and app, opinion vs fact. Counts only. */
@Composable
fun DigestScreen(vm: DigestViewModel, state: DigestUiState, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) { vm.refresh() }
    val locale = LocalConfiguration.current.locales[0]
    val uiLocale = remember(locale) { uiLocaleOf(locale) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenTitle(stringResource(R.string.digest_title))
        NoteText(stringResource(R.string.digest_intro))
        if (state.deleted) MessageCard(stringResource(R.string.msg_digest_deleted), onDismiss = vm::dismissDeleted)
        if (!state.enabled) {
            NoticeCard(stringResource(R.string.digest_off))
        } else {
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DigestPeriod.entries.forEach { p ->
                    FilterChip(
                        selected = state.period == p,
                        onClick = { vm.selectPeriod(p) },
                        label = { Text(stringResource(if (p == DigestPeriod.TODAY) R.string.digest_today else R.string.digest_week)) },
                        modifier = Modifier.heightIn(min = MinTouch),
                    )
                }
            }
            val s = state.summary
            if (s == null) {
                NoteText(stringResource(R.string.digest_unavailable))
            } else if (state.empty) {
                BodyText(stringResource(R.string.digest_empty))
            } else {
                Section(null) {
                    Text(stringResource(R.string.digest_nudges_total, s.nudges.toInt()), style = MaterialTheme.typography.titleLarge)
                    NoteText(stringResource(R.string.digest_totals, s.itemsAnalyzed.toInt(), s.opinionLabels.toInt(), s.scamAlerts.toInt()))
                }
                Section(stringResource(R.string.digest_ratio_title)) {
                    val pct = state.opinionPercent
                    if (pct == null) {
                        NoteText(stringResource(R.string.digest_ratio_none))
                    } else {
                        val line = stringResource(R.string.digest_ratio, pct, 100 - pct)
                        Text(line, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.spokenAs(line))
                        Bar(fraction = pct / 100f)
                        NoteText(stringResource(R.string.digest_ratio_counts, state.opinionCount.toInt(), state.factCount.toInt()))
                    }
                    state.contentKinds.forEach { (kind, n) -> CountRow(stringResource(contentKindLabel(kind)), n, null) }
                }
                if (state.bySignal.isNotEmpty()) {
                    Section(stringResource(R.string.digest_by_signal)) {
                        val max = state.bySignal.maxOf { it.second }
                        state.bySignal.forEach { (signal, n) -> CountRow(localizeSignalLabel(signal, uiLocale), n, max) }
                    }
                }
                if (state.byTopic.isNotEmpty()) {
                    Section(stringResource(R.string.digest_by_topic)) {
                        val max = state.byTopic.maxOf { it.second }
                        state.byTopic.forEach { (topic, n) -> CountRow(stringResource(topicLabel(topic)), n, max) }
                        NoteText(stringResource(R.string.digest_topic_note))
                    }
                }
                if (state.byApp.isNotEmpty()) {
                    Section(stringResource(R.string.digest_by_app)) {
                        val max = state.byApp.maxOf { it.count }
                        state.byApp.forEach { a ->
                            val name = when (a.source) {
                                is SourceLabelUi.AndroidApp -> a.appLabel ?: a.source.packageName
                                SourceLabelUi.AndroidGlobalScreen -> stringResource(R.string.source_android_screen)
                                SourceLabelUi.Manual -> stringResource(R.string.source_manual)
                                SourceLabelUi.Shared -> stringResource(R.string.source_shared)
                                else -> stringResource(R.string.source_unknown)
                            }
                            CountRow(name, a.count, max)
                        }
                    }
                }
            }
            // Which topics are counted (turned-off topics are not; scam warnings always are).
            val t = state.topics
            if (t.none) {
                NoteText(stringResource(R.string.topics_none_on))
            } else {
                val topicsText = when {
                    t.all -> stringResource(R.string.topics_preset_all)
                    t.enabledCount > t.named.size -> stringResource(R.string.topics_names_more, topicNames(t), t.enabledCount - t.named.size)
                    else -> topicNames(t)
                }
                NoteText(stringResource(R.string.digest_topics_on, topicsText))
            }
            NoteText(stringResource(R.string.digest_topics_note))
            NoteText(stringResource(R.string.digest_meaning))
            SecondaryButton(onClick = vm::requestDelete, modifier = FullWidth) { Text(stringResource(R.string.settings_delete_digest)) }
        }
        SecondaryButton(onClick = onBack, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
    }
    if (state.confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.settings_delete_digest),
            body = stringResource(R.string.digest_delete_body),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = vm::confirmDelete,
            onDismiss = vm::dismissDelete,
        )
    }
}

/** "Label ……… 12" with an optional proportional bar; one TalkBack stop ("Label: 12"). */
@Composable
private fun CountRow(label: String, count: Long, max: Long?) {
    val spoken = stringResource(R.string.cd_count_row, label, count.toInt())
    Column(Modifier.fillMaxWidth().spokenAs(spoken), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(count.toString(), style = MaterialTheme.typography.bodyMedium)
        }
        if (max != null && max > 0) Bar(fraction = count.toFloat() / max)
    }
}

@Composable
private fun Bar(fraction: Float) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(6.dp)
                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)),
        )
    }
}

fun topicLabel(t: Topic): Int = when (t) {
    Topic.POLITICS_GOVERNMENT -> R.string.topic_politics_government
    Topic.HEALTH_MEDICINE -> R.string.topic_health_medicine
    Topic.SCIENCE_TECHNOLOGY -> R.string.topic_science_technology
    Topic.ECONOMY_FINANCE -> R.string.topic_economy_finance
    Topic.SOCIETY_PUBLIC_SAFETY -> R.string.topic_society_public_safety
    Topic.INTERNATIONAL -> R.string.topic_international
    Topic.ENVIRONMENT -> R.string.topic_environment
    Topic.CULTURE_ENTERTAINMENT -> R.string.topic_culture_entertainment
    Topic.SPORTS -> R.string.topic_sports
    Topic.PERSONAL_LIFE -> R.string.topic_personal_life
    Topic.OTHER -> R.string.topic_other
}

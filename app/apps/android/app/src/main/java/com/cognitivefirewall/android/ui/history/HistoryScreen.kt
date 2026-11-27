package com.cognitivefirewall.android.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.data.HistoryOrigin
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.Section
import com.cognitivefirewall.android.ui.components.spokenAs
import com.cognitivefirewall.android.ui.text.categoryLabel
import com.cognitivefirewall.android.ui.text.contentKindLabel
import com.cognitivefirewall.android.ui.text.problemLabel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Minimal local history. Rows hold no content text by construction (HistoryRow schema); the only text a card
 * shows is the excerpt from the encrypted 24-hour store. The score shown follows what the row was: a nudge shows
 * "存疑" / "Unverified" with its evidence-gap score and the problems found; only a scam alert shows the scam score.
 */
@Composable
fun HistoryScreen(rows: List<HistoryRowUi>) {
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).withZone(ZoneId.systemDefault())
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ScreenTitle(stringResource(R.string.history_title))
                NoteText(stringResource(R.string.history_intro))
                if (rows.isEmpty()) Text(stringResource(R.string.history_empty), style = MaterialTheme.typography.bodyLarge)
            }
        }
        items(rows, key = { it.id }) { row ->
            HistoryRowCard(row, row.atMs?.let { formatter.format(Instant.ofEpochMilli(it)) })
        }
    }
}

@Composable
private fun HistoryRowCard(row: HistoryRowUi, time: String?) {
    Section(time ?: stringResource(R.string.history_unknown_time)) {
        Text(stringResource(kindTitle(row.kind)), style = MaterialTheme.typography.titleMedium)
        if (row.excerpt != null) {
            Text(
                if (row.appLabel != null) stringResource(R.string.notif_item_line, row.appLabel, row.excerpt) else row.excerpt,
                style = MaterialTheme.typography.bodyLarge,
            )
            NoteText(stringResource(R.string.history_excerpt_note))
        } else if (row.excerptExpired) {
            NoteText(stringResource(R.string.history_excerpt_deleted))
        }
        when (row.kind) {
            HistoryKind.NUDGE, HistoryKind.ANALYZED -> {
                val score = row.unverifiedScore
                if (score != null) {
                    UnverifiedScore(score)
                } else if (row.kind == HistoryKind.NUDGE) {
                    NoteText(stringResource(R.string.history_unverified_not_recorded))
                }
                if (row.problems.isNotEmpty()) {
                    Text(
                        stringResource(R.string.notif_problems_found, row.problems.map { stringResource(problemLabel(it)) }.joinToString(" · ")),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            HistoryKind.SCAM_ALERT, HistoryKind.ALERT -> {
                row.suspicionScore?.let { Text(stringResource(R.string.history_score, it), style = MaterialTheme.typography.titleMedium) }
                Text(
                    if (row.categories.isEmpty()) stringResource(R.string.history_no_category) else row.categories.map { stringResource(categoryLabel(it)) }.joinToString(", "),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            HistoryKind.LABEL -> row.labelKind?.let { Text(stringResource(contentKindLabel(it)), style = MaterialTheme.typography.bodyMedium) }
            HistoryKind.NOT_RATED -> Unit
        }
        NoteText(stringResource(if (row.origin == HistoryOrigin.MANUAL) R.string.history_origin_manual else R.string.history_origin_auto))
        NoteText(stringResource(R.string.history_source, sourceText(row)))
        NoteText(stringResource(R.string.history_model, row.modelId, row.rubricVersion))
    }
}

/** A small "存疑" label followed by the large evidence-gap number, read as "存疑 82 分，满分 100". */
@Composable
private fun UnverifiedScore(score: Int) {
    val label = stringResource(R.string.notif_unverified_label)
    val description = stringResource(R.string.notif_score_description, label, score)
    Row(
        Modifier.spokenAs(description),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(score.toString(), style = MaterialTheme.typography.headlineMedium)
    }
    NoteText(stringResource(R.string.notif_preliminary))
}

private fun kindTitle(kind: HistoryKind): Int = when (kind) {
    HistoryKind.NUDGE -> R.string.history_kind_nudge
    HistoryKind.SCAM_ALERT -> R.string.headline_possible_scam
    HistoryKind.ALERT -> R.string.headline_potentially_misleading
    HistoryKind.LABEL -> R.string.history_kind_label
    HistoryKind.ANALYZED -> R.string.history_kind_analyzed
    HistoryKind.NOT_RATED -> R.string.history_not_rated
}

@Composable
private fun sourceText(row: HistoryRowUi): String = when (val s = row.source) {
    SourceLabelUi.Manual -> stringResource(R.string.source_manual)
    SourceLabelUi.Shared -> stringResource(R.string.source_shared)
    SourceLabelUi.AndroidGlobalScreen -> stringResource(R.string.source_android_screen)
    SourceLabelUi.IosGlobalScreen -> stringResource(R.string.source_ios_screen)
    is SourceLabelUi.AndroidApp -> row.appLabel ?: s.packageName
    SourceLabelUi.Unknown -> stringResource(R.string.source_unknown)
}

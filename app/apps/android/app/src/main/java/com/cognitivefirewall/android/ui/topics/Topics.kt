package com.cognitivefirewall.android.ui.topics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.core.contracts.SERIOUS_NEWS_TOPICS
import com.cognitivefirewall.android.core.contracts.TOPIC_DISPLAY_ORDER
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.NoticeCard
import com.cognitivefirewall.android.ui.digest.topicLabel

/*
 * User-selectable topics: the one topic editor used by onboarding ("What should we check?"), Settings and the
 * Home "Choose topics" page. Every topic is a checkbox (all checked by default); two one-tap presets; the honest notes
 * (scam warnings ignore topics; topics are estimated automatically and can be wrong). A topic is a coarse subject,
 * never a stance. The choice is stored on this device only (NudgePreferences.enabledTopics) and never uploaded.
 */

/** The two quick presets. Never applied without the user tapping one. */
enum class TopicPreset(val topics: List<Topic>) {
    /** "Serious news only": contracts SERIOUS_NEWS_TOPICS. */
    SERIOUS_NEWS(SERIOUS_NEWS_TOPICS),

    /** "All topics": every topic (the default). */
    ALL(TOPIC_DISPLAY_ORDER),
}

/** Pure topic-list rules (JVM-tested): results are always unique and in TOPIC_DISPLAY_ORDER. */
object TopicSelection {
    fun normalized(topics: Collection<Topic>): List<Topic> = TOPIC_DISPLAY_ORDER.filter { it in topics }

    /** [current] with [topic] switched on or off. */
    fun toggled(current: List<Topic>, topic: Topic, enabled: Boolean): List<Topic> =
        normalized(if (enabled) current + topic else current - topic)

    /** The preset the selection equals exactly (order ignored), or null for a custom choice. */
    fun presetOf(current: List<Topic>): TopicPreset? = TopicPreset.entries.firstOrNull { it.topics.toSet() == current.toSet() }
}

/** What Home / the digest say about the topic choice. [named] holds at most [MAX_TOPIC_LABELS] topics. */
data class TopicsSummary(val enabledCount: Int, val total: Int, val named: List<Topic>) {
    val all: Boolean get() = enabledCount == total
    val none: Boolean get() = enabledCount == 0
}

const val MAX_TOPIC_LABELS: Int = 3

fun topicsSummaryOf(enabled: List<Topic>, max: Int = MAX_TOPIC_LABELS): TopicsSummary {
    val ordered = TopicSelection.normalized(enabled)
    return TopicsSummary(ordered.size, TOPIC_DISPLAY_ORDER.size, ordered.take(max))
}

/** "Politics & government, International (+3)" style list of the enabled topics' names. */
@Composable
fun topicNames(summary: TopicsSummary): String = summary.named.map { stringResource(topicLabel(it)) }.joinToString(", ")

/**
 * The editor: presets, one checkbox row per topic (TOPIC_DISPLAY_ORDER), the count, and the notes. [enabled] is the
 * current choice; [onToggle] / [onPreset] change it (the caller decides whether that is a draft or saved at once).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TopicsEditor(enabled: List<Topic>, onToggle: (Topic, Boolean) -> Unit, onPreset: (TopicPreset) -> Unit) {
    val preset = TopicSelection.presetOf(enabled)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TopicPreset.entries.forEach { p ->
                FilterChip(
                    selected = preset == p,
                    onClick = { onPreset(p) },
                    label = { Text(stringResource(if (p == TopicPreset.SERIOUS_NEWS) R.string.topics_preset_serious else R.string.topics_preset_all)) },
                    modifier = Modifier.heightIn(min = MinTouch),
                )
            }
        }
        NoteText(stringResource(R.string.topics_count, enabled.toSet().size, TOPIC_DISPLAY_ORDER.size))
        TOPIC_DISPLAY_ORDER.forEach { topic ->
            val checked = topic in enabled
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MinTouch)
                    .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle(topic, it) })
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = checked, onCheckedChange = null)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(topicLabel(topic)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            }
        }
        if (enabled.isEmpty()) NoticeCard(stringResource(R.string.topics_none_on))
        NoteText(stringResource(R.string.topics_scam_all))
        NoteText(stringResource(R.string.topics_estimated))
    }
}

package com.cognitivefirewall.android.ui.reminder

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.ui.components.MinTouch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.res.stringResource
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.components.ChoiceCard
import com.cognitivefirewall.android.ui.components.ChoiceGroup
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.Section
import com.cognitivefirewall.android.ui.components.SwitchRow

/**
 * "Nudge settings": the three pop-up modes (ST1–ST4a), ST5 / ST6, the per-kind switches for to-check items (user-adjustable,
 * default off), the daily digest notification (ST9) and ST7 at the bottom. No level numbers in the labels.
 */
@Composable
fun ReminderSettingsSection(settings: ReminderSettings, onChange: ((ReminderSettings) -> ReminderSettings) -> Unit, wrongMarks: Int? = null) {
    Section(stringResource(R.string.settings_reminder_title)) {
        Text(stringResource(R.string.settings_when_pop_up), style = MaterialTheme.typography.titleSmall)
        ChoiceGroup {
            ModeCard(DeliveryMode.ALL, R.string.settings_mode_all, R.string.settings_mode_all_desc, settings, onChange)
            ModeCard(DeliveryMode.LEVEL5_ONLY, R.string.settings_mode_level5, R.string.settings_mode_level5_note, settings, onChange)
            ModeCard(DeliveryMode.QUIET, R.string.settings_mode_quiet, R.string.settings_mode_quiet_desc, settings, onChange)
        }
        NoteText(stringResource(R.string.settings_to_check_note))
        NoteText(stringResource(R.string.settings_scam_note))
        HorizontalDivider()
        SwitchRow(stringResource(R.string.settings_look_up_per_item), null, settings.lookUpPerItem) { on -> onChange { it.copy(lookUpPerItem = on) } }
        SwitchRow(stringResource(R.string.settings_pay_check_per_item), null, settings.payCheckPerItem) { on -> onChange { it.copy(payCheckPerItem = on) } }
        NoteText(stringResource(R.string.settings_per_item_desc))
        HorizontalDivider()
        SwitchRow(stringResource(R.string.settings_digest_notification), stringResource(R.string.settings_digest_notification_desc), settings.digestNotification) { on ->
            onChange { it.copy(digestNotification = on) }
        }
        NoteText(stringResource(R.string.settings_no_nudge_note))
        // How many sentences the user marked "Not right" (kept on this phone only; reset by "Delete all local data").
        if (wrongMarks != null) {
            HorizontalDivider()
            Text(pluralStringResource(R.plurals.feedback_wrong_count, wrongMarks, wrongMarks), style = MaterialTheme.typography.bodyLarge)
            NoteText(stringResource(R.string.feedback_wrong_note))
        }
    }
}

@Composable
private fun ModeCard(mode: DeliveryMode, title: Int, body: Int, settings: ReminderSettings, onChange: ((ReminderSettings) -> ReminderSettings) -> Unit) {
    ChoiceCard(
        title = stringResource(title),
        body = stringResource(body),
        selected = settings.deliveryMode == mode,
        enabled = true,
        onSelect = { onChange { it.copy(deliveryMode = mode) } },
    )
}

/**
 * "Look it up" settings: the search engine (none until the
 * first tap picks one) and the ephemeral option, shown only when the user's browser supports it ([ephemeralSupported]).
 */
@Composable
fun LookUpSettingsSection(settings: ReminderSettings, ephemeralSupported: Boolean, onChange: ((ReminderSettings) -> ReminderSettings) -> Unit) {
    val offerBaidu = booleanResource(R.bool.look_up_offers_baidu)
    val current = usableEngine(settings.searchEngine, offerBaidu)
    Section(stringResource(R.string.look_up_button)) {
        Text(stringResource(R.string.look_up_engine_label), style = MaterialTheme.typography.titleSmall)
        if (current == null) NoteText(stringResource(R.string.look_up_engine_none))
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            for (engine in offeredEngines(offerBaidu)) {
                val selected = current == engine
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MinTouch)
                        .selectable(selected = selected, role = Role.RadioButton, onClick = { onChange { it.copy(searchEngine = engine) } }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(engineName(engine)), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        if (ephemeralSupported) {
            HorizontalDivider()
            SwitchRow(stringResource(R.string.look_up_ephemeral), stringResource(R.string.look_up_ephemeral_desc), settings.ephemeralSearch) { on ->
                onChange { it.copy(ephemeralSearch = on) }
            }
        }
        NoteText(stringResource(R.string.look_up_note))
    }
}

package com.cognitivefirewall.android.ui.apps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.components.PrimaryButton
import com.cognitivefirewall.android.ui.components.ConfirmDialog
import com.cognitivefirewall.android.ui.components.MessageCard
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.StepLine

private val FullWidth = Modifier
    .fillMaxWidth()
    .heightIn(min = MinTouch)

/**
 * The app picker (onboarding step 3 and Settings › Apps). Rows are installed launcher apps with their OS icon and
 * label. Checking a box grants nothing: only [onConfirmed] after `vm.confirm()` succeeded means something was stored.
 * BLOCKED apps are disabled with the reason; WARN apps open a confirmation first (tapjacking-hardened).
 */
@Composable
fun AppPickerScreen(
    vm: AppPickerViewModel,
    state: AppPickerUiState,
    context: PickerContext,
    onConfirmed: () -> Unit,
    onBack: (() -> Unit)?,
    step: Pair<Int, Int>? = null,
    scopeNote: String? = null,
) {
    LaunchedEffect(context) { if (vm.state.value.context != context) vm.open(context) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "header") {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    step?.let { StepLine(it.first, it.second) }
                    ScreenTitle(stringResource(R.string.selective_onboarding_title))
                    Text(stringResource(R.string.selective_onboarding_body), style = MaterialTheme.typography.bodyLarge)
                    NoteText(stringResource(if (context == PickerContext.ONBOARDING) R.string.picker_intro_onboarding else R.string.picker_intro_settings))
                    // What leaving an app unchecked means (no reading of that app).
                    NoteText(stringResource(R.string.picker_unchecked_note))
                    scopeNote?.let { NoteText(it) }
                    state.message?.let { MessageCard(stringResource(pickerMessageLabel(it)), onDismiss = vm::dismissMessage) }
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = vm::setQuery,
                        label = { Text(stringResource(R.string.picker_search)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = vm::selectRecommended, enabled = !state.loading, modifier = Modifier.heightIn(min = MinTouch)) {
                            Text(stringResource(R.string.picker_select_recommended))
                        }
                        TextButton(onClick = vm::clearSelection, enabled = !state.loading && state.checkedCount > 0, modifier = Modifier.heightIn(min = MinTouch)) {
                            Text(stringResource(R.string.picker_clear))
                        }
                    }
                    if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (!state.loading && state.totalApps == 0) NoteText(stringResource(R.string.picker_none_found))
                    if (!state.loading && state.totalApps > 0 && state.groups.isEmpty()) NoteText(stringResource(R.string.picker_no_match))
                }
            }
            for (group in state.groups) {
                item(key = "section-" + group.section.name) {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
                        Text(
                            stringResource(sectionTitle(group.section)),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.semantics { heading() },
                        )
                        sectionNote(group.section)?.let { NoteText(stringResource(it)) }
                    }
                }
                items(group.rows, key = { it.packageName }) { row -> PickerRow(row, onToggle = { vm.toggle(row.packageName) }) }
            }
            item(key = "footer") { Spacer(Modifier.heightIn(min = 8.dp)) }
        }
        HorizontalDivider()
        Surface(tonalElevation = 2.dp) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NoteText(stringResource(R.string.picker_selected_count, state.checkedCount))
                if (state.checkedCount == 0 && !state.loading) NoteText(stringResource(R.string.picker_none_selected_note))
                PrimaryButton(
                    onClick = { if (vm.confirm()) onConfirmed() },
                    enabled = !state.loading,
                    modifier = FullWidth,
                ) { Text(stringResource(if (context == PickerContext.ONBOARDING) R.string.picker_confirm else R.string.picker_save)) }
                if (onBack != null) SecondaryButton(onClick = onBack, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
            }
        }
    }
    state.pendingWarn?.let { row ->
        ConfirmDialog(
            title = stringResource(R.string.picker_warn_title, row.label),
            body = stringResource(R.string.picker_warn_body),
            confirmLabel = stringResource(R.string.picker_warn_confirm),
            onConfirm = vm::confirmWarn,
            onDismiss = vm::dismissWarn,
            consent = true,
        )
    }
}

/** One app: icon, name, a short note, and a checkbox (one toggleable row, ≥ 48dp, announced as a checkbox). */
@Composable
private fun PickerRow(row: PickerRowUi, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = row.checked, enabled = row.selectable, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(row.packageName)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                row.label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (row.selectable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            rowNotes(row).forEach { NoteText(stringResource(it)) }
        }
        Spacer(Modifier.width(8.dp))
        Checkbox(checked = row.checked, onCheckedChange = null, enabled = row.selectable)
    }
}

private fun rowNotes(row: PickerRowUi): List<Int> {
    val reason = when {
        row.blockedReason == BlockedReason.FINANCE_OR_SECURITY -> R.string.picker_blocked_finance
        row.blockedReason == BlockedReason.SYSTEM_OR_THIS_APP -> R.string.picker_blocked_system
        row.blockedReason == BlockedReason.READING_APP -> R.string.picker_blocked_reading
        row.needsConfirm -> R.string.picker_warn_row
        else -> null
    }
    // A hint only, the app stays selectable ("looks like a reading / literature app, not recommended").
    val hint = if (!row.selectable) null else when (row.readingHint) {
        ReadingHint.READING -> R.string.picker_hint_reading
        ReadingHint.LITERATURE -> R.string.picker_hint_literature
        null -> null
    }
    return listOfNotNull(reason, hint)
}

private fun sectionTitle(s: PickerSection): Int = when (s) {
    PickerSection.RECOMMENDED -> R.string.picker_section_recommended
    PickerSection.OTHER_APPS -> R.string.picker_section_other
    PickerSection.PRIVATE_CONVERSATIONS -> R.string.picker_section_private
    PickerSection.NOT_AVAILABLE -> R.string.picker_section_blocked
}

private fun sectionNote(s: PickerSection): Int? = when (s) {
    PickerSection.RECOMMENDED -> R.string.picker_section_recommended_note
    PickerSection.PRIVATE_CONVERSATIONS -> R.string.picker_section_private_note
    PickerSection.NOT_AVAILABLE -> R.string.picker_section_blocked_note
    PickerSection.OTHER_APPS -> null
}

fun pickerMessageLabel(m: PickerMessage): Int = when (m) {
    PickerMessage.NOT_SELECTABLE -> R.string.picker_blocked_finance
    PickerMessage.GRANTS_NOT_LOADED -> R.string.msg_grants_not_loaded
    PickerMessage.SOME_NOT_APPLIED -> R.string.picker_some_not_applied
}

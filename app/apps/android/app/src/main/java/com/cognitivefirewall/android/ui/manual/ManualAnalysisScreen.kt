package com.cognitivefirewall.android.ui.manual

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.components.PrimaryButton
import com.cognitivefirewall.android.ui.components.BodyText
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.NoticeCard
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.Section
import com.cognitivefirewall.android.ui.text.limitationLabel
import com.cognitivefirewall.android.ui.text.notAnalyzedTitle
import com.cognitivefirewall.android.ui.text.reasonLabel
import com.cognitivefirewall.android.ui.reminder.ReminderItems
import com.cognitivefirewall.android.ui.reminder.UnlocatedReminderItems

private val FullWidth = Modifier
    .fillMaxWidth()
    .heightIn(min = MinTouch)

/**
 * "Analyze This Content". Used in the main app (Analyze tab) and by the ACTION_SEND share target.
 * [onChooseImage] opens the system photo picker (no storage permission; only the chosen image).
 */
@Composable
fun ManualAnalysisScreen(
    vm: ManualAnalysisViewModel,
    state: ManualUiState,
    onChooseImage: () -> Unit,
    onDone: (() -> Unit)? = null,
    /** "Look it up" for a needs-trace item (ui/reminder lookUpSearch); null hides the button. */
    search: ((String) -> Unit)? = null,
    /** Opens the plain-language guide from the result card's note; null hides the link. */
    onHowItDecides: (() -> Unit)? = null,
) {
    // "Not right" on a card item, with "Undo" (the snackbar shows while ManualUiState.wrongUndo is set).
    val snackbar = remember { SnackbarHostState() }
    val markedWrong = stringResource(R.string.feedback_marked_wrong)
    val undo = stringResource(R.string.reminder_undo)
    LaunchedEffect(state.wrongUndo) {
        val shown = state.wrongUndo ?: return@LaunchedEffect
        // Once, right after the tap: leaving the tab while it is up cancels this effect and clears the undo too, so coming back
        // does not show it again.
        try {
            val r = snackbar.showSnackbar(markedWrong, actionLabel = undo, duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) vm.undoWrong()
        } finally {
            vm.wrongUndoGone(shown)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ScreenTitle(stringResource(R.string.manual_title))
            NoteText(stringResource(R.string.manual_intro))
            if (state.image != null) {
                Section(null) {
                    BodyText(stringResource(if (state.fromShare) R.string.manual_image_shared else R.string.manual_image_selected))
                    if (state.fromShare) NoteText(stringResource(R.string.manual_image_selected))
                    TextButton(onClick = vm::clear, enabled = !state.busy, modifier = Modifier.heightIn(min = MinTouch)) {
                        Text(stringResource(R.string.action_remove_image))
                    }
                }
            } else {
                if (state.fromShare && state.text.isNotEmpty()) NoteText(stringResource(R.string.manual_text_shared))
                // The pasted text lives in the ViewModel only: never in saved instance state, never logged.
                OutlinedTextField(
                    value = state.text,
                    onValueChange = vm::onTextChanged,
                    label = { Text(stringResource(R.string.manual_text_label)) },
                    enabled = !state.busy,
                    minLines = 4,
                    // The keyboard opens only on the user's tap (same focus-on-recreate case as the reminder page's search box).
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, showKeyboardOnFocus = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.truncated) NoteText(stringResource(R.string.manual_truncated))
                SecondaryButton(onClick = onChooseImage, enabled = !state.busy, modifier = FullWidth) {
                    Text(stringResource(R.string.action_choose_image))
                }
            }
            PrimaryButton(onClick = vm::analyze, enabled = state.canAnalyze, modifier = FullWidth) {
                Text(stringResource(R.string.action_check_on_device))
            }
            state.stage?.let { stage ->
                Text(
                    stringResource(if (stage == ManualStage.READING_IMAGE) R.string.manual_reading_image else R.string.manual_analyzing),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            state.result?.let { ResultCard(it, search, hidden = state.hiddenItems, onWrong = { item -> vm.markWrong(item.id) }, onHowItDecides = onHowItDecides) }
            NoteText(stringResource(R.string.manual_footer))
            if (!state.busy && (state.text.isNotEmpty() || state.result != null)) {
                TextButton(onClick = vm::clear, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_clear)) }
            }
            if (onDone != null) {
                SecondaryButton(onClick = onDone, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * The result card: the law program's verdict the way a reminder shows it (ui/reminder ReminderItems: the
 * sentence, the consequence phrase and one plain fact line; "Look it up" for a needs-trace item; also items
 * without a locatable sentence, the incidental level-5 line and the pay-check notice), the scam text alone for a scam
 * warning, or "Not analyzed". No score, no self-question, no advice. The sentences are the user's own (redacted)
 * text; nothing here is stored or notified.
 */
@Composable
fun ResultCard(
    result: ManualResultUi,
    search: ((String) -> Unit)? = null,
    /** Items marked "Not right" (not shown). */
    hidden: Set<String> = emptySet(),
    /** "Not right" on an item; null hides the button. */
    onWrong: ((com.cognitivefirewall.android.ui.reminder.ReminderClaimUi) -> Unit)? = null,
    /** "How it decides" under the note; null hides the link. */
    onHowItDecides: (() -> Unit)? = null,
) {
    when (result) {
        is ManualResultUi.Verdict -> Column(
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.result_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            when (result.verdict) {
                // Located items, then (B) items without a locatable sentence, then (C) the incidental level-5
                // line, then (A) the pay-check notice. Only this card shows B and C; automatic reminders drop them.
                ManualVerdict.ITEMS -> {
                    val post = result.post?.let { p -> p.claims.filter { it.id !in hidden }.takeIf { it.isNotEmpty() }?.let { p.copy(claims = it) } }
                    post?.let { ReminderItems(it, search, onWrong) }
                    if (result.unlocated.isNotEmpty()) UnlocatedReminderItems(result.unlocated, nudgesBefore = post?.nudges?.isNotEmpty() == true, search = search)
                    if (result.incidentalUnlocated) {
                        // After items, a hair rule keeps the C line from reading as part of the look-up item above it.
                        if (post != null || result.unlocated.isNotEmpty()) {
                            Section(null) { BodyText(stringResource(R.string.manual_unlocated_incidental)) }
                        } else {
                            BodyText(stringResource(R.string.manual_unlocated_incidental))
                        }
                    }
                    if (result.payCheck) NoticeCard(stringResource(R.string.manual_pay_check_notice))
                }
                // The law: a scam warning shows only the scam text; the same post's fact items are not shown.
                ManualVerdict.SCAM_WARNING -> NoticeCard(stringResource(R.string.scam_warning_body), title = stringResource(R.string.scam_warning_title))
                ManualVerdict.NOTHING -> {
                    BodyText(stringResource(R.string.manual_verdict_nothing))
                    NoteText(stringResource(R.string.reminder_no_nudge_note))
                }
                ManualVerdict.NOT_JUDGED -> BodyText(stringResource(R.string.manual_verdict_not_judged))
            }
            // The scam text already says "preliminary, not a fact-check".
            if (result.verdict != ManualVerdict.SCAM_WARNING) NoteText(stringResource(R.string.reminder_preliminary))
            // The plain-language guide, after the preliminary note (or the scam text, which says it itself).
            onHowItDecides?.let { com.cognitivefirewall.android.ui.guide.HowItDecidesLink(it) }
            Limitations(result.limitations)
        }
        is ManualResultUi.NotAnalyzed -> Section(stringResource(R.string.result_title), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(stringResource(notAnalyzedTitle(result.reason)), style = MaterialTheme.typography.titleMedium)
            result.reasonCode?.let { BodyText(stringResource(reasonLabel(it))) }
            if (Limitation.NOTHING_SENT in result.limitations) NoticeCard(stringResource(R.string.result_not_ported_body))
            BodyText(stringResource(R.string.result_no_fact_check))
            Limitations(result.limitations)
        }
    }
}

@Composable
private fun Limitations(limitations: List<Limitation>) {
    if (limitations.isEmpty()) return
    HorizontalDivider()
    Text(stringResource(R.string.result_limitations_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
    limitations.forEach { NoteText("• " + stringResource(limitationLabel(it))) }
}

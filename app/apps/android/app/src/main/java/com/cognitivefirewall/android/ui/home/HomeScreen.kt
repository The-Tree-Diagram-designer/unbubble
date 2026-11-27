package com.cognitivefirewall.android.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.components.PrimaryButton
import com.cognitivefirewall.android.app.CaptureMethod
import com.cognitivefirewall.android.ui.components.BodyText
import com.cognitivefirewall.android.ui.components.DialogBody
import com.cognitivefirewall.android.ui.components.MessageCard
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.NoticeCard
import com.cognitivefirewall.android.ui.components.RejectObscuredTouches
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.Section
import com.cognitivefirewall.android.ui.components.BrandTitle
import com.cognitivefirewall.android.ui.components.BubbleIllustration
import com.cognitivefirewall.android.ui.components.StatusLine
import com.cognitivefirewall.android.ui.components.spokenAs
import com.cognitivefirewall.android.ui.reminder.EntryRow
import com.cognitivefirewall.android.ui.model.AnalysisStatus
import com.cognitivefirewall.android.ui.model.PreConsentDisclosure
import com.cognitivefirewall.android.ui.model.RecordingStatus
import com.cognitivefirewall.android.ui.model.StartBlocker
import com.cognitivefirewall.android.ui.text.analysisLabel
import com.cognitivefirewall.android.ui.text.modeLabel
import com.cognitivefirewall.android.ui.text.recordingLabel
import com.cognitivefirewall.android.ui.text.startBlockerLabel
import com.cognitivefirewall.android.ui.topics.topicNames

/** Click handlers the Activity provides. Start/Continue run inside the Activity's user-tap guard. */
class HomeActions(
    val onStartTap: () -> Unit,
    val onPreConsentContinue: () -> Unit,
    val onPreConsentCancel: () -> Unit,
    val onPause: () -> Unit,
    val onResume: () -> Unit,
    val onStop: () -> Unit,
    val onUsePrivateInstead: () -> Unit,
    val onDismissOutcome: () -> Unit,
    val onRequestNotifications: () -> Unit,
    val onOpenAnalyze: () -> Unit,
    val onOpenDigest: () -> Unit = {},
    val onChooseApps: () -> Unit = {},
    /** Opens the topic editor page. */
    val onChooseTopics: () -> Unit = {},
    /** Re-consent: opens the current Global Protection disclosure (Settings) when the accepted one is outdated. */
    val onReviewDisclosure: () -> Unit = {},
)

private val FullWidth = Modifier
    .fillMaxWidth()
    .heightIn(min = MinTouch)

/**
 * Home: ONE calm status card ("Unbubble: On / Paused / Stopped", which apps, Pause / Stop one tap each), the latest
 * nudges from the reminder record (app + what it relates to + time; each opens its detail page) and a link to the digest.
 * Notes stay small and below. [scroll] is kept by CfApp while a reminder opened from here is on top (memory only).
 */
@Composable
fun HomeScreen(
    state: HomeUiState,
    actions: HomeActions,
    onOpenReminder: (postId: String) -> Unit = {},
    onOpenHistory: () -> Unit = {},
    scroll: ScrollState = rememberScrollState(),
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BrandTitle(stringResource(R.string.home_title))
        if (!state.booted) {
            BodyText(stringResource(R.string.loading))
            return@Column
        }
        StatusCard(state, actions)
        if (state.companion != CompanionStatus.PRIVATE_MODE) {
            NudgesCard(state, actions, onOpenReminder, onOpenHistory)
        } else {
            SecondaryButton(onClick = actions.onOpenAnalyze, modifier = FullWidth) { Text(stringResource(R.string.manual_title)) }
        }
        Notes(state, actions)
    }
    state.pendingDisclosure?.let { PreConsentDialog(it, actions) }
}

@Composable
private fun StatusCard(state: HomeUiState, actions: HomeActions) {
    val statusText = stringResource(companionLabel(state.companion))
    val on = state.companion == CompanionStatus.ON || state.companion == CompanionStatus.RECORDING_MODE
    // The status block sits on the page (Swiss grid, no filled card); the thin rules separate the blocks.
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .spokenAs(stringResource(R.string.cd_companion_status, statusText))
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(12.dp)
                        .background(if (on) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape),
                )
                Spacer(Modifier.width(10.dp))
                // One status line with the product name ("Unbubble: On / Paused / Stopped", "戳泡泡：开启 / 已暂停 / 已停止").
                Text(stringResource(R.string.strip_status, statusText), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            }
            // Secondary line: why nothing is analyzed right now (never claims more than the gates allow).
            if (state.analysis != AnalysisStatus.ANALYZING && state.companion in setOf(CompanionStatus.ON, CompanionStatus.PAUSED, CompanionStatus.RECORDING_MODE)) {
                NoteText(stringResource(analysisLabel(state.analysis)))
            }
            if (state.companion == CompanionStatus.PRIVATE_MODE) {
                BodyText(stringResource(R.string.home_private_body))
                return@Column
            }
            if (state.companion == CompanionStatus.UNAVAILABLE) {
                NoticeCard(stringResource(R.string.global_unavailable))
                return@Column
            }
            AppsLine(state, actions)
            TopicsLine(state, actions)
            Controls(state, actions)
            Details(state)
        }
    }
}

/** Recording and analysis status, separately and exactly, behind one tap so the card stays calm. */
@Composable
private fun Details(state: HomeUiState) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }, modifier = Modifier.heightIn(min = MinTouch)) {
        Text(stringResource(if (open) R.string.home_details_hide else R.string.home_details_show))
    }
    if (!open) return
    // A paused reading-companion session still holds its OS session (gates.isRecording), but no screen text is read while
    // paused, so it is not shown as a red "On" under the Paused headline. View-only: the status enum keeps matching
    // gates.isRecording.
    val companionPaused = state.recording == RecordingStatus.READING_COMPANION_LIVE && state.companion == CompanionStatus.PAUSED
    val recordingValue = stringResource(if (companionPaused) R.string.recording_text_paused_companion else recordingLabel(state.recording))
    val analysisValue = stringResource(analysisLabel(state.analysis))
    NoteText(stringResource(R.string.home_mode, stringResource(modeLabel(state.mode))))
    NoteText(stringResource(if (state.selectiveApps) R.string.home_scope_selective else R.string.home_scope_all_apps))
    NoteText(stringResource(if (state.captureMethod == CaptureMethod.SCREEN_RECORDING) R.string.home_method_recording else R.string.home_method_reading))
    StatusLine(
        label = stringResource(R.string.recording_label),
        value = recordingValue,
        on = !companionPaused && (state.recording == RecordingStatus.SCREEN_CAPTURE_LIVE || state.recording == RecordingStatus.READING_COMPANION_LIVE),
        spoken = stringResource(R.string.cd_status_recording, recordingValue),
    )
    StatusLine(
        label = stringResource(R.string.analysis_label),
        value = analysisValue,
        on = state.analysis == AnalysisStatus.ANALYZING,
        spoken = stringResource(R.string.cd_status_analysis, analysisValue),
    )
}

@Composable
private fun AppsLine(state: HomeUiState, actions: HomeActions) {
    val a = state.apps
    val text = when {
        !a.selectiveApps -> stringResource(R.string.home_apps_all_except_sensitive)
        a.allowedCount == 0 -> stringResource(R.string.home_apps_none)
        a.allowedCount > a.labels.size -> stringResource(R.string.home_apps_some_more, a.labels.joinToString(", "), a.allowedCount - a.labels.size)
        else -> stringResource(R.string.home_apps_list, a.labels.joinToString(", "))
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = actions.onChooseApps, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_choose_apps)) }
    }
}

/** Which topics are checked (scam warnings always are), with the way to change it. */
@Composable
private fun TopicsLine(state: HomeUiState, actions: HomeActions) {
    val t = state.topics
    val text = when {
        t.all -> stringResource(R.string.home_topics_all)
        t.none -> stringResource(R.string.home_topics_none)
        t.enabledCount > t.named.size -> stringResource(R.string.home_topics_some_more, topicNames(t), t.enabledCount - t.named.size)
        else -> stringResource(R.string.home_topics_list, topicNames(t))
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = actions.onChooseTopics, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_choose_topics)) }
    }
}

/** Pause / Resume and Stop are one tap each, no confirmation; Start shows its disclosure first. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(state: HomeUiState, actions: HomeActions) {
    if (state.canStop) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.canPause) {
                SecondaryButton(onClick = actions.onPause, modifier = Modifier.heightIn(min = MinTouch).spokenAs(stringResource(R.string.cd_pause_companion))) {
                    Text(stringResource(R.string.action_pause))
                }
            }
            if (state.canResume) {
                PrimaryButton(onClick = actions.onResume, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_resume)) }
            }
            SecondaryButton(onClick = actions.onStop, modifier = Modifier.heightIn(min = MinTouch).spokenAs(stringResource(R.string.cd_stop_session))) {
                Text(stringResource(R.string.action_stop))
            }
        }
        if (state.canPause) NoteText(stringResource(R.string.home_pause_note))
    } else {
        PrimaryButton(onClick = actions.onStartTap, enabled = state.canStart, modifier = FullWidth) {
            // The button is just "Start" / "开启" for both capture methods (the method is named in Details).
            Text(stringResource(R.string.action_start))
        }
        state.startBlocker?.let { b ->
            startBlockerLabel(b)?.let { NoteText(stringResource(it)) }
            if (b == StartBlocker.NOTIFICATIONS_REQUIRED) {
                SecondaryButton(onClick = actions.onRequestNotifications, modifier = FullWidth) { Text(stringResource(R.string.action_allow_notifications)) }
            }
            // Re-consent path: an outdated accepted disclosure is not a dead end on Home.
            if (b == StartBlocker.DISCLOSURE_REQUIRED) {
                SecondaryButton(onClick = actions.onReviewDisclosure, modifier = FullWidth) { Text(stringResource(R.string.action_review_disclosure)) }
            }
        }
    }
}

/**
 * Latest nudges: the newest rows of the reminder record's nudges page, the same rows the History tab shows
 * (deleted items gone, "not right" items labelled), as the digest rows draw them ("{App} · {what it relates to}", when); the
 * sentence itself stays on the detail page (Home is not a FLAG_SECURE screen). A row opens the reminder detail page;
 * "Nudge history" opens the History tab. The empty state is the same as on the History tab.
 */
@Composable
private fun NudgesCard(state: HomeUiState, actions: HomeActions, onOpenReminder: (postId: String) -> Unit, onOpenHistory: () -> Unit) {
    Section(stringResource(R.string.home_nudges_title)) {
        if (state.latestNudges.isEmpty()) {
            // The bubble mark on the empty list.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                BubbleIllustration(72.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BodyText(stringResource(R.string.today_digest_empty))
                    NoteText(stringResource(R.string.today_digest_empty_note))
                }
            }
        }
        Column {
            state.latestNudges.forEach { entry ->
                androidx.compose.runtime.key(entry.post.id + "/" + entry.item.id) { EntryRow(entry, onOpenReminder) }
            }
        }
        if (state.hasReminders) {
            SecondaryButton(onClick = onOpenHistory, modifier = FullWidth) { Text(stringResource(R.string.history_record_title)) }
        }
        NoteText(stringResource(R.string.home_recent_note))
        if (state.digestOn) {
            SecondaryButton(onClick = actions.onOpenDigest, modifier = FullWidth) { Text(stringResource(R.string.action_open_digest)) }
        } else {
            NoteText(stringResource(R.string.home_digest_off))
        }
        TextButton(onClick = actions.onOpenAnalyze, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.manual_title)) }
    }
}

/** Honest, small print: outcomes, the tile, the lock note, experimental status, how resuming works. */
@Composable
private fun Notes(state: HomeUiState, actions: HomeActions) {
    if (state.openedFromStartCta) BodyText(stringResource(R.string.home_opened_from_cta))
    state.tileBlocker?.let { b ->
        MessageCard(
            stringResource(R.string.home_tile_blocked) + (startBlockerLabel(b)?.let { " " + stringResource(it) } ?: ""),
            onDismiss = actions.onDismissOutcome,
        )
    }
    state.lastStartOutcome?.let { outcome ->
        MessageCard(
            stringResource(if (outcome == StartAttemptOutcome.PERMISSION_DENIED) R.string.start_outcome_denied else R.string.start_outcome_failed),
            onDismiss = actions.onDismissOutcome,
        )
        // The equivalent route into Private Mode when screen permission is denied.
        SecondaryButton(onClick = actions.onUsePrivateInstead, modifier = FullWidth) { Text(stringResource(R.string.action_use_private_instead)) }
    }
    if (state.companion == CompanionStatus.PRIVATE_MODE) return
    if (state.showLockNote) NoticeCard(stringResource(R.string.lock_note))
    if (!state.automaticAlertsOn) NoteText(stringResource(R.string.home_alerts_off_note))
    if (state.captureMethod == CaptureMethod.SCREEN_RECORDING) NoteText(stringResource(R.string.home_method_recording))
    NoteText(stringResource(R.string.home_never_auto_start))
}

fun companionLabel(s: CompanionStatus): Int = when (s) {
    CompanionStatus.ON -> R.string.companion_on
    CompanionStatus.PAUSED -> R.string.companion_paused
    CompanionStatus.OFF -> R.string.companion_off
    CompanionStatus.STARTING -> R.string.companion_starting
    CompanionStatus.INTERRUPTED -> R.string.companion_interrupted
    CompanionStatus.RECORDING_MODE -> R.string.companion_recording
    CompanionStatus.PRIVATE_MODE -> R.string.companion_private
    CompanionStatus.UNAVAILABLE -> R.string.companion_unavailable
}

/**
 * Prominent disclosure shown immediately before a session starts (and before the system permission UI,
 * if one opens). Consent is the affirmative "Agree and Continue" tap only; dismissing is never consent.
 */
@Composable
private fun PreConsentDialog(kind: PreConsentDisclosure, actions: HomeActions) {
    val (title, body) = when (kind) {
        PreConsentDisclosure.SCREEN_CAPTURE -> R.string.preconsent_capture_title to R.string.preconsent_capture_body
        PreConsentDisclosure.ACCESSIBILITY_TEXT -> R.string.preconsent_a11y_title to R.string.preconsent_a11y_body
        PreConsentDisclosure.ACCESSIBILITY_TEXT_CONNECTED -> R.string.preconsent_a11y_connected_title to R.string.preconsent_a11y_connected_body
    }
    AlertDialog(
        onDismissRequest = actions.onPreConsentCancel,
        title = { Text(stringResource(title)) },
        text = {
            // Tapjacking hardening: ignore taps while another app's window covers this consent dialog.
            RejectObscuredTouches()
            DialogBody(stringResource(body))
        },
        confirmButton = {
            TextButton(onClick = actions.onPreConsentContinue, modifier = Modifier.heightIn(min = MinTouch)) {
                Text(stringResource(R.string.action_agree_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = actions.onPreConsentCancel, modifier = Modifier.heightIn(min = MinTouch)) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

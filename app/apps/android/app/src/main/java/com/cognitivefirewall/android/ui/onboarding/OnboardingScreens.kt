package com.cognitivefirewall.android.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.components.PrimaryButton
import com.cognitivefirewall.android.ui.apps.AppPickerScreen
import com.cognitivefirewall.android.ui.apps.AppPickerUiState
import com.cognitivefirewall.android.ui.apps.AppPickerViewModel
import com.cognitivefirewall.android.ui.apps.PickerContext
import com.cognitivefirewall.android.ui.components.BodyText
import com.cognitivefirewall.android.ui.components.ChoiceCard
import com.cognitivefirewall.android.ui.components.ChoiceGroup
import com.cognitivefirewall.android.ui.components.ConfirmDialog
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.NoticeCard
import com.cognitivefirewall.android.ui.components.PreviewBlock
import com.cognitivefirewall.android.ui.components.RejectObscuredTouches
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.Section
import com.cognitivefirewall.android.ui.components.StepLine
import com.cognitivefirewall.android.ui.components.SwitchRow
import com.cognitivefirewall.android.ui.settings.GuideActions
import com.cognitivefirewall.android.ui.setup.AccessibilitySteps
import com.cognitivefirewall.android.ui.setup.BatteryGuide
import com.cognitivefirewall.android.ui.setup.PixelNotes
import com.cognitivefirewall.android.ui.topics.TopicsEditor
import com.cognitivefirewall.android.ui.uiLocaleOf
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import com.cognitivefirewall.android.ui.components.spokenAs
import com.cognitivefirewall.android.platform.notifications.ResourceNotificationCopy

private val FullWidth = Modifier
    .fillMaxWidth()
    .heightIn(min = MinTouch)

@Composable
private fun ScrollColumn(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

/**
 * Onboarding host: the six steps (Global) or the mode step alone (Private), or the privacy details page. The app
 * picker's own Confirm is the only thing that grants apps.
 */
@Composable
fun OnboardingFlow(
    vm: OnboardingViewModel,
    state: OnboardingUiState,
    picker: AppPickerViewModel,
    pickerState: AppPickerUiState,
    guide: GuideActions,
    /** The reminder settings asked during setup, and the first-run test nudge. */
    reminderSettings: com.cognitivefirewall.android.ui.reminder.ReminderSettings = com.cognitivefirewall.android.ui.reminder.ReminderSettings(),
    onReminderSettings: ((com.cognitivefirewall.android.ui.reminder.ReminderSettings) -> com.cognitivefirewall.android.ui.reminder.ReminderSettings) -> Unit = {},
    onSendSample: () -> Boolean = { false },
) {
    if (state.showPrivacyDetails) {
        PrivacyDetailsScreen(onBack = { vm.showPrivacyDetails(false) })
        return
    }
    val step = state.stepNumber to state.stepCount
    when (state.step) {
        OnboardingStep.CHOOSE_MODE, OnboardingStep.DONE -> ChooseModeScreen(vm, state)
        OnboardingStep.GLOBAL_DISCLOSURE -> {
            BackHandler { vm.declineGlobalDisclosure() }
            GlobalDisclosureScreen(
                experimental = state.globalExperimental,
                error = state.error,
                onAgree = vm::agreeToGlobalDisclosure,
                onNotNow = vm::declineGlobalDisclosure,
                onUsePrivate = vm::choosePrivate,
                step = step,
            )
        }
        OnboardingStep.APP_PICKER -> AppPickerScreen(
            vm = picker,
            state = pickerState,
            context = PickerContext.ONBOARDING,
            onConfirmed = vm::onAppsConfirmed,
            onBack = null,
            step = step,
            scopeNote = stringResource(R.string.picker_scope_note),
        )
        OnboardingStep.TOPICS -> {
            BackHandler { vm.back() }
            TopicsStepScreen(vm, state)
        }
        OnboardingStep.NUDGES -> {
            BackHandler { vm.back() }
            NudgeChoiceScreen(vm, state, guide, reminderSettings, onReminderSettings)
        }
        OnboardingStep.NOTIFY_TEST -> {
            BackHandler { vm.back() }
            NotifyTestScreen(vm, state, guide, onSendSample)
        }
        OnboardingStep.ACCESSIBILITY -> {
            BackHandler { vm.back() }
            AccessibilityStepScreen(vm, state, guide)
        }
        OnboardingStep.BACKGROUND -> {
            BackHandler { vm.back() }
            BackgroundStepScreen(vm, state, guide)
        }
    }
}

@Composable
private fun ChooseModeScreen(vm: OnboardingViewModel, state: OnboardingUiState) {
    ScrollColumn {
        // The 9A bubble welcomes the user on the first page (decorative).
        com.cognitivefirewall.android.ui.components.BubbleIllustration(112.dp)
        ScreenTitle(stringResource(R.string.onboarding_title))
        // The purpose first (anti-cocoon reading companion), then the honest per-mode copy.
        BodyText(stringResource(R.string.onboarding_purpose))
        // 0.1 is a preview; say so on the first page.
        NoticeCard(stringResource(R.string.preview_notice_body), title = stringResource(R.string.preview_notice_title))
        NoteText(stringResource(R.string.onboarding_subtitle))
        ChoiceGroup {
            ChoiceCard(
                title = stringResource(R.string.mode_global_title),
                lead = stringResource(R.string.mode_global_lead),
                body = stringResource(R.string.mode_global_body),
                selected = state.modeChoice == ModeChoice.GLOBAL,
                enabled = state.globalAvailable,
                onSelect = { vm.selectMode(ModeChoice.GLOBAL) },
            ) {
                when {
                    !state.globalAvailable -> NoticeCard(stringResource(R.string.global_unavailable))
                }
            }
            ChoiceCard(
                title = stringResource(R.string.mode_private_title),
                lead = stringResource(R.string.mode_private_lead),
                body = stringResource(R.string.mode_private_body),
                selected = state.modeChoice == ModeChoice.PRIVATE,
                enabled = true,
                onSelect = { vm.selectMode(ModeChoice.PRIVATE) },
            )
        }
        TextButton(onClick = { vm.showPrivacyDetails(true) }, modifier = Modifier.heightIn(min = MinTouch)) {
            Text(stringResource(R.string.review_privacy_details))
        }
        PrimaryButton(onClick = vm::continueFromMode, enabled = state.canContinue, modifier = FullWidth) { Text(stringResource(R.string.action_continue)) }
        if (!state.canContinue) NoteText(stringResource(R.string.onboarding_choose_first))
        NoteText(stringResource(R.string.onboarding_private_route))
    }
}

/**
 * The affirmative Global Protection disclosure (first run must obtain specific affirmative disclosure).
 * Reused from Settings for B→A. Back / Not now / tapping elsewhere is never consent.
 */
@Composable
fun GlobalDisclosureScreen(
    experimental: Boolean,
    error: OnboardingError?,
    onAgree: () -> Unit,
    onNotNow: () -> Unit,
    onUsePrivate: (() -> Unit)?,
    step: Pair<Int, Int>? = null,
) {
    // Tapjacking hardening: "I understand and agree" records consent; ignore taps through overlays.
    RejectObscuredTouches()
    ScrollColumn {
        step?.let { StepLine(it.first, it.second) }
        ScreenTitle(stringResource(R.string.disclosure_title))
        BodyText(stringResource(R.string.disclosure_intro))
        BodyText(stringResource(R.string.mode_global_body))
        DisclosureSections()
        NoteText(stringResource(R.string.disclosure_agree_note))
        when (error) {
            OnboardingError.GLOBAL_UNAVAILABLE -> NoticeCard(stringResource(R.string.global_unavailable))
            OnboardingError.NOT_ACCEPTED -> NoticeCard(stringResource(R.string.msg_global_not_accepted))
            null -> Unit
        }
        PrimaryButton(onClick = onAgree, modifier = FullWidth) { Text(stringResource(R.string.disclosure_agree)) }
        SecondaryButton(onClick = onNotNow, modifier = FullWidth) { Text(stringResource(R.string.disclosure_not_now)) }
        if (onUsePrivate != null) {
            TextButton(onClick = onUsePrivate, modifier = Modifier.heightIn(min = MinTouch)) {
                Text(stringResource(R.string.action_use_private_instead))
            }
        }
    }
}

@Composable
private fun SubHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
}

/**
 * What may be read (chosen apps, window screenshots on Android 14+, live captions experiment, overlay labels), that it
 * runs in the background also after a restart with nothing in the status bar, what stays on the device (digest), what
 * is kept (the flagged sentences, where they appear; all on the phone), best-effort redaction, how to pause / stop.
 */
@Composable
fun DisclosureSections() {
    SubHeading(stringResource(R.string.disclosure_capture_title))
    BodyText(stringResource(R.string.disclosure_capture_body))
    BodyText(stringResource(R.string.disclosure_video_subtitles_body))
    SubHeading(stringResource(R.string.disclosure_background_title))
    BodyText(stringResource(R.string.disclosure_background_body))
    SubHeading(stringResource(R.string.disclosure_local_title))
    BodyText(stringResource(R.string.disclosure_local_body))
    // The reminder record keeps the marked sentences (B4 / B4b).
    SubHeading(stringResource(R.string.history_record_title))
    BodyText(stringResource(R.string.history_record_note))
    SubHeading(stringResource(R.string.disclosure_kept_title))
    BodyText(stringResource(R.string.disclosure_kept_body))
    SubHeading(stringResource(R.string.disclosure_captions_title))
    BodyText(stringResource(R.string.disclosure_captions_body))
    // Overlay labels are not offered in this version, so the disclosure does not describe them.
    SubHeading(stringResource(R.string.disclosure_filter_title))
    BodyText(stringResource(R.string.disclosure_filter_body))
    SubHeading(stringResource(R.string.disclosure_stop_title))
    BodyText(stringResource(R.string.disclosure_stop_body))
}

/**
 * Step 4 "What should we check?": every topic checked by default, the two presets, the notes that scam
 * warnings ignore topics and that topics are estimated automatically and can be wrong. Saved (on device) on Continue.
 */
@Composable
private fun TopicsStepScreen(vm: OnboardingViewModel, state: OnboardingUiState) {
    ScrollColumn {
        StepLine(state.stepNumber, state.stepCount)
        ScreenTitle(stringResource(R.string.topics_step_title))
        BodyText(stringResource(R.string.topics_intro))
        Section(null) {
            TopicsEditor(state.nudgeDraft.enabledTopics, onToggle = vm::setTopicDraft, onPreset = vm::applyTopicPresetDraft)
        }
        NoteText(stringResource(R.string.topics_step_note))
        PrimaryButton(onClick = vm::continueFromTopics, modifier = FullWidth) { Text(stringResource(R.string.action_continue)) }
        SecondaryButton(onClick = vm::back, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
    }
}

/**
 * Step 5: what a nudge is (OB1 / OB2), when nudges pop up (the three modes; default "all"), and whether to get the daily
 * digest (off unless the user turns it on here). No overlay labels, no weekly digest preview and no score.
 */
@Composable
private fun NudgeChoiceScreen(
    vm: OnboardingViewModel,
    state: OnboardingUiState,
    guide: GuideActions,
    settings: com.cognitivefirewall.android.ui.reminder.ReminderSettings,
    onChange: ((com.cognitivefirewall.android.ui.reminder.ReminderSettings) -> com.cognitivefirewall.android.ui.reminder.ReminderSettings) -> Unit,
) {
    ScrollColumn {
        StepLine(state.stepNumber, state.stepCount)
        ScreenTitle(stringResource(R.string.nudges_step_title))
        BodyText(stringResource(R.string.onboarding_what_it_does))
        NoteText(stringResource(R.string.onboarding_no_nudge_note))
        Section(stringResource(R.string.settings_when_pop_up)) {
            ChoiceGroup {
                for ((mode, title, body) in listOf(
                    Triple(com.cognitivefirewall.android.ui.reminder.DeliveryMode.ALL, R.string.settings_mode_all, R.string.settings_mode_all_desc),
                    Triple(com.cognitivefirewall.android.ui.reminder.DeliveryMode.LEVEL5_ONLY, R.string.settings_mode_level5, R.string.settings_mode_level5_note),
                    Triple(com.cognitivefirewall.android.ui.reminder.DeliveryMode.QUIET, R.string.settings_mode_quiet, R.string.settings_mode_quiet_desc),
                )) {
                    ChoiceCard(
                        title = stringResource(title),
                        body = stringResource(body),
                        selected = settings.deliveryMode == mode,
                        enabled = true,
                        onSelect = { onChange { it.copy(deliveryMode = mode) } },
                    )
                }
            }
            if (state.nudgesNeedNotificationPermission) {
                NoticeCard(stringResource(R.string.nudges_need_notifications))
                SecondaryButton(onClick = guide.requestNotificationPermission, modifier = FullWidth) { Text(stringResource(R.string.action_allow_notifications)) }
            }
        }
        Section(null) {
            BodyText(stringResource(R.string.onboarding_digest_question))
            SwitchRow(stringResource(R.string.settings_digest_notification), stringResource(R.string.settings_digest_notification_desc), settings.digestNotification) { on ->
                onChange { it.copy(digestNotification = on) }
            }
        }
        // Ask once whether to read video text too (experimental; the same consent as Settings).
        if (vm.videoSubtitlesOffered) {
            val videoOn by vm.videoSubtitlesOn.collectAsState()
            val videoDialog by vm.videoDialog.collectAsState()
            Section(null) {
                BodyText(stringResource(R.string.onboarding_video_question))
                SwitchRow(stringResource(R.string.settings_video_subtitles), stringResource(R.string.settings_video_subtitles_desc), videoOn) { on -> vm.setVideoSubtitles(on) }
            }
            if (videoDialog) {
                com.cognitivefirewall.android.ui.components.ConfirmDialog(
                    title = stringResource(R.string.settings_video_subtitles),
                    body = stringResource(R.string.disclosure_video_subtitles_body),
                    confirmLabel = stringResource(R.string.action_agree),
                    onConfirm = vm::agreeVideoSubtitles,
                    onDismiss = vm::dismissVideoDialog,
                    consent = true,
                )
            }
        }
        PrimaryButton(onClick = vm::continueFromNudges, modifier = FullWidth) { Text(stringResource(R.string.action_continue)) }
        SecondaryButton(onClick = vm::back, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
    }
}

/**
 * Step 6: send one sample nudge and ask whether it popped up at the top; if not, the per-brand steps to turn on
 * banners for the nudge channel (not checked on every phone), with a button to that channel's settings.
 */
@Composable
private fun NotifyTestScreen(vm: OnboardingViewModel, state: OnboardingUiState, guide: GuideActions, onSendSample: () -> Boolean) {
    var sent by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var popped by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Boolean?>(null) }
    ScrollColumn {
        StepLine(state.stepNumber, state.stepCount)
        ScreenTitle(stringResource(R.string.onboarding_notify_title))
        BodyText(stringResource(R.string.onboarding_notify_body))
        if (state.nudgesNeedNotificationPermission) {
            NoticeCard(stringResource(R.string.nudges_need_notifications))
            SecondaryButton(onClick = guide.requestNotificationPermission, modifier = FullWidth) { Text(stringResource(R.string.action_allow_notifications)) }
        }
        SecondaryButton(onClick = { sent = onSendSample() || sent; popped = null }, modifier = FullWidth) { Text(stringResource(R.string.onboarding_notify_send)) }
        if (sent) {
            Text(stringResource(R.string.onboarding_notify_question), style = MaterialTheme.typography.titleMedium)
            ChoiceGroup {
                ChoiceCard(stringResource(R.string.onboarding_notify_yes), "", selected = popped == true, enabled = true, onSelect = { popped = true })
                ChoiceCard(stringResource(R.string.onboarding_notify_no), "", selected = popped == false, enabled = true, onSelect = { popped = false })
            }
        }
        if (popped == false) {
            Section(stringResource(R.string.onboarding_notify_fix_title)) {
                BodyText(stringResource(R.string.onboarding_notify_fix_body))
                Text(stringResource(bannerSteps(state.brand)), style = MaterialTheme.typography.bodyLarge)
                NoteText(stringResource(R.string.banner_unverified))
                SecondaryButton(onClick = guide.openNudgeChannelSettings, modifier = FullWidth) { Text(stringResource(R.string.onboarding_notify_open)) }
            }
        }
        PrimaryButton(onClick = vm::continueFromNotifyTest, modifier = FullWidth) { Text(stringResource(R.string.action_continue)) }
        SecondaryButton(onClick = vm::back, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
    }
}

private fun bannerSteps(brand: com.cognitivefirewall.android.ui.setup.DeviceBrand): Int = when (brand) {
    com.cognitivefirewall.android.ui.setup.DeviceBrand.PIXEL -> R.string.banner_pixel
    com.cognitivefirewall.android.ui.setup.DeviceBrand.SAMSUNG -> R.string.banner_samsung
    com.cognitivefirewall.android.ui.setup.DeviceBrand.XIAOMI -> R.string.banner_xiaomi
    com.cognitivefirewall.android.ui.setup.DeviceBrand.OPPO_ONEPLUS -> R.string.banner_oppo
    com.cognitivefirewall.android.ui.setup.DeviceBrand.VIVO -> R.string.banner_vivo
    com.cognitivefirewall.android.ui.setup.DeviceBrand.HUAWEI_HONOR -> R.string.banner_huawei
    else -> R.string.banner_other
}

/**
 * Step 8: keep it running: turn off "Pause app activity if unused" (Android may otherwise pause the app and take
 * back its permissions) and the per-brand battery guide. The "allow restricted
 * settings" help for sideloaded installs stays on the accessibility step, where Android shows that block.
 */
@Composable
private fun BackgroundStepScreen(vm: OnboardingViewModel, state: OnboardingUiState, guide: GuideActions) {
    ScrollColumn {
        StepLine(state.stepNumber, state.stepCount)
        ScreenTitle(stringResource(R.string.onboarding_background_title))
        Section(stringResource(R.string.onboarding_unused_title)) {
            BodyText(stringResource(R.string.onboarding_unused_body))
            SecondaryButton(onClick = guide.openUnusedAppSettings, modifier = FullWidth) { Text(stringResource(R.string.onboarding_unused_open)) }
        }
        BatteryGuide(state.brand, onOpenAppInfo = guide.openAppInfo, onOpenBatterySettings = guide.openBatterySettings)
        PrimaryButton(onClick = vm::continueFromBackground, modifier = FullWidth) { Text(stringResource(R.string.action_continue)) }
        SecondaryButton(onClick = vm::back, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
    }
}

/**
 * Step 6: the accessibility disclosure, then (button) Android Accessibility settings. Turning the service on starts
 * the always-on reading companion (disclosed in step 2). Pixel notes follow; the battery guide is on the background step.
 */
@Composable
private fun AccessibilityStepScreen(vm: OnboardingViewModel, state: OnboardingUiState, guide: GuideActions) {
    // The button below is the affirmative consent to this disclosure: ignore obscured taps.
    RejectObscuredTouches()
    ScrollColumn {
        StepLine(state.stepNumber, state.stepCount)
        ScreenTitle(stringResource(R.string.a11y_step_title))
        Section(null) {
            Text(
                stringResource(
                    when {
                        state.accessibilityConnected -> R.string.a11y_status_on
                        state.accessibilityEnabled -> R.string.a11y_status_enabled
                        else -> R.string.a11y_status_off
                    },
                ),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        BodyText(stringResource(R.string.guide_a11y_body))
        AccessibilitySteps()
        NoteText(stringResource(R.string.guide_disclosure_before))
        if (!state.accessibilityConnected) {
            PrimaryButton(onClick = guide.openAccessibilitySettings, modifier = FullWidth) { Text(stringResource(R.string.guide_a11y_open)) }
        }
        PixelNotes(showRestricted = state.showRestrictedSettingsHelp, onOpenAppInfo = guide.openAppInfo)
        if (state.accessibilityConnected) {
            PrimaryButton(onClick = vm::continueFromAccessibility, modifier = FullWidth) { Text(stringResource(R.string.action_continue)) }
        } else {
            SecondaryButton(onClick = vm::continueFromAccessibility, modifier = FullWidth) { Text(stringResource(R.string.a11y_set_up_later)) }
            NoteText(stringResource(R.string.a11y_later_note))
        }
        SecondaryButton(onClick = vm::back, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
    }
}

/** Full privacy details (the accessible "Review Privacy Details" target; also opened from Settings). */
@Composable
fun PrivacyDetailsScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    ScrollColumn {
        ScreenTitle(stringResource(R.string.privacy_details_title))
        BodyText(stringResource(R.string.onboarding_purpose))
        SubHeading(stringResource(R.string.mode_global_title))
        BodyText(stringResource(R.string.mode_global_body))
        DisclosureSections()
        SubHeading(stringResource(R.string.privacy_private_title))
        BodyText(stringResource(R.string.privacy_private_body))
        SubHeading(stringResource(R.string.privacy_history_title))
        BodyText(stringResource(R.string.privacy_history_body))
        BodyText(stringResource(R.string.privacy_no_analytics))
        BodyText(stringResource(R.string.privacy_not_fact_check))
        SecondaryButton(onClick = onBack, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
    }
}

package com.cognitivefirewall.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.components.PrimaryButton
import com.cognitivefirewall.android.app.CaptureMethod
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.platform.capture.WindowShotPlanner
import com.cognitivefirewall.android.ui.components.BodyText
import com.cognitivefirewall.android.ui.components.ChoiceCard
import com.cognitivefirewall.android.ui.components.ChoiceGroup
import com.cognitivefirewall.android.ui.components.ConfirmDialog
import com.cognitivefirewall.android.ui.components.MessageCard
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.NoticeCard
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.Section
import com.cognitivefirewall.android.ui.components.SwitchRow
import com.cognitivefirewall.android.ui.components.spokenAs
import com.cognitivefirewall.android.ui.model.PlatformStatus
import com.cognitivefirewall.android.ui.onboarding.GlobalDisclosureScreen
import com.cognitivefirewall.android.ui.onboarding.PrivacyDetailsScreen
import com.cognitivefirewall.android.ui.text.grantStatusLabel
import com.cognitivefirewall.android.ui.topics.TopicsEditor
import com.cognitivefirewall.android.ui.text.settingsMessageLabel

private enum class SettingsPage { MAIN, PRIVACY_DETAILS, GUIDE_NOTIFICATIONS, GUIDE_ACCESSIBILITY, GUIDE_USAGE_ACCESS, ABOUT, LICENSES, HOW_IT_DECIDES }

private val FullWidth = Modifier
    .fillMaxWidth()
    .heightIn(min = MinTouch)

/**
 * Settings, in the order people look for things: mode, apps + scope, nudge delivery + thresholds, how the reading
 * companion runs (always-on, window screenshots, live captions, method), permissions, privacy + delete data,
 * advanced (developer fallbacks, wake apps, counters), about. [onChooseApps] opens the app picker page.
 */
@Composable
fun SettingsScreen(
    vm: SettingsViewModel,
    state: SettingsUiState,
    platform: PlatformStatus,
    experimental: Boolean,
    guideActions: GuideActions,
    onChooseApps: () -> Unit = {},
    /** The reminder settings (pop-up modes, to-check delivery, digest notification, search engine). */
    reminderSettings: com.cognitivefirewall.android.ui.reminder.ReminderSettings? = null,
    onReminderSettings: ((com.cognitivefirewall.android.ui.reminder.ReminderSettings) -> com.cognitivefirewall.android.ui.reminder.ReminderSettings) -> Unit = {},
    /** The "Look it up" settings rows (search engine, ephemeral search); null = not shown. */
    lookUpSettings: (@Composable () -> Unit)? = null,
    /** The "Not right" counter under the reminder settings; null = not shown. */
    wrongMarks: Int? = null,
) {
    // Only the page NAME is saveable; no field content is ever put in saved state.
    var page by rememberSaveable { mutableStateOf(SettingsPage.MAIN.name) }
    val back = { page = SettingsPage.MAIN.name }
    if (state.showGlobalDisclosure) {
        androidx.activity.compose.BackHandler { vm.declineGlobalDisclosure() }
        GlobalDisclosureScreen(
            experimental = experimental,
            error = null,
            onAgree = vm::agreeGlobalDisclosure,
            onNotNow = vm::declineGlobalDisclosure,
            onUsePrivate = null,
        )
        return
    }
    when (SettingsPage.valueOf(page)) {
        SettingsPage.PRIVACY_DETAILS -> return PrivacyDetailsScreen(onBack = back)
        SettingsPage.GUIDE_NOTIFICATIONS -> return PermissionGuideScreen(PermissionGuide.NOTIFICATIONS, platform, guideActions, back)
        SettingsPage.GUIDE_ACCESSIBILITY -> return PermissionGuideScreen(PermissionGuide.ACCESSIBILITY, platform, guideActions, back)
        SettingsPage.GUIDE_USAGE_ACCESS -> return PermissionGuideScreen(PermissionGuide.USAGE_ACCESS, platform, guideActions, back)
        // About (version, models, law, offline) and its open-source licenses page (AboutScreens.kt).
        SettingsPage.ABOUT -> return AboutScreen(
            onLicenses = { page = SettingsPage.LICENSES.name },
            onHowItDecides = { page = SettingsPage.HOW_IT_DECIDES.name },
            onBack = back,
        )
        SettingsPage.LICENSES -> return LicensesScreen(onBack = { page = SettingsPage.ABOUT.name })
        // The plain-language guide (ui/guide/GuideScreen.kt); Back returns to About.
        SettingsPage.HOW_IT_DECIDES -> return com.cognitivefirewall.android.ui.guide.GuideScreen(onBack = { page = SettingsPage.ABOUT.name })
        SettingsPage.MAIN -> Unit
    }
    val scroll = rememberScrollState()
    KeepEndInView(scroll)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenTitle(stringResource(R.string.settings_title))
        state.message?.let { MessageCard(stringResource(settingsMessageLabel(it)), onDismiss = vm::dismissMessage) }
        ModeSection(vm, state, experimental)
        if (state.mode == PrivacyMode.GLOBAL_PROTECTION) AppsSection(vm, state, onChooseApps)
        // The three pop-up modes (no instant / pop-up switches, no threshold sliders).
        reminderSettings?.let { com.cognitivefirewall.android.ui.reminder.ReminderSettingsSection(it, onReminderSettings, wrongMarks) }
        lookUpSettings?.invoke()
        // No overlay labels and no weekly digest counts in this version, so the "Nudges" section (digest counts switch,
        // overlay and opinion labels) has no entry.
        TopicsSection(vm, state)
        AlertsSection(vm, state)
        if (state.mode == PrivacyMode.GLOBAL_PROTECTION) CaptureSection(vm, state, platform)
        PermissionsSection(platform) { page = it.name }
        PrivacySection(vm, state) { page = SettingsPage.PRIVACY_DETAILS.name }
        if (state.mode == PrivacyMode.GLOBAL_PROTECTION) {
            GrantsSection(vm, state)
            WakeAppsSection(vm, state)
        }
        UsageSection(vm, state)
        Section(stringResource(R.string.settings_about_title)) {
            // The model state (StudentRuntime.status via PlatformStatus.model).
            BodyText(stringResource(modelStateLabel(platform.model)))
            // Which edition this APK is: shown only on a full (two-layer) build; a layer-1-only build is not called a "lite edition".
            if (com.cognitivefirewall.android.app.AppEdition.current == com.cognitivefirewall.android.app.AppEdition.FULL) BodyText(stringResource(editionLabel(com.cognitivefirewall.android.app.AppEdition.current)))
            BodyText(stringResource(R.string.about_version, com.cognitivefirewall.android.BuildConfig.VERSION_NAME, com.cognitivefirewall.android.BuildConfig.VERSION_CODE))
            TextButton(onClick = { page = SettingsPage.ABOUT.name }) { Text(stringResource(R.string.about_title)) }
        }
    }
    SettingsDialogs(vm, state)
}

@Composable
@Suppress("UNUSED_PARAMETER")
private fun ModeSection(vm: SettingsViewModel, state: SettingsUiState, experimental: Boolean) {
    Section(stringResource(R.string.settings_mode_section)) {
        NoteText(stringResource(R.string.settings_mode_switch_note))
        // Selected = the mode the user already chose (never a default). Tapping the other one asks first.
        ChoiceGroup {
            ChoiceCard(
                title = stringResource(R.string.mode_global_title),
                lead = stringResource(R.string.mode_global_lead),
                body = stringResource(R.string.mode_global_body),
                selected = state.mode == PrivacyMode.GLOBAL_PROTECTION,
                enabled = state.booted && state.globalAvailable,
                onSelect = { vm.requestMode(SelectableMode.GLOBAL_PROTECTION) },
            ) {
                if (!state.globalAvailable) NoticeCard(stringResource(R.string.global_unavailable))
            }
            ChoiceCard(
                title = stringResource(R.string.mode_private_title),
                lead = stringResource(R.string.mode_private_lead),
                body = stringResource(R.string.mode_private_body),
                selected = state.mode == PrivacyMode.PRIVATE_MANUAL,
                enabled = state.booted,
                onSelect = { vm.requestMode(SelectableMode.PRIVATE_MANUAL) },
            )
        }
        // Re-consent: Global A is chosen but the accepted disclosure is outdated (nothing is read until agreed).
        if (state.mode == PrivacyMode.GLOBAL_PROTECTION && !state.disclosureCurrent && state.globalAvailable) {
            NoticeCard(stringResource(R.string.reconsent_needed_note))
            PrimaryButton(onClick = vm::requestReviewDisclosure, modifier = FullWidth) { Text(stringResource(R.string.action_review_disclosure)) }
        }
    }
}

/** Apps to read (the picker) and the scope. Widening to all apps always asks first. */
@Composable
private fun AppsSection(vm: SettingsViewModel, state: SettingsUiState, onChooseApps: () -> Unit) {
    Section(stringResource(R.string.settings_apps_title)) {
        BodyText(
            if (state.allowedAppCount == 0) stringResource(R.string.settings_apps_none) else stringResource(R.string.settings_apps_count, state.allowedAppCount),
        )
        PrimaryButton(onClick = onChooseApps, modifier = FullWidth) { Text(stringResource(R.string.action_choose_apps)) }
        NoteText(stringResource(R.string.grants_sensitive_default_note))
        HorizontalDivider()
        Text(stringResource(R.string.settings_scope_title), style = MaterialTheme.typography.titleSmall)
        ChoiceGroup {
            ChoiceCard(
                title = stringResource(R.string.scope_selective_title),
                body = stringResource(R.string.settings_selective_desc),
                selected = state.selectiveApps,
                enabled = state.booted,
                onSelect = { vm.setSelectiveApps(true) },
            )
            ChoiceCard(
                title = stringResource(R.string.scope_all_apps_title),
                body = stringResource(R.string.scope_all_apps_body),
                selected = !state.selectiveApps,
                enabled = state.booted,
                onSelect = { vm.setSelectiveApps(false) },
            )
        }
        if (!state.selectiveApps) NoteText(stringResource(R.string.grants_selective_off_note))
    }
}

/**
 * Each delivery form is user-selectable; the digest stays on this device. Nudge threshold default 75 on factual and mixed
 * claims; the note says the default balances catching more claims against occasional false
 * prompts and that raising it shows fewer prompts.
 */
@Composable
private fun NudgesSection(vm: SettingsViewModel, state: SettingsUiState) {
    val p = state.nudgePreferences
    Section(stringResource(R.string.settings_nudges_title)) {
        // "Instant nudges" and "Pop-up nudges" are covered by the pop-up modes (ReminderSettingsSection).
        SwitchRow(stringResource(R.string.settings_reading_digest), stringResource(R.string.settings_reading_digest_desc), p.readingDigest, onChange = vm::setReadingDigest)
        state.digestSummary?.let { d ->
            NoteText(stringResource(R.string.settings_digest_summary, d.itemsAnalyzed.toInt(), d.nudges.toInt(), d.opinionLabels.toInt(), d.scamAlerts.toInt()))
        }
        SwitchRow(stringResource(R.string.settings_overlay_labels), stringResource(R.string.settings_overlay_labels_desc), p.overlayLabels, onChange = vm::setOverlayLabels)
        // Opinion / satire / quotation chips can be switched off separately (overlay surface only).
        SwitchRow(stringResource(R.string.settings_opinion_labels), stringResource(R.string.settings_opinion_labels_desc), p.opinionLabels, enabled = p.overlayLabels, onChange = vm::setOpinionLabels)
        // No evidence-gap threshold slider (the law path has no score); the stored value is untouched.
    }
}

/** Which topics get nudges, labels and digest entries (saved at once, on this device only). */
@Composable
private fun TopicsSection(vm: SettingsViewModel, state: SettingsUiState) {
    Section(stringResource(R.string.topics_title)) {
        NoteText(stringResource(R.string.topics_intro))
        TopicsEditor(state.nudgePreferences.enabledTopics, onToggle = vm::setTopicEnabled, onPreset = vm::applyTopicPreset)
    }
}

/** The Home "Choose topics" page: the same editor as Settings, full screen. */
@Composable
fun TopicsPage(vm: SettingsViewModel, state: SettingsUiState, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenTitle(stringResource(R.string.topics_title))
        BodyText(stringResource(R.string.topics_intro))
        Section(null) { TopicsEditor(state.nudgePreferences.enabledTopics, onToggle = vm::setTopicEnabled, onPreset = vm::applyTopicPreset) }
        NoteText(stringResource(R.string.topics_step_note))
        SecondaryButton(onClick = onBack, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
    }
}

private const val CAPTIONS_API = 33

/** Scam warnings: their own switch and threshold (default 80, precision first), separate from nudges. */
@Composable
private fun AlertsSection(vm: SettingsViewModel, state: SettingsUiState) {
    Section(stringResource(R.string.settings_scanning_section)) {
        SwitchRow(stringResource(R.string.settings_alerts), stringResource(R.string.settings_alerts_desc), state.automaticAlerts, onChange = vm::setAutomaticAlerts)
        // No scam threshold slider; the stored value (default 80) is untouched.
    }
}

/** How the reading companion runs: always-on, Auto Scan, window screenshots, live captions, capture method. */
@Composable
private fun CaptureSection(vm: SettingsViewModel, state: SettingsUiState, platform: PlatformStatus) {
    val f = state.captureFeatures
    val a11yOn = platform.accessibilityEnabledInSettings || platform.accessibilityConnected
    Section(stringResource(R.string.settings_capture_title)) {
        SwitchRow(
            title = stringResource(R.string.settings_always_on),
            description = stringResource(R.string.settings_always_on_desc),
            checked = state.alwaysOn,
            onChange = vm::setAlwaysOn,
        )
        SwitchRow(stringResource(R.string.settings_auto_scan), stringResource(R.string.settings_auto_scan_desc), state.autoScan, onChange = vm::setAutoScan)
        NoteText(stringResource(R.string.settings_auto_pause_note))
        HorizontalDivider()
        SwitchRow(
            title = stringResource(R.string.settings_window_shots),
            description = stringResource(R.string.settings_window_shots_desc),
            checked = f.windowScreenshots,
            enabled = WindowShotPlanner.supported(state.sdkInt),
            onChange = vm::setWindowScreenshots,
        )
        // API 30-33 (display crop) is off by policy (WindowShotPlanner.DISPLAY_CROP_DEFAULT): "Needs Android 14".
        if (state.sdkInt > 0 && !WindowShotPlanner.supported(state.sdkInt)) NoteText(stringResource(R.string.settings_window_shots_unsupported))
        SwitchRow(
            title = stringResource(R.string.settings_video_subtitles),
            description = stringResource(R.string.settings_video_subtitles_desc),
            checked = f.videoSubtitles,
            enabled = WindowShotPlanner.supported(state.sdkInt),
            onChange = vm::setVideoSubtitles,
        )
        SwitchRow(
            title = stringResource(R.string.settings_live_captions),
            description = stringResource(R.string.settings_live_captions_desc),
            checked = f.liveCaptions,
            enabled = state.sdkInt >= CAPTIONS_API,
            onChange = vm::setLiveCaptions,
        )
        if (state.sdkInt in 1 until CAPTIONS_API) NoteText(stringResource(R.string.settings_live_captions_unsupported))
        HorizontalDivider()
        Text(stringResource(R.string.settings_method_title), style = MaterialTheme.typography.titleSmall)
        NoteText(stringResource(R.string.settings_capture_note))
        ChoiceGroup {
            ChoiceCard(
                title = stringResource(R.string.method_reading_title),
                body = stringResource(R.string.method_reading_body),
                selected = f.method == CaptureMethod.READING_COMPANION,
                enabled = true,
                onSelect = { vm.setCaptureMethod(CaptureMethod.READING_COMPANION) },
            )
            ChoiceCard(
                title = stringResource(R.string.method_recording_title),
                body = stringResource(R.string.method_recording_body),
                selected = f.method == CaptureMethod.SCREEN_RECORDING,
                enabled = !state.selectiveApps && !a11yOn,
                onSelect = { vm.setCaptureMethod(CaptureMethod.SCREEN_RECORDING) },
            ) {
                if (state.selectiveApps) NoteText(stringResource(R.string.start_blocked_recording_selective))
                if (a11yOn) NoteText(stringResource(R.string.start_blocked_recording_a11y_on))
                NoteText(stringResource(R.string.method_recording_tile_note))
            }
        }
    }
}

/** Developer fallback: stored decisions by package name. The picker is the normal way to choose apps. */
@Composable
private fun GrantsSection(vm: SettingsViewModel, state: SettingsUiState) {
    var pkg by remember { mutableStateOf("") }
    Section(stringResource(R.string.settings_grants_advanced_title)) {
        NoteText(stringResource(R.string.settings_grants_advanced_note))
        if (state.grants.isEmpty()) NoteText(stringResource(R.string.grants_empty))
        state.grants.forEach { row ->
            HorizontalDivider()
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(row.appId, style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(grantStatusLabel(row.effective)), style = MaterialTheme.typography.bodyMedium)
                if (!row.scanned) NoteText(stringResource(R.string.app_not_approved))
                if (row.sensitiveByDefault) NoteText(stringResource(R.string.grant_sensitive_tag))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!row.scanned) TextButton(onClick = { vm.allowApp(row.appId) }, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_allow)) }
                    else TextButton(onClick = { vm.denyApp(row.appId) }, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_deny)) }
                    TextButton(onClick = { vm.resetApp(row.appId) }, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_reset)) }
                }
            }
        }
        HorizontalDivider()
        OutlinedTextField(
            value = pkg,
            onValueChange = { pkg = it.take(256) },
            label = { Text(stringResource(R.string.grants_add_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        SecondaryButton(
            onClick = {
                vm.allowApp(pkg)
                pkg = ""
            },
            enabled = pkg.isNotBlank(),
            modifier = FullWidth,
        ) { Text(stringResource(R.string.grants_add_allow)) }
    }
}

@Composable
private fun WakeAppsSection(vm: SettingsViewModel, state: SettingsUiState) {
    var pkg by remember { mutableStateOf("") }
    Section(stringResource(R.string.settings_wake_title)) {
        NoteText(stringResource(R.string.settings_wake_desc))
        // Disclosure of the accessibility use for wake apps (also in Settings › Permissions › Accessibility).
        NoteText(stringResource(R.string.settings_wake_a11y_note))
        if (state.wakeApps.isEmpty()) NoteText(stringResource(R.string.wake_empty))
        state.wakeApps.forEach { p ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(p, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { vm.removeWakeApp(p) }, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_remove)) }
            }
        }
        OutlinedTextField(
            value = pkg,
            onValueChange = { pkg = it.take(256) },
            label = { Text(stringResource(R.string.wake_add_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        SecondaryButton(
            onClick = {
                vm.addWakeApp(pkg)
                pkg = ""
            },
            enabled = pkg.isNotBlank(),
            modifier = FullWidth,
        ) { Text(stringResource(R.string.action_add)) }
    }
}

@Composable
private fun PermissionsSection(platform: PlatformStatus, open: (SettingsPage) -> Unit) {
    Section(stringResource(R.string.settings_permissions_title)) {
        PermissionRow(
            name = stringResource(R.string.perm_notifications),
            status = stringResource(if (platform.notificationsGranted) R.string.perm_status_granted else R.string.perm_status_not_granted),
        ) { open(SettingsPage.GUIDE_NOTIFICATIONS) }
        PermissionRow(
            name = stringResource(R.string.perm_accessibility),
            status = stringResource(accessibilityStatusLabel(platform)),
        ) { open(SettingsPage.GUIDE_ACCESSIBILITY) }
        if (platform.showRestrictedSettingsHelp) NoteText(stringResource(R.string.guide_restricted_title))
        PermissionRow(
            name = stringResource(R.string.perm_usage_access),
            status = stringResource(R.string.perm_status_not_used),
        ) { open(SettingsPage.GUIDE_USAGE_ACCESS) }
    }
}

@Composable
private fun PermissionRow(name: String, status: String, onReview: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            NoteText(status)
        }
        TextButton(
            onClick = onReview,
            modifier = Modifier
                .heightIn(min = MinTouch)
                .spokenAs(stringResource(R.string.cd_review_permission, name)),
        ) { Text(stringResource(R.string.action_review_permission)) }
    }
}

@Composable
private fun PrivacySection(vm: SettingsViewModel, state: SettingsUiState, openDetails: () -> Unit) {
    Section(stringResource(R.string.settings_privacy_title)) {
        SecondaryButton(onClick = openDetails, modifier = FullWidth) { Text(stringResource(R.string.action_privacy_details)) }
        if (state.mode == PrivacyMode.GLOBAL_PROTECTION || state.disclosureCurrent) {
            SecondaryButton(onClick = vm::requestRevokeConsent, modifier = FullWidth) { Text(stringResource(R.string.action_revoke_consent)) }
        }
        SecondaryButton(onClick = vm::requestDeleteHistory, modifier = FullWidth) { Text(stringResource(R.string.action_delete_history)) }
        // No separate digest-count delete ("Delete all local data" clears those counts).
        SecondaryButton(onClick = vm::requestDeleteAllData, modifier = FullWidth) { Text(stringResource(R.string.action_delete_all_data)) }
        NoteText(stringResource(R.string.settings_history_note))
    }
}

@Composable
private fun UsageSection(vm: SettingsViewModel, state: SettingsUiState) {
    val u = state.usage
    Section(stringResource(R.string.settings_usage_title)) {
        BodyText(stringResource(R.string.usage_history_rows, u.historyRows))
        BodyText(stringResource(R.string.usage_manual, u.manualRequested.toInt()))
        BodyText(stringResource(R.string.usage_auto_observations, u.automaticObservations.toInt()))
        NoteText(stringResource(R.string.usage_note))
        TextButton(onClick = vm::refreshUsage, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_refresh)) }
    }
}

@Composable
private fun SettingsDialogs(vm: SettingsViewModel, state: SettingsUiState) {
    when (val d = state.dialog) {
        is SettingsDialog.ConfirmSwitchToPrivate -> ConfirmDialog(
            title = stringResource(R.string.dialog_switch_private_title),
            body = stringResource(if (d.sessionLive) R.string.dialog_switch_private_live else R.string.dialog_switch_private_idle),
            confirmLabel = stringResource(R.string.action_switch),
            onConfirm = vm::confirmSwitchToPrivate,
            onDismiss = vm::dismissDialog,
        )
        is SettingsDialog.ConfirmSelectiveApps -> ConfirmDialog(
            title = stringResource(R.string.dialog_scope_title),
            body = stringResource(R.string.dialog_scope_body),
            confirmLabel = stringResource(R.string.action_switch),
            onConfirm = vm::confirmSelectiveApps,
            onDismiss = vm::dismissDialog,
        )
        is SettingsDialog.ConfirmAllAppsScope -> ConfirmDialog(
            title = stringResource(R.string.dialog_all_apps_title),
            body = stringResource(R.string.dialog_all_apps_body) +
                (if (d.sessionLive) "\n\n" + stringResource(R.string.dialog_scope_body) else ""),
            confirmLabel = stringResource(R.string.action_agree),
            onConfirm = vm::agreeAllAppsScope,
            onDismiss = vm::dismissDialog,
            consent = true,
        )
        SettingsDialog.ConfirmVideoSubtitles -> ConfirmDialog(
            title = stringResource(R.string.settings_video_subtitles),
            body = stringResource(R.string.disclosure_video_subtitles_body),
            confirmLabel = stringResource(R.string.action_agree),
            onConfirm = vm::agreeVideoSubtitles,
            onDismiss = vm::dismissDialog,
            consent = true,
        )
        SettingsDialog.ConfirmLiveCaptions -> ConfirmDialog(
            title = stringResource(R.string.dialog_live_captions_title),
            body = stringResource(R.string.dialog_live_captions_body),
            confirmLabel = stringResource(R.string.action_agree),
            onConfirm = vm::agreeLiveCaptions,
            onDismiss = vm::dismissDialog,
            consent = true,
        )
        is SettingsDialog.ConfirmSensitiveAllow -> ConfirmDialog(
            title = stringResource(R.string.sensitive_confirm_title),
            body = d.appId + "\n\n" + stringResource(R.string.sensitive_confirm_body),
            confirmLabel = stringResource(R.string.sensitive_confirm_allow),
            onConfirm = vm::confirmSensitiveAllow,
            onDismiss = vm::dismissDialog,
            consent = true,
        )
        SettingsDialog.ConfirmOverlayLabels -> ConfirmDialog(
            title = stringResource(R.string.dialog_overlay_title),
            body = stringResource(R.string.dialog_overlay_body),
            confirmLabel = stringResource(R.string.action_agree),
            onConfirm = vm::agreeOverlayLabels,
            onDismiss = vm::dismissDialog,
            consent = true,
        )
        SettingsDialog.ConfirmDeleteDigest -> ConfirmDialog(
            title = stringResource(R.string.settings_delete_digest),
            body = stringResource(R.string.digest_delete_body),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = vm::confirmDeleteDigest,
            onDismiss = vm::dismissDialog,
        )
        SettingsDialog.ConfirmDeleteHistory -> ConfirmDialog(
            title = stringResource(R.string.dialog_delete_history_title),
            body = stringResource(R.string.dialog_delete_history_body),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = vm::confirmDeleteHistory,
            onDismiss = vm::dismissDialog,
        )
        SettingsDialog.ConfirmDeleteAllData -> ConfirmDialog(
            title = stringResource(R.string.dialog_delete_all_title),
            body = stringResource(R.string.dialog_delete_all_body),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = vm::confirmDeleteAllData,
            onDismiss = vm::dismissDialog,
        )
        is SettingsDialog.ConfirmRevokeConsent -> ConfirmDialog(
            title = stringResource(R.string.dialog_revoke_title),
            body = stringResource(if (d.sessionLive) R.string.dialog_revoke_body_live else R.string.dialog_revoke_body_idle),
            confirmLabel = stringResource(R.string.action_revoke),
            onConfirm = vm::confirmRevokeConsent,
            onDismiss = vm::dismissDialog,
        )
        null -> Unit
    }
}

/**
 * When the "Unbubble: On" strip appears above this screen while it is scrolled to the end, the viewport gets shorter but
 * Compose keeps the scroll offset, so the last section would sit half under the tab bar. A screen that was at its end stays
 * at its end when the viewport shrinks; a user's own scroll is never moved.
 */
@Composable
private fun KeepEndInView(scroll: androidx.compose.foundation.ScrollState) {
    androidx.compose.runtime.LaunchedEffect(scroll) {
        var lastMax = scroll.maxValue
        var atEnd = scroll.value >= lastMax
        androidx.compose.runtime.snapshotFlow { scroll.value to scroll.maxValue }.collect { (value, max) ->
            if (max != Int.MAX_VALUE && lastMax != Int.MAX_VALUE && max > lastMax && atEnd && value < max) scroll.scrollTo(max)
            atEnd = scroll.value >= max
            lastMax = max
        }
    }
}

/** The Settings line for the on-device model state. */
internal fun modelStateLabel(state: com.cognitivefirewall.android.ui.model.ModelState): Int = when (state) {
    com.cognitivefirewall.android.ui.model.ModelState.NOT_READY -> R.string.settings_model_not_ready
    com.cognitivefirewall.android.ui.model.ModelState.LAYER1_ONLY -> R.string.settings_model_layer1
    com.cognitivefirewall.android.ui.model.ModelState.TWO_LAYERS -> R.string.settings_model_two_layers
}

/** The Settings › About / About page line naming this APK's edition. Never a warning. */
internal fun editionLabel(edition: com.cognitivefirewall.android.app.AppEdition): Int = when (edition) {
    com.cognitivefirewall.android.app.AppEdition.FULL -> R.string.about_edition_full
    com.cognitivefirewall.android.app.AppEdition.LITE -> R.string.about_edition_lite
}

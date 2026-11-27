package com.cognitivefirewall.android.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cognitivefirewall.android.app.CaptureFeatures
import com.cognitivefirewall.android.app.CaptureFeaturesPort
import com.cognitivefirewall.android.app.CaptureMethod
import com.cognitivefirewall.android.app.ProtectionUiState
import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.gating.GrantAction
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.core.gating.GrantActionResult
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.SelectiveAppsConfig
import com.cognitivefirewall.android.core.gating.AppSensitivityTier
import com.cognitivefirewall.android.core.gating.classifyAppSensitivity
import com.cognitivefirewall.android.core.gating.isUngrantable
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName
import com.cognitivefirewall.android.core.gating.lookupGrant
import com.cognitivefirewall.android.core.gating.resolveGrantStatus
import com.cognitivefirewall.android.core.session.hasCurrentDisclosure
import com.cognitivefirewall.android.core.session.isLiveState
import com.cognitivefirewall.android.data.GrantStore
import com.cognitivefirewall.android.data.HistoryStore
import com.cognitivefirewall.android.ui.model.ProtectionPort
import com.cognitivefirewall.android.ui.model.WakeAppsPort
import com.cognitivefirewall.android.ui.onboarding.OnboardingViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One Selective Apps row: the stored decision and what the gate would actually do now. */
data class GrantRowUi(
    val appId: String,
    val stored: AppGrantStatus,
    /** resolveGrantStatus now: only ALLOWED is ever scanned. */
    val effective: AppGrantStatus,
    /** Banking/payments/messaging/password-manager class: excluded unless confirmed. */
    val sensitiveByDefault: Boolean,
) {
    val scanned: Boolean get() = effective == AppGrantStatus.ALLOWED
}

sealed interface SettingsDialog {
    data class ConfirmSwitchToPrivate(val sessionLive: Boolean) : SettingsDialog

    /** Only when a session is live: changing the scope ends it. */
    data class ConfirmSelectiveApps(val enable: Boolean) : SettingsDialog

    /**
     * Widening to All apps except sensitive is an explicit opt-in: a disclosure with an
     * affirmative "Agree" first, always (and it ends a live session).
     */
    data class ConfirmAllAppsScope(val sessionLive: Boolean) : SettingsDialog

    data object ConfirmVideoSubtitles : SettingsDialog

    /** Allowing a sensitive app always needs this extra confirmation. */
    data class ConfirmSensitiveAllow(val appId: String) : SettingsDialog

    data object ConfirmDeleteHistory : SettingsDialog

    /** Privacy › Delete all local data: history rows and the reading digest (settings and consent stay). */
    data object ConfirmDeleteAllData : SettingsDialog

    data class ConfirmRevokeConsent(val sessionLive: Boolean) : SettingsDialog
}

enum class SettingsMessage {
    RECORDING_NEEDS_ALL_APPS,

    /** Screen recording mode is offered only while the accessibility service is off (reboot risk). */
    RECORDING_NEEDS_SERVICE_OFF,
    ALL_DATA_DELETED,

    /** Choosing Selective Apps switched the capture method back to the reading companion. */
    METHOD_RESET_TO_READING,
    HISTORY_DELETED,
    INVALID_PACKAGE,
    NEVER_SCAN_PACKAGE,

    /** A BLOCKED-tier app (banking, payments, brokerage/crypto, passwords, 2FA) can never be allowed. */
    APP_NOT_SELECTABLE,
    GRANTS_NOT_LOADED,
    GRANT_REFUSED,
    GLOBAL_UNAVAILABLE,
    GLOBAL_NOT_ACCEPTED,
}

data class SettingsUiState(
    val booted: Boolean,
    val mode: PrivacyMode,
    val globalAvailable: Boolean,
    val disclosureCurrent: Boolean,
    val selectiveApps: Boolean,
    val sessionLive: Boolean,
    val autoScan: Boolean,
    val automaticAlerts: Boolean,
    val grants: List<GrantRowUi>,
    val grantsLoaded: Boolean,
    val wakeApps: List<String>,
    val captureFeatures: CaptureFeatures,
    /** Build.VERSION.SDK_INT (window screenshots need 30+). */
    val sdkInt: Int,
    val dialog: SettingsDialog?,
    val showGlobalDisclosure: Boolean,
    val message: SettingsMessage?,
    /** Always-on reading companion. */
    val alwaysOn: Boolean = false,
) {
    /** Apps the gate reads now (effective ALLOWED) among the stored decisions. */
    val allowedAppCount: Int get() = grants.count { it.scanned }
}

private data class Local(
    val dialog: SettingsDialog? = null,
    val showGlobalDisclosure: Boolean = false,
    val message: SettingsMessage? = null,
)

/**
 * Settings. Mode switches always confirm (A→B: "switching stops the session") or go through the
 * affirmative disclosure (B→A). Allowing a sensitive app needs a dialog.
 */
class SettingsViewModel(
    private val protection: ProtectionPort,
    private val grantStore: GrantStore,
    private val wakeAppsPort: WakeAppsPort,
    private val history: HistoryStore,
    private val captureFeatures: CaptureFeaturesPort,
    private val selectiveConfig: () -> SelectiveAppsConfig,
    private val sdkInt: () -> Int,
    private val nowMs: () -> Long,
    scope: CoroutineScope,
    /** Our (Unbubble) accessibility service is enabled or connected (recording mode is then not offered). */
    private val accessibilityOn: () -> Boolean = { false },
    /**
     * Removes the posted nudges and scam alerts (ProtectionNotifications.cancelReadingNotifications), so
     * no copy of a deleted excerpt stays in the shade or on the lock screen after a delete.
     */
    private val cancelReadingNotifications: () -> Unit = {},
    /** "Delete local history" also empties the reminder record. */
    private val clearReminderRecord: () -> Unit = {},
    /**
     * "Delete all local data" in one call (AppGraph.deleteAllLocalData / app LocalDataEraser: held and posted
     * notifications, the reminder record, the reading flow's memory, video results, history rows and excerpts, the digest).
     */
    private val deleteAllLocalData: () -> Unit = {},
) : ViewModel(scope) {
    private val local = MutableStateFlow(Local())

    private data class Stores(val grants: GrantMap, val loaded: Boolean, val wake: Set<String>, val features: CaptureFeatures)

    private val stores = combine(grantStore.grants, grantStore.loaded, wakeAppsPort.wakeApps, captureFeatures.features, ::Stores)

    val state: StateFlow<SettingsUiState> = combine(protection.state, stores, local, ::compose)
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            compose(
                protection.state.value,
                Stores(grantStore.grants.value, grantStore.loaded.value, wakeAppsPort.wakeApps.value, captureFeatures.features.value),
                local.value,
            ),
        )

    private fun compose(ui: ProtectionUiState, st: Stores, l: Local): SettingsUiState {
        val s = ui.snapshot
        val config = selectiveConfig()
        val now = nowMs()
        val rows = st.grants.keys.sorted().map { appId ->
            GrantRowUi(
                appId = appId,
                stored = st.grants.getValue(appId).status,
                effective = resolveGrantStatus(appId, st.grants, now, config).status,
                sensitiveByDefault = classifyAppSensitivity(appId, config).tier != AppSensitivityTier.NORMAL,
            )
        }
        return SettingsUiState(
            booted = ui.booted,
            mode = s.mode,
            globalAvailable = s.globalCapability != GlobalCaptureCapability.UNSUPPORTED,
            disclosureCurrent = hasCurrentDisclosure(s),
            selectiveApps = s.selectiveApps,
            sessionLive = isLiveState(s.session.state),
            autoScan = s.settings.autoScan,
            automaticAlerts = s.settings.automaticAlerts,
            grants = rows,
            grantsLoaded = st.loaded,
            wakeApps = st.wake.sorted(),
            captureFeatures = st.features,
            sdkInt = sdkInt(),
            dialog = l.dialog,
            showGlobalDisclosure = l.showGlobalDisclosure,
            message = l.message,
            alwaysOn = s.settings.alwaysOn,
        )
    }

    private val snapshot get() = protection.state.value.snapshot

    private fun live(): Boolean = isLiveState(snapshot.session.state)

    private fun note(m: SettingsMessage?) = local.update { it.copy(message = m) }

    fun dismissMessage() = note(null)

    fun dismissDialog() {
        local.update { it.copy(dialog = null) }
    }

    // -- Protection Mode (A/B) ---------------------------------------------------------------------

    /** Selecting a mode never switches immediately: it confirms (A→B) or shows the disclosure (B→A). */
    fun requestMode(target: SelectableMode) {
        if (snapshot.mode == target.privacyMode) {
            // Global A whose accepted disclosure is outdated (CONSENT_POLICY_VERSION bumped): this is the re-consent path.
            if (target == SelectableMode.GLOBAL_PROTECTION) requestReviewDisclosure()
            return
        }
        when (target) {
            SelectableMode.PRIVATE_MANUAL -> local.update { it.copy(dialog = SettingsDialog.ConfirmSwitchToPrivate(live())) }
            SelectableMode.GLOBAL_PROTECTION ->
                if (snapshot.globalCapability == GlobalCaptureCapability.UNSUPPORTED) {
                    note(SettingsMessage.GLOBAL_UNAVAILABLE)
                } else {
                    local.update { it.copy(showGlobalDisclosure = true) }
                }
        }
    }

    /** Confirmed A→B: MODE_SELECTED(private_manual) — the reducer stops capture and discards the queue. */
    fun confirmSwitchToPrivate() {
        if (local.value.dialog !is SettingsDialog.ConfirmSwitchToPrivate) return
        local.update { it.copy(dialog = null) }
        protection.dispatch(ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL))
    }

    /**
     * Re-consent (if only the disclosure version changed, one notification asks for re-consent): with Global A selected
     * but an OUTDATED accepted disclosure, the mode switch returns early and onboarding is finished, so this is the way to
     * show the new disclosure. Opened from that notification, Home and Settings; "I understand and agree" dispatches
     * DISCLOSURE_ACCEPTED (current version) only. Nothing starts from it: the user then taps Start (the reducer starts
     * nothing on re-consent).
     */
    fun requestReviewDisclosure() {
        if (!protection.state.value.booted) {
            // Opened from the notification into a cold-started process: decide once the persisted state is restored.
            viewModelScope.launch {
                protection.state.first { it.booted }
                requestReviewDisclosure()
            }
            return
        }
        val s = snapshot
        if (s.mode != PrivacyMode.GLOBAL_PROTECTION || hasCurrentDisclosure(s)) return
        if (s.globalCapability == GlobalCaptureCapability.UNSUPPORTED) return note(SettingsMessage.GLOBAL_UNAVAILABLE)
        local.update { it.copy(dialog = null, showGlobalDisclosure = true) }
    }

    /** "I understand and agree" on the disclosure opened from Settings. */
    fun agreeGlobalDisclosure() {
        if (!local.value.showGlobalDisclosure) return
        local.update { it.copy(showGlobalDisclosure = false) }
        if (!OnboardingViewModel.acceptGlobalDisclosure(protection)) note(SettingsMessage.GLOBAL_NOT_ACCEPTED)
    }

    fun declineGlobalDisclosure() {
        local.update { it.copy(showGlobalDisclosure = false) }
    }

    // -- Selective Apps scope ----------------------------------------------------------------------

    /**
     * Scope: Selective Apps (true) narrows and only confirms when it ends a live session; All apps except
     * sensitive (false) widens and therefore ALWAYS goes through its disclosure + "Agree" first.
     */
    fun setSelectiveApps(enable: Boolean) {
        val s = snapshot
        if (s.mode != PrivacyMode.GLOBAL_PROTECTION || s.selectiveApps == enable) return
        when {
            !enable -> local.update { it.copy(dialog = SettingsDialog.ConfirmAllAppsScope(live())) }
            live() -> local.update { it.copy(dialog = SettingsDialog.ConfirmSelectiveApps(true)) }
            else -> applySelective(true)
        }
    }

    fun confirmSelectiveApps() {
        val d = local.value.dialog as? SettingsDialog.ConfirmSelectiveApps ?: return
        local.update { it.copy(dialog = null) }
        applySelective(d.enable)
    }

    /** "Agree" on the All-apps-except-sensitive disclosure. */
    fun agreeAllAppsScope() {
        if (local.value.dialog !is SettingsDialog.ConfirmAllAppsScope) return
        local.update { it.copy(dialog = null) }
        applySelective(false)
    }

    private fun applySelective(enable: Boolean) {
        protection.dispatch(ProtectionEvent.SelectiveAppsSet(enable))
        // Recording mode cannot honour an allowlist: choosing Selective Apps returns Start to the reading companion.
        val f = captureFeatures.features.value
        if (enable && protection.state.value.snapshot.selectiveApps && f.method == CaptureMethod.SCREEN_RECORDING) {
            viewModelScope.launch { captureFeatures.set(f.copy(method = CaptureMethod.READING_COMPANION)) }
            note(SettingsMessage.METHOD_RESET_TO_READING)
        }
    }

    // -- Capture method, window screenshots, video text --------------------------------------------

    /** Applies at the next Start (a live session keeps its own authorization). Recording needs All apps. */
    fun setCaptureMethod(method: CaptureMethod) {
        val f = captureFeatures.features.value
        if (f.method == method) return
        if (method == CaptureMethod.SCREEN_RECORDING && snapshot.selectiveApps) return note(SettingsMessage.RECORDING_NEEDS_ALL_APPS)
        if (method == CaptureMethod.SCREEN_RECORDING && safe { accessibilityOn() }) return note(SettingsMessage.RECORDING_NEEDS_SERVICE_OFF)
        viewModelScope.launch { captureFeatures.set(f.copy(method = method)) }
    }

    /** Covered by the Global Protection disclosure; on by default with the reading companion. */
    fun setWindowScreenshots(enabled: Boolean) {
        val f = captureFeatures.features.value
        if (f.windowScreenshots == enabled) return
        viewModelScope.launch { captureFeatures.set(f.copy(windowScreenshots = enabled)) }
    }

    fun setVideoSubtitles(enabled: Boolean) {
        if (enabled) local.update { it.copy(dialog = SettingsDialog.ConfirmVideoSubtitles) }
        else viewModelScope.launch { captureFeatures.set(captureFeatures.features.value.copy(videoSubtitles = false)) }
    }

    fun agreeVideoSubtitles() {
        if (local.value.dialog != SettingsDialog.ConfirmVideoSubtitles) return
        local.update { it.copy(dialog = null) }
        viewModelScope.launch { captureFeatures.set(captureFeatures.features.value.copy(
            videoSubtitles = true, videoConsentVersion = com.cognitivefirewall.android.app.VIDEO_SUBTITLE_CONSENT_VERSION)) }
    }

    // -- Always-on ------------------------------------------------------------------------------------

    /** ALWAYS_ON_SET (the reducer refuses it outside Global A); never starts or ends a session by itself. */
    fun setAlwaysOn(enabled: Boolean) {
        if (snapshot.settings.alwaysOn != enabled) protection.dispatch(ProtectionEvent.AlwaysOnSet(enabled))
    }

    private inline fun safe(block: () -> Boolean): Boolean = try {
        block()
    } catch (_: RuntimeException) {
        true // unknown: fail closed (recording mode not offered)
    }

    private inline fun safeRun(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) {
        }
    }

    // -- Auto Scan / Automatic Alerts --------------------------------------------------------------

    fun setAutoScan(enabled: Boolean) {
        protection.dispatch(ProtectionEvent.AutoScanSet(enabled))
    }

    fun setAutomaticAlerts(enabled: Boolean) {
        protection.dispatch(ProtectionEvent.AutomaticAlertsSet(enabled))
    }

    // -- Selective Apps grants ---------------------------------------------------------------------

    /** BLOCKED-tier apps are not selectable (no confirmation can enable them). */
    private fun notSelectable(appId: String): Boolean = classifyAppSensitivity(appId, selectiveConfig()).tier == AppSensitivityTier.BLOCKED

    /** WARN-tier apps (messengers, SMS, email, user-listed) and stored-sensitive rows need the confirmation sheet. */
    private fun needsSensitiveConfirm(appId: String): Boolean =
        classifyAppSensitivity(appId, selectiveConfig()).tier == AppSensitivityTier.WARN ||
            lookupGrant(grantStore.grants.value, appId)?.status == AppGrantStatus.SENSITIVE

    /**
     * Allow scanning visible text in one app. WARN-tier apps open the confirmation dialog instead; BLOCKED-tier
     * apps are refused with an explanation.
     */
    fun allowApp(appId: String) {
        val id = appId.trim()
        if (!isWellFormedPackageName(id)) return note(SettingsMessage.INVALID_PACKAGE)
        if (isUngrantable(id, selectiveConfig())) return note(SettingsMessage.NEVER_SCAN_PACKAGE)
        if (notSelectable(id)) return note(SettingsMessage.APP_NOT_SELECTABLE)
        if (needsSensitiveConfirm(id)) {
            local.update { it.copy(dialog = SettingsDialog.ConfirmSensitiveAllow(id)) }
            return
        }
        apply(GrantActionRequest(id, GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION))
    }

    /** Opened from a one-time notification token (MainActivity) or from the list. Display only. */
    fun requestSensitiveConfirm(appId: String) {
        if (!isWellFormedPackageName(appId) || isUngrantable(appId, selectiveConfig())) return
        if (notSelectable(appId)) return note(SettingsMessage.APP_NOT_SELECTABLE)
        local.update { it.copy(dialog = SettingsDialog.ConfirmSensitiveAllow(appId)) }
    }

    /** "Allow Anyway" in the sensitive-app dialog: the only path that sets confirmSensitive. */
    fun confirmSensitiveAllow() {
        val d = local.value.dialog as? SettingsDialog.ConfirmSensitiveAllow ?: return
        local.update { it.copy(dialog = null) }
        apply(GrantActionRequest(d.appId, GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION, confirmSensitive = true))
    }

    fun denyApp(appId: String) = apply(GrantActionRequest(appId, GrantAction.DENY, AppGrantSource.EXPLICIT_USER_ACTION))

    fun resetApp(appId: String) = apply(GrantActionRequest(appId, GrantAction.RESET, AppGrantSource.EXPLICIT_USER_ACTION))

    private fun apply(request: GrantActionRequest) {
        when (grantStore.applyAction(request, IsoTime.formatMillis(nowMs()))) {
            null -> note(SettingsMessage.GRANTS_NOT_LOADED)
            is GrantActionResult.Err -> note(SettingsMessage.GRANT_REFUSED)
            is GrantActionResult.Ok -> Unit
        }
    }

    // -- Wake apps ---------------------------------------------------------------------------------

    fun addWakeApp(packageName: String) {
        val id = packageName.trim()
        viewModelScope.launch { if (!wakeAppsPort.setWakeApp(id, true)) note(SettingsMessage.INVALID_PACKAGE) }
    }

    fun removeWakeApp(packageName: String) {
        viewModelScope.launch { wakeAppsPort.setWakeApp(packageName, false) }
    }

    // -- Privacy -----------------------------------------------------------------------------------

    fun requestRevokeConsent() {
        if (snapshot.disclosureAcceptedVersion == null) return
        local.update { it.copy(dialog = SettingsDialog.ConfirmRevokeConsent(live())) }
    }

    fun confirmRevokeConsent() {
        if (local.value.dialog !is SettingsDialog.ConfirmRevokeConsent) return
        local.update { it.copy(dialog = null) }
        protection.dispatch(ProtectionEvent.DisclosureRevoked)
        // Video text was agreed to separately; revoking Global A consent turns it off too.
        val f = captureFeatures.features.value
        viewModelScope.launch { captureFeatures.set(f.copy(videoSubtitles = false, videoConsentVersion = 0)) }
    }

    fun requestDeleteAllData() {
        local.update { it.copy(dialog = SettingsDialog.ConfirmDeleteAllData) }
    }

    /** Everything local (one call, [deleteAllLocalData]); settings, consent and app choices stay. */
    fun confirmDeleteAllData() {
        if (local.value.dialog != SettingsDialog.ConfirmDeleteAllData) return
        safeRun { deleteAllLocalData() }
        local.update { it.copy(dialog = null, message = SettingsMessage.ALL_DATA_DELETED) }
    }

    fun requestDeleteHistory() {
        local.update { it.copy(dialog = SettingsDialog.ConfirmDeleteHistory) }
    }

    fun confirmDeleteHistory() {
        if (local.value.dialog != SettingsDialog.ConfirmDeleteHistory) return
        safeRun { clearReminderRecord() }
        history.clear()
        safeRun { cancelReadingNotifications() }
        local.update { it.copy(dialog = null, message = SettingsMessage.HISTORY_DELETED) }
    }

}

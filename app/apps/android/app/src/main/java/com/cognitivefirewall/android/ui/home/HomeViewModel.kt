package com.cognitivefirewall.android.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cognitivefirewall.android.app.CaptureFeatures
import com.cognitivefirewall.android.app.CaptureMethod
import com.cognitivefirewall.android.app.ProtectionUiState
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.session.isLiveState
import com.cognitivefirewall.android.ui.model.AnalysisStatus
import com.cognitivefirewall.android.ui.model.PlatformStatus
import com.cognitivefirewall.android.ui.model.PreConsentDisclosure
import com.cognitivefirewall.android.ui.model.ProtectionPort
import com.cognitivefirewall.android.ui.model.RecordingStatus
import com.cognitivefirewall.android.ui.model.StartBlocker
import com.cognitivefirewall.android.ui.model.analysisStatusOf
import com.cognitivefirewall.android.ui.model.method
import com.cognitivefirewall.android.ui.model.preConsentDisclosureOf
import com.cognitivefirewall.android.ui.model.recordingStatusOf
import com.cognitivefirewall.android.ui.model.showLockNote
import com.cognitivefirewall.android.ui.model.startBlockerOf
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.SelectiveAppsConfig
import com.cognitivefirewall.android.core.gating.resolveGrantStatus
import com.cognitivefirewall.android.ui.model.InstalledApp
import com.cognitivefirewall.android.ui.reminder.ReminderEntry
import com.cognitivefirewall.android.ui.reminder.ReminderPostUi
import com.cognitivefirewall.android.ui.reminder.latestNudgeEntries
import com.cognitivefirewall.android.ui.topics.TopicsSummary
import com.cognitivefirewall.android.ui.topics.topicsSummaryOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Outcome of the user's last Start attempt, shown honestly on Home. */
enum class StartAttemptOutcome {
    /** The system dialog was declined (or could not be shown): nothing was captured. */
    PERMISSION_DENIED,

    /** Consent was given but the capture could not be set up; the session ended. */
    COULD_NOT_START,
}

/** The one calm status line of Home's card (status lives in the app, there is no ongoing notification). */
enum class CompanionStatus {
    /** Reading companion session active. */
    ON,

    /** Session paused (by the user or automatically). */
    PAUSED,

    /** No session. */
    OFF,

    /** Waiting for Android (system dialog / Accessibility settings). Nothing is read yet. */
    STARTING,
    INTERRUPTED,

    /** Screen recording mode (MediaProjection) is live: it keeps its own OS notification. */
    RECORDING_MODE,
    PRIVATE_MODE,
    UNAVAILABLE,
}

fun companionStatusOf(mode: PrivacyMode, unsupported: Boolean, session: CaptureSessionState, recording: RecordingStatus): CompanionStatus = when {
    mode == PrivacyMode.PRIVATE_MANUAL -> CompanionStatus.PRIVATE_MODE
    unsupported -> CompanionStatus.UNAVAILABLE
    recording == RecordingStatus.SCREEN_CAPTURE_LIVE -> CompanionStatus.RECORDING_MODE
    session == CaptureSessionState.PAUSED -> CompanionStatus.PAUSED
    session == CaptureSessionState.ACTIVE -> CompanionStatus.ON
    session == CaptureSessionState.AWAITING_OS_CONSENT -> CompanionStatus.STARTING
    session == CaptureSessionState.INTERRUPTED -> CompanionStatus.INTERRUPTED
    else -> CompanionStatus.OFF
}

/** Which apps may be read (labels only; at most [MAX_APP_LABELS] named). */
data class AppsSummary(val selectiveApps: Boolean, val allowedCount: Int, val labels: List<String>)

const val MAX_APP_LABELS: Int = 3

/** How many rows Home's "Latest nudges" shows (the rest is on the History tab). */
const val MAX_HOME_NUDGES: Int = 5

/** Apps the gate would read now (effective ALLOWED), named by their OS label when installed. */
fun appsSummaryOf(selective: Boolean, grants: GrantMap, apps: List<InstalledApp>?, nowMs: Long, config: SelectiveAppsConfig): AppsSummary {
    val allowed = grants.keys.filter { resolveGrantStatus(it, grants, nowMs, config).status == AppGrantStatus.ALLOWED }
    val labels = apps.orEmpty().associate { it.packageName to it.label }
    val named = allowed.map { labels[it] ?: it }.sorted()
    return AppsSummary(selective, allowed.size, named.take(MAX_APP_LABELS))
}

data class HomeUiState(
    val booted: Boolean,
    val mode: PrivacyMode,
    val selectiveApps: Boolean,
    val sessionState: CaptureSessionState,
    val recording: RecordingStatus,
    val analysis: AnalysisStatus,
    val automaticAlertsOn: Boolean,
    val startBlocker: StartBlocker?,
    val canPause: Boolean,
    val canResume: Boolean,
    /** Stop is shown whenever anything is live: always one tap away, no confirmation. */
    val canStop: Boolean,
    val experimental: Boolean,
    val unsupported: Boolean,
    val showLockNote: Boolean,
    val pendingDisclosure: PreConsentDisclosure?,
    val lastStartOutcome: StartAttemptOutcome?,
    val openedFromStartCta: Boolean,
    /** What Start uses (Settings › Capture method): the reading companion or screen recording mode. */
    val captureMethod: CaptureMethod,
    /** Opened from the Quick Settings tile but recording mode cannot start now (why: [tileBlocker]). */
    val tileBlocker: StartBlocker?,
    val companion: CompanionStatus = CompanionStatus.OFF,
    val apps: AppsSummary = AppsSummary(selectiveApps = true, allowedCount = 0, labels = emptyList()),
    /**
     * The newest rows of the reminder record's nudges page (the same rows and rules as the History tab: deleted items are
     * gone, items marked "not right" stay labelled). Each opens the reminder detail page.
     */
    val latestNudges: List<ReminderEntry> = emptyList(),
    /** The reminder record has at least one entry of any kind (Home then links to the History tab). */
    val hasReminders: Boolean = false,
    /** The reading digest is on (Home links to it). */
    val digestOn: Boolean = false,
    /** Which topics get nudges and labels (names of at most MAX_TOPIC_LABELS; local only). */
    val topics: TopicsSummary = topicsSummaryOf(DEFAULT_NUDGE_PREFERENCES.enabledTopics),
    /** The accessibility service is enabled in Android settings or connected. */
    val accessibilityOn: Boolean = false,
) {
    val canStart: Boolean get() = startBlocker == null
}

private data class Local(
    val pendingDisclosure: PreConsentDisclosure? = null,
    val startRequested: Boolean = false,
    val lastStartOutcome: StartAttemptOutcome? = null,
    val openedFromStartCta: Boolean = false,
    val tileBlocker: StartBlocker? = null,
)

/**
 * Home / status screen. Start is ONLY ever triggered by [onStartTapped] → [onPreConsentContinue], both
 * called from a visible button's click handler; no state change, CTA, notification extra or init path
 * dispatches a start.
 */
class HomeViewModel(
    private val protection: ProtectionPort,
    private val platform: StateFlow<PlatformStatus>,
    private val features: StateFlow<CaptureFeatures>,
    private val engineAvailable: () -> Boolean,
    scope: CoroutineScope,
    private val grants: StateFlow<GrantMap> = MutableStateFlow(emptyMap()),
    /** The on-device reminder record (newest first): the source of "Latest nudges" (the History tab's store). */
    private val reminders: StateFlow<List<ReminderPostUi>> = MutableStateFlow(emptyList()),
    private val installedApps: StateFlow<List<InstalledApp>?> = MutableStateFlow(null),
    private val nudgePreferences: StateFlow<NudgePreferences> = MutableStateFlow(DEFAULT_NUDGE_PREFERENCES),
    private val selectiveConfig: () -> SelectiveAppsConfig = { DEFAULT_SELECTIVE_APPS_CONFIG },
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Emits when the engine availability may have changed (none does in this build); [engineAvailable] stays the truth. */
    private val engineChanges: StateFlow<Boolean> = MutableStateFlow(false),
) : ViewModel(scope) {
    private val local = MutableStateFlow(Local())

    private data class Extras(val grants: GrantMap, val reminders: List<ReminderPostUi>, val apps: List<InstalledApp>?, val prefs: NudgePreferences, val engine: Boolean)

    private val extras = combine(grants, reminders, installedApps, nudgePreferences, engineChanges, ::Extras)

    val state: StateFlow<HomeUiState> = combine(protection.state, platform, features, local, extras, ::compose)
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            compose(protection.state.value, platform.value, features.value, local.value, Extras(grants.value, reminders.value, installedApps.value, nudgePreferences.value, engineChanges.value)),
        )

    init {
        viewModelScope.launch { protection.state.collect { reconcileStart(it) } }
    }

    private fun compose(ui: ProtectionUiState, p: PlatformStatus, f: CaptureFeatures, l: Local, x: Extras): HomeUiState {
        val s = ui.snapshot
        val st = s.session.state
        val a11yOn = p.accessibilityEnabledInSettings || p.accessibilityConnected
        val blocker = startBlockerOf(ui, p.notificationsGranted, f.method, a11yOn)
        val recording = recordingStatusOf(s, ui.gates)
        return HomeUiState(
            booted = ui.booted,
            mode = s.mode,
            selectiveApps = s.selectiveApps,
            sessionState = st,
            recording = recording,
            analysis = analysisStatusOf(s, ui.gates, engineAvailable()),
            automaticAlertsOn = s.settings.automaticAlerts,
            startBlocker = blocker,
            canPause = ui.booted && st == CaptureSessionState.ACTIVE,
            canResume = ui.booted && st == CaptureSessionState.PAUSED,
            canStop = ui.booted && isLiveState(st),
            experimental = s.globalCapability == GlobalCaptureCapability.EXPERIMENTAL,
            unsupported = s.globalCapability == GlobalCaptureCapability.UNSUPPORTED,
            showLockNote = showLockNote(s, p.sdkInt, f.method),
            // A stale sheet never survives its Start becoming unavailable.
            pendingDisclosure = l.pendingDisclosure?.takeIf { startBlockerOf(ui, p.notificationsGranted, it.method(), a11yOn) == null },
            lastStartOutcome = l.lastStartOutcome.takeIf { !isLiveState(st) && s.mode == PrivacyMode.GLOBAL_PROTECTION },
            openedFromStartCta = l.openedFromStartCta && !isLiveState(st),
            captureMethod = f.method,
            tileBlocker = l.tileBlocker.takeIf { !isLiveState(st) },
            companion = companionStatusOf(s.mode, s.globalCapability == GlobalCaptureCapability.UNSUPPORTED, st, recording),
            apps = appsSummaryOf(s.selectiveApps, x.grants, x.apps, nowMs(), selectiveConfig()),
            latestNudges = latestNudgeEntries(x.reminders, MAX_HOME_NUDGES),
            hasReminders = x.reminders.isNotEmpty(),
            digestOn = x.prefs.readingDigest,
            topics = topicsSummaryOf(x.prefs.enabledTopics),
            accessibilityOn = a11yOn,
        )
    }

    /** Tracks the outcome of a Start the user requested (state may be conflated: compare end states). */
    private fun reconcileStart(ui: ProtectionUiState) {
        val l = local.value
        if (!l.startRequested) return
        when (ui.snapshot.session.state) {
            CaptureSessionState.AWAITING_OS_CONSENT -> Unit
            CaptureSessionState.INACTIVE -> local.update { it.copy(startRequested = false, lastStartOutcome = StartAttemptOutcome.PERMISSION_DENIED) }
            CaptureSessionState.ENDED -> local.update { it.copy(startRequested = false, lastStartOutcome = StartAttemptOutcome.COULD_NOT_START) }
            else -> local.update { it.copy(startRequested = false, lastStartOutcome = null) }
        }
    }

    /**
     * The Start Protection button. Shows the prominent disclosure that must precede the session (and
     * the system permission UI, if one opens next); it never dispatches anything itself. The session
     * starts only from [onPreConsentContinue], the user's affirmative tap on that disclosure.
     */
    fun onStartTapped() {
        val s = state.value
        if (!s.canStart) return
        val d = preConsentDisclosureOf(features.value.method, platform.value.accessibilityConnected)
        local.update { it.copy(pendingDisclosure = d, tileBlocker = null) }
    }

    /**
     * Opened from the Quick Settings tile "Start screen recording mode". Display
     * only: shows the screen-recording disclosure (or why it cannot start). It never dispatches anything;
     * the session starts only from the user's "Agree and Continue" tap ([onPreConsentContinue]).
     */
    fun openRecordingStartFromTile() {
        val blocker = startBlockerOf(protection.state.value, platform.value.notificationsGranted, CaptureMethod.SCREEN_RECORDING, a11yOn())
        local.update {
            if (blocker == null) it.copy(pendingDisclosure = PreConsentDisclosure.SCREEN_CAPTURE, tileBlocker = null) else it.copy(tileBlocker = blocker)
        }
    }

    /** "Continue" on the pre-consent disclosure: a user tap; the OS consent UI opens from inside it. */
    fun onPreConsentContinue() {
        val d = state.value.pendingDisclosure ?: return
        local.update { it.copy(pendingDisclosure = null) }
        start(d.method())
    }

    fun onPreConsentCancel() {
        local.update { it.copy(pendingDisclosure = null) }
    }

    private fun start(method: CaptureMethod) {
        if (startBlockerOf(protection.state.value, platform.value.notificationsGranted, method, a11yOn()) != null) return
        local.update { it.copy(startRequested = true, lastStartOutcome = null, openedFromStartCta = false, tileBlocker = null) }
        protection.startFromUserTap(method.authorization)
        reconcileStart(protection.state.value)
    }

    private fun a11yOn(): Boolean = platform.value.let { it.accessibilityEnabledInSettings || it.accessibilityConnected }

    fun onPauseTapped() {
        protection.dispatch(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
    }

    fun onResumeTapped() {
        protection.dispatch(ProtectionEvent.ResumeRequested(ActionSource.USER_IN_APP))
    }

    /** One tap, no confirmation: Stop must never be harder than Start. */
    fun onStopTapped() {
        local.update { it.copy(startRequested = false, pendingDisclosure = null) }
        protection.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
    }

    /** The equivalent route into Private Mode after screen permission was denied. */
    fun onUsePrivateModeInstead() {
        if (isLiveState(protection.state.value.snapshot.session.state)) return // Settings confirms switches that stop a session
        local.update { it.copy(lastStartOutcome = null) }
        protection.dispatch(ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL))
    }

    fun dismissStartOutcome() {
        local.update { it.copy(lastStartOutcome = null, tileBlocker = null) }
    }

    /** The app was opened from the "Start Protection" CTA notification. Display only: starts nothing. */
    fun markOpenedFromStartCta() {
        local.update { it.copy(openedFromStartCta = true) }
    }
}

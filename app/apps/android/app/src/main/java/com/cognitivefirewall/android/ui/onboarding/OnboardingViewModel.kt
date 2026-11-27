package com.cognitivefirewall.android.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cognitivefirewall.android.app.DispatchOutcome
import com.cognitivefirewall.android.app.ProtectionUiState
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.data.NudgePreferencesPort
import com.cognitivefirewall.android.ui.model.PlatformStatus
import com.cognitivefirewall.android.ui.model.ProtectionPort
import com.cognitivefirewall.android.ui.model.SetupProgressPort
import com.cognitivefirewall.android.ui.setup.DeviceBrand
import com.cognitivefirewall.android.ui.topics.TopicPreset
import com.cognitivefirewall.android.ui.topics.TopicSelection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The two first-run choices. Neither is ever preselected. */
enum class ModeChoice { GLOBAL, PRIVATE }

/**
 * First run: (1) mode choice → Global: (2) disclosure with explicit agreement → (3) app picker →
 * (4) "What should we check?" topics (every topic checked by default) → (5) nudge delivery → (6) enable the
 * accessibility service. Private: (1) only. Steps 3–6 are the "setup" steps: they are persisted ([SetupProgressPort]) so
 * a process death mid-setup resumes there. A stored "RELAY" step is not a setup step, so it reads as finished (DONE).
 */
/** NOTIFY_TEST: a sample nudge (did it pop up?). BACKGROUND: unused-app pause, battery. */
enum class OnboardingStep { CHOOSE_MODE, GLOBAL_DISCLOSURE, APP_PICKER, TOPICS, NUDGES, NOTIFY_TEST, ACCESSIBILITY, BACKGROUND, DONE }

/** Steps after the mode choice, in order. Only these are ever persisted (by name). */
private val SETUP_STEPS: List<OnboardingStep> =
    listOf(OnboardingStep.APP_PICKER, OnboardingStep.TOPICS, OnboardingStep.NUDGES, OnboardingStep.NOTIFY_TEST, OnboardingStep.ACCESSIBILITY, OnboardingStep.BACKGROUND)

/** Setup steps that only make sense in Global Protection. */
private val GLOBAL_ONLY_STEPS: Set<OnboardingStep> = setOf(
    OnboardingStep.APP_PICKER, OnboardingStep.TOPICS, OnboardingStep.NUDGES, OnboardingStep.NOTIFY_TEST, OnboardingStep.ACCESSIBILITY, OnboardingStep.BACKGROUND,
)

/** Global path: steps 1..8 (CHOOSE_MODE … BACKGROUND). */
private const val GLOBAL_STEP_COUNT = 8

enum class OnboardingError { GLOBAL_UNAVAILABLE, NOT_ACCEPTED }

data class OnboardingUiState(
    val visible: Boolean,
    val step: OnboardingStep,
    val mode: PrivacyMode,
    val modeChoice: ModeChoice?,
    val globalAvailable: Boolean,
    val globalExperimental: Boolean,
    val showPrivacyDetails: Boolean,
    val error: OnboardingError?,
    /** Step N of [stepCount] for the progress line (Global: 6 steps; Private: 1). */
    val stepNumber: Int,
    val stepCount: Int,
    /**
     * Steps 4–5 draft: its topics are saved by [OnboardingViewModel.continueFromTopics], its delivery choices only by
     * [OnboardingViewModel.continueFromNudges].
     */
    val nudgeDraft: NudgePreferences,
    /** Overlay labels need their own disclosure + "Agree" before the draft turns them on. */
    val showOverlayConsent: Boolean,
    val notificationsGranted: Boolean,
    val accessibilityEnabled: Boolean,
    val accessibilityConnected: Boolean,
    val showRestrictedSettingsHelp: Boolean,
    val sdkInt: Int,
    val brand: DeviceBrand,
) {
    val canContinue: Boolean
        get() = when (step) {
            OnboardingStep.CHOOSE_MODE -> modeChoice == ModeChoice.PRIVATE || (modeChoice == ModeChoice.GLOBAL && globalAvailable)
            else -> false
        }

    /** Instant nudges are notifications: on Android 13+ they need the notification permission. */
    val nudgesNeedNotificationPermission: Boolean get() = nudgeDraft.instantNudges && !notificationsGranted
}

private data class Local(
    /** Before a mode is chosen: CHOOSE_MODE or GLOBAL_DISCLOSURE. */
    val preModeStep: OnboardingStep = OnboardingStep.CHOOSE_MODE,
    val modeChoice: ModeChoice? = null,
    val showPrivacyDetails: Boolean = false,
    val error: OnboardingError? = null,
    val nudgeDraft: NudgePreferences? = null,
    val showOverlayConsent: Boolean = false,
)

/** In-memory [SetupProgressPort] (tests, and the default when nothing is persisted). */
class MemorySetupProgress(initial: String? = null) : SetupProgressPort {
    private val flow = MutableStateFlow(initial)
    override val setupStep: StateFlow<String?> = flow.asStateFlow()

    override fun setSetupStep(step: String?) {
        flow.value = step
    }
}

/**
 * Onboarding. Events: choosing Private dispatches MODE_SELECTED(private_manual). Agreeing to the disclosure
 * dispatches DISCLOSURE_ACCEPTED(CONSENT_POLICY_VERSION) then MODE_SELECTED(global_protection), in that order
 * (the reducer rejects Global without a current disclosure); on Android that defaults to Selective Apps and
 * always-on. Nothing here starts a session or opens OS consent: the app picker grants only on its own Confirm, the
 * accessibility step only opens Android settings after its disclosure button, and the session itself starts when the
 * user turns the service on (always-on, disclosed in step 2) or taps Start on Home.
 */
class OnboardingViewModel(
    private val protection: ProtectionPort,
    scope: CoroutineScope,
    private val setup: SetupProgressPort = MemorySetupProgress(),
    private val nudgePreferences: NudgePreferencesPort? = null,
    private val platform: StateFlow<PlatformStatus> = MutableStateFlow(PlatformStatus()),
    /** The video-text switch offered in onboarding (same consent as Settings); null = not offered. */
    private val captureFeatures: com.cognitivefirewall.android.app.CaptureFeaturesPort? = null,
) : ViewModel(scope) {
    /** Whether video-text reading is on (Settings › capture features). */
    val videoSubtitlesOn: StateFlow<Boolean> = captureFeatures?.features
        ?.let { f -> kotlinx.coroutines.flow.MutableStateFlow(f.value.videoSubtitles).also { out -> viewModelScope.launch { f.collect { out.value = it.videoSubtitles } } } }
        ?: MutableStateFlow(false)
    /** Whether the video-text consent dialog is showing. */
    val videoDialog = MutableStateFlow(false)
    val videoSubtitlesOffered: Boolean get() = captureFeatures != null &&
        com.cognitivefirewall.android.BuildConfig.SUBTITLE_OCR_ENABLED && android.os.Build.VERSION.SDK_INT >= 34

    fun setVideoSubtitles(on: Boolean) {
        val port = captureFeatures ?: return
        if (on) videoDialog.value = true
        else viewModelScope.launch { port.set(port.features.value.copy(videoSubtitles = false)) }
    }

    fun agreeVideoSubtitles() {
        val port = captureFeatures ?: return
        if (!videoDialog.value) return
        videoDialog.value = false
        viewModelScope.launch { port.set(port.features.value.copy(videoSubtitles = true, videoConsentVersion = com.cognitivefirewall.android.app.VIDEO_SUBTITLE_CONSENT_VERSION)) }
    }

    fun dismissVideoDialog() { videoDialog.value = false }
    private val local = MutableStateFlow(Local())
    private val prefs: StateFlow<NudgePreferences> = nudgePreferences?.nudgePreferences ?: MutableStateFlow(DEFAULT_NUDGE_PREFERENCES)

    private data class Inputs(val ui: ProtectionUiState, val step: String?, val platform: PlatformStatus, val prefs: NudgePreferences)

    private val inputs = combine(protection.state, setup.setupStep, platform, prefs, ::Inputs)

    val state: StateFlow<OnboardingUiState> = combine(inputs, local, ::compose)
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            compose(Inputs(protection.state.value, setup.setupStep.value, platform.value, prefs.value), local.value),
        )

    init {
        viewModelScope.launch {
            // A revoked disclosure (mode back to unselected) starts over with NOTHING preselected.
            var previous: PrivacyMode? = null
            protection.state.collect { ui ->
                if (!ui.booted) return@collect
                val mode = ui.snapshot.mode
                if (previous != null && previous != PrivacyMode.UNSELECTED && mode == PrivacyMode.UNSELECTED) {
                    local.value = Local()
                    setup.setSetupStep(null)
                }
                previous = mode
            }
        }
    }

    private fun persistedStep(name: String?): OnboardingStep? = SETUP_STEPS.firstOrNull { it.name == name }

    /** The effective step from the mode, the persisted setup step and the local pre-mode step. */
    private fun stepOf(mode: PrivacyMode, storedName: String?, l: Local): OnboardingStep {
        val stored = persistedStep(storedName)
        return when {
            mode == PrivacyMode.UNSELECTED -> l.preModeStep
            stored == null -> OnboardingStep.DONE
            stored in GLOBAL_ONLY_STEPS && mode != PrivacyMode.GLOBAL_PROTECTION -> OnboardingStep.DONE
            else -> stored
        }
    }

    /** Read from the sources (not the derived [state]), so a click handler never acts on a stale step. */
    private fun currentStep(): OnboardingStep = stepOf(protection.state.value.snapshot.mode, setup.setupStep.value, local.value)

    private fun compose(i: Inputs, l: Local): OnboardingUiState {
        val s = i.ui.snapshot
        val capability = s.globalCapability
        val unselected = s.mode == PrivacyMode.UNSELECTED
        val step = stepOf(s.mode, i.step, l)
        val globalPath = s.mode == PrivacyMode.GLOBAL_PROTECTION || (unselected && l.modeChoice != ModeChoice.PRIVATE)
        val (number, count) = if (globalPath) {
            (OnboardingStep.entries.indexOf(step).coerceAtMost(GLOBAL_STEP_COUNT - 1) + 1) to GLOBAL_STEP_COUNT
        } else {
            1 to 1
        }
        return OnboardingUiState(
            visible = i.ui.booted && step != OnboardingStep.DONE,
            step = step,
            mode = s.mode,
            modeChoice = l.modeChoice,
            globalAvailable = capability != GlobalCaptureCapability.UNSUPPORTED,
            globalExperimental = capability == GlobalCaptureCapability.EXPERIMENTAL,
            showPrivacyDetails = l.showPrivacyDetails,
            error = l.error,
            stepNumber = number,
            stepCount = count,
            nudgeDraft = l.nudgeDraft ?: i.prefs,
            showOverlayConsent = l.showOverlayConsent,
            notificationsGranted = i.platform.notificationsGranted,
            accessibilityEnabled = i.platform.accessibilityEnabledInSettings || i.platform.accessibilityConnected,
            accessibilityConnected = i.platform.accessibilityConnected,
            showRestrictedSettingsHelp = i.platform.showRestrictedSettingsHelp,
            sdkInt = i.platform.sdkInt,
            brand = i.platform.brand,
        )
    }

    private fun goTo(step: OnboardingStep) {
        setup.setSetupStep(if (step in SETUP_STEPS) step.name else null)
    }

    // -- (1) Mode -------------------------------------------------------------------------------------

    fun selectMode(choice: ModeChoice) {
        local.update { it.copy(modeChoice = choice, error = null) }
    }

    fun showPrivacyDetails(show: Boolean) {
        local.update { it.copy(showPrivacyDetails = show) }
    }

    /** "Continue" on the mode step. Only acts on an explicit choice; never on a default. */
    fun continueFromMode() {
        if (currentStep() != OnboardingStep.CHOOSE_MODE) return
        val choice = local.value.modeChoice
        val globalAvailable = protection.state.value.snapshot.globalCapability != GlobalCaptureCapability.UNSUPPORTED
        if (choice == ModeChoice.GLOBAL && !globalAvailable) return
        when (choice) {
            ModeChoice.PRIVATE -> choosePrivate()
            ModeChoice.GLOBAL -> local.update { it.copy(preModeStep = OnboardingStep.GLOBAL_DISCLOSURE, error = null) }
            null -> Unit
        }
    }

    /**
     * The equivalent route into Private Mode (from the mode step, the disclosure, or after declining it). Private Mode has
     * no setup steps, so a successful choice finishes onboarding.
     */
    fun choosePrivate() {
        if (protection.state.value.snapshot.mode != PrivacyMode.UNSELECTED) return
        goTo(OnboardingStep.DONE)
        if (applied(protection.dispatch(ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL)))) {
            local.update { it.copy(modeChoice = ModeChoice.PRIVATE, error = null) }
        }
    }

    // -- (2) Disclosure -------------------------------------------------------------------------------

    /** "I understand and agree" — the only path that records Global A consent. */
    fun agreeToGlobalDisclosure() {
        if (currentStep() != OnboardingStep.GLOBAL_DISCLOSURE) return
        goTo(OnboardingStep.APP_PICKER)
        if (!acceptGlobalDisclosure(protection)) {
            goTo(OnboardingStep.DONE)
            val unavailable = protection.state.value.snapshot.globalCapability == GlobalCaptureCapability.UNSUPPORTED
            local.update { it.copy(error = if (unavailable) OnboardingError.GLOBAL_UNAVAILABLE else OnboardingError.NOT_ACCEPTED) }
            return
        }
        local.update { it.copy(error = null) }
    }

    /** Back from the disclosure without agreeing: nothing is recorded. */
    fun declineGlobalDisclosure() {
        local.update { it.copy(preModeStep = OnboardingStep.CHOOSE_MODE, error = null) }
    }

    // -- (3) Apps ------------------------------------------------------------------------------------

    /** The app picker's Confirm stored the selection (AppPickerViewModel.confirm returned true). */
    fun onAppsConfirmed() {
        if (currentStep() == OnboardingStep.APP_PICKER) goTo(OnboardingStep.TOPICS)
    }

    private fun draft(): NudgePreferences = local.value.nudgeDraft ?: prefs.value

    // -- (4) Topics ----------------------------------------------------------------------------------

    /** Checks / unchecks one topic in the draft (nothing is stored until Continue). */
    fun setTopicDraft(topic: Topic, enabled: Boolean) {
        if (currentStep() != OnboardingStep.TOPICS) return
        local.update { it.copy(nudgeDraft = draft().copy(enabledTopics = TopicSelection.toggled(draft().enabledTopics, topic, enabled))) }
    }

    /** "Serious news only" / "All topics": replaces the draft's topics with the preset (only on the user's tap). */
    fun applyTopicPresetDraft(preset: TopicPreset) {
        if (currentStep() != OnboardingStep.TOPICS) return
        local.update { it.copy(nudgeDraft = draft().copy(enabledTopics = TopicSelection.normalized(preset.topics))) }
    }

    /**
     * Stores ONLY the topic choice (local only; an empty choice is valid: scam warnings only) and moves on. The draft is
     * kept, so the delivery step starts from the chosen topics and its own Continue never undoes them.
     */
    fun continueFromTopics() {
        if (currentStep() != OnboardingStep.TOPICS) return
        val topics = TopicSelection.normalized(draft().enabledTopics)
        val port = nudgePreferences
        if (port != null) {
            val stored = port.nudgePreferences.value
            if (stored.enabledTopics != topics) {
                val next = stored.copy(enabledTopics = topics)
                viewModelScope.launch { port.setNudgePreferences(next) }
            }
        }
        local.update { it.copy(nudgeDraft = draft().copy(enabledTopics = topics)) }
        goTo(OnboardingStep.NUDGES)
    }

    // -- (5) Nudge delivery --------------------------------------------------------------------------

    fun setInstantNudgesDraft(enabled: Boolean) {
        local.update { it.copy(nudgeDraft = draft().copy(instantNudges = enabled)) }
    }

    fun setReadingDigestDraft(enabled: Boolean) {
        local.update { it.copy(nudgeDraft = draft().copy(readingDigest = enabled)) }
    }

    /** Turning overlay labels ON needs their own disclosure + "Agree"; turning them off is immediate. */
    fun setOverlayLabelsDraft(enabled: Boolean) {
        if (enabled) {
            local.update { it.copy(showOverlayConsent = true) }
        } else {
            local.update { it.copy(nudgeDraft = draft().copy(overlayLabels = false)) }
        }
    }

    fun agreeOverlayLabels() {
        if (!local.value.showOverlayConsent) return
        local.update { it.copy(showOverlayConsent = false, nudgeDraft = draft().copy(overlayLabels = true)) }
    }

    fun dismissOverlayConsent() {
        local.update { it.copy(showOverlayConsent = false) }
    }

    /** Stores the delivery choices (local only) and moves on. */
    fun continueFromNudges() {
        if (currentStep() != OnboardingStep.NUDGES) return
        val chosen = draft()
        val port = nudgePreferences
        if (port != null && chosen != port.nudgePreferences.value) viewModelScope.launch { port.setNudgePreferences(chosen) }
        local.update { it.copy(nudgeDraft = null) }
        goTo(OnboardingStep.NOTIFY_TEST)
    }

    // -- (6) Test nudge ------------------------------------------------------------------------------

    /** Continue from the test-nudge step (whether or not the sample popped up; the banner help is on that screen). */
    fun continueFromNotifyTest() {
        if (currentStep() == OnboardingStep.NOTIFY_TEST) goTo(OnboardingStep.ACCESSIBILITY)
    }

    // -- (6) Accessibility ---------------------------------------------------------------------------

    /**
     * Continue (or "Set up later") on the accessibility step, the last setup step: setup is complete. Opening Android
     * settings is the screen's own button.
     */
    fun continueFromAccessibility() {
        if (currentStep() == OnboardingStep.ACCESSIBILITY) goTo(OnboardingStep.BACKGROUND)
    }

    // -- (8) Background ------------------------------------------------------------------------------

    /** The last setup step (unused-app pause, battery): setup is complete. */
    fun continueFromBackground() {
        if (currentStep() == OnboardingStep.BACKGROUND) goTo(OnboardingStep.DONE)
    }

    /** Back inside the setup steps. Never undoes consent or grants. */
    fun back() {
        when (currentStep()) {
            OnboardingStep.TOPICS -> {
                local.update { it.copy(nudgeDraft = null, showOverlayConsent = false) }
                goTo(OnboardingStep.APP_PICKER)
            }
            // The draft (topics already saved, delivery choices not yet) is kept for the topics step.
            OnboardingStep.NUDGES -> {
                local.update { it.copy(showOverlayConsent = false) }
                goTo(OnboardingStep.TOPICS)
            }
            OnboardingStep.NOTIFY_TEST -> goTo(OnboardingStep.NUDGES)
            OnboardingStep.ACCESSIBILITY -> goTo(OnboardingStep.NOTIFY_TEST)
            OnboardingStep.BACKGROUND -> goTo(OnboardingStep.ACCESSIBILITY)
            OnboardingStep.GLOBAL_DISCLOSURE -> declineGlobalDisclosure()
            else -> Unit
        }
    }

    companion object {
        private fun applied(o: DispatchOutcome): Boolean = o is DispatchOutcome.Applied && o.transition.rejected == null

        /**
         * DISCLOSURE_ACCEPTED(CONSENT_POLICY_VERSION) then MODE_SELECTED(global_protection). Shared by
         * onboarding and the Settings mode switch. Returns true only if Global A is now selected.
         */
        fun acceptGlobalDisclosure(protection: ProtectionPort): Boolean {
            if (!applied(protection.dispatch(ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION)))) return false
            protection.dispatch(ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION))
            return protection.state.value.snapshot.mode == PrivacyMode.GLOBAL_PROTECTION
        }
    }
}

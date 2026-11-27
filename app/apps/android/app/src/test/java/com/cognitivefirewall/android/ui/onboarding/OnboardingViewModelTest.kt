package com.cognitivefirewall.android.ui.onboarding

import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.SERIOUS_NEWS_TOPICS
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.TOPIC_DISPLAY_ORDER
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.ui.topics.TopicPreset
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.data.GrantStore
import com.cognitivefirewall.android.data.NudgePreferencesPort
import com.cognitivefirewall.android.ui.FakeInstalledApps
import com.cognitivefirewall.android.ui.MemoryGrantPersistence
import com.cognitivefirewall.android.ui.RecordingProtectionPort
import com.cognitivefirewall.android.ui.SAMPLE_APPS
import com.cognitivefirewall.android.ui.apps.AppPickerViewModel
import com.cognitivefirewall.android.ui.apps.PickerContext
import com.cognitivefirewall.android.ui.bootedHarness
import com.cognitivefirewall.android.ui.model.PlatformStatus
import com.cognitivefirewall.android.ui.setup.DeviceBrand
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The v2.5 first run over the REAL controller + reducer (fake platform ports). Mocks only. */
@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {
    private class FakeNudgePrefs : NudgePreferencesPort {
        private val flow = MutableStateFlow(DEFAULT_NUDGE_PREFERENCES)
        override val nudgePreferences: StateFlow<NudgePreferences> = flow
        val writes = mutableListOf<NudgePreferences>()

        override suspend fun setNudgePreferences(value: NudgePreferences) {
            writes += value
            flow.value = value
        }
    }

    private class Fixture(
        val vm: OnboardingViewModel,
        val port: RecordingProtectionPort,
        val h: com.cognitivefirewall.android.app.Harness,
        val setup: MemorySetupProgress,
        val prefs: FakeNudgePrefs,
        val platform: MutableStateFlow<PlatformStatus>,
    )

    private suspend fun TestScope.fixture(
        capability: GlobalCaptureCapability = GlobalCaptureCapability.EXPERIMENTAL,
        setup: MemorySetupProgress = MemorySetupProgress(),
        persisted: com.cognitivefirewall.android.app.PersistedProtection? = null,
    ): Fixture {
        val h = bootedHarness(backgroundScope, persisted = persisted, capability = capability)
        val port = RecordingProtectionPort(h.controller)
        val prefs = FakeNudgePrefs()
        val platform = MutableStateFlow(PlatformStatus(sdkInt = 36, brand = DeviceBrand.PIXEL))
        return Fixture(OnboardingViewModel(port, backgroundScope, setup, prefs, platform), port, h, setup, prefs, platform)
    }

    private fun Fixture.agreeToGlobal() {
        vm.selectMode(ModeChoice.GLOBAL)
        vm.continueFromMode()
        vm.agreeToGlobalDisclosure()
    }

    @Test
    fun firstRunShowsBothModesWithNothingPreselected() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        val s = f.vm.state.value
        assertTrue(s.visible)
        assertEquals(OnboardingStep.CHOOSE_MODE, s.step)
        assertNull("no mode may be preselected", s.modeChoice)
        assertFalse("Continue is disabled until the user chooses", s.canContinue)
        assertEquals(PrivacyMode.UNSELECTED, f.h.controller.snapshot.mode)
        // Continue without a choice does nothing.
        f.vm.continueFromMode()
        assertTrue(f.port.events.isEmpty())
        assertEquals(OnboardingStep.CHOOSE_MODE, f.vm.state.value.step)
        assertNull(f.setup.setupStep.value)
    }

    @Test
    fun selectingACardDispatchesNothingUntilContinue() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.selectMode(ModeChoice.PRIVATE)
        f.vm.selectMode(ModeChoice.GLOBAL)
        assertTrue(f.port.events.isEmpty())
        assertEquals(ModeChoice.GLOBAL, f.vm.state.value.modeChoice)
        assertTrue(f.vm.state.value.canContinue)
    }

    @Test
    fun privateModeDispatchesOnlyModeSelectedPrivateAndFinishes() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.selectMode(ModeChoice.PRIVATE)
        assertEquals(1 to 1, f.vm.state.value.stepNumber to f.vm.state.value.stepCount)
        f.vm.continueFromMode()
        assertEquals(listOf<ProtectionEvent>(ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL)), f.port.events)
        assertEquals(PrivacyMode.PRIVATE_MANUAL, f.h.controller.snapshot.mode)
        // Private Mode has no setup steps (the relay step is gone): onboarding is finished.
        val s = f.vm.state.value
        assertFalse(s.visible)
        assertEquals(OnboardingStep.DONE, s.step)
        assertNull(f.setup.setupStep.value)
        // Back cannot reach Global-only steps from Private Mode.
        f.vm.back()
        assertEquals(OnboardingStep.DONE, f.vm.state.value.step)
        // A privacy choice is never OS screen permission: nothing was requested or started.
        assertEquals(0, f.h.ui.projectionLaunches)
        assertTrue(f.h.capture.starts.isEmpty())
    }

    @Test
    fun choosingGlobalShowsTheDisclosureAndRecordsNothingYet() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.selectMode(ModeChoice.GLOBAL)
        f.vm.continueFromMode()
        assertEquals(OnboardingStep.GLOBAL_DISCLOSURE, f.vm.state.value.step)
        assertEquals(2 to 8, f.vm.state.value.stepNumber to f.vm.state.value.stepCount)
        assertTrue("no consent is recorded before the affirmative action", f.port.events.isEmpty())
        assertNull(f.h.controller.snapshot.disclosureAcceptedVersion)
        // Declining (Not now / back) is never consent.
        f.vm.declineGlobalDisclosure()
        assertEquals(OnboardingStep.CHOOSE_MODE, f.vm.state.value.step)
        assertTrue(f.port.events.isEmpty())
        assertEquals(PrivacyMode.UNSELECTED, f.h.controller.snapshot.mode)
        assertNull(f.setup.setupStep.value)
    }

    @Test
    fun agreeingDispatchesDisclosureAcceptedThenModeSelectedGlobalAndOpensThePicker() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.agreeToGlobal()
        assertEquals(
            listOf(
                ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION),
                ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION),
            ),
            f.port.events,
        )
        val snap = f.h.controller.snapshot
        assertEquals(PrivacyMode.GLOBAL_PROTECTION, snap.mode)
        assertEquals(CONSENT_POLICY_VERSION, snap.disclosureAcceptedVersion)
        // v2.5 defaults for Android Global A: Selective Apps + always-on (both disclosed).
        assertTrue(snap.selectiveApps)
        assertTrue(snap.settings.alwaysOn)
        // Agreeing never starts a session or opens the OS dialog.
        assertEquals(CaptureSessionState.INACTIVE, snap.session.state)
        assertEquals(0, f.h.ui.projectionLaunches)
        assertEquals(0, f.port.startCalls)
        val s = f.vm.state.value
        assertTrue(s.visible)
        assertEquals(OnboardingStep.APP_PICKER, s.step)
        assertEquals(3 to 8, s.stepNumber to s.stepCount)
        assertEquals(OnboardingStep.APP_PICKER.name, f.setup.setupStep.value)
    }

    @Test
    fun thePresetIsAppliedOnlyWhenThePickerIsConfirmed() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        val grants = GrantStore(MemoryGrantPersistence(), backgroundScope).also { it.load() }
        val picker = AppPickerViewModel(FakeInstalledApps(SAMPLE_APPS), grants, { DEFAULT_SELECTIVE_APPS_CONFIG }, { 1_800_000_000_000L }, backgroundScope)
        f.agreeToGlobal()
        picker.open(PickerContext.ONBOARDING)
        assertTrue(picker.state.value.checkedCount > 0)
        // Leaving the step without confirming applies nothing (the step does not advance either).
        f.vm.continueFromNudges()
        assertEquals(OnboardingStep.APP_PICKER, f.vm.state.value.step)
        assertTrue(grants.grants.value.isEmpty())
        // The screen calls onAppsConfirmed only after confirm() returned true.
        assertTrue(picker.confirm())
        f.vm.onAppsConfirmed()
        assertEquals(OnboardingStep.TOPICS, f.vm.state.value.step)
        assertEquals(setOf("com.android.chrome", "com.google.android.youtube", "com.sina.weibo", "com.zhihu.android"), grants.grants.value.keys)
    }

    @Test
    fun nudgeChoicesAreDraftedAndSavedOnlyOnContinue() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.agreeToGlobal()
        f.vm.onAppsConfirmed()
        f.vm.continueFromTopics()
        val s = f.vm.state.value
        assertEquals(OnboardingStep.NUDGES, s.step)
        assertEquals(DEFAULT_NUDGE_PREFERENCES, s.nudgeDraft)
        f.vm.setInstantNudgesDraft(false)
        f.vm.setReadingDigestDraft(false)
        assertTrue("drafts are not stored", f.prefs.writes.isEmpty())
        // Overlay labels need their own Agree; dismissing leaves them off.
        f.vm.setOverlayLabelsDraft(true)
        assertTrue(f.vm.state.value.showOverlayConsent)
        assertFalse(f.vm.state.value.nudgeDraft.overlayLabels)
        f.vm.dismissOverlayConsent()
        assertFalse(f.vm.state.value.nudgeDraft.overlayLabels)
        f.vm.setOverlayLabelsDraft(true)
        f.vm.agreeOverlayLabels()
        assertTrue(f.vm.state.value.nudgeDraft.overlayLabels)
        assertTrue(f.prefs.writes.isEmpty())
        f.vm.continueFromNudges()
        // The onboarding draft keeps the default threshold (75); only the switches changed.
        assertEquals(listOf(NudgePreferences(instantNudges = false, readingDigest = false, overlayLabels = true, nudgeThreshold = 75)), f.prefs.writes)
        // The test-nudge step follows (step 6 of 8).
        assertEquals(OnboardingStep.NOTIFY_TEST, f.vm.state.value.step)
        assertEquals(6 to 8, f.vm.state.value.stepNumber to f.vm.state.value.stepCount)
    }

    @Test
    fun instantNudgesFlagTheMissingNotificationPermission() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.agreeToGlobal()
        f.vm.onAppsConfirmed()
        f.vm.continueFromTopics()
        assertTrue(f.vm.state.value.nudgesNeedNotificationPermission)
        f.platform.value = f.platform.value.copy(notificationsGranted = true)
        assertFalse(f.vm.state.value.nudgesNeedNotificationPermission)
        f.platform.value = f.platform.value.copy(notificationsGranted = false)
        f.vm.setInstantNudgesDraft(false)
        assertFalse(f.vm.state.value.nudgesNeedNotificationPermission)
    }

    @Test
    fun accessibilityStepStartsNothingAndFinishesTheSetup() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.agreeToGlobal()
        f.vm.onAppsConfirmed()
        f.vm.continueFromTopics()
        f.vm.continueFromNudges()
        assertEquals(OnboardingStep.NOTIFY_TEST, f.vm.state.value.step)
        f.vm.continueFromNotifyTest()
        val s = f.vm.state.value
        assertEquals(OnboardingStep.ACCESSIBILITY, s.step)
        assertEquals(DeviceBrand.PIXEL, s.brand)
        assertFalse(s.accessibilityConnected)
        f.platform.value = f.platform.value.copy(accessibilityEnabledInSettings = true, accessibilityConnected = true)
        assertTrue(f.vm.state.value.accessibilityConnected)
        // The accessibility step is 7 of 8; the background step (unused-app pause, battery) is the last.
        assertEquals(7 to 8, s.stepNumber to s.stepCount)
        // Back walks the setup steps without undoing consent.
        f.vm.back()
        assertEquals(OnboardingStep.NOTIFY_TEST, f.vm.state.value.step)
        f.vm.back()
        assertEquals(OnboardingStep.NUDGES, f.vm.state.value.step)
        f.vm.continueFromNudges()
        f.vm.continueFromNotifyTest()
        assertEquals(OnboardingStep.ACCESSIBILITY, f.vm.state.value.step)
        f.vm.continueFromAccessibility()
        assertEquals(OnboardingStep.BACKGROUND, f.vm.state.value.step)
        assertEquals(8 to 8, f.vm.state.value.stepNumber to f.vm.state.value.stepCount)
        f.vm.back()
        assertEquals(OnboardingStep.ACCESSIBILITY, f.vm.state.value.step)
        f.vm.continueFromAccessibility()
        f.vm.continueFromBackground()
        assertEquals(OnboardingStep.DONE, f.vm.state.value.step)
        assertFalse(f.vm.state.value.visible)
        assertNull(f.setup.setupStep.value)
        assertEquals(PrivacyMode.GLOBAL_PROTECTION, f.h.controller.snapshot.mode)
        // No step of onboarding requests a session.
        assertEquals(0, f.port.startCalls)
        assertTrue(f.port.events.none { it is ProtectionEvent.StartSessionRequested })
    }

    @Test
    fun aProcessDeathMidSetupResumesAtTheStoredStep() = runTest(UnconfinedTestDispatcher()) {
        val stored = MemorySetupProgress(OnboardingStep.NUDGES.name)
        val f = fixture(setup = stored, persisted = com.cognitivefirewall.android.ui.GLOBAL_READY)
        val s = f.vm.state.value
        assertTrue(s.visible)
        assertEquals(OnboardingStep.NUDGES, s.step)
        assertTrue(f.port.events.isEmpty())
    }

    @Test
    fun aStoredGlobalStepIsIgnoredOutsideGlobalProtection() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(setup = MemorySetupProgress(OnboardingStep.APP_PICKER.name), persisted = com.cognitivefirewall.android.ui.PRIVATE_READY)
        assertFalse(f.vm.state.value.visible)
        // An unknown stored value is never interpreted.
        val g = fixture(setup = MemorySetupProgress("SOMETHING_ELSE"), persisted = com.cognitivefirewall.android.ui.GLOBAL_READY)
        assertFalse(g.vm.state.value.visible)
        // The old relay step stored by an earlier build reads as a finished setup, in both modes.
        for (persisted in listOf(com.cognitivefirewall.android.ui.GLOBAL_READY, com.cognitivefirewall.android.ui.PRIVATE_READY)) {
            val r = fixture(setup = MemorySetupProgress("RELAY"), persisted = persisted)
            assertFalse(r.vm.state.value.visible)
            assertEquals(OnboardingStep.DONE, r.vm.state.value.step)
        }
    }

    @Test
    fun privateRouteFromTheDisclosure() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.selectMode(ModeChoice.GLOBAL)
        f.vm.continueFromMode()
        f.vm.choosePrivate()
        assertEquals(listOf<ProtectionEvent>(ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL)), f.port.events)
        assertNull(f.h.controller.snapshot.disclosureAcceptedVersion)
        assertEquals(OnboardingStep.DONE, f.vm.state.value.step)
    }

    @Test
    fun unsupportedDeviceCannotChooseGlobalButPrivateWorks() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(GlobalCaptureCapability.UNSUPPORTED)
        assertFalse(f.vm.state.value.globalAvailable)
        f.vm.selectMode(ModeChoice.GLOBAL)
        assertFalse(f.vm.state.value.canContinue)
        f.vm.continueFromMode()
        assertEquals(OnboardingStep.CHOOSE_MODE, f.vm.state.value.step)
        assertTrue(f.port.events.isEmpty())
        f.vm.selectMode(ModeChoice.PRIVATE)
        f.vm.continueFromMode()
        assertEquals(PrivacyMode.PRIVATE_MANUAL, f.h.controller.snapshot.mode)
    }

    @Test
    fun revokingStartsOverWithNothingPreselected() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.agreeToGlobal()
        f.vm.onAppsConfirmed()
        f.vm.continueFromTopics()
        f.vm.continueFromNudges()
        f.vm.continueFromNotifyTest()
        f.vm.continueFromAccessibility()
        f.vm.continueFromBackground()
        assertFalse(f.vm.state.value.visible)
        f.h.controller.dispatch(ProtectionEvent.DisclosureRevoked)
        val s = f.vm.state.value
        assertTrue(s.visible)
        assertEquals(OnboardingStep.CHOOSE_MODE, s.step)
        assertNull(s.modeChoice)
        assertNull(f.setup.setupStep.value)
    }

    @Test
    fun revokingMidSetupAlsoStartsOver() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.agreeToGlobal()
        f.vm.onAppsConfirmed()
        f.h.controller.dispatch(ProtectionEvent.DisclosureRevoked)
        assertEquals(OnboardingStep.CHOOSE_MODE, f.vm.state.value.step)
        assertNull(f.setup.setupStep.value)
        assertNull(f.vm.state.value.modeChoice)
    }

    /** "What should we check?": every topic checked, presets, only the topics saved on Continue. */
    @Test
    fun theTopicsStepDraftsPresetsAndSavesOnlyTheTopics() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.agreeToGlobal()
        f.vm.onAppsConfirmed()
        val s = f.vm.state.value
        assertEquals(OnboardingStep.TOPICS, s.step)
        assertEquals(4 to 8, s.stepNumber to s.stepCount)
        assertEquals(OnboardingStep.TOPICS.name, f.setup.setupStep.value)
        assertEquals("every topic is checked by default", TOPIC_DISPLAY_ORDER, s.nudgeDraft.enabledTopics)
        f.vm.setTopicDraft(Topic.CULTURE_ENTERTAINMENT, false)
        assertFalse(Topic.CULTURE_ENTERTAINMENT in f.vm.state.value.nudgeDraft.enabledTopics)
        f.vm.applyTopicPresetDraft(TopicPreset.SERIOUS_NEWS)
        assertEquals(SERIOUS_NEWS_TOPICS, f.vm.state.value.nudgeDraft.enabledTopics)
        f.vm.setTopicDraft(Topic.SPORTS, true)
        assertEquals(SERIOUS_NEWS_TOPICS + Topic.SPORTS, f.vm.state.value.nudgeDraft.enabledTopics)
        assertTrue("drafts are not stored", f.prefs.writes.isEmpty())
        // Delivery choices are not part of this step: only the topics are written.
        f.vm.continueFromTopics()
        assertEquals(listOf(DEFAULT_NUDGE_PREFERENCES.copy(enabledTopics = SERIOUS_NEWS_TOPICS + Topic.SPORTS)), f.prefs.writes)
        assertEquals(OnboardingStep.NUDGES, f.vm.state.value.step)
        // The delivery step starts from the chosen topics, and its Continue keeps them.
        f.vm.setInstantNudgesDraft(false)
        f.vm.continueFromNudges()
        assertEquals(DEFAULT_NUDGE_PREFERENCES.copy(enabledTopics = SERIOUS_NEWS_TOPICS + Topic.SPORTS, instantNudges = false), f.prefs.writes.last())
    }

    @Test
    fun theTopicsStepAllowsNoTopicAndBackWalksTheSteps() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.agreeToGlobal()
        f.vm.onAppsConfirmed()
        for (t in TOPIC_DISPLAY_ORDER) f.vm.setTopicDraft(t, false)
        assertTrue(f.vm.state.value.nudgeDraft.enabledTopics.isEmpty())
        f.vm.continueFromTopics()
        assertEquals(emptyList<Topic>(), f.prefs.writes.single().enabledTopics)
        // Back from the delivery step returns to the topics, which show the saved choice.
        f.vm.back()
        assertEquals(OnboardingStep.TOPICS, f.vm.state.value.step)
        assertTrue(f.vm.state.value.nudgeDraft.enabledTopics.isEmpty())
        f.vm.applyTopicPresetDraft(TopicPreset.ALL)
        assertEquals(TOPIC_DISPLAY_ORDER, f.vm.state.value.nudgeDraft.enabledTopics)
        // Back from the topics discards the draft and returns to the picker (never undoes consent or grants).
        f.vm.back()
        assertEquals(OnboardingStep.APP_PICKER, f.vm.state.value.step)
        assertEquals(PrivacyMode.GLOBAL_PROTECTION, f.h.controller.snapshot.mode)
        // Topic edits outside the topics step are ignored.
        f.vm.setTopicDraft(Topic.SPORTS, false)
        assertEquals(1, f.prefs.writes.size)
        // A process death on the topics step resumes there; the Global-only step is ignored in Private Mode.
        val g = fixture(setup = MemorySetupProgress(OnboardingStep.TOPICS.name), persisted = com.cognitivefirewall.android.ui.GLOBAL_READY)
        assertEquals(OnboardingStep.TOPICS, g.vm.state.value.step)
        val p = fixture(setup = MemorySetupProgress(OnboardingStep.TOPICS.name), persisted = com.cognitivefirewall.android.ui.PRIVATE_READY)
        assertFalse(p.vm.state.value.visible)
    }

    /** The instant-nudge example is checked against the real resources in ReadingNotificationContentTest. */
    @Test
    fun nudgePreviewsUseTheRealTemplates() {
        assertEquals("Unbubble · This is an opinion · Not fact-checked", overlayLabelPreview("Unbubble", com.cognitivefirewall.android.core.contracts.UiLocale.EN_US))
        assertTrue(overlayLabelPreview("戳泡泡", com.cognitivefirewall.android.core.contracts.UiLocale.ZH_CN).startsWith("戳泡泡 · "))
    }
}

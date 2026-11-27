package com.cognitivefirewall.android.ui.home

import com.cognitivefirewall.android.app.CaptureFeatures
import com.cognitivefirewall.android.app.CaptureMethod
import com.cognitivefirewall.android.app.ConsentResultOutcome
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.app.FakeGrant
import com.cognitivefirewall.android.app.Harness
import com.cognitivefirewall.android.app.PersistedProtection
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.WakeIntent
import com.cognitivefirewall.android.core.contracts.WakeSource
import com.cognitivefirewall.android.ui.GLOBAL_READY
import com.cognitivefirewall.android.ui.PRIVATE_READY
import com.cognitivefirewall.android.ui.RecordingProtectionPort
import com.cognitivefirewall.android.ui.bootedHarness
import com.cognitivefirewall.android.ui.model.AnalysisStatus
import com.cognitivefirewall.android.ui.model.PlatformStatus
import com.cognitivefirewall.android.ui.model.PreConsentDisclosure
import com.cognitivefirewall.android.ui.model.RecordingStatus
import com.cognitivefirewall.android.ui.model.StartBlocker
import com.cognitivefirewall.android.ui.platform
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    private class Fixture(val vm: HomeViewModel, val port: RecordingProtectionPort, val h: Harness, val platform: MutableStateFlow<PlatformStatus>)

    private suspend fun TestScope.fixture(
        persisted: PersistedProtection? = GLOBAL_READY,
        platform: MutableStateFlow<PlatformStatus> = platform(),
        attachUi: Boolean = true,
        // Most tests below exercise the MediaProjection path (recording mode, All apps scope); Selective Apps
        // can only use the reading companion.
        method: CaptureMethod = if (persisted?.selectiveApps == true) CaptureMethod.READING_COMPANION else CaptureMethod.SCREEN_RECORDING,
    ): Fixture {
        val h = bootedHarness(backgroundScope, persisted, attachUi = attachUi)
        val port = RecordingProtectionPort(h.controller)
        val features = MutableStateFlow(CaptureFeatures(method = method))
        return Fixture(HomeViewModel(port, platform, features, engineAvailable = { h.pipeline.automaticAnalysisAvailable }, scope = backgroundScope), port, h, platform)
    }

    /** User taps Start, then Continue on the pre-consent disclosure, then the OS dialog grants. */
    private fun Fixture.startActive(): String {
        vm.onStartTapped()
        vm.onPreConsentContinue()
        assertEquals(ConsentResultOutcome.STARTING, h.controller.onMediaProjectionConsentResult(true, FakeGrant))
        val id = h.capture.starts.last()
        assertTrue(h.controller.onProjectionStarted(id))
        return id
    }

    // -- Start requires a user action --------------------------------------------------------------

    @Test
    fun nothingStartsWithoutAUserTap() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        // State changes, a CTA open, a wake trigger and settings changes must never start a session.
        f.vm.markOpenedFromStartCta()
        f.h.controller.dispatch(ProtectionEvent.WakeTrigger(WakeSource.ANDROID_FOREGROUND_APP, WakeIntent.PREPARE))
        f.h.controller.dispatch(ProtectionEvent.AutoScanSet(false))
        f.h.controller.dispatch(ProtectionEvent.AutoScanSet(true))
        f.platform.value = f.platform.value.copy(accessibilityConnected = true)
        assertEquals(0, f.port.startCalls)
        assertEquals(0, f.h.ui.projectionLaunches)
        assertTrue(f.h.capture.starts.isEmpty())
        assertEquals(CaptureSessionState.INACTIVE, f.h.controller.snapshot.session.state)
        // The wake only surfaced a visible CTA (it can never open consent).
        assertEquals(1, f.h.notifier.ctaShown)
        assertTrue(f.vm.state.value.openedFromStartCta)
        // With the accessibility service on, screen recording mode is not offered (reboot risk).
        assertEquals(StartBlocker.RECORDING_NEEDS_SERVICE_OFF, f.vm.state.value.startBlocker)
        f.platform.value = f.platform.value.copy(accessibilityConnected = false)
        assertTrue(f.vm.state.value.canStart)
    }

    @Test
    fun startTapShowsTheProminentDisclosureFirst() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.onStartTapped()
        assertEquals(PreConsentDisclosure.SCREEN_CAPTURE, f.vm.state.value.pendingDisclosure)
        assertEquals("the disclosure precedes the system dialog", 0, f.port.startCalls)
        assertEquals(0, f.h.ui.projectionLaunches)
        // Cancel: nothing happens.
        f.vm.onPreConsentCancel()
        assertNull(f.vm.state.value.pendingDisclosure)
        assertEquals(0, f.port.startCalls)
        // Continue (a second explicit tap) → START_SESSION_REQUESTED{user_action} → OS consent.
        f.vm.onStartTapped()
        f.vm.onPreConsentContinue()
        assertEquals(1, f.port.startCalls)
        assertEquals(1, f.h.ui.projectionLaunches)
        assertEquals(CaptureSessionState.AWAITING_OS_CONSENT, f.h.controller.snapshot.session.state)
        assertEquals(RecordingStatus.WAITING_FOR_PERMISSION, f.vm.state.value.recording)
        assertEquals(AnalysisStatus.WAITING_FOR_PERMISSION, f.vm.state.value.analysis)
        assertTrue("Stop is available while waiting", f.vm.state.value.canStop)
    }

    @Test
    fun continueWithoutAPendingDisclosureDoesNothing() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.onPreConsentContinue()
        assertEquals(0, f.port.startCalls)
    }

    @Test
    fun startIsBlockedWithoutNotificationsAndInPrivateMode() = runTest(UnconfinedTestDispatcher()) {
        val noNotifications = fixture(platform = platform(notifications = false))
        assertEquals(StartBlocker.NOTIFICATIONS_REQUIRED, noNotifications.vm.state.value.startBlocker)
        noNotifications.vm.onStartTapped()
        assertNull(noNotifications.vm.state.value.pendingDisclosure)
        assertEquals(0, noNotifications.port.startCalls)

        val private = fixture(persisted = PRIVATE_READY)
        assertEquals(StartBlocker.NOT_GLOBAL_MODE, private.vm.state.value.startBlocker)
        assertEquals(AnalysisStatus.PRIVATE_MODE, private.vm.state.value.analysis)
        assertEquals(RecordingStatus.OFF, private.vm.state.value.recording)
        private.vm.onStartTapped()
        assertEquals(0, private.port.startCalls)
    }

    @Test
    fun outdatedDisclosureBlocksStart() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(persisted = GLOBAL_READY.copy(disclosureAcceptedVersion = "consent-old"))
        assertEquals(StartBlocker.DISCLOSURE_REQUIRED, f.vm.state.value.startBlocker)
        assertEquals(AnalysisStatus.NOT_AUTHORIZED, f.vm.state.value.analysis)
    }

    // -- Recording vs analysis indicators -----------------------------------------------------------

    @Test
    fun activeSessionShowsRecordingAndHonestAnalysisStatus() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.startActive()
        val s = f.vm.state.value
        assertEquals(RecordingStatus.SCREEN_CAPTURE_LIVE, s.recording)
        // The gates allow analysis but this build's engine is the fail-closed placeholder: never "Analyzing".
        assertTrue(f.h.controller.gates().canAutoAnalyze)
        assertEquals(AnalysisStatus.ENGINE_NOT_AVAILABLE, s.analysis)
        assertTrue(s.canStop && s.canPause && !s.canResume)
    }

    /**
     * Regression: when the engine became available (then: relay enrollment) Home kept the old analysis
     * line because nothing it combined had emitted. An engine availability flow re-composes the state. This build has
     * no engine (nothing emits); the seam stays for the on-device engine.
     */
    @Test
    fun engineAvailabilityChangesUpdateTheAnalysisLineWithoutAnyOtherStateChange() = runTest(UnconfinedTestDispatcher()) {
        val h = bootedHarness(backgroundScope, GLOBAL_READY)
        val port = RecordingProtectionPort(h.controller)
        var engine = false
        val engineFlow = MutableStateFlow(false)
        val vm = HomeViewModel(
            port, platform(), MutableStateFlow(CaptureFeatures(method = CaptureMethod.SCREEN_RECORDING)),
            engineAvailable = { engine }, scope = backgroundScope, engineChanges = engineFlow,
        )
        vm.onStartTapped()
        vm.onPreConsentContinue()
        assertEquals(ConsentResultOutcome.STARTING, h.controller.onMediaProjectionConsentResult(true, FakeGrant))
        assertTrue(h.controller.onProjectionStarted(h.capture.starts.last()))
        assertEquals(AnalysisStatus.ENGINE_NOT_AVAILABLE, vm.state.value.analysis)
        engine = true
        engineFlow.value = true // an engine became available
        assertEquals(AnalysisStatus.ANALYZING, vm.state.value.analysis)
        engine = false
        engineFlow.value = false // and went away again
        assertEquals(AnalysisStatus.ENGINE_NOT_AVAILABLE, vm.state.value.analysis)
    }

    @Test
    fun pauseKeepsRecordingButStopsAnalysis() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.startActive()
        f.vm.onPauseTapped()
        assertEquals(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP), f.port.events.last())
        assertEquals(RecordingStatus.SCREEN_CAPTURE_LIVE, f.vm.state.value.recording)
        assertEquals(AnalysisStatus.PAUSED_BY_USER, f.vm.state.value.analysis)
        assertTrue(f.vm.state.value.canResume)
        f.vm.onResumeTapped()
        assertEquals(ProtectionEvent.ResumeRequested(ActionSource.USER_IN_APP), f.port.events.last())
        assertEquals(AnalysisStatus.ENGINE_NOT_AVAILABLE, f.vm.state.value.analysis)
    }

    @Test
    fun autoScanOffAndScreenLockAreShownSeparately() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.startActive()
        f.h.controller.dispatch(ProtectionEvent.AutoScanSet(false))
        assertEquals(AnalysisStatus.AUTO_SCAN_OFF, f.vm.state.value.analysis)
        assertEquals(RecordingStatus.SCREEN_CAPTURE_LIVE, f.vm.state.value.recording)
        f.h.controller.dispatch(ProtectionEvent.AutoScanSet(true))
        f.h.controller.dispatch(ProtectionEvent.ScreenChanged(interactive = true, locked = true))
        assertEquals(AnalysisStatus.SCREEN_LOCKED, f.vm.state.value.analysis)
    }

    @Test
    fun stopIsOneTapAndEndsCapture() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.startActive()
        val stopsBefore = f.h.capture.stops
        f.vm.onStopTapped()
        assertEquals(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP), f.port.events.last())
        assertTrue(f.h.capture.stops > stopsBefore)
        assertEquals(CaptureSessionState.ENDED, f.h.controller.snapshot.session.state)
        assertEquals(RecordingStatus.OFF, f.vm.state.value.recording)
        assertFalse(f.vm.state.value.canStop)
        assertNull("a user Stop is not reported as a failed start", f.vm.state.value.lastStartOutcome)
    }

    // -- Denied consent: equivalent route into Private Mode ----------------------------------------

    @Test
    fun deniedScreenPermissionOffersPrivateMode() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.onStartTapped()
        f.vm.onPreConsentContinue()
        f.h.controller.onMediaProjectionConsentResult(false, null)
        assertEquals(CaptureSessionState.INACTIVE, f.h.controller.snapshot.session.state)
        assertEquals(StartAttemptOutcome.PERMISSION_DENIED, f.vm.state.value.lastStartOutcome)
        f.vm.onUsePrivateModeInstead()
        assertEquals(ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL), f.port.events.last())
        assertEquals(PrivacyMode.PRIVATE_MANUAL, f.h.controller.snapshot.mode)
        assertNull(f.vm.state.value.lastStartOutcome)
    }

    @Test
    fun consentUiUnavailableFailsClosedAsDenied() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(attachUi = false)
        f.vm.onStartTapped()
        f.vm.onPreConsentContinue()
        assertEquals(CaptureSessionState.INACTIVE, f.h.controller.snapshot.session.state)
        assertEquals(StartAttemptOutcome.PERMISSION_DENIED, f.vm.state.value.lastStartOutcome)
        assertTrue(f.h.capture.starts.isEmpty())
    }

    // -- Selective Apps / lock note -----------------------------------------------------------------

    @Test
    fun selectiveAppsShowsTheAccessibilityDisclosureUnlessConnected() = runTest(UnconfinedTestDispatcher()) {
        val selective = GLOBAL_READY.copy(selectiveApps = true)
        val notConnected = fixture(persisted = selective)
        notConnected.vm.onStartTapped()
        assertEquals(PreConsentDisclosure.ACCESSIBILITY_TEXT, notConnected.vm.state.value.pendingDisclosure)
        assertEquals(0, notConnected.h.ui.settingsOpens)
        notConnected.vm.onPreConsentContinue()
        assertEquals(1, notConnected.h.ui.settingsOpens)

        // Service already connected (possibly enabled straight from system Settings, without our
        // disclosure): the Start tap still shows the accessibility disclosure first and starts nothing;
        // the affirmative "Agree and Continue" starts the text session without settings.
        val connected = fixture(persisted = selective, platform = platform(a11yConnected = true))
        connected.h.a11y.connected = true
        connected.vm.onStartTapped()
        assertEquals(PreConsentDisclosure.ACCESSIBILITY_TEXT_CONNECTED, connected.vm.state.value.pendingDisclosure)
        assertEquals(0, connected.port.startCalls)
        assertEquals(CaptureSessionState.INACTIVE, connected.h.controller.snapshot.session.state)
        connected.vm.onPreConsentContinue()
        assertNull(connected.vm.state.value.pendingDisclosure)
        assertEquals(1, connected.port.startCalls)
        assertEquals(0, connected.h.ui.settingsOpens)
        assertEquals(RecordingStatus.READING_COMPANION_LIVE, connected.vm.state.value.recording)
    }

    @Test
    fun lockNoteOnlyForScreenCaptureOnAndroid15Plus() = runTest(UnconfinedTestDispatcher()) {
        assertTrue(fixture(platform = platform(sdkInt = 35)).vm.state.value.showLockNote)
        assertFalse(fixture(platform = platform(sdkInt = 34)).vm.state.value.showLockNote)
        assertFalse(fixture(persisted = GLOBAL_READY.copy(selectiveApps = true), platform = platform(sdkInt = 36)).vm.state.value.showLockNote)
        assertFalse(fixture(persisted = PRIVATE_READY, platform = platform(sdkInt = 36)).vm.state.value.showLockNote)
    }

    // -- v2.5: reading companion default, recording mode, Quick Settings tile ---------------------------

    @Test
    fun readingCompanionStartOpensAccessibilitySettingsNeverTheProjectionDialog() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(method = CaptureMethod.READING_COMPANION) // All apps except sensitive
        f.vm.onStartTapped()
        assertEquals(PreConsentDisclosure.ACCESSIBILITY_TEXT, f.vm.state.value.pendingDisclosure)
        f.vm.onPreConsentContinue()
        assertEquals(listOf(SessionAuthorization.ANDROID_ACCESSIBILITY), f.port.startAuthorizations)
        assertEquals(1, f.h.ui.settingsOpens)
        assertEquals(0, f.h.ui.projectionLaunches)
    }

    @Test
    fun recordingModeStartNamesTheProjectionAuthorization() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(method = CaptureMethod.SCREEN_RECORDING)
        f.vm.onStartTapped()
        f.vm.onPreConsentContinue()
        assertEquals(listOf(SessionAuthorization.ANDROID_MEDIA_PROJECTION), f.port.startAuthorizations)
        assertEquals(1, f.h.ui.projectionLaunches)
        assertEquals(0, f.h.ui.settingsOpens)
    }

    @Test
    fun recordingModeIsBlockedUnderSelectiveApps() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(persisted = GLOBAL_READY.copy(selectiveApps = true), method = CaptureMethod.SCREEN_RECORDING)
        assertEquals(StartBlocker.RECORDING_NEEDS_ALL_APPS, f.vm.state.value.startBlocker)
        f.vm.onStartTapped()
        f.vm.onPreConsentContinue()
        assertEquals(0, f.port.startCalls)
    }

    /** The Quick Settings tile only opens the app: the recording disclosure shows, nothing starts until "Agree and Continue". */
    @Test
    fun tileOpensOnlyTheRecordingDisclosure() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(method = CaptureMethod.READING_COMPANION) // the setting does not matter for the tile
        f.vm.openRecordingStartFromTile()
        assertEquals(PreConsentDisclosure.SCREEN_CAPTURE, f.vm.state.value.pendingDisclosure)
        assertEquals(0, f.port.startCalls)
        assertEquals(0, f.h.ui.projectionLaunches)
        f.vm.onPreConsentCancel()
        assertEquals(0, f.port.startCalls)
        f.vm.openRecordingStartFromTile()
        f.vm.onPreConsentContinue()
        assertEquals(listOf(SessionAuthorization.ANDROID_MEDIA_PROJECTION), f.port.startAuthorizations)
        assertEquals(1, f.h.ui.projectionLaunches)
    }

    @Test
    fun tileExplainsWhyRecordingCannotStartAndStartsNothing() = runTest(UnconfinedTestDispatcher()) {
        val selective = fixture(persisted = GLOBAL_READY.copy(selectiveApps = true))
        selective.vm.openRecordingStartFromTile()
        assertNull(selective.vm.state.value.pendingDisclosure)
        assertEquals(StartBlocker.RECORDING_NEEDS_ALL_APPS, selective.vm.state.value.tileBlocker)
        val private = fixture(persisted = PRIVATE_READY)
        private.vm.openRecordingStartFromTile()
        assertEquals(StartBlocker.NOT_GLOBAL_MODE, private.vm.state.value.tileBlocker)
        assertEquals(0, selective.port.startCalls + private.port.startCalls)
        assertEquals(0, selective.h.ui.projectionLaunches + private.h.ui.projectionLaunches)
    }

    @Test
    fun experimentalLabelReflectsCapability() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        assertTrue(f.vm.state.value.experimental)
        assertFalse(f.vm.state.value.unsupported)
    }
}

package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.LaunchReason
import com.cognitivefirewall.android.core.contracts.OsSessionEndCause
import com.cognitivefirewall.android.core.contracts.PausedBy
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSettings
import com.cognitivefirewall.android.core.contracts.RejectionReason
import com.cognitivefirewall.android.core.contracts.ScreenState
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.StartTrigger
import com.cognitivefirewall.android.core.contracts.WakeIntent
import com.cognitivefirewall.android.core.contracts.WakeResult
import com.cognitivefirewall.android.core.contracts.WakeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProtectionControllerTest {
    private val globalReady = PersistedProtection(
        mode = PrivacyMode.GLOBAL_PROTECTION,
        disclosureAcceptedVersion = CONSENT_POLICY_VERSION,
        selectiveApps = false,
        settings = ProtectionSettings(autoScan = true, automaticAlerts = true, alertThreshold = 80, alwaysOn = false),
    )

    private suspend fun TestScope.booted(
        persisted: PersistedProtection? = globalReady,
        capability: GlobalCaptureCapability = GlobalCaptureCapability.EXPERIMENTAL,
        attachUi: Boolean = true,
        monoNowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    ): Harness {
        val h = newHarness(backgroundScope, persisted, capability, monoNowMs = monoNowMs)
        h.controller.boot(LaunchReason.COLD_START)
        if (attachUi) h.controller.attachConsentUi(h.ui)
        return h
    }

    /** User tap → consent dialog → OK → service set up → OS_CONSENT_GRANTED. Returns the session id. */
    private fun Harness.startActiveProjection(): String {
        controller.startFromUserTap(MP)
        assertEquals(ConsentResultOutcome.STARTING, controller.onMediaProjectionConsentResult(true, FakeGrant))
        val id = capture.starts.last()
        assertTrue(controller.onProjectionStarted(id))
        assertEquals(CaptureSessionState.ACTIVE, controller.snapshot.session.state)
        return id
    }

    // -- boot -------------------------------------------------------------------------------------

    @Test
    fun appLaunchedNeverRestoresASessionOrRequestsConsent() = runTest {
        val h = booted()
        val s = h.controller.snapshot
        assertEquals(PrivacyMode.GLOBAL_PROTECTION, s.mode)
        assertEquals(CONSENT_POLICY_VERSION, s.disclosureAcceptedVersion)
        assertEquals(CaptureSessionState.INACTIVE, s.session.state)
        assertNull(s.session.captureSessionId)
        assertFalse(h.controller.gates().isRecording)
        assertFalse(h.controller.gates().canAutoAnalyze)
        assertEquals(0, h.ui.projectionLaunches)
        assertTrue(h.capture.starts.isEmpty())
        assertEquals(0, h.notifier.ctaShown)
        // Boot invalidates anything from a previous process and clears the stale status notification.
        assertTrue(h.pipeline.effects.any { it is ProtectionEffect.InvalidatePending })
        assertTrue(ProtectionEffect.DiscardQueuedContent in h.pipeline.effects)
        assertNull(h.notifier.lastStatus)
        assertTrue(h.controller.state.value.booted)
    }

    @Test
    fun capabilityIsNeverReportedSupported() = runTest {
        val h = booted(capability = GlobalCaptureCapability.SUPPORTED)
        assertEquals(GlobalCaptureCapability.EXPERIMENTAL, h.controller.snapshot.globalCapability)
        assertEquals(GlobalCaptureCapability.EXPERIMENTAL, ProtectionController.honestCapability(GlobalCaptureCapability.SUPPORTED))
        assertEquals(GlobalCaptureCapability.UNSUPPORTED, ProtectionController.honestCapability(GlobalCaptureCapability.UNSUPPORTED))
    }

    @Test
    fun unsupportedCapabilityBlocksStartWithoutConsent() = runTest {
        val h = booted(capability = GlobalCaptureCapability.UNSUPPORTED)
        assertEquals(CaptureSessionState.UNSUPPORTED, h.controller.snapshot.session.state)
        val out = h.controller.startFromUserTap(MP) as DispatchOutcome.Applied
        assertEquals(RejectionReason.CAPABILITY_UNSUPPORTED, out.transition.rejected)
        assertEquals(0, h.ui.projectionLaunches)
    }

    @Test
    fun firstRunHasNoModeAndCannotStart() = runTest {
        val h = booted(persisted = null)
        assertEquals(PrivacyMode.UNSELECTED, h.controller.snapshot.mode)
        val out = h.controller.startFromUserTap(MP) as DispatchOutcome.Applied
        assertEquals(RejectionReason.MODE_UNSELECTED, out.transition.rejected)
        assertEquals(0, h.ui.projectionLaunches)
    }

    @Test
    fun persistedValuesAreSanitizedAndEventsBeforeBootAreReplayed() = runTest {
        val h = newHarness(backgroundScope, globalReady.copy(disclosureAcceptedVersion = "", settings = globalReady.settings.copy(alertThreshold = 150)))
        assertEquals(DispatchOutcome.Deferred, h.controller.dispatch(ProtectionEvent.AutoScanSet(false)))
        h.controller.boot()
        val s = h.controller.snapshot
        assertNull(s.disclosureAcceptedVersion)
        assertEquals(80, s.settings.alertThreshold)
        assertFalse(s.settings.autoScan)
    }

    @Test
    fun unknownScreenStateAtBootFailsClosed() = runTest {
        val h = newHarness(backgroundScope, globalReady, screen = ScreenState(interactive = false, locked = true))
        h.controller.boot()
        assertFalse(h.controller.snapshot.screen.interactive)
        assertTrue(h.controller.snapshot.screen.locked)
    }

    // -- wake / CTA -------------------------------------------------------------------------------

    @Test
    fun wakeNeverLaunchesConsentOnlyShowsTheStartAction() = runTest {
        val h = booted()
        val out = h.controller.dispatch(ProtectionEvent.WakeTrigger(WakeSource.ANDROID_FOREGROUND_APP, WakeIntent.PREPARE)) as DispatchOutcome.Applied
        assertEquals(WakeResult.REQUIRES_USER_CONSENT, out.transition.wakeResult)
        assertEquals(1, h.notifier.ctaShown)
        assertTrue(h.controller.state.value.startActionPosted)
        h.controller.dispatch(ProtectionEvent.StartSessionRequested(StartTrigger.WAKE))
        assertEquals(2, h.notifier.ctaShown)
        assertEquals(0, h.ui.projectionLaunches)
        assertTrue(h.capture.starts.isEmpty())
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
    }

    @Test
    fun consentAndOsEventsCannotBeDispatchedFromReceiversOrWakePaths() = runTest {
        val h = booted()
        val refused = listOf(
            ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION),
            ProtectionEvent.OsConsentGranted("forged", SessionAuthorization.ANDROID_MEDIA_PROJECTION),
            ProtectionEvent.OsConsentDenied,
            ProtectionEvent.OsSessionEnded(OsSessionEndCause.UNKNOWN),
            ProtectionEvent.OsSessionRestored("forged"),
            ProtectionEvent.OsSessionInterrupted,
            ProtectionEvent.AppLaunched(LaunchReason.MIGRATION),
            ProtectionEvent.CapabilityReported(GlobalCaptureCapability.SUPPORTED),
        )
        for (e in refused) assertTrue(e.eventType.name, h.controller.dispatch(e) is DispatchOutcome.Refused)
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
        assertEquals(GlobalCaptureCapability.EXPERIMENTAL, h.controller.snapshot.globalCapability)
        assertEquals(0, h.ui.projectionLaunches)
    }

    @Test
    fun wakeAfterOsEndedSessionShowsCtaButNeverRestartsCapture() = runTest {
        val h = booted()
        val id = h.startActiveProjection()
        h.controller.onProjectionStopped(id, OsSessionEndCause.SCREEN_LOCKED)
        assertEquals(CaptureSessionState.ENDED, h.controller.snapshot.session.state)
        val launchesBefore = h.ui.projectionLaunches
        val out = h.controller.dispatch(ProtectionEvent.WakeTrigger(WakeSource.ANDROID_FOREGROUND_APP, WakeIntent.PREPARE)) as DispatchOutcome.Applied
        assertEquals(WakeResult.REQUIRES_USER_CONSENT, out.transition.wakeResult)
        assertEquals(launchesBefore, h.ui.projectionLaunches)
        assertEquals(1, h.capture.starts.size)
        assertEquals(1, h.notifier.ctaShown)
    }

    // -- consent flow ------------------------------------------------------------------------------

    @Test
    fun userTapLaunchesConsentOnceAndOnlyTheServiceSetupGrants() = runTest {
        val h = booted()
        h.controller.dispatch(ProtectionEvent.WakeTrigger(WakeSource.ANDROID_FOREGROUND_APP, WakeIntent.PREPARE)) // CTA posted
        h.controller.startFromUserTap(MP)
        assertEquals(1, h.ui.projectionLaunches)
        assertEquals(CaptureSessionState.AWAITING_OS_CONSENT, h.controller.snapshot.session.state)
        assertEquals(SessionAuthorization.ANDROID_MEDIA_PROJECTION, h.controller.state.value.pendingConsent)
        assertFalse(h.controller.gates().isRecording)

        assertEquals(ConsentResultOutcome.STARTING, h.controller.onMediaProjectionConsentResult(true, FakeGrant))
        val id = h.capture.starts.single()
        // Still awaiting until the service finished getMediaProjection + registerCallback + createVirtualDisplay.
        assertEquals(CaptureSessionState.AWAITING_OS_CONSENT, h.controller.snapshot.session.state)
        assertTrue(h.controller.isProjectionSetupWanted(id))
        assertFalse(h.controller.isProjectionSetupWanted("other-session"))
        assertTrue(h.controller.onProjectionStarted(id))

        val s = h.controller.snapshot
        assertEquals(CaptureSessionState.ACTIVE, s.session.state)
        assertEquals(id, s.session.captureSessionId)
        assertTrue(h.controller.gates().isRecording)
        assertTrue(h.controller.gates().canAutoAnalyze)
        // Gates allow analysis, but the automatic engine is the fail-closed placeholder: the ongoing
        // notification must not claim "Analysis: on".
        assertEquals(StatusModel(CaptureSessionState.ACTIVE, SessionAuthorization.ANDROID_MEDIA_PROJECTION, true, true, false, null), h.notifier.lastStatus)
        assertEquals(false, h.notifier.lastStatus?.analyzing)
        assertEquals(StatusModel.AnalysisLine.NOT_IN_THIS_BUILD, h.notifier.lastStatus?.analysisLine)
        assertTrue(h.notifier.ctaCancelled >= 1)
        assertEquals(1, h.ui.projectionLaunches)
        // A duplicate result for the same request is stale: the grant is never used twice.
        assertEquals(ConsentResultOutcome.IGNORED_STALE, h.controller.onMediaProjectionConsentResult(true, FakeGrant))
        assertEquals(1, h.capture.starts.size)
    }

    @Test
    fun deniedConsentReturnsToInactiveWithoutCapture() = runTest {
        val h = booted()
        h.controller.startFromUserTap(MP)
        assertEquals(ConsentResultOutcome.DENIED, h.controller.onMediaProjectionConsentResult(false, null))
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
        assertTrue(h.capture.starts.isEmpty())
    }

    @Test
    fun withoutAVisibleActivityConsentFailsClosed() = runTest {
        val h = booted(attachUi = false)
        h.controller.startFromUserTap(MP)
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
        assertNull(h.controller.state.value.pendingConsent)
        assertEquals(0, h.ui.projectionLaunches)
    }

    @Test
    fun consentUiRefusingOutsideATapFailsClosed() = runTest {
        val h = booted()
        h.ui.accept = false
        h.controller.startFromUserTap(MP)
        assertEquals(1, h.ui.projectionLaunches)
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
    }

    @Test
    fun detachedActivityNoLongerReceivesConsentRequests() = runTest {
        val h = booted()
        h.controller.detachConsentUi(h.ui)
        h.controller.startFromUserTap(MP)
        assertEquals(0, h.ui.projectionLaunches)
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
    }

    @Test
    fun lateConsentResultAfterStopIsIgnored() = runTest {
        val h = booted()
        h.controller.startFromUserTap(MP)
        h.controller.dispatch(ProtectionEvent.StopRequested(ActionSource.NOTIFICATION_ACTION))
        assertEquals(CaptureSessionState.ENDED, h.controller.snapshot.session.state)
        assertEquals(1, h.capture.stops) // the open consent flow is abandoned with STOP_OS_CAPTURE
        assertEquals(ConsentResultOutcome.IGNORED_STALE, h.controller.onMediaProjectionConsentResult(true, FakeGrant))
        assertTrue(h.capture.starts.isEmpty())
    }

    @Test
    fun serviceSetupIsNotAdoptedAfterStop() = runTest {
        val h = booted()
        h.controller.startFromUserTap(MP)
        h.controller.onMediaProjectionConsentResult(true, FakeGrant)
        val id = h.capture.starts.single()
        h.controller.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
        assertFalse(h.controller.isProjectionSetupWanted(id))
        assertFalse(h.controller.onProjectionStarted(id))
        assertEquals(CaptureSessionState.ENDED, h.controller.snapshot.session.state)
        assertNull(h.controller.snapshot.session.captureSessionId)
    }

    @Test
    fun captureStartFailureEndsTheSession() = runTest {
        val h = booted()
        h.capture.failStart = true
        h.controller.startFromUserTap(MP)
        assertEquals(ConsentResultOutcome.FAILED, h.controller.onMediaProjectionConsentResult(true, FakeGrant))
        assertEquals(CaptureSessionState.ENDED, h.controller.snapshot.session.state)
        assertTrue(h.controller.platformErrors > 0)
    }

    @Test
    fun serviceSetupFailureEndsTheSession() = runTest {
        val h = booted()
        h.controller.startFromUserTap(MP)
        h.controller.onMediaProjectionConsentResult(true, FakeGrant)
        h.controller.onProjectionSetupFailed(h.capture.starts.single())
        assertEquals(CaptureSessionState.ENDED, h.controller.snapshot.session.state)
        assertFalse(h.controller.gates().isRecording)
    }

    // -- stop / pause / OS callbacks ---------------------------------------------------------------

    @Test
    fun stopStopsCaptureAndForwardsTeardownInCanonicalOrder() = runTest {
        val h = booted()
        h.startActiveProjection()
        h.pipeline.effects.clear()
        h.controller.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
        assertEquals(1, h.capture.stops)
        assertTrue(h.capture.clears >= 1)
        assertEquals(CaptureSessionState.ENDED, h.controller.snapshot.session.state)
        val types = h.pipeline.effects.map { it.effectType.name }
        assertEquals(listOf("STOP_OS_CAPTURE", "SUSPEND_ANALYSIS", "CLEAR_FRAME_BUFFERS", "INVALIDATE_PENDING", "DISCARD_QUEUED_CONTENT"), types)
        assertNull(h.notifier.lastStatus)
        assertFalse(h.controller.gates().isRecording)
    }

    @Test
    fun notificationPauseIsAUserPauseThatWakeCannotLift() = runTest {
        val h = booted()
        h.startActiveProjection()
        h.controller.dispatch(ProtectionEvent.PauseRequested(ActionSource.NOTIFICATION_ACTION))
        assertEquals(PausedBy.USER, h.controller.snapshot.session.pausedBy)
        assertTrue(ProtectionEffect.SuspendAnalysis in h.pipeline.effects)
        assertEquals(true, h.notifier.lastStatus?.canResume)
        h.controller.dispatch(ProtectionEvent.WakeTrigger(WakeSource.ANDROID_FOREGROUND_APP, WakeIntent.PREPARE))
        assertEquals(CaptureSessionState.PAUSED, h.controller.snapshot.session.state)
        h.controller.dispatch(ProtectionEvent.ResumeRequested(ActionSource.NOTIFICATION_ACTION))
        assertEquals(CaptureSessionState.ACTIVE, h.controller.snapshot.session.state)
        assertTrue(ProtectionEffect.ResumeAnalysis in h.pipeline.effects)
        assertEquals(0, h.capture.stops)
    }

    @Test
    fun capturedContentVisibilityMapsToAutomationPauseAndWake() = runTest {
        val h = booted()
        val id = h.startActiveProjection()
        h.controller.onCapturedContentVisibilityChanged(id, false)
        assertEquals(PausedBy.AUTOMATION, h.controller.snapshot.session.pausedBy)
        h.controller.onCapturedContentVisibilityChanged("some-other-session", true)
        assertEquals(CaptureSessionState.PAUSED, h.controller.snapshot.session.state)
        h.controller.onCapturedContentVisibilityChanged(id, true)
        assertEquals(CaptureSessionState.ACTIVE, h.controller.snapshot.session.state)
    }

    @Test
    fun osStopEndsSessionAndStaleIdsAreIgnored() = runTest {
        val h = booted()
        val id = h.startActiveProjection()
        h.controller.onProjectionStopped("stale-session", OsSessionEndCause.UNKNOWN)
        assertEquals(CaptureSessionState.ACTIVE, h.controller.snapshot.session.state)
        h.controller.onProjectionStopped(id, OsSessionEndCause.UNKNOWN)
        assertEquals(CaptureSessionState.ENDED, h.controller.snapshot.session.state)
        assertNull(h.notifier.lastStatus)
    }

    @Test
    fun reentrantOsCallbackDuringStopIsSafe() = runTest {
        val h = booted()
        val id = h.startActiveProjection()
        h.capture.onStopAll = { h.controller.onProjectionStopped(id, OsSessionEndCause.UNKNOWN) }
        h.controller.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
        assertEquals(CaptureSessionState.ENDED, h.controller.snapshot.session.state)
        assertEquals(1, h.capture.stops)
    }

    @Test
    fun screenLockSuspendsAnalysisButKeepsRecordingIndicator() = runTest {
        val h = booted()
        h.startActiveProjection()
        h.controller.dispatch(ProtectionEvent.ScreenChanged(interactive = true, locked = true))
        assertTrue(ProtectionEffect.SuspendAnalysis in h.pipeline.effects)
        assertEquals(true, h.notifier.lastStatus?.recording)
        assertEquals(false, h.notifier.lastStatus?.analyzing)
        h.controller.dispatch(ProtectionEvent.ScreenChanged(interactive = true, locked = false))
        assertTrue(h.controller.gates().canAutoAnalyze)
    }

    @Test
    fun modeSwitchToPrivateStopsCaptureAndCancelsCta() = runTest {
        val h = booted()
        h.controller.dispatch(ProtectionEvent.WakeTrigger(WakeSource.ANDROID_FOREGROUND_APP, WakeIntent.PREPARE))
        h.startActiveProjection()
        h.controller.dispatch(ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL))
        assertEquals(PrivacyMode.PRIVATE_MANUAL, h.controller.snapshot.mode)
        assertEquals(1, h.capture.stops)
        assertFalse(h.controller.state.value.startActionPosted)
        // Private Mode can never start capture.
        val out = h.controller.startFromUserTap(MP) as DispatchOutcome.Applied
        assertEquals(RejectionReason.PRIVATE_MODE_NO_CAPTURE, out.transition.rejected)
    }

    // -- persistence -------------------------------------------------------------------------------

    @Test
    fun persistsSettingsButNeverTheSession() = runTest {
        val h = booted(persisted = null)
        h.controller.dispatch(ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION))
        h.controller.dispatch(ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION))
        // Global A defaults to Selective Apps; recording mode needs the explicit all-apps choice.
        h.controller.dispatch(ProtectionEvent.SelectiveAppsSet(false))
        h.controller.dispatch(ProtectionEvent.AlertThresholdSet(65))
        h.startActiveProjection()
        runCurrent()
        assertNotNull(h.store.value)
        val saved = h.store.value!!
        assertEquals(PrivacyMode.GLOBAL_PROTECTION, saved.mode)
        assertEquals(65, saved.settings.alertThreshold)
        // PersistedProtectionState: always-on (the Global A default) and the user's last explicit action.
        assertFalse(saved.selectiveApps)
        assertTrue(saved.settings.alwaysOn)
        assertEquals(com.cognitivefirewall.android.core.contracts.UserProtectionAction.START, saved.lastUserAction)

        // A new process from the same store: settings restored, session NOT (always-on auto-start is not
        // wired on this platform: nothing reports ACCESSIBILITY_SERVICE_AVAILABLE).
        val h2 = newHarness(backgroundScope, saved)
        h2.controller.boot(LaunchReason.APP_UPDATE)
        assertEquals(65, h2.controller.snapshot.settings.alertThreshold)
        assertEquals(saved.lastUserAction, h2.controller.snapshot.lastUserAction)
        assertTrue(h2.controller.snapshot.settings.alwaysOn)
        assertEquals(CaptureSessionState.INACTIVE, h2.controller.snapshot.session.state)
        assertTrue(h2.capture.starts.isEmpty())
    }

    // -- Selective Apps (accessibility text session) ----------------------------------------------

    @Test
    fun selectiveAppsStartWithConnectedServiceGrantsTextSessionWithoutProjection() = runTest {
        val h = booted()
        h.controller.dispatch(ProtectionEvent.SelectiveAppsSet(true))
        h.a11y.connected = true
        h.controller.startFromUserTap()
        val s = h.controller.snapshot
        assertEquals(CaptureSessionState.ACTIVE, s.session.state)
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, s.session.authorization)
        assertEquals(0, h.ui.projectionLaunches)
        assertTrue(h.capture.starts.isEmpty())
    }

    @Test
    fun selectiveAppsOpensSettingsAndReturnWithoutEnablingIsDenied() = runTest {
        val h = booted()
        h.controller.dispatch(ProtectionEvent.SelectiveAppsSet(true))
        h.controller.startFromUserTap()
        assertEquals(1, h.ui.settingsOpens)
        assertEquals(CaptureSessionState.AWAITING_OS_CONSENT, h.controller.snapshot.session.state)
        h.controller.attachConsentUi(h.ui) // resumed without having left: still waiting
        assertEquals(CaptureSessionState.AWAITING_OS_CONSENT, h.controller.snapshot.session.state)
        h.controller.detachConsentUi(h.ui)
        h.controller.attachConsentUi(h.ui)
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
    }

    @Test
    fun selectiveAppsServiceConnectingCompletesPendingStartAndDisconnectEndsIt() = runTest {
        val h = booted()
        h.controller.dispatch(ProtectionEvent.SelectiveAppsSet(true))
        h.controller.startFromUserTap()
        h.controller.detachConsentUi(h.ui)
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected()
        assertEquals(CaptureSessionState.ACTIVE, h.controller.snapshot.session.state)
        h.a11y.connected = false
        h.controller.onAccessibilityServiceDisconnected()
        assertEquals(CaptureSessionState.ENDED, h.controller.snapshot.session.state)
    }

    /** After reboot / process death the service reconnects; only "Tap to resume" is posted. */
    @Test
    fun accessibilityConnectWithoutPendingStartPostsOnlyTheResumeCta() = runTest {
        val h = booted()
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected()
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
        assertNull(h.controller.snapshot.session.authorization)
        assertFalse(h.controller.gates().canAutoAnalyze)
        assertEquals(1, h.notifier.resumeShown)
        assertEquals(0, h.notifier.ctaShown)
        assertEquals(0, h.ui.projectionLaunches)
        assertEquals(0, h.ui.settingsOpens)
        assertTrue(h.capture.starts.isEmpty())
        // A later ordinary CTA (wake app) uses the normal wording again.
        h.controller.dispatch(ProtectionEvent.WakeTrigger(WakeSource.ANDROID_FOREGROUND_APP, WakeIntent.PREPARE))
        assertEquals(1, h.notifier.ctaShown)
        assertEquals(1, h.notifier.resumeShown)
    }

    @Test
    fun serviceConnectingBeforeBootIsReplayedAsTheResumeCtaOnly() = runTest {
        val h = newHarness(backgroundScope, globalReady)
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected() // system binds the service before the app finished booting
        h.controller.boot(LaunchReason.OS_REBOOT)
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
        assertEquals(1, h.notifier.resumeShown)
        assertTrue(h.capture.starts.isEmpty())
    }

    @Test
    fun resumeCtaIsNotPostedOutsideGlobalOrWhileLiveOrWithAnOutdatedDisclosure() = runTest {
        val priv = booted(persisted = globalReady.copy(mode = PrivacyMode.PRIVATE_MANUAL, disclosureAcceptedVersion = null))
        priv.controller.onAccessibilityServiceConnected()
        assertEquals(0, priv.notifier.resumeShown)

        val outdated = booted(persisted = globalReady.copy(disclosureAcceptedVersion = "consent-2026-10-15.v1"))
        outdated.controller.onAccessibilityServiceConnected()
        assertEquals(0, outdated.notifier.resumeShown)

        val live = booted()
        live.startActiveProjection()
        live.controller.onAccessibilityServiceConnected()
        assertEquals(0, live.notifier.resumeShown)
        assertEquals(CaptureSessionState.ACTIVE, live.controller.snapshot.session.state)
    }

    @Test
    fun defaultStartRequestsTheReadingCompanionInEitherScope() = runTest {
        val h = booted() // All apps except sensitive (selectiveApps = false)
        h.controller.startFromUserTap()
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, h.controller.state.value.pendingConsent)
        assertEquals(1, h.ui.settingsOpens)
        assertEquals(0, h.ui.projectionLaunches)
        h.controller.detachConsentUi(h.ui)
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected()
        assertEquals(CaptureSessionState.ACTIVE, h.controller.snapshot.session.state)
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, h.controller.snapshot.session.authorization)
        assertFalse(h.controller.snapshot.selectiveApps)
        assertEquals(0, h.notifier.resumeShown)
    }

    /** Review fix: a Start tapped long ago never turns a much later service enablement into a session. */
    @Test
    fun aStaleReadingCompanionStartBecomesOnlyTheResumeCta() = runTest {
        var mono = 5_000_000L
        val h = booted(monoNowMs = { mono })
        h.controller.startFromUserTap()
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, h.controller.state.value.pendingConsent)
        h.controller.detachConsentUi(h.ui) // the user went to Settings and never came back
        mono += PendingConsentAge.ACCESSIBILITY_WINDOW_MS + 1
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected() // enabled much later, outside our flow
        assertFalse(h.controller.snapshot.session.state == CaptureSessionState.ACTIVE)
        assertFalse(h.controller.gates().canAutoAnalyze)
        assertNull(h.controller.state.value.pendingConsent)
        assertEquals(1, h.notifier.resumeShown)
        // Inside the window the same flow still completes the user's Start.
        val fresh = booted(monoNowMs = { mono })
        fresh.controller.startFromUserTap()
        fresh.controller.detachConsentUi(fresh.ui)
        mono += PendingConsentAge.ACCESSIBILITY_WINDOW_MS - 1
        fresh.a11y.connected = true
        fresh.controller.onAccessibilityServiceConnected()
        assertEquals(CaptureSessionState.ACTIVE, fresh.controller.snapshot.session.state)
        assertFalse("a clock regression is stale", PendingConsentAge.fresh(10_000, 9_999))
    }

    @Test
    fun recordingModeIsRefusedUnderSelectiveApps() = runTest {
        val h = booted()
        h.controller.dispatch(ProtectionEvent.SelectiveAppsSet(true))
        val out = h.controller.startFromUserTap(MP) as DispatchOutcome.Applied
        assertEquals(RejectionReason.INVALID_TRANSITION, out.transition.rejected)
        assertEquals(0, h.ui.projectionLaunches)
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
    }

    @Test
    fun aProjectionGrantNeverCompletesAReadingCompanionStart() = runTest {
        val h = booted()
        h.controller.startFromUserTap() // accessibility requested
        assertEquals(ConsentResultOutcome.IGNORED_STALE, h.controller.onMediaProjectionConsentResult(true, FakeGrant))
        assertTrue(h.capture.starts.isEmpty())
        assertFalse(h.controller.onProjectionStarted("fake-session-1"))
        assertEquals(CaptureSessionState.AWAITING_OS_CONSENT, h.controller.snapshot.session.state)
    }

    private companion object {
        val MP = SessionAuthorization.ANDROID_MEDIA_PROJECTION
    }
}

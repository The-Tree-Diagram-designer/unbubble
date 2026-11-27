package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.LaunchReason
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSettings
import com.cognitivefirewall.android.core.contracts.RejectionReason
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.UserProtectionAction
import com.cognitivefirewall.android.platform.notifications.StatusNotificationPolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The always-on reading companion wired in the controller (fakes only; no device): service connect →
 * ACCESSIBILITY_SERVICE_AVAILABLE with a fresh id; a connect before boot folded into APP_LAUNCHED; disable → LOST;
 * re-consent prompt; never over a user Pause / Stop; recording mode only while the service is off; no ongoing
 * notification for accessibility sessions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProtectionControllerAlwaysOnTest {
    private val alwaysOn = PersistedProtection(
        mode = PrivacyMode.GLOBAL_PROTECTION,
        disclosureAcceptedVersion = CONSENT_POLICY_VERSION,
        selectiveApps = true,
        settings = ProtectionSettings(autoScan = true, automaticAlerts = true, alertThreshold = 80, alwaysOn = true),
        lastUserAction = UserProtectionAction.START,
    )

    @Test
    fun aServiceConnectAfterBootResumesTheReadingCompanionWithoutConsentUi() = runTest {
        val h = newHarness(backgroundScope, alwaysOn)
        h.controller.boot(LaunchReason.OS_REBOOT)
        h.controller.attachConsentUi(h.ui)
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected()
        val s = h.controller.snapshot.session
        assertEquals(CaptureSessionState.ACTIVE, s.state)
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, s.authorization)
        assertEquals("fake-session-1", s.captureSessionId)
        assertEquals(0, h.ui.settingsOpens)
        assertEquals(0, h.ui.projectionLaunches)
        assertTrue(h.capture.starts.isEmpty())
        assertEquals(0, h.notifier.resumeShown)
        assertTrue(ProtectionEffect.ResumeAnalysis in h.pipeline.effects)
        // No ongoing notification for an accessibility session.
        assertFalse(StatusNotificationPolicy.postsOngoing(h.controller.statusModel()))
        // Disabling the service ends it; a later connect mints a FRESH id.
        h.a11y.connected = false
        h.controller.onAccessibilityServiceDisconnected()
        assertEquals(CaptureSessionState.ENDED, h.controller.snapshot.session.state)
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected()
        assertEquals(CaptureSessionState.ACTIVE, h.controller.snapshot.session.state)
        assertNotEquals("fake-session-1", h.controller.snapshot.session.captureSessionId)
    }

    @Test
    fun aConnectBeforeBootIsFoldedIntoAppLaunched() = runTest {
        val h = newHarness(backgroundScope, alwaysOn)
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected() // the system bound the service before the store was read
        assertFalse(h.controller.state.value.booted)
        h.controller.boot(LaunchReason.OS_REBOOT)
        val s = h.controller.snapshot.session
        assertEquals(CaptureSessionState.ACTIVE, s.state)
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, s.authorization)
        assertEquals("fake-session-1", s.captureSessionId)
        assertEquals(0, h.notifier.resumeShown)

        // A connect that was undone before boot is not folded.
        val g = newHarness(backgroundScope, alwaysOn)
        g.a11y.connected = true
        g.controller.onAccessibilityServiceConnected()
        g.a11y.connected = false
        g.controller.onAccessibilityServiceDisconnected()
        g.controller.boot(LaunchReason.OS_REBOOT)
        assertEquals(CaptureSessionState.INACTIVE, g.controller.snapshot.session.state)
    }

    @Test
    fun aUserPauseOrStopIsNeverOverriddenByARestart() = runTest {
        for (last in listOf(UserProtectionAction.PAUSE, UserProtectionAction.STOP)) {
            val h = newHarness(backgroundScope, alwaysOn.copy(lastUserAction = last))
            h.controller.boot(LaunchReason.OS_REBOOT)
            h.a11y.connected = true
            h.controller.onAccessibilityServiceConnected()
            assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
            assertFalse(h.controller.gates().canAutoAnalyze)
            // After a Pause the user gets "Tap to resume"; after a Stop nothing is posted at all.
            assertEquals(if (last == UserProtectionAction.PAUSE) 1 else 0, h.notifier.resumeShown)
        }
    }

    @Test
    fun alwaysOnOffKeepsTheTapToResumeBehaviour() = runTest {
        val h = newHarness(backgroundScope, alwaysOn.copy(settings = alwaysOn.settings.copy(alwaysOn = false)))
        h.controller.boot(LaunchReason.OS_REBOOT)
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected()
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
        assertEquals(1, h.notifier.resumeShown)
    }

    @Test
    fun anOutdatedDisclosurePostsOneReconsentPromptCancelledOnAcceptance() = runTest {
        val h = newHarness(backgroundScope, alwaysOn.copy(disclosureAcceptedVersion = "consent-2026-10-15.v1"))
        h.controller.boot(LaunchReason.OS_REBOOT)
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected()
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
        assertEquals(1, h.notifier.reconsentShown)
        assertEquals(0, h.notifier.resumeShown)
        h.controller.dispatch(ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION))
        assertEquals(1, h.notifier.reconsentCancelled)
        // Re-consent starts nothing by itself.
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
    }

    /**
     * The real v2 → v3 bump (disclosure copy: always-on after a restart, no status-bar indicator, window
     * screenshots). A user who agreed to v2 updates the app: one re-consent prompt, nothing captured, no consent UI;
     * a stale screen cannot re-accept v2; agreeing to the current text clears the prompt and starts nothing by itself.
     */
    @Test
    fun aStoreThatAcceptedV2GetsOneReconsentPromptAndCapturesNothing() = runTest { reconsentAfterAnUpdateFrom("consent-2026-10-16.v2") }

    /** The real v3 → v4 bump (product rename + the 24-hour history excerpt): the same single prompt for a v3 store. */
    @Test
    fun aStoreThatAcceptedV3GetsOneReconsentPromptAndCapturesNothing() = runTest { reconsentAfterAnUpdateFrom("consent-2026-10-16.v3") }

    private suspend fun kotlinx.coroutines.test.TestScope.reconsentAfterAnUpdateFrom(previous: String) {
        assertNotEquals(previous, CONSENT_POLICY_VERSION)
        val h = newHarness(backgroundScope, alwaysOn.copy(disclosureAcceptedVersion = previous))
        h.controller.boot(LaunchReason.APP_UPDATE)
        h.controller.attachConsentUi(h.ui)
        h.a11y.connected = true
        h.controller.onAccessibilityServiceConnected()
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
        assertFalse(h.controller.gates().isRecording)
        assertFalse(h.controller.gates().canAutoAnalyze)
        assertFalse(h.controller.gates().canAutoAlert)
        assertEquals(1, h.notifier.reconsentShown)
        assertEquals(0, h.notifier.resumeShown)
        assertTrue(h.capture.starts.isEmpty())
        assertFalse(ProtectionEffect.ResumeAnalysis in h.pipeline.effects)
        assertEquals(0, h.ui.settingsOpens)
        assertEquals(0, h.ui.projectionLaunches)

        val stale = h.controller.dispatch(ProtectionEvent.DisclosureAccepted(previous))
        assertEquals(RejectionReason.DISCLOSURE_OUTDATED, (stale as DispatchOutcome.Applied).transition.rejected)
        assertEquals(previous, h.controller.snapshot.disclosureAcceptedVersion)
        assertEquals(0, h.notifier.reconsentCancelled)

        h.controller.dispatch(ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION))
        assertEquals(CONSENT_POLICY_VERSION, h.controller.snapshot.disclosureAcceptedVersion)
        assertEquals(1, h.notifier.reconsentCancelled)
        assertEquals(1, h.notifier.reconsentShown)
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
        assertFalse(h.controller.gates().canAutoAnalyze)
        assertTrue(h.capture.starts.isEmpty())
        assertFalse(ProtectionEffect.ResumeAnalysis in h.pipeline.effects)
        assertEquals(0, h.ui.settingsOpens)
    }

    @Test
    fun theServiceCallbacksAreTheOnlyPathForServiceEvents() = runTest {
        val h = newHarness(backgroundScope, alwaysOn)
        h.controller.boot(LaunchReason.COLD_START)
        assertTrue(h.controller.dispatch(ProtectionEvent.AccessibilityServiceAvailable("forged-id-0001")) is DispatchOutcome.Refused)
        assertTrue(h.controller.dispatch(ProtectionEvent.AccessibilityServiceLost) is DispatchOutcome.Refused)
        assertEquals(CaptureSessionState.INACTIVE, h.controller.snapshot.session.state)
    }

    @Test
    fun alwaysOnPersistsAndTheSettingCanBeTurnedOff() = runTest {
        val h = newHarness(backgroundScope, alwaysOn)
        h.controller.boot(LaunchReason.COLD_START)
        h.controller.dispatch(ProtectionEvent.AlwaysOnSet(false))
        runCurrent()
        assertFalse(h.store.value!!.settings.alwaysOn)
        h.controller.attachConsentUi(h.ui)
        h.a11y.connected = true
        h.controller.startFromUserTap()
        h.controller.dispatch(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        runCurrent()
        assertEquals(UserProtectionAction.PAUSE, h.store.value!!.lastUserAction)
    }

    @Test
    fun recordingModeIsRefusedWhileTheServiceIsOn() = runTest {
        val h = newHarness(backgroundScope, alwaysOn.copy(selectiveApps = false))
        h.controller.boot(LaunchReason.COLD_START)
        h.controller.attachConsentUi(h.ui)
        h.a11y.connected = true
        val out = h.controller.startFromUserTap(SessionAuthorization.ANDROID_MEDIA_PROJECTION)
        assertEquals(DispatchOutcome.Refused(ProtectionController.RECORDING_NEEDS_SERVICE_OFF), out)
        assertEquals(0, h.ui.projectionLaunches)
        h.a11y.connected = false
        h.controller.startFromUserTap(SessionAuthorization.ANDROID_MEDIA_PROJECTION)
        assertEquals(1, h.ui.projectionLaunches)
    }

    @Test
    fun onlyRecordingModeGetsTheOngoingNotification() {
        assertFalse(StatusNotificationPolicy.postsOngoing(null))
        val a11y = StatusModel(CaptureSessionState.ACTIVE, SessionAuthorization.ANDROID_ACCESSIBILITY, true, true, true, null)
        assertFalse(StatusNotificationPolicy.postsOngoing(a11y))
        assertTrue(StatusNotificationPolicy.postsOngoing(a11y.copy(authorization = SessionAuthorization.ANDROID_MEDIA_PROJECTION)))
    }

    /**
     * The recording notification's title is Home's status line ("Unbubble: <state>", HomeCardTest), not
     * the bare name: while the projection is open (also paused) it is "On (screen recording mode)".
     */
    @Test
    fun theRecordingNotificationTitleNamesTheState() {
        val rec = StatusModel(CaptureSessionState.ACTIVE, SessionAuthorization.ANDROID_MEDIA_PROJECTION, true, true, true, null)
        assertEquals(R.string.companion_recording, StatusNotificationPolicy.titleStateRes(rec))
        assertEquals(R.string.companion_recording, StatusNotificationPolicy.titleStateRes(rec.copy(state = CaptureSessionState.PAUSED, analysisAllowed = false)))
        assertEquals(R.string.companion_paused, StatusNotificationPolicy.titleStateRes(rec.copy(state = CaptureSessionState.PAUSED, recording = false)))
        assertEquals(R.string.companion_starting, StatusNotificationPolicy.titleStateRes(rec.copy(state = CaptureSessionState.AWAITING_OS_CONSENT, recording = false)))
        assertEquals(R.string.companion_starting, StatusNotificationPolicy.titleStateRes(null))
        assertEquals(R.string.companion_interrupted, StatusNotificationPolicy.titleStateRes(rec.copy(state = CaptureSessionState.INTERRUPTED, recording = false)))
        assertEquals(R.string.companion_off, StatusNotificationPolicy.titleStateRes(rec.copy(state = CaptureSessionState.ENDED, recording = false)))
        assertEquals(R.string.companion_on, StatusNotificationPolicy.titleStateRes(rec.copy(authorization = SessionAuthorization.ANDROID_ACCESSIBILITY)))
    }
}

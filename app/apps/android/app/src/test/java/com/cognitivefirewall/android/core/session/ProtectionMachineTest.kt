package com.cognitivefirewall.android.core.session

import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.LaunchReason
import com.cognitivefirewall.android.core.contracts.PausedBy
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.RejectionReason
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.defaultSessionAuthorization
import com.cognitivefirewall.android.core.contracts.validate
import com.cognitivefirewall.android.core.contracts.StartTrigger
import com.cognitivefirewall.android.core.contracts.WakeIntent
import com.cognitivefirewall.android.core.contracts.WakeResult
import com.cognitivefirewall.android.core.contracts.WakeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Targeted checks on top of the shared vectors (named states built through real events only). */
class ProtectionMachineTest {
    private val sessionA = "fake-capture-session-a"

    private fun run(start: ProtectionSnapshot, events: List<ProtectionEvent>): ProtectionSnapshot =
        events.fold(start) { s, e ->
            val t = reduceProtection(s, e)
            assertNull("setup event ${e.eventType} was rejected: ${t.rejected}", t.rejected)
            t.snapshot
        }

    private fun live(platform: Platform, selective: Boolean = false): List<ProtectionEvent> {
        val auth = defaultSessionAuthorization(platform)
        return buildList {
            add(ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION))
            add(ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION))
            if (selective) add(ProtectionEvent.SelectiveAppsSet(true))
            add(ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION))
            add(ProtectionEvent.OsConsentGranted(sessionA, auth))
        }
    }

    private fun namedStates(platform: Platform): Map<String, ProtectionSnapshot> {
        val initial = initialProtectionSnapshot(platform, GlobalCaptureCapability.SUPPORTED)
        val l = live(platform)
        return mapOf(
            "unselected" to initial,
            "private" to run(initial, listOf(ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL))),
            "global_inactive" to run(initial, l.take(2)),
            "awaiting" to run(initial, l.take(3)),
            "active" to run(initial, l),
            "paused_user" to run(initial, l + ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP)),
            "paused_automation" to run(initial, l + ProtectionEvent.PauseRequested(ActionSource.SYSTEM)),
            "interrupted" to run(initial, l + ProtectionEvent.OsSessionInterrupted),
            "ended" to run(initial, l + ProtectionEvent.StopRequested(ActionSource.USER_IN_APP)),
            "unsupported" to initialProtectionSnapshot(platform, GlobalCaptureCapability.UNSUPPORTED),
        )
    }

    @Test
    fun wakeTriggersNeverRequestOsConsentFromAnyStateSourceIntentOrScreen() {
        var checked = 0
        for (platform in Platform.entries) {
            for ((name, base) in namedStates(platform)) {
                for (interactive in listOf(true, false)) for (locked in listOf(true, false)) {
                    val s = base.copy(screen = base.screen.copy(interactive = interactive, locked = locked))
                    for (source in WakeSource.entries) for (intent in WakeIntent.entries) {
                        val t = reduceProtection(s, ProtectionEvent.WakeTrigger(source, intent))
                        val where = "$platform/$name/$source/$intent/interactive=$interactive/locked=$locked"
                        assertTrue(where, t.effects.none { it is ProtectionEffect.RequestOsConsent })
                        assertEquals(where, s.mode, t.snapshot.mode)
                        assertEquals(where, s.settings, t.snapshot.settings)
                        assertEquals(where, s.disclosureAcceptedVersion, t.snapshot.disclosureAcceptedVersion)
                        assertNull(where, t.rejected)
                        checked++
                    }
                }
            }
        }
        assertEquals(2 * 10 * 4 * 3 * 3, checked)
    }

    @Test
    fun wakeTriggeredStartOnlyShowsAVisibleCallToAction() {
        val s = namedStates(Platform.ANDROID).getValue("ended")
        val t = reduceProtection(s, ProtectionEvent.StartSessionRequested(StartTrigger.WAKE))
        assertEquals(listOf(ProtectionEffect.ShowStartProtectionAction), t.effects)
        assertEquals(CaptureSessionState.ENDED, t.snapshot.session.state)
    }

    @Test
    fun onlyAutomationPausesAreResumedByAWake() {
        val states = namedStates(Platform.IOS)
        val prepare = ProtectionEvent.WakeTrigger(WakeSource.IOS_APP_INTENT, WakeIntent.PREPARE)
        val resumed = reduceProtection(states.getValue("paused_automation"), prepare)
        assertEquals(WakeResult.RESUMED_LIVE_SESSION, resumed.wakeResult)
        assertEquals(CaptureSessionState.ACTIVE, resumed.snapshot.session.state)
        assertTrue(resumed.effects.contains(ProtectionEffect.ResumeAnalysis))
        val userPaused = reduceProtection(states.getValue("paused_user"), prepare)
        assertEquals(WakeResult.IGNORED, userPaused.wakeResult)
        assertEquals(PausedBy.USER, userPaused.snapshot.session.pausedBy)
        assertEquals(emptyList<ProtectionEffect>(), userPaused.effects)
    }

    @Test
    fun notificationTapPauseIsAUserPauseThatNoWakeOrIntentCanLift() {
        val active = namedStates(Platform.IOS).getValue("active")
        val paused = reduceProtection(active, ProtectionEvent.WakeTrigger(WakeSource.NOTIFICATION_TAP, WakeIntent.PAUSE)).snapshot
        assertEquals(PausedBy.USER, paused.session.pausedBy)
        val wake = reduceProtection(paused, ProtectionEvent.WakeTrigger(WakeSource.IOS_APP_INTENT, WakeIntent.PREPARE))
        assertEquals(WakeResult.IGNORED, wake.wakeResult)
        assertEquals(RejectionReason.INVALID_TRANSITION, reduceProtection(paused, ProtectionEvent.ResumeRequested(ActionSource.IOS_APP_INTENT)).rejected)
        assertEquals(CaptureSessionState.ACTIVE, reduceProtection(paused, ProtectionEvent.ResumeRequested(ActionSource.USER_IN_APP)).snapshot.session.state)
    }

    @Test
    fun appIntentResumeNeedsAUsableScreen() {
        val paused = namedStates(Platform.IOS).getValue("paused_automation")
        val locked = paused.copy(screen = paused.screen.copy(locked = true))
        assertEquals(RejectionReason.INVALID_TRANSITION, reduceProtection(locked, ProtectionEvent.ResumeRequested(ActionSource.IOS_APP_INTENT)).rejected)
        val ok = reduceProtection(paused, ProtectionEvent.ResumeRequested(ActionSource.IOS_APP_INTENT))
        assertNull(ok.rejected)
        // Resume starts a fresh epoch: buffers cleared and epoch moved BEFORE analysis resumes.
        assertEquals(
            listOf(ProtectionEffect.ClearFrameBuffers, ProtectionEffect.InvalidatePending(paused.session.epoch + 1), ProtectionEffect.ResumeAnalysis,
                ProtectionEffect.UpdateIndicators(recording = true, analyzing = true)),
            ok.effects,
        )
    }

    @Test
    fun capabilityDowngradeAbandonsAnOpenConsentDialog() {
        val awaiting = namedStates(Platform.ANDROID).getValue("awaiting")
        val t = reduceProtection(awaiting, ProtectionEvent.CapabilityReported(GlobalCaptureCapability.UNSUPPORTED))
        assertEquals(ProtectionEffect.StopOsCapture, t.effects.first())
        assertEquals(CaptureSessionState.UNSUPPORTED, t.snapshot.session.state)
    }

    @Test
    fun appLaunchNeverResurrectsSelectiveAppsOutsideAndroidGlobal() {
        val restored = initialProtectionSnapshot(Platform.IOS, GlobalCaptureCapability.SUPPORTED).copy(selectiveApps = true)
        val t = reduceProtection(restored, ProtectionEvent.AppLaunched(LaunchReason.MIGRATION))
        assertFalse(t.snapshot.selectiveApps)
        assertTrue(t.effects.contains(ProtectionEffect.PersistSettings))
    }

    @Test
    fun appLaunchNeverRestartsCaptureAndStopsAHeldSession() {
        for ((name, s) in namedStates(Platform.ANDROID)) {
            val t = reduceProtection(s, ProtectionEvent.AppLaunched(LaunchReason.OS_REBOOT))
            assertFalse(name, t.snapshot.session.state in LIVE_STATES)
            assertTrue(name, t.effects.none { it is ProtectionEffect.RequestOsConsent })
            assertEquals(name, holdsOsCapture(s.session.state), t.effects.firstOrNull() == ProtectionEffect.StopOsCapture)
            assertEquals(name, s.session.epoch + 1, t.snapshot.session.epoch)
        }
    }

    /** v2.5: START_SESSION_REQUESTED may name the authorization; recording mode never under Selective Apps. */
    @Test
    fun startNamesTheAuthorizationAndOnlyThatGrantIsAdopted() {
        val initial = initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.EXPERIMENTAL)
        // Choosing Global A on Android defaults to Selective Apps and always-on.
        val chosen = run(initial, live(Platform.ANDROID).take(2))
        assertTrue(chosen.selectiveApps)
        assertTrue(chosen.settings.alwaysOn)
        // Recording mode needs the explicit "all apps except sensitive" choice first.
        val global = run(chosen, listOf(ProtectionEvent.SelectiveAppsSet(false)))
        // Default (omitted) = the accessibility reading companion, in both scopes.
        val dflt = reduceProtection(global, ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION))
        assertEquals(listOf(ProtectionEffect.RequestOsConsent(SessionAuthorization.ANDROID_ACCESSIBILITY)), dflt.effects.filterIsInstance<ProtectionEffect.RequestOsConsent>())
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, dflt.snapshot.session.authorization)
        // Recording mode, named explicitly; the remembered authorization is the only grant adopted.
        val rec = reduceProtection(global, ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION, SessionAuthorization.ANDROID_MEDIA_PROJECTION))
        assertEquals(SessionAuthorization.ANDROID_MEDIA_PROJECTION, rec.snapshot.session.authorization)
        assertEquals(SessionAuthorization.ANDROID_MEDIA_PROJECTION, expectedAuthorization(rec.snapshot))
        val wrongGrant = reduceProtection(rec.snapshot, ProtectionEvent.OsConsentGranted(sessionA, SessionAuthorization.ANDROID_ACCESSIBILITY))
        assertEquals(RejectionReason.INVALID_TRANSITION, wrongGrant.rejected)
        assertEquals(listOf(ProtectionEffect.StopOsCapture), wrongGrant.effects)
        assertNull(reduceProtection(rec.snapshot, ProtectionEvent.OsConsentGranted(sessionA, SessionAuthorization.ANDROID_MEDIA_PROJECTION)).rejected)
        // Recording mode under Selective Apps, iOS naming an Android authorization, ios_screen_capture_kit named: refused.
        val selective = run(global, listOf(ProtectionEvent.SelectiveAppsSet(true)))
        assertEquals(
            RejectionReason.INVALID_TRANSITION,
            reduceProtection(selective, ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION, SessionAuthorization.ANDROID_MEDIA_PROJECTION)).rejected,
        )
        assertEquals(
            RejectionReason.INVALID_TRANSITION,
            reduceProtection(selective, ProtectionEvent.StartSessionRequested(StartTrigger.WAKE, SessionAuthorization.ANDROID_MEDIA_PROJECTION)).rejected,
        )
        val ios = namedStates(Platform.IOS).getValue("global_inactive")
        assertEquals(
            RejectionReason.INVALID_TRANSITION,
            reduceProtection(ios, ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION, SessionAuthorization.ANDROID_ACCESSIBILITY)).rejected,
        )
        assertTrue(ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION, SessionAuthorization.IOS_SCREEN_CAPTURE_KIT).validate().isNotEmpty())
        assertTrue(ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION).validate().isEmpty())
        // The optional field is omitted on the wire when null (TS `undefined`).
        assertEquals(
            """{"type":"START_SESSION_REQUESTED","trigger":"user_action"}""",
            com.cognitivefirewall.android.core.contracts.ContractJson.json.encodeToString(ProtectionEvent.serializer(), ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION)),
        )
    }

    @Test
    fun selectiveAppsUsesTheAccessibilityAuthorizationAndRejectsMisScopedGrants() {
        val initial = initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.EXPERIMENTAL)
        val awaiting = run(initial, live(Platform.ANDROID, selective = true).dropLast(1))
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, expectedAuthorization(awaiting))
        val wrong = reduceProtection(awaiting, ProtectionEvent.OsConsentGranted(sessionA, SessionAuthorization.ANDROID_MEDIA_PROJECTION))
        assertEquals(RejectionReason.INVALID_TRANSITION, wrong.rejected)
        assertEquals(listOf(ProtectionEffect.StopOsCapture), wrong.effects)
        assertEquals(awaiting, wrong.snapshot)
        val iosSelective = reduceProtection(namedStates(Platform.IOS).getValue("global_inactive"), ProtectionEvent.SelectiveAppsSet(true))
        assertEquals(RejectionReason.SELECTIVE_APPS_ANDROID_ONLY, iosSelective.rejected)
    }

    @Test
    fun recordingIsDistinctFromAnalyzing() {
        val active = namedStates(Platform.ANDROID).getValue("active")
        val t = reduceProtection(active, ProtectionEvent.AutoScanSet(false))
        val gates = protectionGates(t.snapshot)
        assertTrue(gates.isRecording)
        assertFalse(gates.canAutoAnalyze)
        assertFalse(gates.canAutoAlert)
        assertTrue(gates.canManualAnalyze)
        assertEquals(
            listOf(
                ProtectionEffect.SuspendAnalysis,
                ProtectionEffect.ClearFrameBuffers,
                ProtectionEffect.InvalidatePending(active.session.epoch + 1),
                ProtectionEffect.UpdateIndicators(recording = true, analyzing = false),
                ProtectionEffect.PersistSettings,
            ),
            t.effects,
        )
    }

    @Test
    fun canonicalizeEffectsIsAStableSortIntoCanonicalOrder() {
        val shuffled = listOf(
            ProtectionEffect.PersistSettings,
            ProtectionEffect.InvalidatePending(3),
            ProtectionEffect.StopOsCapture,
            ProtectionEffect.InvalidatePending(2),
            ProtectionEffect.SuspendAnalysis,
        )
        val sorted = canonicalizeEffects(shuffled)
        assertEquals(
            listOf(
                ProtectionEffect.StopOsCapture,
                ProtectionEffect.SuspendAnalysis,
                ProtectionEffect.InvalidatePending(3),
                ProtectionEffect.InvalidatePending(2),
                ProtectionEffect.PersistSettings,
            ),
            sorted,
        )
        assertFalse(isCanonicalEffectList(sorted)) // duplicate type
        assertTrue(isCanonicalEffectList(sorted.filterNot { it == ProtectionEffect.InvalidatePending(2) }))
    }
}

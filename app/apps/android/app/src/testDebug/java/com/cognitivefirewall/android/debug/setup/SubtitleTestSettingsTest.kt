package com.cognitivefirewall.android.debug.setup

import com.cognitivefirewall.android.core.contracts.AccessibilityServiceReport
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.LaunchReason
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.session.initialProtectionSnapshot
import com.cognitivefirewall.android.core.session.reduceProtection
import org.junit.Assert.*
import org.junit.Test

class SubtitleTestSettingsTest {
    @Test
    fun fixtureUsesCurrentConsentAndAutomaticSelectiveDefaultsWithoutSession() {
        val settings = SubtitleTestSettings.protection()
        assertEquals(PrivacyMode.GLOBAL_PROTECTION, settings.mode)
        assertEquals(CONSENT_POLICY_VERSION, settings.disclosureAcceptedVersion)
        assertTrue(settings.selectiveApps)
        assertTrue(settings.settings.autoScan)
        assertTrue(settings.settings.alwaysOn)
        assertNull(settings.lastUserAction)
        val restored = settings.applyTo(initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.EXPERIMENTAL))
        assertEquals(CaptureSessionState.INACTIVE, restored.session.state)
        assertNull(restored.session.authorization)
        assertNull(restored.session.captureSessionId)
        val boot = reduceProtection(restored, ProtectionEvent.AppLaunched(LaunchReason.COLD_START))
        assertEquals(CaptureSessionState.INACTIVE, boot.snapshot.session.state)
        // Only the actual OS report on restart may start an accessibility session.
        val connected = reduceProtection(restored, ProtectionEvent.AppLaunched(
            LaunchReason.COLD_START, AccessibilityServiceReport("real-os-connection"),
        ))
        assertEquals(CaptureSessionState.ACTIVE, connected.snapshot.session.state)
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, connected.snapshot.session.authorization)
    }

    @Test
    fun onlyTestbedIsGrantedAndTheFixtureIsMarkedAsTestSetup() {
        val grants = SubtitleTestSettings.grants("2026-10-19T12:00:00Z", DEFAULT_SELECTIVE_APPS_CONFIG)
        assertEquals(setOf("com.cognitivefirewall.testbed"), grants.keys)
        assertEquals(AppGrantStatus.ALLOWED, grants.getValue(SubtitleTestSettings.TESTBED).status)
        assertTrue(grants.getValue(SubtitleTestSettings.TESTBED).isValid())
        assertEquals("test_setup", SubtitleTestSettings.SOURCE)
    }
}

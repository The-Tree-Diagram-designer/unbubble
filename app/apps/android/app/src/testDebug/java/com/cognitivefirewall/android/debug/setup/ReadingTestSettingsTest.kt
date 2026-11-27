package com.cognitivefirewall.android.debug.setup

import com.cognitivefirewall.android.core.contracts.*
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.session.initialProtectionSnapshot
import com.cognitivefirewall.android.core.session.reduceProtection
import org.junit.Assert.*
import org.junit.Test

class ReadingTestSettingsTest {
    @Test fun onlyTestbedIsSelected() {
        val grants = ReadingTestSettings.grants("2026-10-19T12:00:00Z", DEFAULT_SELECTIVE_APPS_CONFIG)
        assertEquals(setOf("com.cognitivefirewall.testbed"), grants.keys)
        assertEquals(AppGrantStatus.ALLOWED, grants.values.single().status)
        assertTrue(grants.values.single().isValid())
    }

    @Test fun automaticFixtureRequiresTheRealServiceBeforeAnySessionCanStart() {
        val settings = ReadingTestSettings.protection()
        assertEquals(PrivacyMode.GLOBAL_PROTECTION, settings.mode)
        assertEquals(CONSENT_POLICY_VERSION, settings.disclosureAcceptedVersion)
        assertTrue(settings.selectiveApps && settings.settings.autoScan && settings.settings.alwaysOn)
        assertNull(settings.lastUserAction)
        val restored = settings.applyTo(initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.EXPERIMENTAL))
        val boot = reduceProtection(restored, ProtectionEvent.AppLaunched(LaunchReason.COLD_START))
        assertEquals(CaptureSessionState.INACTIVE, boot.snapshot.session.state)
        assertNull(boot.snapshot.session.authorization)
        val connected = reduceProtection(restored, ProtectionEvent.AppLaunched(
            LaunchReason.COLD_START, AccessibilityServiceReport("real-os-service"),
        ))
        assertEquals(CaptureSessionState.ACTIVE, connected.snapshot.session.state)
        assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, connected.snapshot.session.authorization)
    }
}

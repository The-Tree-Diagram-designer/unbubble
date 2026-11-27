package com.cognitivefirewall.android.ui.model

import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.PausedBy
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.ScreenState
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.session.holdsOsCapture
import com.cognitivefirewall.android.core.session.initialProtectionSnapshot
import com.cognitivefirewall.android.core.session.protectionGates
import java.util.Locale
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.ui.uiLocaleOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import com.cognitivefirewall.android.app.CaptureMethod
import org.junit.Assert.assertTrue
import org.junit.Test

/** The indicators can never claim more than the gates allow, over every combination of inputs. */
class StatusLogicTest {
    private fun allSnapshots(): Sequence<ProtectionSnapshot> = sequence {
        val base = initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.EXPERIMENTAL)
        for (mode in PrivacyMode.entries) for (disclosure in listOf(null, CONSENT_POLICY_VERSION, "consent-old")) {
            for (capability in GlobalCaptureCapability.entries) for (state in CaptureSessionState.entries) {
                for (pausedBy in listOf(null, PausedBy.USER, PausedBy.AUTOMATION)) for (selective in listOf(false, true)) {
                    for (autoScan in listOf(true, false)) for (interactive in listOf(true, false)) for (locked in listOf(false, true)) {
                        val auth = when {
                            !holdsOsCapture(state) -> null
                            selective || interactive -> SessionAuthorization.ANDROID_ACCESSIBILITY
                            else -> SessionAuthorization.ANDROID_MEDIA_PROJECTION
                        }
                        yield(
                            base.copy(
                                mode = mode,
                                disclosureAcceptedVersion = disclosure,
                                globalCapability = capability,
                                selectiveApps = selective,
                                session = base.session.copy(state = state, captureSessionId = auth?.let { "s1" }, authorization = auth, pausedBy = pausedBy),
                                screen = ScreenState(interactive, locked),
                                settings = base.settings.copy(autoScan = autoScan),
                            ),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun analyzingOnlyWhenTheGatesAllowItAndTheEngineExists() {
        var n = 0
        for (s in allSnapshots()) {
            val g = protectionGates(s)
            for (engine in listOf(false, true)) {
                val a = analysisStatusOf(s, g, engine)
                if (a == AnalysisStatus.ANALYZING) assertTrue("ANALYZING without gates: $s", g.canAutoAnalyze && engine)
                if (g.canAutoAnalyze) assertEquals(if (engine) AnalysisStatus.ANALYZING else AnalysisStatus.ENGINE_NOT_AVAILABLE, a)
                if (a == AnalysisStatus.ENGINE_NOT_AVAILABLE) assertTrue(g.canAutoAnalyze && !engine)
                n++
            }
        }
        assertTrue(n > 1000)
    }

    @Test
    fun recordingIsLiveExactlyWhenTheOsSessionRecords() {
        for (s in allSnapshots()) {
            val g = protectionGates(s)
            val r = recordingStatusOf(s, g)
            val live = r == RecordingStatus.SCREEN_CAPTURE_LIVE || r == RecordingStatus.READING_COMPANION_LIVE
            assertEquals("recording indicator must match gates.isRecording: $s", g.isRecording, live)
            if (r == RecordingStatus.READING_COMPANION_LIVE) assertEquals(SessionAuthorization.ANDROID_ACCESSIBILITY, s.session.authorization)
            if (r == RecordingStatus.SCREEN_CAPTURE_LIVE) assertEquals(SessionAuthorization.ANDROID_MEDIA_PROJECTION, s.session.authorization)
        }
    }

    @Test
    fun privateModeIsNeverAnalyzingOrRecording() {
        for (s in allSnapshots().filter { it.mode == PrivacyMode.PRIVATE_MANUAL }) {
            val g = protectionGates(s)
            assertEquals(AnalysisStatus.PRIVATE_MODE, analysisStatusOf(s, g, engineAvailable = true))
            assertFalse(g.isRecording)
        }
    }

    @Test
    fun preConsentDisclosureMatchesTheCaptureMethod() {
        assertEquals(PreConsentDisclosure.SCREEN_CAPTURE, preConsentDisclosureOf(CaptureMethod.SCREEN_RECORDING, accessibilityConnected = true))
        assertEquals(PreConsentDisclosure.SCREEN_CAPTURE, preConsentDisclosureOf(CaptureMethod.SCREEN_RECORDING, accessibilityConnected = false))
        assertEquals(PreConsentDisclosure.ACCESSIBILITY_TEXT, preConsentDisclosureOf(CaptureMethod.READING_COMPANION, accessibilityConnected = false))
        // Review fix: a connected service never skips the in-app disclosure.
        assertEquals(PreConsentDisclosure.ACCESSIBILITY_TEXT_CONNECTED, preConsentDisclosureOf(CaptureMethod.READING_COMPANION, accessibilityConnected = true))
        for (d in PreConsentDisclosure.entries) assertEquals(d == PreConsentDisclosure.SCREEN_CAPTURE, d.method() == CaptureMethod.SCREEN_RECORDING)
    }

    @Test
    fun recordingModeIsBlockedUnderSelectiveAppsAndTheLockNoteFollowsTheMethod() {
        val global = initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.EXPERIMENTAL)
            .copy(mode = PrivacyMode.GLOBAL_PROTECTION, disclosureAcceptedVersion = CONSENT_POLICY_VERSION)
        fun ui(s: ProtectionSnapshot) = com.cognitivefirewall.android.app.ProtectionUiState(true, s, protectionGates(s), null, false, null, null)
        assertEquals(StartBlocker.RECORDING_NEEDS_ALL_APPS, startBlockerOf(ui(global.copy(selectiveApps = true)), true, CaptureMethod.SCREEN_RECORDING))
        assertEquals(null, startBlockerOf(ui(global.copy(selectiveApps = true)), true, CaptureMethod.READING_COMPANION))
        assertEquals(null, startBlockerOf(ui(global), true, CaptureMethod.SCREEN_RECORDING))
        assertTrue(showLockNote(global, ANDROID_15_API, CaptureMethod.SCREEN_RECORDING))
        assertFalse(showLockNote(global, ANDROID_15_API, CaptureMethod.READING_COMPANION))
        assertFalse(showLockNote(global, ANDROID_15_API - 1, CaptureMethod.SCREEN_RECORDING))
    }

    @Test
    fun manualAnalysisLocale() {
        assertEquals(UiLocale.ZH_CN, uiLocaleOf(Locale.SIMPLIFIED_CHINESE))
        assertEquals(UiLocale.ZH_CN, uiLocaleOf(Locale.forLanguageTag("zh-Hans-HK")))
        assertEquals(UiLocale.EN_US, uiLocaleOf(Locale.TRADITIONAL_CHINESE))
        assertEquals(UiLocale.EN_US, uiLocaleOf(Locale.forLanguageTag("zh-Hant-CN")))
        assertEquals(UiLocale.EN_US, uiLocaleOf(Locale.US))
        assertEquals(UiLocale.EN_US, uiLocaleOf(Locale.GERMANY))
    }
}

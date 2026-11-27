package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review fix: the ongoing notification said "Analysis: on" whenever the gates allowed analysis, although
 * this build's automatic engine is the fail-closed placeholder (nothing is ever analyzed). The line may
 * now say "on" only when the gates allow it AND an engine exists.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StatusModelTest {
    private fun model(allowed: Boolean, engine: Boolean) =
        StatusModel(CaptureSessionState.ACTIVE, SessionAuthorization.ANDROID_MEDIA_PROJECTION, recording = true, analysisAllowed = allowed, engineAvailable = engine, pausedBy = null)

    @Test
    fun analysisLineNeverClaimsMoreThanTheEngineAndGates() {
        assertEquals(StatusModel.AnalysisLine.ON, model(allowed = true, engine = true).analysisLine)
        assertEquals(StatusModel.AnalysisLine.NOT_IN_THIS_BUILD, model(allowed = true, engine = false).analysisLine)
        assertEquals(StatusModel.AnalysisLine.PAUSED, model(allowed = false, engine = true).analysisLine)
        assertEquals(StatusModel.AnalysisLine.PAUSED, model(allowed = false, engine = false).analysisLine)
        for (a in listOf(true, false)) for (e in listOf(true, false)) {
            val m = model(a, e)
            assertEquals(a && e, m.analyzing)
            assertEquals(m.analyzing, m.analysisLine == StatusModel.AnalysisLine.ON)
        }
    }

    @Test
    fun theControllerReportsThePlaceholderEngineAsUnavailable() = runTest {
        val h = newHarness(backgroundScope, PersistedProtection(
            mode = com.cognitivefirewall.android.core.contracts.PrivacyMode.GLOBAL_PROTECTION,
            disclosureAcceptedVersion = com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION,
            selectiveApps = false,
            settings = com.cognitivefirewall.android.core.contracts.ProtectionSettings(autoScan = true, automaticAlerts = true, alertThreshold = 80, alwaysOn = false),
        ))
        h.controller.boot()
        h.controller.attachConsentUi(h.ui)
        h.controller.startFromUserTap(SessionAuthorization.ANDROID_MEDIA_PROJECTION)
        h.controller.onMediaProjectionConsentResult(true, FakeGrant)
        assertTrue(h.controller.onProjectionStarted(h.capture.starts.single()))
        assertTrue(h.controller.gates().canAutoAnalyze)
        val status = h.controller.statusModel()!!
        assertTrue(status.analysisAllowed)
        assertFalse(status.engineAvailable)
        assertFalse(status.analyzing)
        assertEquals(StatusModel.AnalysisLine.NOT_IN_THIS_BUILD, status.analysisLine)
    }
}

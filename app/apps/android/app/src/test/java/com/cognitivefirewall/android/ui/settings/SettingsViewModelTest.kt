package com.cognitivefirewall.android.ui.settings

import com.cognitivefirewall.android.app.ConsentResultOutcome
import com.cognitivefirewall.android.app.FakeGrant
import com.cognitivefirewall.android.app.Harness
import com.cognitivefirewall.android.app.PersistedProtection
import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.StartTrigger
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.data.GrantStore
import com.cognitivefirewall.android.data.HistoryOrigin
import com.cognitivefirewall.android.data.HistoryRow
import com.cognitivefirewall.android.data.HistoryStore
import com.cognitivefirewall.android.ui.CountingPipeline
import com.cognitivefirewall.android.ui.FakeCaptureFeatures
import com.cognitivefirewall.android.app.CaptureFeatures
import com.cognitivefirewall.android.app.CaptureMethod
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.ui.FakeWakeApps
import com.cognitivefirewall.android.ui.GLOBAL_READY
import com.cognitivefirewall.android.ui.MemoryGrantPersistence
import com.cognitivefirewall.android.ui.MemoryHistoryPersistence
import com.cognitivefirewall.android.ui.PRIVATE_READY
import com.cognitivefirewall.android.ui.RecordingProtectionPort
import com.cognitivefirewall.android.ui.bootedHarness
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @Test fun videoSubtitlesRequireAffirmativeConsentAndRevocationForgetsIt() = runTest {
        val f = fixture()
        assertFalse(f.features.features.value.videoSubtitles)
        f.vm.setVideoSubtitles(true)
        assertFalse(f.features.features.value.videoSubtitles)
        f.vm.dismissDialog()
        f.vm.agreeVideoSubtitles()
        assertFalse(f.features.features.value.videoSubtitles)
        f.vm.setVideoSubtitles(true)
        f.vm.agreeVideoSubtitles()
        testScheduler.runCurrent()
        assertTrue(f.features.features.value.videoSubtitles)
        assertEquals(com.cognitivefirewall.android.app.VIDEO_SUBTITLE_CONSENT_VERSION, f.features.features.value.videoConsentVersion)
        f.vm.requestRevokeConsent()
        f.vm.confirmRevokeConsent()
        testScheduler.runCurrent()
        assertFalse(f.features.features.value.videoSubtitles)
        assertEquals(0, f.features.features.value.videoConsentVersion)
    }

    private val now = IsoTime.parseMillis("2026-10-15T12:00:00.000Z")!!

    private class Fixture(
        val vm: SettingsViewModel,
        val port: RecordingProtectionPort,
        val h: Harness,
        val grants: GrantStore,
        val history: HistoryStore,
        val counting: CountingPipeline,
        val features: FakeCaptureFeatures,
    )

    private suspend fun TestScope.fixture(
        persisted: PersistedProtection? = GLOBAL_READY,
        historyRows: List<HistoryRow> = emptyList(),
        features: CaptureFeatures = CaptureFeatures(),
        sdkInt: Int = 34,
    ): Fixture {
        val h = bootedHarness(backgroundScope, persisted)
        val port = RecordingProtectionPort(h.controller)
        val grants = GrantStore(MemoryGrantPersistence(), backgroundScope)
        grants.load()
        val history = HistoryStore(MemoryHistoryPersistence(historyRows), backgroundScope)
        history.load()
        val counting = CountingPipeline()
        val featuresPort = FakeCaptureFeatures(features)
        val vm = SettingsViewModel(
            protection = port,
            grantStore = grants,
            wakeAppsPort = FakeWakeApps(),
            history = history,
            captureFeatures = featuresPort,
            selectiveConfig = { DEFAULT_SELECTIVE_APPS_CONFIG },
            pipelineCounters = counting::counters,
            engineAvailable = { counting.automaticAnalysisAvailable },
            sdkInt = { sdkInt },
            nowMs = { now },
            scope = backgroundScope,
        )
        return Fixture(vm, port, h, grants, history, counting, featuresPort)
    }

    private fun Harness.startActiveProjection() {
        controller.startFromUserTap(SessionAuthorization.ANDROID_MEDIA_PROJECTION)
        assertEquals(ConsentResultOutcome.STARTING, controller.onMediaProjectionConsentResult(true, FakeGrant))
        assertTrue(controller.onProjectionStarted(capture.starts.last()))
        assertEquals(CaptureSessionState.ACTIVE, controller.snapshot.session.state)
    }

    // -- Mode switch -------------------------------------------------------------------------------

    @Test
    fun switchingToPrivateConfirmsThenStopsTheSession() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.h.startActiveProjection()
        val stopsBefore = f.h.capture.stops
        f.vm.requestMode(SelectableMode.PRIVATE_MANUAL)
        assertEquals(SettingsDialog.ConfirmSwitchToPrivate(sessionLive = true), f.vm.state.value.dialog)
        assertTrue("nothing switches before confirmation", f.port.events.isEmpty())
        assertEquals(CaptureSessionState.ACTIVE, f.h.controller.snapshot.session.state)

        f.vm.confirmSwitchToPrivate()
        assertEquals(listOf<ProtectionEvent>(ProtectionEvent.ModeSelected(SelectableMode.PRIVATE_MANUAL)), f.port.events)
        assertEquals(PrivacyMode.PRIVATE_MANUAL, f.h.controller.snapshot.mode)
        assertEquals(CaptureSessionState.ENDED, f.h.controller.snapshot.session.state)
        assertTrue("capture is stopped, not just hidden", f.h.capture.stops > stopsBefore)
        assertTrue(ProtectionEffect.DiscardQueuedContent in f.h.pipeline.effects)
        assertNull(f.vm.state.value.dialog)
    }

    @Test
    fun cancellingTheSwitchDispatchesNothing() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.requestMode(SelectableMode.PRIVATE_MANUAL)
        assertEquals(SettingsDialog.ConfirmSwitchToPrivate(sessionLive = false), f.vm.state.value.dialog)
        f.vm.dismissDialog()
        f.vm.confirmSwitchToPrivate() // stale confirm after dismiss: ignored
        assertTrue(f.port.events.isEmpty())
        assertEquals(PrivacyMode.GLOBAL_PROTECTION, f.h.controller.snapshot.mode)
    }

    @Test
    fun selectingTheCurrentModeDoesNothing() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.requestMode(SelectableMode.GLOBAL_PROTECTION)
        assertNull(f.vm.state.value.dialog)
        assertFalse(f.vm.state.value.showGlobalDisclosure)
        assertTrue(f.port.events.isEmpty())
    }

    /**
     * Re-consent: Global A with an OUTDATED accepted disclosure (CONSENT_POLICY_VERSION bumped)
     * had no way back to the disclosure: the mode switch returned early and onboarding was finished, so the re-consent
     * notification led nowhere. Now Settings (and Home / the notification, via MainActivity) show the current
     * disclosure; agreeing dispatches DISCLOSURE_ACCEPTED(current) only, keeps every other choice and starts nothing.
     */
    @Test
    fun anOutdatedDisclosureIsReviewedAndReacceptedWithoutStartingAnything() = runTest(UnconfinedTestDispatcher()) {
        val outdated = GLOBAL_READY.copy(disclosureAcceptedVersion = "consent-2026-01-01.v1", selectiveApps = true)
        val f = fixture(persisted = outdated)
        assertEquals(PrivacyMode.GLOBAL_PROTECTION, f.h.controller.snapshot.mode)
        assertFalse(f.vm.state.value.disclosureCurrent)
        assertFalse("nothing can be read with an outdated disclosure", f.h.controller.gates().canAutoAnalyze)

        // Tapping the (already selected) Global card is the re-consent path.
        f.vm.requestMode(SelectableMode.GLOBAL_PROTECTION)
        assertTrue(f.vm.state.value.showGlobalDisclosure)
        f.vm.declineGlobalDisclosure()
        assertFalse(f.vm.state.value.showGlobalDisclosure)
        assertTrue("declining sends nothing", f.port.events.isEmpty())
        assertEquals("consent-2026-01-01.v1", f.h.controller.snapshot.disclosureAcceptedVersion)

        // The dedicated button (Settings, Home, the re-consent notification).
        f.vm.requestReviewDisclosure()
        assertTrue(f.vm.state.value.showGlobalDisclosure)
        f.vm.agreeGlobalDisclosure()
        assertEquals(
            listOf(ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION), ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION)),
            f.port.events,
        )
        val s = f.h.controller.snapshot
        assertEquals(CONSENT_POLICY_VERSION, s.disclosureAcceptedVersion)
        assertTrue(f.vm.state.value.disclosureCurrent)
        assertTrue("the user's scope choice is kept (same-mode MODE_SELECTED is a no-op)", s.selectiveApps)
        assertEquals(CaptureSessionState.INACTIVE, s.session.state)
        assertEquals(0, f.port.startCalls)

        // With a current disclosure both entry points do nothing.
        f.vm.requestReviewDisclosure()
        f.vm.requestMode(SelectableMode.GLOBAL_PROTECTION)
        assertFalse(f.vm.state.value.showGlobalDisclosure)
    }

    @Test
    fun reviewingTheDisclosureOutsideGlobalModeDoesNothing() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(persisted = PRIVATE_READY.copy(disclosureAcceptedVersion = "consent-2026-01-01.v1"))
        f.vm.requestReviewDisclosure()
        assertFalse(f.vm.state.value.showGlobalDisclosure)
        assertTrue(f.port.events.isEmpty())
    }

    @Test
    fun switchingToGlobalGoesThroughTheAffirmativeDisclosure() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(persisted = PRIVATE_READY.copy(disclosureAcceptedVersion = null))
        f.vm.requestMode(SelectableMode.GLOBAL_PROTECTION)
        assertTrue(f.vm.state.value.showGlobalDisclosure)
        assertTrue(f.port.events.isEmpty())
        f.vm.declineGlobalDisclosure()
        assertTrue(f.port.events.isEmpty())
        assertEquals(PrivacyMode.PRIVATE_MANUAL, f.h.controller.snapshot.mode)

        f.vm.requestMode(SelectableMode.GLOBAL_PROTECTION)
        f.vm.agreeGlobalDisclosure()
        assertEquals(
            listOf(ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION), ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION)),
            f.port.events,
        )
        assertEquals(PrivacyMode.GLOBAL_PROTECTION, f.h.controller.snapshot.mode)
        // Switching mode never starts a session.
        assertEquals(CaptureSessionState.INACTIVE, f.h.controller.snapshot.session.state)
        assertTrue(f.port.events.none { it is ProtectionEvent.StartSessionRequested })
        assertEquals(0, f.h.ui.projectionLaunches)
    }

    @Test
    fun selectiveAppsChangeConfirmsOnlyWhenLive() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.setSelectiveApps(true)
        assertEquals(listOf<ProtectionEvent>(ProtectionEvent.SelectiveAppsSet(true)), f.port.events)
        // Widening back to all apps always asks first (disclosure + Agree), even with no live session.
        f.vm.setSelectiveApps(false)
        assertEquals(SettingsDialog.ConfirmAllAppsScope(sessionLive = false), f.vm.state.value.dialog)
        f.vm.agreeAllAppsScope()
        assertEquals(false, f.h.controller.snapshot.selectiveApps)
        f.port.events.clear()

        f.h.startActiveProjection()
        f.vm.setSelectiveApps(true)
        assertEquals(SettingsDialog.ConfirmSelectiveApps(enable = true), f.vm.state.value.dialog)
        assertTrue(f.port.events.isEmpty())
        f.vm.confirmSelectiveApps()
        assertEquals(listOf<ProtectionEvent>(ProtectionEvent.SelectiveAppsSet(true)), f.port.events)
        assertEquals(CaptureSessionState.ENDED, f.h.controller.snapshot.session.state)
    }

    // -- Threshold ---------------------------------------------------------------------------------

    @Test
    fun thresholdChangeDispatchesOnceOnReleaseAndNeverTriggersAnalysis() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.h.startActiveProjection()
        val effectsBefore = f.h.pipeline.effects.size
        assertEquals(80, f.vm.state.value.displayedThreshold)

        f.vm.onThresholdDrag(70f)
        f.vm.onThresholdDrag(61.6f)
        f.vm.onThresholdDrag(55f)
        assertTrue("dragging dispatches nothing", f.port.events.isEmpty())
        assertEquals(55, f.vm.state.value.displayedThreshold)
        assertEquals(80, f.h.controller.snapshot.settings.alertThreshold)

        f.vm.onThresholdCommit()
        assertEquals(listOf<ProtectionEvent>(ProtectionEvent.AlertThresholdSet(55)), f.port.events)
        assertEquals(55, f.h.controller.snapshot.settings.alertThreshold)
        assertNull(f.vm.state.value.thresholdDraft)

        // No analysis of any kind: no manual run, no automatic submission, no pipeline effect
        // (no RESUME/INVALIDATE/re-run), and the session is untouched.
        assertTrue(f.counting.manualInputs.isEmpty())
        assertEquals(0, f.counting.automaticSubmissions)
        assertEquals(effectsBefore, f.h.pipeline.effects.size)
        assertEquals(CaptureSessionState.ACTIVE, f.h.controller.snapshot.session.state)
        assertEquals(0, f.port.startCalls)
        assertTrue(f.h.pipeline.submitted.isEmpty())
    }

    @Test
    fun committingTheSameThresholdDispatchesNothing() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.onThresholdCommit() // no drag
        f.vm.onThresholdDrag(80f)
        f.vm.onThresholdCommit()
        assertTrue(f.port.events.isEmpty())
        f.vm.onThresholdDrag(150f) // clamped
        f.vm.onThresholdCommit()
        assertEquals(listOf<ProtectionEvent>(ProtectionEvent.AlertThresholdSet(100)), f.port.events)
    }

    @Test
    fun scanAndAlertTogglesDispatchTheirEvents() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.setAutoScan(false)
        f.vm.setAutomaticAlerts(false)
        assertEquals(listOf(ProtectionEvent.AutoScanSet(false), ProtectionEvent.AutomaticAlertsSet(false)), f.port.events)
        assertFalse(f.vm.state.value.autoScan)
        assertFalse(f.vm.state.value.automaticAlerts)
    }

    // -- Selective Apps grants ---------------------------------------------------------------------

    @Test
    fun allowingASensitiveAppRequiresTheConfirmationDialog() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.allowApp("com.whatsapp")
        assertEquals(SettingsDialog.ConfirmSensitiveAllow("com.whatsapp"), f.vm.state.value.dialog)
        assertTrue("nothing is allowed before confirming", f.grants.grants.value.isEmpty())
        f.vm.dismissDialog()
        f.vm.confirmSensitiveAllow() // stale: ignored
        assertTrue(f.grants.grants.value.isEmpty())

        f.vm.allowApp("com.whatsapp")
        f.vm.confirmSensitiveAllow()
        val g = f.grants.grants.value.getValue("com.whatsapp")
        assertEquals(AppGrantStatus.ALLOWED, g.status)
        assertEquals(AppGrantSource.EXPLICIT_USER_ACTION, g.source)
        assertEquals(true, g.sensitiveConfirmed)
        val row = f.vm.state.value.grants.single()
        assertTrue(row.sensitiveByDefault)
        assertEquals(AppGrantStatus.ALLOWED, row.effective)
    }

    @Test
    fun ordinaryAppsAreAllowedDirectlyAndSensitiveRowsShowExcluded() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.allowApp(" com.example.news ")
        assertNull(f.vm.state.value.dialog)
        f.vm.denyApp("com.chase.sig.android")
        f.vm.denyApp("com.whatsapp")
        val rows = f.vm.state.value.grants.associateBy { it.appId }
        assertEquals(AppGrantStatus.ALLOWED, rows.getValue("com.example.news").effective)
        assertTrue(rows.getValue("com.example.news").scanned)
        // A BLOCKED-tier app (bank) is sensitive whatever is stored; a denied WARN-tier app stays denied.
        assertEquals(AppGrantStatus.SENSITIVE, rows.getValue("com.chase.sig.android").effective)
        assertTrue(rows.getValue("com.chase.sig.android").sensitiveByDefault)
        assertFalse(rows.getValue("com.chase.sig.android").scanned)
        assertEquals(AppGrantStatus.DENIED, rows.getValue("com.whatsapp").effective)
        assertTrue(rows.getValue("com.whatsapp").sensitiveByDefault)
        f.vm.resetApp("com.example.news")
        f.vm.resetApp("com.whatsapp")
        assertEquals(listOf("com.chase.sig.android"), f.vm.state.value.grants.map { it.appId })
    }

    /** A BLOCKED-tier app gets no confirmation sheet; Allow is refused with an explanation. */
    @Test
    fun blockedTierAppsAreNotSelectable() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        for (id in listOf("com.chase.sig.android", "com.example.mybankapp", "com.x8bit.bitwarden")) {
            f.vm.allowApp(id)
            assertNull(f.vm.state.value.dialog)
            assertEquals(SettingsMessage.APP_NOT_SELECTABLE, f.vm.state.value.message)
            f.vm.requestSensitiveConfirm(id)
            assertNull(f.vm.state.value.dialog)
        }
        assertTrue(f.grants.grants.value.isEmpty())
    }

    @Test
    fun malformedAndNeverScanPackagesAreRefused() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.allowApp("not a package")
        assertEquals(SettingsMessage.INVALID_PACKAGE, f.vm.state.value.message)
        f.vm.allowApp("app.unbubble")
        assertEquals(SettingsMessage.NEVER_SCAN_PACKAGE, f.vm.state.value.message)
        f.vm.allowApp("not a package")
        f.vm.allowApp("com.cognitivefirewall.android") // the old build id, possibly installed next to it
        assertEquals(SettingsMessage.NEVER_SCAN_PACKAGE, f.vm.state.value.message)
        assertTrue(f.grants.grants.value.isEmpty())
    }

    // -- Privacy / history / proxy -----------------------------------------------------------------

    @Test
    fun revokeConfirmsThenReturnsToNoMode() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.h.startActiveProjection()
        f.vm.requestRevokeConsent()
        assertEquals(SettingsDialog.ConfirmRevokeConsent(sessionLive = true), f.vm.state.value.dialog)
        assertTrue(f.port.events.isEmpty())
        f.vm.confirmRevokeConsent()
        assertEquals(listOf<ProtectionEvent>(ProtectionEvent.DisclosureRevoked), f.port.events)
        assertEquals(PrivacyMode.UNSELECTED, f.h.controller.snapshot.mode)
        assertEquals(CaptureSessionState.ENDED, f.h.controller.snapshot.session.state)
    }

    @Test
    fun deleteHistoryNeedsConfirmation() = runTest(UnconfinedTestDispatcher()) {
        val row = HistoryRow(
            id = "row_00000001",
            at = "2026-10-15T10:00:00.000Z",
            origin = HistoryOrigin.MANUAL,
            contentId = "cid_0123456789abcdef",
            sourceLabel = "manual",
            suspicionScore = 40,
            categories = emptyList(),
            alertKind = null,
            abstainReason = null,
            modelId = "jev-1.13.0",
            rubricVersion = "suspicion-rubric-2026-10-15.v1",
            userFeedback = null,
        )
        val f = fixture(historyRows = listOf(row))
        assertEquals(1, f.vm.state.value.usage.historyRows)
        f.vm.confirmDeleteHistory() // no dialog open: ignored
        assertEquals(1, f.history.rows.value.size)
        f.vm.requestDeleteHistory()
        f.vm.confirmDeleteHistory()
        assertTrue(f.history.rows.value.isEmpty())
        assertEquals(SettingsMessage.HISTORY_DELETED, f.vm.state.value.message)
        assertEquals(0, f.vm.state.value.usage.historyRows)
    }

    // -- v2.5 capture settings ------------------------------------------------------------------------

    @Test
    fun liveCaptionsNeedTheirOwnAgreeAndTurnOffImmediately() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        assertFalse(f.vm.state.value.captureFeatures.liveCaptions)
        f.vm.setLiveCaptions(true)
        assertEquals(SettingsDialog.ConfirmLiveCaptions, f.vm.state.value.dialog)
        assertFalse("nothing changes before Agree", f.vm.state.value.captureFeatures.liveCaptions)
        f.vm.dismissDialog()
        f.vm.agreeLiveCaptions() // stale agree after dismiss: ignored
        assertFalse(f.vm.state.value.captureFeatures.liveCaptions)
        f.vm.setLiveCaptions(true)
        f.vm.agreeLiveCaptions()
        assertTrue(f.vm.state.value.captureFeatures.liveCaptions)
        f.vm.setLiveCaptions(false)
        assertFalse(f.vm.state.value.captureFeatures.liveCaptions)
        assertNull(f.vm.state.value.dialog)
    }

    @Test
    fun revokingConsentAlsoTurnsTheCaptionExperimentOff() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(features = CaptureFeatures(liveCaptions = true))
        f.vm.requestRevokeConsent()
        f.vm.confirmRevokeConsent()
        assertFalse(f.vm.state.value.captureFeatures.liveCaptions)
    }

    @Test
    fun windowScreenshotsToggleAndRecordingNeedsAllApps() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(persisted = GLOBAL_READY.copy(selectiveApps = true))
        assertTrue("on by default", f.vm.state.value.captureFeatures.windowScreenshots)
        f.vm.setWindowScreenshots(false)
        assertFalse(f.vm.state.value.captureFeatures.windowScreenshots)
        f.vm.setCaptureMethod(CaptureMethod.SCREEN_RECORDING)
        assertEquals(SettingsMessage.RECORDING_NEEDS_ALL_APPS, f.vm.state.value.message)
        assertEquals(CaptureMethod.READING_COMPANION, f.vm.state.value.captureFeatures.method)

        val all = fixture()
        all.vm.setCaptureMethod(CaptureMethod.SCREEN_RECORDING)
        assertEquals(CaptureMethod.SCREEN_RECORDING, all.vm.state.value.captureFeatures.method)
        // Choosing Selective Apps returns Start to the reading companion (recording cannot honour an allowlist).
        all.vm.setSelectiveApps(true)
        assertTrue(all.h.controller.snapshot.selectiveApps)
        assertEquals(CaptureMethod.READING_COMPANION, all.vm.state.value.captureFeatures.method)
        assertEquals(SettingsMessage.METHOD_RESET_TO_READING, all.vm.state.value.message)
        // Settings never starts a session.
        assertEquals(0, all.port.startCalls)
    }

    @Test
    fun usageStatsAreLocalCountersOnly() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        val u = f.vm.state.value.usage
        assertFalse(u.engineAvailable)
        assertEquals(0L, u.manualRequested)
        // Settings never starts anything.
        assertTrue(f.port.events.none { it is ProtectionEvent.StartSessionRequested && it.trigger == StartTrigger.USER_ACTION })
    }
}

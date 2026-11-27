package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.app.RecordingPipeline
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ScreenState
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundReason
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.PromptRecord
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.decideForeground
import com.cognitivefirewall.android.core.session.protectionGates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review fixes in the accessibility metadata path:
 * 1. Below API 33 no window root is fetched (getRoot() prefetches descendants there); packages are
 *    learned only from window-state events attributed by the system to an application window id.
 * 2. Window metadata is sampled only when something can use it right now.
 */
class WindowPrivacyTest {
    // -- 1. root fetch policy + window-id attribution ----------------------------------------------

    @Test
    fun rootsAreFetchedOnlyWhereNoPrefetchIsPossible() {
        for (sdk in 29..32) assertFalse("API $sdk: getRoot() prefetches descendants", RootFetchPolicy.mayFetchRoot(sdk))
        for (sdk in 33..37) assertTrue("API $sdk: getRoot(0) has no prefetch", RootFetchPolicy.mayFetchRoot(sdk))
    }

    @Test
    fun packagesAreLearnedOnlyFromEventsOfListedApplicationWindows() {
        val m = WindowPackageMemory()
        // An event from a window that is not a listed application window (IME, overlay, system) is ignored.
        m.update(applicationWindowIds = setOf(7), eventWindowId = 9, eventPackage = IME)
        assertNull(m.packageOf(9))
        // Events without a window id or package teach nothing.
        m.update(setOf(7), eventWindowId = null, eventPackage = SOCIAL)
        m.update(setOf(7), eventWindowId = WindowSample.NO_WINDOW_ID, eventPackage = SOCIAL)
        m.update(setOf(7), eventWindowId = 7, eventPackage = null)
        assertNull(m.packageOf(7))
        // A window-state event of application window 7 attributes its package.
        m.update(setOf(7), eventWindowId = 7, eventPackage = SOCIAL)
        assertEquals(SOCIAL, m.packageOf(7))
        // TYPE_WINDOWS_CHANGED (no event package) keeps what is known while the window exists.
        m.update(setOf(7, 8), eventWindowId = null, eventPackage = null)
        assertEquals(SOCIAL, m.packageOf(7))
        assertNull("window 8 never told us its package", m.packageOf(8))
        // The window disappears: forgotten (no stale attribution if an id were ever reused).
        m.update(setOf(8), eventWindowId = null, eventPackage = null)
        assertNull(m.packageOf(7))
        assertNull(m.packageOf(WindowSample.NO_WINDOW_ID))
    }

    @Test
    fun memoryIsBounded() {
        val m = WindowPackageMemory(capacity = 4)
        val ids = (1..10).toSet()
        for (id in ids) m.update(ids, id, "com.example.app$id")
        assertEquals(4, ids.count { m.packageOf(it) != null })
        assertEquals("com.example.app10", m.packageOf(10))
        m.clear()
        assertTrue(ids.all { m.packageOf(it) == null })
    }

    @Test
    fun unknownWindowPackagesFailClosedBelowApi33() {
        // Below 33 an application window whose package was never attributed has packageName = null.
        val unknown = WindowSample(WindowType.APPLICATION, active = true, focused = true, pictureInPicture = false, packageName = null, systemBar = false, windowId = 7)
        val d = decideForeground(ForegroundObservationBuilder.build(null, listOf(unknown), NOW_ISO), allowed(SOCIAL), emptyList(), NOW_ISO)
        assertEquals(ForegroundAction.BLOCK, d.action)
        assertEquals(ForegroundReason.PACKAGE_UNVERIFIED, d.reason)
    }

    // -- 2. sample only when something can use it --------------------------------------------------

    private fun gatesOf(s: com.cognitivefirewall.android.core.contracts.ProtectionSnapshot) = protectionGates(s)

    @Test
    fun metadataIsNeverSampledInPrivateModeOrWithoutAMode() {
        val p = privateMode()
        assertFalse(ForegroundMetadataPolicy.shouldSample(p, gatesOf(p), wakeAppsConfigured = true))
        assertFalse(ForegroundMetadataPolicy.shouldSample(p, gatesOf(p), wakeAppsConfigured = false))
        val unselected = com.cognitivefirewall.android.core.session.initialProtectionSnapshot(
            com.cognitivefirewall.android.core.contracts.Platform.ANDROID,
            com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability.EXPERIMENTAL,
        )
        assertFalse(ForegroundMetadataPolicy.shouldSample(unselected, gatesOf(unselected), wakeAppsConfigured = true))
    }

    @Test
    fun selectiveAppsSamplesOnlyWhileAnalysisIsAllowed() {
        // Selective Apps chosen but no session running: prompts/scans could not happen, so no sampling.
        val idle = reduceAll(globalInactive(), ProtectionEvent.SelectiveAppsSet(true))
        assertFalse(gatesOf(idle).canAutoAnalyze)
        assertFalse(ForegroundMetadataPolicy.shouldSample(idle, gatesOf(idle), wakeAppsConfigured = false))
        // Active accessibility-text session with analysis allowed: sample.
        val active = selectiveActive()
        assertTrue(ForegroundMetadataPolicy.shouldSample(active, gatesOf(active), wakeAppsConfigured = false))
        // Paused by the user, or screen locked: analysis not allowed → no sampling.
        val paused = reduceAll(active, ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        assertFalse(ForegroundMetadataPolicy.shouldSample(paused, gatesOf(paused), wakeAppsConfigured = false))
        val locked = reduceAll(active, ProtectionEvent.ScreenChanged(interactive = true, locked = true))
        assertFalse(ForegroundMetadataPolicy.shouldSample(locked, gatesOf(locked), wakeAppsConfigured = false))
        // Whole-screen Global A without wake apps never needs accessibility metadata.
        val whole = globalInactive()
        assertFalse(ForegroundMetadataPolicy.shouldSample(whole, gatesOf(whole), wakeAppsConfigured = false))
    }

    /** v2.5: either reading-companion scope samples while analysis is allowed; recording mode never via events. */
    @Test
    fun readingCompanionSamplesInBothScopesButRecordingModeDoesNot() {
        val all = allAppsActive()
        assertTrue(ForegroundMetadataPolicy.shouldSample(all, gatesOf(all), wakeAppsConfigured = false))
        val rec = recordingActive()
        assertTrue(gatesOf(rec).canAutoAnalyze)
        assertFalse(ForegroundMetadataPolicy.shouldSample(rec, gatesOf(rec), wakeAppsConfigured = false))
    }

    @Test
    fun wakeAppsSampleInGlobalProtectionOnly() {
        val whole = globalInactive()
        assertTrue(ForegroundMetadataPolicy.shouldSample(whole, gatesOf(whole), wakeAppsConfigured = true))
        val idleSelective = reduceAll(globalInactive(), ProtectionEvent.SelectiveAppsSet(true))
        assertTrue(ForegroundMetadataPolicy.shouldSample(idleSelective, gatesOf(idleSelective), wakeAppsConfigured = true))
    }

    @Test
    fun resetInvalidatesALeftScanAndForgetsTheDecision() {
        var snapshot = selectiveActive()
        val pipeline = RecordingPipeline()
        val monitor = ForegroundMonitor(
            snapshot = { snapshot },
            gates = { protectionGates(snapshot) },
            dispatch = {},
            grants = object : GrantSource {
                override val isLoaded = true
                override fun grants(): GrantMap = allowed(SOCIAL)
                override fun promptHistory(): List<PromptRecord> = emptyList()
                override fun recordPromptShown(appId: String, now: String) = Unit
            },
            wakeApps = { emptySet() },
            prompts = { _, _, _ -> true },
            pipeline = pipeline,
            config = { DEFAULT_SELECTIVE_APPS_CONFIG },
            wallNowMs = { NOW_MS },
            monoNowMs = { 1_000L },
        )
        val out = monitor.onObservation(ForegroundObservationBuilder.build(SOCIAL, listOf(app(SOCIAL)), NOW_ISO))
        assertEquals(ForegroundAction.SCAN, out.decision?.action)
        assertEquals(0, pipeline.foregroundChanges)
        monitor.reset()
        assertEquals("leaving a scan invalidates pending work", 1, pipeline.foregroundChanges)
        monitor.reset()
        assertEquals("idempotent", 1, pipeline.foregroundChanges)
        snapshot = reduceAll(snapshot, ProtectionEvent.ScreenChanged(interactive = false, locked = true))
        assertFalse(ForegroundMetadataPolicy.shouldSample(snapshot, protectionGates(snapshot), wakeAppsConfigured = false))
        // ScreenState import kept honest: the lock above is the platform's SCREEN_CHANGED mapping.
        assertEquals(ScreenState(interactive = false, locked = true), snapshot.screen)
    }
}

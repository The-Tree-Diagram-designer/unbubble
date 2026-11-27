package com.cognitivefirewall.android.ui.home

import com.cognitivefirewall.android.app.CaptureFeatures
import com.cognitivefirewall.android.app.Harness
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.gating.GrantAction
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.data.GrantStore
import com.cognitivefirewall.android.ui.GLOBAL_READY
import com.cognitivefirewall.android.ui.MemoryGrantPersistence
import com.cognitivefirewall.android.ui.PRIVATE_READY
import com.cognitivefirewall.android.ui.RecordingProtectionPort
import com.cognitivefirewall.android.ui.SAMPLE_APPS
import com.cognitivefirewall.android.ui.bootedHarness
import com.cognitivefirewall.android.ui.model.RecordingStatus
import com.cognitivefirewall.android.ui.platform
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home's calm status card and the apps line (the latest-nudges block: HomeLatestNudgesTest). Mocks only. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeCardTest {
    private val now = IsoTime.parseMillis("2026-10-16T12:00:00.000Z")!!

    @Test
    fun companionStatusIsOneCalmLine() {
        fun s(mode: PrivacyMode, session: CaptureSessionState, rec: RecordingStatus = RecordingStatus.OFF, unsupported: Boolean = false) =
            companionStatusOf(mode, unsupported, session, rec)
        assertEquals(CompanionStatus.ON, s(PrivacyMode.GLOBAL_PROTECTION, CaptureSessionState.ACTIVE, RecordingStatus.READING_COMPANION_LIVE))
        assertEquals(CompanionStatus.PAUSED, s(PrivacyMode.GLOBAL_PROTECTION, CaptureSessionState.PAUSED, RecordingStatus.READING_COMPANION_LIVE))
        assertEquals(CompanionStatus.OFF, s(PrivacyMode.GLOBAL_PROTECTION, CaptureSessionState.INACTIVE))
        assertEquals(CompanionStatus.STARTING, s(PrivacyMode.GLOBAL_PROTECTION, CaptureSessionState.AWAITING_OS_CONSENT))
        assertEquals(CompanionStatus.RECORDING_MODE, s(PrivacyMode.GLOBAL_PROTECTION, CaptureSessionState.PAUSED, RecordingStatus.SCREEN_CAPTURE_LIVE))
        assertEquals(CompanionStatus.PRIVATE_MODE, s(PrivacyMode.PRIVATE_MANUAL, CaptureSessionState.INACTIVE))
        assertEquals(CompanionStatus.UNAVAILABLE, s(PrivacyMode.GLOBAL_PROTECTION, CaptureSessionState.INACTIVE, unsupported = true))
    }

    private class Fixture(val vm: HomeViewModel, val port: RecordingProtectionPort, val h: Harness, val grants: GrantStore)

    private suspend fun TestScope.fixture(persisted: com.cognitivefirewall.android.app.PersistedProtection = GLOBAL_READY.copy(selectiveApps = true)): Fixture {
        val h = bootedHarness(backgroundScope, persisted)
        val port = RecordingProtectionPort(h.controller)
        val grants = GrantStore(MemoryGrantPersistence(), backgroundScope).also { it.load() }
        val vm = HomeViewModel(
            port,
            platform(),
            MutableStateFlow(CaptureFeatures()),
            engineAvailable = { true },
            scope = backgroundScope,
            grants = grants.grants,
            installedApps = MutableStateFlow(SAMPLE_APPS),
            selectiveConfig = { DEFAULT_SELECTIVE_APPS_CONFIG },
            nowMs = { now },
        )
        return Fixture(vm, port, h, grants)
    }

    @Test
    fun theCardNamesTheAllowedAppsByTheirLabels() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        assertEquals(0, f.vm.state.value.apps.allowedCount)
        assertTrue(f.vm.state.value.apps.selectiveApps)
        val at = IsoTime.formatMillis(now)
        for (id in listOf("com.sina.weibo", "com.zhihu.android", "com.android.chrome", "com.google.android.youtube")) {
            f.grants.applyAction(GrantActionRequest(id, GrantAction.ALLOW, AppGrantSource.ONBOARDING), at)
        }
        val apps = f.vm.state.value.apps
        assertEquals(4, apps.allowedCount)
        assertEquals(listOf("Chrome", "Weibo", "YouTube"), apps.labels) // sorted, at most 3 named
    }

    @Test
    fun pauseAndStopAreOneTapEachAndNeverStartAnything() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        assertEquals(CompanionStatus.OFF, f.vm.state.value.companion)
        f.vm.onPauseTapped()
        f.vm.onStopTapped()
        assertEquals(
            listOf<ProtectionEvent>(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP), ProtectionEvent.StopRequested(ActionSource.USER_IN_APP)),
            f.port.events,
        )
        assertEquals(0, f.port.startCalls)
        assertFalse(f.vm.state.value.canStop)
    }

    @Test
    fun privateModeShowsThePrivateLine() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(PRIVATE_READY)
        assertEquals(CompanionStatus.PRIVATE_MODE, f.vm.state.value.companion)
    }

    /** The card says which topics are checked, live from the stored choice. */
    @Test
    fun theCardShowsWhichTopicsAreOn() = runTest(UnconfinedTestDispatcher()) {
        val h = bootedHarness(backgroundScope, GLOBAL_READY.copy(selectiveApps = true))
        val prefs = MutableStateFlow(com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES)
        val vm = HomeViewModel(RecordingProtectionPort(h.controller), platform(), MutableStateFlow(CaptureFeatures()), engineAvailable = { true }, scope = backgroundScope, nudgePreferences = prefs)
        assertTrue(vm.state.value.topics.all)
        prefs.value = prefs.value.copy(enabledTopics = com.cognitivefirewall.android.core.contracts.SERIOUS_NEWS_TOPICS.reversed())
        val t = vm.state.value.topics
        assertEquals(5, t.enabledCount)
        assertEquals(listOf(Topic.POLITICS_GOVERNMENT, Topic.INTERNATIONAL, Topic.ECONOMY_FINANCE), t.named)
        prefs.value = prefs.value.copy(enabledTopics = emptyList())
        assertTrue(vm.state.value.topics.none)
    }
}

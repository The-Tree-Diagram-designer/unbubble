package com.cognitivefirewall.android.ui.settings

import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.DigestSummary
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.gating.GrantAction
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.data.GrantStore
import com.cognitivefirewall.android.data.HistoryOrigin
import com.cognitivefirewall.android.data.HistoryRow
import com.cognitivefirewall.android.data.HistoryStore
import com.cognitivefirewall.android.ui.CountingPipeline
import com.cognitivefirewall.android.ui.FakeCaptureFeatures
import com.cognitivefirewall.android.ui.FakeWakeApps
import com.cognitivefirewall.android.ui.GLOBAL_READY
import com.cognitivefirewall.android.ui.MemoryGrantPersistence
import com.cognitivefirewall.android.ui.MemoryHistoryPersistence
import com.cognitivefirewall.android.ui.RecordingProtectionPort
import com.cognitivefirewall.android.ui.bootedHarness
import com.cognitivefirewall.android.ui.model.DigestPort
import com.cognitivefirewall.android.data.NudgeDeliveryCodec
import com.cognitivefirewall.android.data.NudgeDeliveryPort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.5 Settings additions: delete all local data, the apps count. Mocks only. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsV25UxTest {
    private val now = IsoTime.parseMillis("2026-10-16T12:00:00.000Z")!!

    private class FakeDigest : DigestPort {
        var deletes = 0

        override fun summary(start: String, end: String): DigestSummary? = null

        override fun deleteAll() {
            deletes++
        }
    }

    /** "Pop-up nudges" store fake. */
    private class FakeNudgeDelivery(initial: Boolean = NudgeDeliveryCodec.DEFAULT_POP_UP_NUDGES) : NudgeDeliveryPort {
        val writes = mutableListOf<Boolean>()
        override val popUpNudges = MutableStateFlow(initial)

        override suspend fun setPopUpNudges(enabled: Boolean) {
            writes += enabled
            popUpNudges.value = enabled
        }
    }

    private class Fixture(val vm: SettingsViewModel, val history: HistoryStore, val digest: FakeDigest, val grants: GrantStore, val cancels: IntArray)

    private suspend fun TestScope.fixture(nudgeDelivery: NudgeDeliveryPort? = null): Fixture {
        val h = bootedHarness(backgroundScope, GLOBAL_READY.copy(selectiveApps = true))
        val grants = GrantStore(MemoryGrantPersistence(), backgroundScope).also { it.load() }
        val row = HistoryRow(
            id = "row_00000001",
            at = "2026-10-16T10:00:00.000Z",
            origin = HistoryOrigin.MANUAL,
            contentId = "cid_0123456789abcdef_1",
            sourceLabel = "manual",
            suspicionScore = 90,
            categories = listOf(RiskCategory.IMPERSONATION),
            alertKind = AlertKind.POSSIBLE_SCAM,
            abstainReason = null,
            modelId = "jev-1.13.0",
            rubricVersion = "evidence-gap-rubric-2026-10-16.v3",
            userFeedback = null,
        )
        val history = HistoryStore(MemoryHistoryPersistence(listOf(row)), backgroundScope).also { it.load() }
        val digest = FakeDigest()
        val counting = CountingPipeline()
        // [0] = posted reading notifications cancelled by the screen itself, [1] = AppGraph.deleteAllLocalData calls.
        val cancels = IntArray(2)
        val vm = SettingsViewModel(
            protection = RecordingProtectionPort(h.controller),
            grantStore = grants,
            wakeAppsPort = FakeWakeApps(),
            history = history,
            captureFeatures = FakeCaptureFeatures(),
            selectiveConfig = { DEFAULT_SELECTIVE_APPS_CONFIG },
            pipelineCounters = counting::counters,
            engineAvailable = { true },
            sdkInt = { 36 },
            nowMs = { now },
            scope = backgroundScope,
            digest = digest,
            nudgeDelivery = nudgeDelivery,
            cancelReadingNotifications = { cancels[0]++ },
            deleteAllLocalData = { cancels[1]++ },
        )
        return Fixture(vm, history, digest, grants, cancels)
    }

    /** "Delete all local data" is ONE call (AppGraph.deleteAllLocalData; what it deletes: LocalDataEraserTest). */
    @Test
    fun deleteAllLocalDataNeedsConfirmationAndMakesOneCall() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.confirmDeleteAllData() // no dialog: nothing
        assertEquals(0, f.cancels[1])
        f.vm.requestDeleteAllData()
        assertEquals(SettingsDialog.ConfirmDeleteAllData, f.vm.state.value.dialog)
        f.vm.dismissDialog()
        assertEquals(0, f.cancels[1])
        f.vm.requestDeleteAllData()
        f.vm.confirmDeleteAllData()
        assertEquals(1, f.cancels[1])
        // The screen no longer clears the stores one by one (the graph does, in its order).
        assertEquals(1, f.history.rows.value.size)
        assertEquals(0, f.digest.deletes)
        assertEquals(0, f.cancels[0])
        assertNull(f.vm.state.value.dialog)
        assertEquals(SettingsMessage.ALL_DATA_DELETED, f.vm.state.value.message)
    }

    /** "Delete local history" also removes the posted nudges / scam alerts (no excerpt copy left). */
    @Test
    fun deleteLocalHistoryAlsoCancelsThePostedReadingNotifications() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.confirmDeleteHistory() // no dialog: nothing
        assertEquals(0, f.cancels[0])
        f.vm.requestDeleteHistory()
        f.vm.confirmDeleteHistory()
        assertTrue(f.history.rows.value.isEmpty())
        assertEquals(1, f.cancels[0])
        assertEquals(0, f.digest.deletes)
        // The production wiring passes the real canceller.
        val root = sequenceOf(java.io.File("src/main/java"), java.io.File("app/src/main/java"), java.io.File("apps/android/app/src/main/java")).first { it.isDirectory }
        val factories = java.io.File(root, "com/cognitivefirewall/android/ui/ViewModelFactories.kt").readText()
        assertTrue(factories.contains("cancelReadingNotifications = graph.notifications::cancelReadingNotifications"))
    }

    @Test
    fun theAppsCountIsWhatTheGateReadsNow() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        assertEquals(0, f.vm.state.value.allowedAppCount)
        val at = IsoTime.formatMillis(now)
        f.grants.applyAction(GrantActionRequest("com.sina.weibo", GrantAction.ALLOW, AppGrantSource.ONBOARDING), at)
        f.grants.applyAction(GrantActionRequest("com.zhihu.android", GrantAction.DENY, AppGrantSource.EXPLICIT_USER_ACTION), at)
        assertEquals(1, f.vm.state.value.allowedAppCount)
    }

    /** "Pop-up nudges" defaults to ON, is saved at once, and without a store stays the read-only default. */
    @Test
    fun popUpNudgesDefaultOnAndSwitchToQuiet() = runTest(UnconfinedTestDispatcher()) {
        val none = fixture()
        assertTrue(none.vm.state.value.popUpNudges)
        none.vm.setPopUpNudges(false) // no store: nothing to change
        assertTrue(none.vm.state.value.popUpNudges)

        val store = FakeNudgeDelivery()
        val f = fixture(nudgeDelivery = store)
        assertTrue(f.vm.state.value.popUpNudges)
        f.vm.setPopUpNudges(true) // unchanged: no write
        assertTrue(store.writes.isEmpty())
        f.vm.setPopUpNudges(false)
        assertEquals(listOf(false), store.writes)
        assertFalse(f.vm.state.value.popUpNudges)
        f.vm.setPopUpNudges(true)
        assertEquals(listOf(false, true), store.writes)
        assertTrue(f.vm.state.value.popUpNudges)

        // A stored "off" (e.g. seeded on upgrade from a blocked channel) is shown as off.
        val off = fixture(nudgeDelivery = FakeNudgeDelivery(initial = false))
        assertFalse(off.vm.state.value.popUpNudges)
    }
}

package com.cognitivefirewall.android.ui.apps

import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.gating.AppSensitivityTier
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.gating.GrantAction
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.core.gating.RECOMMENDED_PRESET_PACKAGES
import com.cognitivefirewall.android.core.gating.lookupGrant
import com.cognitivefirewall.android.core.gating.resolveGrantStatus
import com.cognitivefirewall.android.data.GrantStore
import com.cognitivefirewall.android.ui.FakeInstalledApps
import com.cognitivefirewall.android.ui.MemoryGrantPersistence
import com.cognitivefirewall.android.ui.SAMPLE_APPS
import com.cognitivefirewall.android.ui.model.InstalledApp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app picker rules, with a real GrantStore + the real gating core (MOCK installed apps):
 * the preset is pre-checked but applied only on Confirm, BLOCKED apps are never selectable, WARN apps need the confirm
 * dialog, and Confirm stores exactly the user's selection.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppPickerViewModelTest {
    private val now = IsoTime.parseMillis("2026-10-16T09:00:00.000Z")!!

    private class Fixture(val vm: AppPickerViewModel, val grants: GrantStore, val apps: FakeInstalledApps)

    private suspend fun TestScope.fixture(apps: List<InstalledApp> = SAMPLE_APPS, loadGrants: Boolean = true, eager: Boolean = true): Fixture {
        val grants = GrantStore(MemoryGrantPersistence(), backgroundScope)
        if (loadGrants) grants.load()
        val installed = FakeInstalledApps(apps, eager)
        val vm = AppPickerViewModel(installed, grants, { DEFAULT_SELECTIVE_APPS_CONFIG }, { now }, backgroundScope)
        return Fixture(vm, grants, installed)
    }

    private fun AppPickerUiState.row(id: String): PickerRowUi = groups.flatMap { it.rows }.single { it.packageName == id }

    private fun AppPickerUiState.checkedIds(): Set<String> = groups.flatMap { it.rows }.filter { it.checked }.map { it.packageName }.toSet()

    private fun Fixture.allowedIds(): Set<String> =
        grants.grants.value.keys.filter { resolveGrantStatus(it, grants.grants.value, now).status == AppGrantStatus.ALLOWED }.toSet()

    private val presetInstalled = setOf("com.android.chrome", "com.google.android.youtube", "com.sina.weibo", "com.zhihu.android")

    @Test
    fun onboardingPreChecksOnlyInstalledPresetAppsAndGrantsNothingBeforeConfirm() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.open(PickerContext.ONBOARDING)
        val s = f.vm.state.value
        assertFalse(s.loading)
        assertEquals(presetInstalled, s.checkedIds())
        // Uninstalled preset apps never appear; installed ones are grouped as recommended, in preset order.
        val recommended = s.groups.single { it.section == PickerSection.RECOMMENDED }.rows.map { it.packageName }
        assertEquals(RECOMMENDED_PRESET_PACKAGES.filter { it in presetInstalled }, recommended)
        assertTrue("pre-checking grants nothing", f.grants.grants.value.isEmpty())
        // Toggling, searching and re-checking still grant nothing.
        f.vm.toggle("com.sina.weibo")
        f.vm.toggle("com.example.notes")
        f.vm.setQuery("we")
        f.vm.selectRecommended()
        assertTrue(f.grants.grants.value.isEmpty())
        assertTrue(f.vm.state.value.hasChanges)
    }

    @Test
    fun confirmAppliesExactlyTheCheckedAppsWithTheOnboardingSource() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.open(PickerContext.ONBOARDING)
        f.vm.toggle("com.zhihu.android") // uncheck one preset app
        f.vm.toggle("com.example.notes") // check an ordinary app
        assertTrue(f.vm.confirm())
        assertEquals(presetInstalled - "com.zhihu.android" + "com.example.notes", f.allowedIds())
        for (id in f.allowedIds()) {
            val g = lookupGrant(f.grants.grants.value, id)!!
            assertEquals(AppGrantSource.ONBOARDING, g.source)
            assertNull("ordinary apps carry no sensitive confirmation", g.sensitiveConfirmed)
        }
        // An unchecked preset app that was never allowed gets no row at all (it simply stays unread).
        assertNull(lookupGrant(f.grants.grants.value, "com.zhihu.android"))
        val s = f.vm.state.value
        assertTrue(s.applied)
        assertFalse(s.hasChanges)
    }

    @Test
    fun blockedAppsAreShownDisabledWithTheReasonAndCanNeverBeSelected() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.open(PickerContext.ONBOARDING)
        val blocked = f.vm.state.value.groups.single { it.section == PickerSection.NOT_AVAILABLE }.rows
        assertEquals(setOf("com.chase.sig.android", "com.x8bit.bitwarden", "com.android.settings"), blocked.map { it.packageName }.toSet())
        assertTrue(blocked.all { !it.selectable && !it.checked && it.tier == AppSensitivityTier.BLOCKED })
        assertEquals(BlockedReason.FINANCE_OR_SECURITY, f.vm.state.value.row("com.chase.sig.android").blockedReason)
        assertEquals(BlockedReason.FINANCE_OR_SECURITY, f.vm.state.value.row("com.x8bit.bitwarden").blockedReason)
        assertEquals(BlockedReason.SYSTEM_OR_THIS_APP, f.vm.state.value.row("com.android.settings").blockedReason)
        // Tapping explains and changes nothing; neither "check recommended" nor Confirm can include them.
        f.vm.toggle("com.chase.sig.android")
        assertEquals(PickerMessage.NOT_SELECTABLE, f.vm.state.value.message)
        assertFalse(f.vm.state.value.row("com.chase.sig.android").checked)
        assertNull(f.vm.state.value.pendingWarn)
        f.vm.selectRecommended()
        assertTrue(f.vm.confirm())
        assertTrue(f.allowedIds().none { it in setOf("com.chase.sig.android", "com.x8bit.bitwarden", "com.android.settings") })
        assertNull(lookupGrant(f.grants.grants.value, "com.chase.sig.android"))
    }

    @Test
    fun warnTierAppsNeedTheConfirmDialogBeforeTheyAreChecked() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.open(PickerContext.ONBOARDING)
        val wechat = f.vm.state.value.row("com.tencent.mm")
        assertEquals(PickerSection.PRIVATE_CONVERSATIONS, wechat.section)
        assertTrue(wechat.needsConfirm && !wechat.checked)
        // Tapping opens the dialog; the app is still unchecked.
        f.vm.toggle("com.tencent.mm")
        assertEquals("com.tencent.mm", f.vm.state.value.pendingWarn?.packageName)
        assertFalse(f.vm.state.value.row("com.tencent.mm").checked)
        // Dismissing is never consent.
        f.vm.dismissWarn()
        assertNull(f.vm.state.value.pendingWarn)
        assertFalse(f.vm.state.value.row("com.tencent.mm").checked)
        // Confirming checks it; Confirm then stores an explicit, confirmed allow.
        f.vm.toggle("com.tencent.mm")
        f.vm.confirmWarn()
        assertTrue(f.vm.state.value.row("com.tencent.mm").checked)
        assertTrue("checking grants nothing yet", lookupGrant(f.grants.grants.value, "com.tencent.mm") == null)
        assertTrue(f.vm.confirm())
        val g = lookupGrant(f.grants.grants.value, "com.tencent.mm")!!
        assertEquals(AppGrantSource.EXPLICIT_USER_ACTION, g.source)
        assertEquals(true, g.sensitiveConfirmed)
        assertEquals(AppGrantStatus.ALLOWED, resolveGrantStatus("com.tencent.mm", f.grants.grants.value, now).status)
        // WhatsApp was never confirmed: not allowed.
        assertNull(lookupGrant(f.grants.grants.value, "com.whatsapp"))
    }

    @Test
    fun uncheckingAWarnAppDropsItsConfirmationSoRecheckingAsksAgain() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.open(PickerContext.ONBOARDING)
        f.vm.toggle("com.whatsapp")
        f.vm.confirmWarn()
        f.vm.toggle("com.whatsapp") // uncheck
        f.vm.toggle("com.whatsapp") // check again: the dialog again
        assertEquals("com.whatsapp", f.vm.state.value.pendingWarn?.packageName)
        assertFalse(f.vm.state.value.row("com.whatsapp").checked)
    }

    @Test
    fun settingsPreChecksOnlyWhatIsAllowedAndUncheckingDenies() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        val at = IsoTime.formatMillis(now)
        f.grants.applyAction(GrantActionRequest("com.example.notes", GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION), at)
        f.grants.applyAction(GrantActionRequest("com.sina.weibo", GrantAction.ALLOW, AppGrantSource.ONBOARDING), at)
        f.vm.open(PickerContext.SETTINGS)
        assertEquals("no preset in Settings", setOf("com.example.notes", "com.sina.weibo"), f.vm.state.value.checkedIds())
        f.vm.toggle("com.sina.weibo") // uncheck
        f.vm.toggle("com.android.chrome") // check
        assertTrue(f.vm.confirm())
        assertEquals(AppGrantStatus.DENIED, lookupGrant(f.grants.grants.value, "com.sina.weibo")!!.status)
        assertEquals(AppGrantSource.EXPLICIT_USER_ACTION, lookupGrant(f.grants.grants.value, "com.android.chrome")!!.source)
        assertEquals(setOf("com.example.notes", "com.android.chrome"), f.allowedIds())
    }

    @Test
    fun aConfirmedMessengerStaysCheckedWithoutAskingAgainInSettings() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.grants.applyAction(
            GrantActionRequest("com.tencent.mm", GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION, confirmSensitive = true),
            IsoTime.formatMillis(now),
        )
        f.vm.open(PickerContext.SETTINGS)
        assertTrue(f.vm.state.value.row("com.tencent.mm").checked)
        assertTrue(f.vm.confirm())
        assertEquals(AppGrantStatus.ALLOWED, resolveGrantStatus("com.tencent.mm", f.grants.grants.value, now).status)
    }

    @Test
    fun nothingCanBeConfirmedBeforeDecisionsAndAppsAreLoaded() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(loadGrants = false, eager = false)
        f.vm.open(PickerContext.ONBOARDING)
        assertEquals(1, f.apps.refreshes)
        assertTrue("still loading: decisions not loaded", f.vm.state.value.loading)
        assertFalse(f.vm.confirm())
        assertTrue(f.grants.grants.value.isEmpty())
        // Once decisions load, the picker seeds itself (preset pre-checked) and works.
        f.grants.load()
        assertFalse(f.vm.state.value.loading)
        assertEquals(presetInstalled, f.vm.state.value.checkedIds())
        assertTrue(f.vm.confirm())
        assertEquals(presetInstalled, f.allowedIds())
    }

    @Test
    fun searchFiltersByNameOrPackageWithoutChangingTheSelection() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.open(PickerContext.ONBOARDING)
        f.vm.setQuery("  WEI ")
        val visible = f.vm.state.value.groups.flatMap { it.rows }.map { it.packageName }
        assertEquals(listOf("com.sina.weibo"), visible)
        assertEquals(4, f.vm.state.value.checkedCount)
        f.vm.setQuery("zzz")
        assertTrue(f.vm.state.value.groups.isEmpty())
        f.vm.setQuery("")
        assertEquals(SAMPLE_APPS.size, f.vm.state.value.groups.sumOf { it.rows.size })
    }

    @Test
    fun reopeningDiscardsAnUnconfirmedSelection() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.open(PickerContext.ONBOARDING)
        f.vm.clearSelection()
        assertEquals(0, f.vm.state.value.checkedCount)
        f.vm.open(PickerContext.SETTINGS)
        assertEquals(emptySet<String>(), f.vm.state.value.checkedIds())
        assertTrue(f.grants.grants.value.isEmpty())
        f.vm.open(PickerContext.ONBOARDING)
        assertEquals(presetInstalled, f.vm.state.value.checkedIds())
        assertNotNull(f.vm.state.value.context)
    }

    // ---- reading and literature apps (platform/apps ReadingApps over the bundled list) ----

    private val readingApps = SAMPLE_APPS + listOf(
        InstalledApp("com.qidian.QDReader", "Example listed reader"), // listed by package id
        InstalledApp("org.example.unknownpoetry", "西窗烛"), // listed by OS label only (package id unknown in the list)
        InstalledApp("org.example.novelreader", "Example Novel Reader"), // looks like a reading app: hint only
        InstalledApp("com.jianshu.haruki", "简书"), // mixed literature platform: hint only
    )

    @Test
    fun listedReadingAppsAreBlockedWithTheirOwnReasonAndCanNeverBeSelected() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(readingApps)
        f.vm.open(PickerContext.SETTINGS)
        for (id in listOf("com.qidian.QDReader", "org.example.unknownpoetry")) {
            val row = f.vm.state.value.row(id)
            assertTrue(id, row.readingApp)
            assertEquals(id, PickerSection.NOT_AVAILABLE, row.section)
            assertEquals(id, BlockedReason.READING_APP, row.blockedReason)
            assertFalse(id, row.selectable)
            assertNull(id, row.readingHint)
            f.vm.toggle(id)
            assertEquals(PickerMessage.NOT_SELECTABLE, f.vm.state.value.message)
            assertFalse(f.vm.state.value.row(id).checked)
            f.vm.dismissMessage()
        }
        f.vm.selectRecommended()
        assertTrue(f.vm.confirm())
        assertNull(lookupGrant(f.grants.grants.value, "com.qidian.QDReader"))
        assertNull(lookupGrant(f.grants.grants.value, "org.example.unknownpoetry"))
    }

    @Test
    fun appsThatOnlyLookLikeReadingOrLiteratureAppsStaySelectableWithAHint() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture(readingApps)
        f.vm.open(PickerContext.SETTINGS)
        val reader = f.vm.state.value.row("org.example.novelreader")
        assertEquals(ReadingHint.READING, reader.readingHint)
        assertTrue(reader.selectable); assertFalse(reader.readingApp); assertNull(reader.blockedReason)
        val jianshu = f.vm.state.value.row("com.jianshu.haruki")
        assertEquals(ReadingHint.LITERATURE, jianshu.readingHint)
        assertTrue(jianshu.selectable)
        assertNull(f.vm.state.value.row("com.sina.weibo").readingHint)
        f.vm.toggle("org.example.novelreader")
        assertTrue(f.vm.state.value.row("org.example.novelreader").checked)
        assertTrue(f.vm.confirm())
        assertTrue("org.example.novelreader" in f.allowedIds())
    }

    @Test
    fun aListReadFailureOnlyDropsTheHintsInThePicker() = runTest(UnconfinedTestDispatcher()) {
        val grants = GrantStore(MemoryGrantPersistence(), backgroundScope)
        grants.load()
        val vm = AppPickerViewModel(FakeInstalledApps(readingApps, true), grants, { DEFAULT_SELECTIVE_APPS_CONFIG }, { now }, backgroundScope,
            readingApps = { _, _ -> throw IllegalStateException("list unreadable") })
        vm.open(PickerContext.SETTINGS)
        assertFalse(vm.state.value.row("com.qidian.QDReader").readingApp)
        assertNull(vm.state.value.row("org.example.novelreader").readingHint)
    }
}

package com.cognitivefirewall.android.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reminder detail page keeps its scroll position under "How it decides" (the guide page). Before, the detail
 * page left the composition when the guide opened and came back at the top. The position is kept per stack entry, in memory
 * (NavViewModel; never saved state), and dropped when the entry is closed, so reopening a post starts at the top.
 */
class NavScrollTest {
    @Test
    fun theDetailPageGetsItsPositionBackAfterTheGuide() {
        val nav = NavViewModel()
        nav.select(AppTab.HISTORY)
        nav.openReminder("p")
        val detail = nav.pageEntry.value!!
        assertEquals(0, nav.scrollOf(detail))
        // CfApp keeps the position when the detail page leaves the screen for the guide
        nav.open(AppPage.GUIDE)
        nav.keepScroll(detail, 1_234)
        assertEquals(AppPage.GUIDE, nav.page.value)
        assertNotEquals(detail, nav.pageEntry.value)
        nav.closePage()
        assertEquals(AppPage.REMINDER, nav.page.value)
        assertEquals("p", nav.reminderPostId.value)
        assertEquals(detail, nav.pageEntry.value)
        assertEquals(1_234, nav.scrollOf(detail))
    }

    @Test
    fun closingTheDetailPageForgetsItsPositionAndReopeningStartsAtTheTop() {
        val nav = NavViewModel()
        nav.openReminder("p")
        val first = nav.pageEntry.value!!
        nav.open(AppPage.GUIDE); nav.keepScroll(first, 500); nav.closePage()
        nav.closePage() // Back from the detail page
        assertNull(nav.page.value)
        assertNull(nav.pageEntry.value)
        nav.keepScroll(first, 700) // the page's dispose after the close: ignored
        assertEquals(0, nav.scrollOf(first))
        nav.openReminder("p")
        val second = nav.pageEntry.value!!
        assertNotEquals(first, second)
        assertEquals("the same post opened again starts at the top", 0, nav.scrollOf(second))
        // switching tabs clears every page and position
        nav.open(AppPage.GUIDE); nav.keepScroll(second, 300)
        nav.select(AppTab.HOME)
        assertEquals(0, nav.scrollOf(second))
    }

    @Test
    fun cfAppHandsTheKeptScrollStateToTheDetailPage() {
        val ui = sequenceOf(File("."), File("app"), File("apps/android/app"))
            .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile }
            ?.let { File(it, "src/main/java/com/cognitivefirewall/android/ui") } ?: error("app module not found")
        val app = File(ui, "CfApp.kt").readText().substringAfter("AppPage.REMINDER -> {").substringBefore("AppPage.TODAY ->")
        assertTrue(app.contains("ScrollState(entry?.let(vms.nav::scrollOf) ?: 0)"))
        assertTrue(app.contains("onDispose { if (entry != null) vms.nav.keepScroll(entry, scroll.value) }"))
        assertTrue(app.contains("scroll = scroll,"))
        val detail = File(ui, "reminder/ReminderDetailScreen.kt").readText().substringAfter("fun ReminderDetailScreen(").substringBefore("\n}\n")
        assertTrue(detail.contains(".verticalScroll(scroll)"))
    }

    /**
     * The History tab keeps its list position and sub-tab under a reminder detail page (memory only). CfApp keeps
     * the place from the tab's dispose; it is kept only while the tab is still the selected one.
     */
    @Test
    fun theHistoryTabGetsItsPlaceBackAfterTheDetailPage() {
        val nav = NavViewModel()
        nav.select(AppTab.HISTORY)
        assertEquals(TabPlace(), nav.placeOf(AppTab.HISTORY))
        nav.openReminder("p") // the History tab leaves the composition and reports where it was
        nav.keepPlace(AppTab.HISTORY, TabPlace(subTab = 1, index = 7, offset = 42))
        nav.open(AppPage.GUIDE)
        nav.closePage()
        nav.closePage() // Back from the detail page: the tab is shown again
        assertNull(nav.page.value)
        assertEquals(AppTab.HISTORY, nav.tab.value)
        assertEquals(TabPlace(subTab = 1, index = 7, offset = 42), nav.placeOf(AppTab.HISTORY))
        // The Activity recreated (rotation): the tab is still selected, its place is kept the same way.
        nav.keepPlace(AppTab.HISTORY, TabPlace(subTab = 1, index = 9, offset = 0))
        assertEquals(TabPlace(subTab = 1, index = 9, offset = 0), nav.placeOf(AppTab.HISTORY))
    }

    @Test
    fun leavingTheTabWithTheBottomBarStartsItAtTheTopNextTime() {
        val nav = NavViewModel()
        nav.select(AppTab.HISTORY)
        nav.openReminder("p")
        nav.keepPlace(AppTab.HISTORY, TabPlace(subTab = 1, index = 3, offset = 5))
        nav.closePage()
        nav.select(AppTab.HOME) // the bottom bar
        nav.keepPlace(AppTab.HISTORY, TabPlace(subTab = 1, index = 4, offset = 6)) // the tab's dispose comes after: ignored
        nav.select(AppTab.HISTORY)
        assertEquals(TabPlace(), nav.placeOf(AppTab.HISTORY))
        // A detail page's "settings" link (select) also drops the place.
        nav.openReminder("p")
        nav.keepPlace(AppTab.HISTORY, TabPlace(index = 2))
        nav.select(AppTab.SETTINGS)
        assertEquals(TabPlace(), nav.placeOf(AppTab.HISTORY))
        // Home keeps its scroll pixels the same way, separately from History.
        nav.select(AppTab.HOME)
        nav.openReminder("q")
        nav.keepPlace(AppTab.HOME, TabPlace(offset = 900))
        nav.keepPlace(AppTab.HISTORY, TabPlace(index = 1)) // not the selected tab: ignored
        nav.closePage()
        assertEquals(900, nav.placeOf(AppTab.HOME).offset)
        assertEquals(TabPlace(), nav.placeOf(AppTab.HISTORY))
    }

    @Test
    fun cfAppHandsTheKeptPlaceToTheHistoryAndHomeTabs() {
        val ui = sequenceOf(File("."), File("app"), File("apps/android/app"))
            .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile }
            ?.let { File(it, "src/main/java/com/cognitivefirewall/android/ui") } ?: error("app module not found")
        val cfApp = File(ui, "CfApp.kt").readText()
        val history = cfApp.substringAfter("AppTab.HISTORY -> com.cognitivefirewall").substringBefore("AppTab.SETTINGS ->")
        assertTrue(history.contains("place = remember { vms.nav.placeOf(AppTab.HISTORY) }"))
        assertTrue(history.contains("onKeepPlace = { vms.nav.keepPlace(AppTab.HISTORY, it) }"))
        val home = cfApp.substringAfter("AppTab.HOME -> Column {").substringBefore("AppTab.ANALYZE ->")
        assertTrue(home.contains("ScrollState(vms.nav.placeOf(AppTab.HOME).offset)"))
        assertTrue(home.contains("vms.nav.keepPlace(AppTab.HOME, TabPlace(offset = homeScroll.value))"))
        assertTrue(home.contains("scroll = homeScroll,"))
        val screen = File(ui, "reminder/ReminderHistoryScreen.kt").readText().substringAfter("fun ReminderHistoryScreen(").substringBefore("\n}\n")
        assertTrue(screen.contains("mutableIntStateOf(place.subTab.coerceIn(0, 1))"))
        assertTrue(screen.contains("LazyListState(place.index, place.offset)"))
        assertTrue(screen.contains("onKeepPlace(TabPlace(page, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset))"))
        assertTrue(screen.contains("state = list,"))
        assertTrue("never in saved state", !screen.contains("rememberSaveable"))
        assertTrue(File(ui, "home/HomeScreen.kt").readText().contains(".verticalScroll(scroll)"))
    }
}

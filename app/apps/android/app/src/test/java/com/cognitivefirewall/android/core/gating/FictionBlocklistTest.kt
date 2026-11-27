package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The novel block's app and site layers: the bundled data file and the never-scan overlay. */
class FictionBlocklistTest {
    private val list = FictionBlocklist.bundled
    private val now = "2026-11-20T12:00:00.000Z"
    private fun obs(pkg: String) = ForegroundObservation(Platform.ANDROID, pkg, true, WindowType.APPLICATION, false, emptyList(), null, ForegroundSource.ACCESSIBILITY_EVENT, now)

    @Test fun theBundledListLoadsAndCoversBothLanguages() {
        assertEquals("fiction-blocklist-2", list.version)
        for (p in listOf("com.qidian.QDReader", "com.dragon.read", "com.tencent.weread", "com.qq.reader", "com.kuaikan.comic",
            "com.amazon.kindle", "com.google.android.apps.books", "wp.wattpad", "com.naver.linewebtoon", "com.overdrive.mobile.android.libby")) {
            assertTrue(p, list.isBlockedApp(p))
        }
        assertTrue(list.blockedPackages.all { isWellFormedPackageName(it) })
        assertEquals(list.blockedPackages.size, list.blockedPackages.toSet().size)
        val pending = list.apps.filter { it.needsCheck }
        assertTrue("entries to check are marked", pending.isNotEmpty())
        assertTrue("an app without a known id is listed but not blocked", list.apps.any { it.packageName == null && it.needsCheck })
        assertTrue(list.apps.all { it.status == "known" || it.status == "待核对" })
    }

    @Test fun overlappingNothingInTheVectorPinnedCatalogs() {
        val sensitive = SENSITIVE_PACKAGE_CATALOG.map { it.appId }.toSet() + NEVER_SCAN_PACKAGES
        assertTrue(list.blockedPackages.none { it in sensitive })
    }

    @Test fun aListedReadingAppIsNeverReadInAnyScopeWhateverTheGrant() {
        val config = list.applyTo(DEFAULT_SELECTIVE_APPS_CONFIG)
        val pkg = "com.qidian.QDReader"
        assertEquals(AppSensitivityTier.BLOCKED, classifyAppSensitivity(pkg, config).tier)
        assertEquals(AppSensitivityTier.NORMAL, classifyAppSensitivity("com.example.news", config).tier)
        val allowed = mapOf(pkg to StoredAppGrant(Platform.ANDROID, pkg, AppGrantStatus.ALLOWED, AppGrantSource.EXPLICIT_USER_ACTION, now, null))
        for (scope in CaptureScope.entries) {
            assertEquals(scope.name, ForegroundAction.BLOCK, decideForegroundInScope(scope, obs(pkg), allowed, emptyList(), now, config).action)
        }
        assertEquals(ForegroundAction.SCAN, decideForegroundInScope(CaptureScope.ALL_EXCEPT_SENSITIVE, obs("com.example.news"), emptyMap(), emptyList(), now, config).action)
        assertTrue("idempotent", list.applyTo(config) === config)
        assertTrue("the pinned default is untouched", DEFAULT_SELECTIVE_APPS_CONFIG.extraNeverScanPackages.isEmpty())
    }

    @Test fun nameHintsAreOnlyForUnlistedAppsAndSkipPdfRssAndNewsReaders() {
        assertTrue(list.looksLikeReadingApp("com.example.novelhub", null))
        assertTrue(list.looksLikeReadingApp("com.example.BookReader4Android", null))
        assertTrue(list.looksLikeReadingApp("com.example.app", "某某小说大全"))
        assertTrue(list.looksLikeReadingApp("com.example.app", "Free Books Pro"))
        assertFalse("listed apps are blocked, not hinted", list.looksLikeReadingApp("com.qidian.QDReader", "起点读书"))
        assertFalse(list.looksLikeReadingApp("com.facebook.katana", "Facebook"))
        assertFalse(list.looksLikeReadingApp("com.adobe.reader", "Adobe Acrobat Reader"))
        assertFalse(list.looksLikeReadingApp("com.innologica.inoreader", "Inoreader"))
        assertFalse(list.looksLikeReadingApp("com.example.rss", "News Reader"))
        assertFalse(list.looksLikeReadingApp("com.android.chrome", "Chrome"))
        assertFalse(list.looksLikeReadingApp("com.booking", "Booking.com"))
        assertEquals(listOf("com", "qidian", "qd", "reader"), FictionBlocklist.packageWordsOf("com.qidian.QDReader"))
    }

    @Test fun literatureAppsByLabelAndMixedPlatformsAsHints() {
        assertEquals("fiction-blocklist-2", list.version)
        assertTrue("an unknown id is blocked by its OS label", list.isBlocked("com.example.unknown", "西窗烛"))
        assertTrue(list.isBlocked("com.example.unknown", "Poem Hunter")); assertTrue(list.isBlocked("com.example.unknown", "poemhunter"))
        assertFalse("labels match exactly, not by substring", list.isBlocked("com.example.unknown", "西窗烛诗词笔记本"))
        assertEquals(listOf("com.example.unknown"), list.blockedPackagesAmong(listOf("com.example.unknown" to "AllPoetry", "com.example.news" to "News")) - list.blockedPackages.toSet())
        assertTrue("简书 is a hint, not a block", list.looksLikeLiteratureApp("com.example.jianshu", "简书")); assertFalse(list.isBlocked("com.example.jianshu", "简书"))
        assertTrue(list.looksLikeLiteratureApp("com.lofter.android", null))
        assertTrue(list.looksLikeLiteratureApp("com.example.shici", null)); assertTrue(list.looksLikeLiteratureApp("com.example.app", "每日诗词"))
        assertFalse(list.looksLikeLiteratureApp("com.example.news", "Example News"))
        assertTrue("豆瓣阅读 stays a blocked reading app", list.isBlocked("com.douban.book.reader", null) && list.isBlocked("x.y", "豆瓣阅读"))
    }

    @Test fun literatureSites() {
        for (h in listOf("www.gushiwen.cn/shiwenv.aspx", "shicimingju.com", "www.poetryfoundation.org/poems/1", "poets.org", "allpoetry.com", "www.poemhunter.com", "read.douban.com/ebook/1")) {
            assertNotNull(h, list.siteMatch(h))
        }
        assertEquals(FictionBlocklist.SiteMatch.Keyword("poem"), list.siteMatch("mypoems.example"))
        assertNull(list.siteMatch("www.douban.com/group/1"))
    }

    @Test fun siteMatching() {
        assertEquals(FictionBlocklist.SiteMatch.Domain("jjwxc.net"), list.siteMatch("https://www.jjwxc.net/onebook.php?novelid=1"))
        assertEquals(FictionBlocklist.SiteMatch.Domain("qidian.com"), list.siteMatch("m.qidian.com/book/1"))
        assertNotNull(list.siteMatch("archiveofourown.org/works/1"))
        assertNotNull(list.siteMatch("book.qq.com"))
        assertNull("other qq.com hosts are not fiction", list.siteMatch("news.qq.com"))
        assertEquals(FictionBlocklist.SiteMatch.Keyword("biquge"), list.siteMatch("www.xbiquge.example"))
        assertEquals(FictionBlocklist.SiteMatch.Keyword("novel"), list.siteMatch("readnovelfull.example"))
        assertNotNull(list.siteMatch("免费小说网.example"))
        assertNull(list.siteMatch("www.novell.com")); assertNull(list.siteMatch("novelis.com")); assertNull(list.siteMatch("novelty-gifts.example"))
        assertNull(list.siteMatch("example.com"))
        assertNull("a search being typed is not a host", list.siteMatch("free novel online"))
        assertEquals("m.example.com", FictionBlocklist.hostOf("HTTPS://user@m.Example.com:8080/a?b#c"))
        assertNull(FictionBlocklist.hostOf("localhost"))
    }
}

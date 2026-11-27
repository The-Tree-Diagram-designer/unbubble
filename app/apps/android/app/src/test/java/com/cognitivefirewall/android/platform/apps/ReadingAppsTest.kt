package com.cognitivefirewall.android.platform.apps

import com.cognitivefirewall.android.core.gating.AppSensitivityTier
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.core.gating.classifyAppSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The picker interface of the novel block. */
class ReadingAppsTest {
    @Test fun threeStatuses() {
        val b = ReadingApps.classify("com.tencent.weread", "微信读书")
        assertEquals(ReadingApps.Status.BLOCKED_READING_APP, b.status); assertEquals("微信读书", b.listed!!.nameZh)
        val h = ReadingApps.classify("com.example.xiaoshuo", "免费小说")
        assertEquals(ReadingApps.Status.LOOKS_LIKE_READING_APP, h.status); assertNull(h.listed)
        assertEquals(ReadingApps.Status.NONE, ReadingApps.classify("com.example.news", "Example News").status)
        assertEquals("listed by label", ReadingApps.Status.BLOCKED_READING_APP, ReadingApps.classify("com.example.unknown", "古诗文网").status)
        val lofter = ReadingApps.classify("com.lofter.android", "LOFTER")
        assertEquals(ReadingApps.Status.LOOKS_LIKE_LITERATURE_APP, lofter.status); assertEquals("LOFTER", lofter.listed!!.nameZh)
        assertEquals(ReadingApps.Status.LOOKS_LIKE_LITERATURE_APP, ReadingApps.classify("com.example.app", "现代诗歌集").status)
        assertEquals(listOf("com.example.unknown"), ReadingApps.blockedPackagesAmong(listOf("com.example.unknown" to "西窗烛")) - ReadingApps.blockedPackages().toSet())
    }

    @Test fun theOverlayMakesThePickerReportBlocked() {
        val config = ReadingApps.applyTo(DEFAULT_SELECTIVE_APPS_CONFIG)
        assertTrue(ReadingApps.blockedPackages().all { classifyAppSensitivity(it, config).tier == AppSensitivityTier.BLOCKED })
    }
}

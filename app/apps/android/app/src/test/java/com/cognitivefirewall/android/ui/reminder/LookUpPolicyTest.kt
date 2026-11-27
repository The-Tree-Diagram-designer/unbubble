package com.cognitivefirewall.android.ui.reminder

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Look it up", static checks: normal result pages on the picked engine, UTF-8 percent-encoding without any
 * network API, Custom Tabs WITHOUT warm-up, prefetch or binding, and the app still requests no network
 * permission (the merged manifests are checked too once a build produced them).
 */
class LookUpPolicyTest {
    private val appDir: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile } ?: error("app module not found")

    @Test
    fun normalResultPagesWithEncodedTerms() {
        assertEquals("https://www.google.com/search?q=city%20council%20bus", SearchUrls.url(SearchEngine.GOOGLE, " city council bus "))
        assertEquals("https://www.bing.com/search?q=a%26b%3Dc", SearchUrls.url(SearchEngine.BING, "a&b=c"))
        assertEquals("https://www.baidu.com/s?wd=%E9%AB%98%E8%A1%80%E5%8E%8B", SearchUrls.url(SearchEngine.BAIDU, "高血压"))
        assertEquals("https://duckduckgo.com/?q=AHA-2024_guide.v1~x", SearchUrls.url(SearchEngine.DUCKDUCKGO, "AHA-2024_guide.v1~x"))
        for (e in SearchEngine.entries) assertFalse("no light variant", SearchUrls.url(e, "x").contains("udm="))
    }

    /** Baidu is offered only in the Chinese UI; a stored Baidu choice is not used in the English UI (it asks again). */
    @Test
    fun baiduIsOfferedOnlyInTheChineseUi() {
        assertEquals(listOf(SearchEngine.GOOGLE, SearchEngine.BING, SearchEngine.DUCKDUCKGO), offeredEngines(offerBaidu = false))
        assertEquals(SearchEngine.entries.toList(), offeredEngines(offerBaidu = true))
        assertEquals(null, usableEngine(SearchEngine.BAIDU, offerBaidu = false))
        assertEquals(SearchEngine.BAIDU, usableEngine(SearchEngine.BAIDU, offerBaidu = true))
        assertEquals(SearchEngine.BING, usableEngine(SearchEngine.BING, offerBaidu = false))
        assertEquals(null, usableEngine(null, offerBaidu = true))
        fun offers(dir: String): String = File(appDir, "src/main/res/$dir/bools.xml").readText()
            .substringAfter("name=\"look_up_offers_baidu\">").substringBefore("<")
        assertEquals("false", offers("values"))
        assertEquals("true", offers("values-zh-rCN"))
    }

    @Test
    fun noWarmUpNoPrefetchNoBindingAnywhere() {
        val sources = listOf("main", "debug", "release").flatMap { set ->
            File(appDir, "src/$set").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
        for (f in sources) {
            val text = f.readText()
            for (banned in listOf("mayLaunchUrl", ".warmup(", "bindCustomTabsService", "CustomTabsServiceConnection", "newSession(")) {
                assertFalse("${f.path} uses $banned", text.contains(banned))
            }
        }
        val opener = File(appDir, "src/main/java/com/cognitivefirewall/android/platform/search/LookUpOpener.kt").readText()
        assertTrue(opener.contains("Intent.ACTION_WEB_SEARCH"))
        assertTrue("ephemeral only where supported", opener.contains("isEphemeralBrowsingSupported"))
    }

    @Test
    fun stillNoNetworkPermission() {
        val manifests = listOf(File(appDir, "src/main/AndroidManifest.xml")) + listOf("debug", "release").map {
            File(appDir, "build/intermediates/merged_manifest/$it/process${it.replaceFirstChar(Char::uppercase)}MainManifest/AndroidManifest.xml")
        }.filter { it.isFile }
        for (m in manifests) {
            val requested = Regex("""<uses-permission[^>]*android:name="([^"]+)"[^>]*?(/>|>)""").findAll(m.readText())
                .filterNot { it.value.contains("tools:node=\"remove\"") }.map { it.groupValues[1] }.toSet()
            assertFalse("${m.path}: INTERNET", "android.permission.INTERNET" in requested)
            assertFalse("${m.path}: ACCESS_NETWORK_STATE", "android.permission.ACCESS_NETWORK_STATE" in requested)
        }
        val catalog = File(appDir, "../gradle/libs.versions.toml").readText()
        assertTrue(catalog.contains("androidxBrowser = \"1.10.0\""))
    }
}

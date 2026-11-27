package com.cognitivefirewall.android.ui.settings

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Settings › About and Open-source licenses: both languages carry the same strings and format arguments, no banned word
 * (each language names only its own product), the About page shows the version, the model version from the bundle index,
 * the launch law, "everything on the phone" and the licenses entry, and the licenses page shows the bundled notices
 * (res/raw/open_source_licenses.txt).
 */
class AboutPagesTest {
    private val app: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile } ?: error("app module not found")

    private data class Entry(val name: String, val text: String)

    private fun load(dir: String): List<Entry> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(app, "src/main/res/$dir/strings_about.xml")).documentElement
        val out = ArrayList<Entry>()
        val kids = root.childNodes
        for (i in 0 until kids.length) {
            val n = kids.item(i)
            if (n is Element && n.tagName == "string") out += Entry(n.getAttribute("name"), n.textContent)
        }
        return out
    }

    private val en = load("values")
    private val zh = load("values-zh-rCN")

    @Test
    fun bothLanguagesHaveTheSameKeysAndArguments() {
        assertTrue(en.isNotEmpty())
        assertEquals(en.map { it.name }.toSet(), zh.map { it.name }.toSet())
        val arg = Regex("""%\d\$[sd]""")
        val zhByName = zh.associateBy { it.name }
        for (e in en) assertEquals(e.name, arg.findAll(e.text).map { it.value }.toSet(), arg.findAll(zhByName.getValue(e.name).text).map { it.value }.toSet())
        for (e in en + zh) assertTrue("${e.name}: not empty", e.text.isNotBlank())
        // no key collides with the other string files (they belong to other lines)
        for (other in listOf("strings.xml", "strings_reminder.xml")) {
            val text = File(app, "src/main/res/values/$other").readText()
            for (e in en) assertFalse("${e.name} also in $other", text.contains("name=\"${e.name}\""))
        }
    }

    @Test
    fun noBannedWords() {
        for (e in zh) for (w in listOf("Unbubble", "保护", "防护", "阅读伴侣")) assertFalse("${e.name} uses $w", e.text.contains(w))
        for (e in en) for (w in listOf("戳泡泡", "protect", "reading companion", "Jev", "relay")) assertFalse("${e.name} uses $w", e.text.contains(w, ignoreCase = true))
        val zhByName = zh.associateBy { it.name }
        assertEquals("全部在手机上处理，不联网。", zhByName.getValue("about_offline").text)
    }

    @Test
    fun theAboutPageShowsVersionModelsLawOfflineAndLicenses() {
        val about = File(app, "src/main/java/com/cognitivefirewall/android/ui/settings/AboutScreens.kt").readText()
        assertTrue(about.contains("BuildConfig.VERSION_NAME"))
        assertTrue("64-bit only, said on the About page", about.contains("R.string.about_requires_64bit"))
        assertTrue("model version from the bundle index", about.contains("AssetModelProvider.create(context).bundle()") && about.contains("Dispatchers.IO"))
        assertTrue(about.contains("LawEngine.LAUNCH_LAW"))
        assertTrue(about.contains("R.string.about_offline") && about.contains("R.string.about_licenses") && about.contains("R.raw.open_source_licenses"))
        assertFalse("no saved state in the about pages", about.contains("rememberSaveable"))
        val settings = File(app, "src/main/java/com/cognitivefirewall/android/ui/settings/SettingsScreen.kt").readText()
        assertTrue(settings.contains("SettingsPage.ABOUT -> return AboutScreen("))
        assertFalse("the Jev-era about text and the experimental-build note are gone from Settings › About",
            settings.substringAfter("Section(stringResource(R.string.settings_about_title))").substringBefore("\n        }").let { it.contains("settings_about_body") || it.contains("privacy_build_status") })
        val gradle = File(app, "build.gradle.kts").readText()
        assertTrue(gradle.contains("versionName = \"\$appVersionMajor.\$appVersionMinor.\$appVersionPatch\""))
        // The first release is 0.1.0, a preview.
        assertTrue(Regex("""val appVersionMajor = 0\s+val appVersionMinor = 1\s+val appVersionPatch = 0""").containsMatchIn(gradle))
        assertTrue("the About page says it is a preview", about.contains("R.string.preview_notice_body"))
    }
    @Test
    fun theLicensesPageShowsTheBundledNotices() {
        val pages = File(app, "src/main/java/com/cognitivefirewall/android/ui/settings/AboutScreens.kt").readText()
        assertTrue(pages.contains("R.raw.open_source_licenses") && pages.contains("R.string.about_licenses"))
        assertFalse("no saved state in the about pages", pages.contains("rememberSaveable"))
        val settings = File(app, "src/main/java/com/cognitivefirewall/android/ui/settings/SettingsScreen.kt").readText()
        assertTrue(settings.contains("SettingsPage.LICENSES -> return LicensesScreen("))
        assertFalse("the old licenses dialog is gone", settings.contains("R.raw.subtitle_licenses"))
    }
}

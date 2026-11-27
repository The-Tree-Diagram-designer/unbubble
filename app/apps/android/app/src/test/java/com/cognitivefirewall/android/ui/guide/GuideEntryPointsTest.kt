package com.cognitivefirewall.android.ui.guide

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The guide page is reachable from Settings › About (above "Open-source licenses"), the reminder detail page and the
 * manual result card (both next to the "preliminary" note); its entry labels are the only strings in strings_guide.xml,
 * and the page reads the bundled raw file offline (no WebView, no links).
 */
class GuideEntryPointsTest {
    private val app: File = sequenceOf(File("."), File("app"), File("apps/android/app"))
        .firstOrNull { File(it, "src/main/AndroidManifest.xml").isFile } ?: error("app module not found")
    private val ui = File(app, "src/main/java/com/cognitivefirewall/android/ui")

    private fun src(path: String) = File(ui, path).readText()

    @Test fun settingsAboutHasTheRowAboveTheLicenses() {
        val about = src("settings/AboutScreens.kt").substringAfter("internal fun AboutScreen(").substringBefore("\n}\n")
        val guide = about.indexOf("R.string.guide_entry_about")
        val licenses = about.indexOf("R.string.about_licenses")
        assertTrue(guide in 0 until licenses)
        assertTrue(about.contains("onClick = onHowItDecides"))
        val settings = src("settings/SettingsScreen.kt")
        assertTrue(settings.contains("onHowItDecides = { page = SettingsPage.HOW_IT_DECIDES.name }"))
        assertTrue(settings.contains("SettingsPage.HOW_IT_DECIDES -> return com.cognitivefirewall.android.ui.guide.GuideScreen(onBack = { page = SettingsPage.ABOUT.name })"))
    }

    @Test fun theReminderDetailPageAndTheManualCardLinkNextToThePreliminaryNote() {
        val detail = src("reminder/ReminderDetailScreen.kt").substringAfter("fun ReminderDetailScreen(").substringBefore("\n}\n")
        val afterNote = detail.substringAfter("NoteText(stringResource(R.string.reminder_preliminary))").lines().drop(1).take(3).joinToString("\n")
        assertTrue(afterNote.contains("HowItDecidesLink("))
        val card = src("manual/ManualAnalysisScreen.kt").substringAfter("fun ResultCard(").substringBefore("\n}\n")
        val afterCardNote = card.substringAfter("NoteText(stringResource(R.string.reminder_preliminary))").lines().drop(1).take(3).joinToString("\n")
        assertTrue(afterCardNote.contains("HowItDecidesLink("))
        assertTrue(src("manual/ManualAnalysisScreen.kt").contains("onHowItDecides = onHowItDecides"))
        val app = src("CfApp.kt")
        assertEquals("both in-app links open the GUIDE page", 2, Regex("""onHowItDecides = \{ vms\.nav\.open\(AppPage\.GUIDE\) \}""").findAll(app).count())
        assertTrue(app.contains("AppPage.GUIDE -> {") && app.contains("GuideScreen(onBack = vms.nav::closePage)"))
        assertTrue(src("guide/GuideScreen.kt").contains("R.string.guide_entry_link"))
    }

    @Test fun thePageReadsTheBundledGuideOffline() {
        // code lines only (the KDoc says "no WebView, no links")
        val page = (src("guide/GuideScreen.kt") + "\n" + src("guide/GuideMarkdown.kt")).lines()
            .filterNot { it.trimStart().let { t -> t.startsWith("*") || t.startsWith("//") || t.startsWith("/*") } }.joinToString("\n")
        assertTrue(page.contains("R.raw.how_it_works"))
        for (banned in listOf("WebView", "Uri", "Intent", "LinkAnnotation", "UriHandler", "rememberSaveable", "http")) assertFalse("guide uses $banned", page.contains(banned))
        assertTrue(page.contains("heading()"))
    }

    private data class Entry(val name: String, val text: String)

    private fun load(dir: String): List<Entry> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(app, "src/main/res/$dir/strings_guide.xml")).documentElement
        val out = ArrayList<Entry>()
        val kids = root.childNodes
        for (i in 0 until kids.length) {
            val n = kids.item(i)
            if (n is Element) out += Entry(n.getAttribute("name"), n.textContent)
        }
        return out
    }

    @Test fun onlyTheEntryLabelsLiveInTheGuideStrings() {
        val en = load("values").associateBy { it.name }
        val zh = load("values-zh-rCN").associateBy { it.name }
        assertEquals(setOf("guide_entry_about", "guide_entry_link"), en.keys)
        assertEquals(en.keys, zh.keys)
        assertEquals("How Unbubble decides", en.getValue("guide_entry_about").text)
        assertEquals("How it decides", en.getValue("guide_entry_link").text)
        assertEquals("它是怎么判断的", zh.getValue("guide_entry_about").text)
        assertEquals("它是怎么判断的", zh.getValue("guide_entry_link").text)
        // the guide's own titles match the About row (each language only names its own product)
        val res = File(app, "src/main/res")
        assertTrue(File(res, "raw/how_it_works.md").readText().startsWith("# How Unbubble decides\n"))
        assertTrue(File(res, "raw-zh-rCN/how_it_works.md").readText().startsWith("# 它是怎么判断的\n"))
        for (e in zh.values) assertFalse(e.text.contains("Unbubble"))
        for (e in en.values) assertFalse(e.text.contains("戳泡泡"))
        for (other in File(res, "values").listFiles().orEmpty().filter { it.name != "strings_guide.xml" && it.name.startsWith("strings") }) {
            for (k in en.keys) assertFalse("$k also in ${other.name}", other.readText().contains("name=\"$k\""))
        }
    }
}

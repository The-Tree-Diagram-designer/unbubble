package com.cognitivefirewall.android.ui.reminder

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * The reminder screens' strings (strings_reminder.xml): both languages carry the same names and format arguments, no entry
 * is empty, and nothing uses a banned word: the other language's product name, 保护 / 防护 / 阅读伴侣, truth words or alarm
 * words.
 */
class ReminderStringsTest {
    private val res: File = sequenceOf(File("src/main/res"), File("app/src/main/res"), File("apps/android/app/src/main/res"))
        .firstOrNull { it.isDirectory } ?: error("res not found")

    private data class Entry(val name: String, val text: String)

    private fun load(dir: String, file: String = "strings_reminder.xml"): List<Entry> {
        val f = File(res, "$dir/$file")
        if (!f.isFile) return emptyList()
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).documentElement
        val out = ArrayList<Entry>()
        val kids = root.childNodes
        for (i in 0 until kids.length) {
            val n = kids.item(i)
            when {
                n is Element && n.tagName == "string" -> out += Entry(n.getAttribute("name"), n.textContent)
                n is Element && n.tagName == "plurals" -> {
                    val items = n.getElementsByTagName("item")
                    for (j in 0 until items.length) out += Entry(n.getAttribute("name") + "#" + (items.item(j) as Element).getAttribute("quantity"), items.item(j).textContent)
                }
                n.nodeType == Node.TEXT_NODE -> Unit
            }
        }
        return out
    }

    private val en = load("values")
    private val zh = load("values-zh-rCN")

    @Test
    fun sameNamesAndFormatArguments() {
        assertTrue(en.isNotEmpty())
        val enNames = en.map { it.name.substringBefore('#') }.toSet()
        val zhNames = zh.map { it.name.substringBefore('#') }.toSet()
        assertEquals(enNames, zhNames)
        val arg = Regex("""%\d\$[sd]""")
        val zhByName = zh.associateBy { it.name }
        for (e in en.filter { '#' !in it.name }) {
            assertEquals(e.name, arg.findAll(e.text).map { it.value }.toSet(), arg.findAll(zhByName.getValue(e.name).text).map { it.value }.toSet())
        }
    }

    @Test
    fun noEntryIsEmpty() {
        for (e in en + zh) assertTrue("${e.name} is empty", e.text.isNotBlank())
    }

    @Test
    fun noBannedWords() {
        // The user's phone use is not "reading"; the reminder opener is the one exception.
        for (e in zh.filter { it.name != "reminder_opener" }) assertFalse("${e.name} uses 读到/阅读", e.text.contains("读到") || (e.text.contains("阅读") && !e.text.contains("阅读类") && !e.text.contains("阅读和文学类")))
        val zhBanned = listOf("Unbubble", "保护", "防护", "阅读伴侣", "谣言", "虚假", "不实", "误导", "警告", "危险", "小心", "你应该", "分数", "存疑", "可能性", "%%")
        val enBanned = listOf("戳泡泡", "protect", "reading companion", "false", "misleading", "fake", "rumor", "warning", "danger", "beware", "you should", "score", "probability", "unverified")
        for (e in zh) for (w in zhBanned) assertFalse("${e.name} uses $w", e.text.contains(w))
        for (e in en) for (w in enBanned) assertFalse("${e.name} uses $w", e.text.contains(w, ignoreCase = true))
        // The fact lines ask nothing and advise nothing; no self-question strings remain.
        for (e in (en + zh).filter { it.name.startsWith("fact_r") }) {
            assertFalse(e.name, e.text.contains("?") || e.text.contains("？"))
        }
        assertTrue((en + zh).none { it.name.startsWith("question_") || it.name.startsWith("statement_") || it.name.startsWith("reason_r") })
        // The "scam" word appears only in the strong-signal scam alert's own names, never in a pay check.
        for (e in (en + zh).filter { it.name.startsWith("pay_check") }) {
            assertFalse(e.name, e.text.contains("scam", ignoreCase = true) || e.text.contains("诈骗") || e.text.contains("骗局"))
        }
    }
}

/** Notification channel names and descriptions, both languages. */
class ReminderChannelCopyTest {
    private val res: File = sequenceOf(File("src/main/res"), File("app/src/main/res"), File("apps/android/app/src/main/res"))
        .firstOrNull { it.isDirectory } ?: error("res not found")

    private fun load(dir: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(res, "$dir/strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { (nodes.item(it) as Element).let { e -> e.getAttribute("name") to e.textContent } }
    }

    @Test
    fun channelNamesAndDescriptions() {
        val en = load("values")
        val zh = load("values-zh-rCN")
        assertEquals("Scam alerts", en["channel_alerts_name"])
        assertEquals("诈骗提醒", zh["channel_alerts_name"])
        assertEquals("App reading requests", en["channel_prompts_name"])
        assertEquals("读取 App 的请求", zh["channel_prompts_name"])
        assertEquals("提醒（不弹出）", zh["channel_nudges_quiet_name"])
        assertFalse("the alert channel description has no \"warning\"", en.getValue("channel_alerts_desc").contains("warning", ignoreCase = true))
        for (k in listOf("channel_nudges_desc", "channel_nudges_quiet_desc")) {
            assertFalse(k, en.getValue(k).contains("Unverified") || en.getValue(k).contains("score"))
            assertFalse(k, zh.getValue(k).contains("存疑") || zh.getValue(k).contains("分数"))
        }
        for (k in listOf("channel_nudges_name", "channel_nudges_desc", "channel_nudges_quiet_desc", "channel_alerts_name", "channel_prompts_name", "a11y_service_description")) {
            assertTrue(k, en.getValue(k).isNotBlank() && zh.getValue(k).isNotBlank())
        }
    }
}

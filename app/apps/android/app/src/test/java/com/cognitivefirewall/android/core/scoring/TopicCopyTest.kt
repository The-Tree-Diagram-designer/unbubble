package com.cognitivefirewall.android.core.scoring

import com.cognitivefirewall.android.core.contracts.TOPIC_DISPLAY_ORDER
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.wireName
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Port of packages/risk-core/src/scoring/topicCopy.test.ts: the topic names and the topic-list copy are
 * byte-identical to strings.ts TOPIC_LABELS / TOPIC_UI_STRINGS (parsed when the checkout is available), complete,
 * distinct and neutral (subjects only, never a verdict or a side).
 */
class TopicCopyTest {
    private fun tsSource(): String? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            File(dir, "packages/risk-core/src/scoring/strings.ts").takeIf { it.isFile }?.let { return it.readText().replace("\r\n", "\n") }
            dir = dir.parentFile
        }
        return null
    }

    private fun table(source: String, name: String): Map<String, Pair<String, String>> {
        val start = source.indexOf("export const $name")
        assertTrue("missing $name", start >= 0)
        val end = listOf(source.indexOf("\n});", start), source.indexOf("\n} satisfies", start)).filter { it > start }.minOrNull()!!
        return Regex("""(\w+):\s*\{\s*'en-US':\s*'([^']*)',\s*'zh-CN':\s*'([^']*)',?\s*\}""")
            .findAll(source.substring(start, end)).associate { it.groupValues[1] to (it.groupValues[2] to it.groupValues[3]) }
    }

    @Test
    fun tablesMatchTheTypeScriptReference() {
        val src = tsSource()
        assumeTrue("scoring/strings.ts not found", src != null)
        val labels = table(src!!, "TOPIC_LABELS")
        assertEquals(Topic.entries.map { it.wireName() }.toSet(), labels.keys)
        assertEquals("same order as the TS table (TOPIC_DISPLAY_ORDER)", labels.keys.toList(), TOPIC_LABELS.keys.map { it.wireName() })
        for ((topic, copy) in TOPIC_LABELS) assertEquals(topic.wireName(), labels.getValue(topic.wireName()), copy.en to copy.zh)
        val ui = table(src, "TOPIC_UI_STRINGS")
        assertEquals(ui.keys, TopicUiString.entries.map { it.tsKey }.toSet())
        for (k in TopicUiString.entries) assertEquals(k.tsKey, ui.getValue(k.tsKey), k.copy.en to k.copy.zh)
    }

    @Test
    fun pinsTheReferenceNames() {
        assertEquals("Politics & government", localizeTopic(Topic.POLITICS_GOVERNMENT, UiLocale.EN_US))
        assertEquals("文化娱乐", localizeTopic(Topic.CULTURE_ENTERTAINMENT, UiLocale.ZH_CN))
        assertEquals("Everyday life", localizeTopic(Topic.PERSONAL_LIFE, UiLocale.EN_US))
        assertEquals("其他", localizeTopic(null, UiLocale.ZH_CN))
        assertEquals("Topics are estimated automatically and can be wrong.", localizeTopicUiString(TopicUiString.TOPICS_ESTIMATED, UiLocale.EN_US))
        assertEquals(TOPIC_DISPLAY_ORDER, topicChoices(UiLocale.ZH_CN).map { it.topic })
        assertEquals(TopicChoice(Topic.POLITICS_GOVERNMENT, "Politics & government"), topicChoices(UiLocale.EN_US).first())
    }

    @Test
    fun namesAreCompleteDistinctAndNeutral() {
        for (locale in UiLocale.entries) {
            val names = TOPIC_DISPLAY_ORDER.map { localizeTopic(it, locale) }
            assertTrue(names.all { it.isNotEmpty() && it.length <= 40 })
            assertEquals(names.size, names.toSet().size)
        }
        val enBanned = Regex("""(?i)\bverified\b|\btrue\b|\bfalse\b|fact[- ]?check(ed)? passed|\bfake\b|\bhoax\b""")
        val zhBanned = Regex("已验证|已核实|经核实|属实|真实|虚假|假的|真的|辟谣|谣言|事实核查通过")
        val stance = Regex("""(?i)\b(left|right|liberal|conservative|progressive|wing|partisan)\b|左派|右派|自由派|保守派|立场""")
        val all = TOPIC_LABELS.values + TopicUiString.entries.map { it.copy }
        for (c in all) {
            assertFalse(c.en, enBanned.containsMatchIn(c.en) || stance.containsMatchIn(c.en))
            assertFalse(c.zh, zhBanned.containsMatchIn(c.zh) || stance.containsMatchIn(c.zh))
        }
        for (k in TopicUiString.entries) assertNotEquals(k.tsKey, k.copy.en, k.copy.zh)
    }
}

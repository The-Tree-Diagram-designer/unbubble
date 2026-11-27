package com.cognitivefirewall.android.core.text

import com.cognitivefirewall.android.core.pipeline.minimizeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The item excerpt (first ~30 characters of the title or first sentence of the REDACTED text): Chinese and English,
 * grapheme-safe cuts (emoji sequences, flags, combining marks, never half a surrogate pair), whole redaction tokens, no
 * control or bidi characters. Fake texts only.
 */
class ExcerptTest {
    private fun clusters(s: String): Int = graphemeClusters(s.removeSuffix(ITEM_EXCERPT_ELLIPSIS)).size

    private fun assertWellFormed(s: String) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (Character.isHighSurrogate(c)) {
                assertTrue("lone high surrogate at $i in $s", i + 1 < s.length && Character.isLowSurrogate(s[i + 1]))
                i += 2
                continue
            }
            assertFalse("lone low surrogate at $i in $s", Character.isLowSurrogate(c))
            i++
        }
    }

    @Test
    fun chineseIsCutAtThirtyCharacters() {
        val text = "研究表明每天喝两杯咖啡的人平均多活十年，专家呼吁所有人立刻开始喝咖啡，否则后果不堪设想。"
        val e = itemExcerptOf(text)!!
        assertEquals("研究表明每天喝两杯咖啡的人平均多活十年，专家呼吁所有人立刻开…", e)
        assertEquals(ITEM_EXCERPT_MAX_CLUSTERS, clusters(e))
        // A cut right after a comma drops the comma.
        assertEquals("研究表明每天喝两杯咖啡的人平均多活十年…", itemExcerptOf("研究表明每天喝两杯咖啡的人平均多活十年，专家呼吁", maxClusters = 20))
        assertTrue(e.endsWith(ITEM_EXCERPT_ELLIPSIS))
    }

    @Test
    fun shortTextIsKeptWholeWithoutAnEllipsis() {
        assertEquals("央行宣布降息。", itemExcerptOf("  央行宣布降息。 "))
        assertEquals("Rates were cut today.", itemExcerptOf("Rates were cut today."))
    }

    @Test
    fun englishBacksOffToAWordBoundary() {
        val e = itemExcerptOf("Scientists confirm that drinking two cups of coffee a day adds ten years to your life.")!!
        assertEquals("Scientists confirm that…", e)
        // A single very long word has no space to back off to: it is cut inside the word.
        val long = itemExcerptOf("Supercalifragilisticexpialidocious-and-more-words-without-spaces")!!
        assertEquals(30, clusters(long))
    }

    @Test
    fun theTitleOrFirstSentenceComesFirstAndAShortFirstLineTakesTheNextAlong() {
        assertEquals("突发：", itemExcerptOf("突发：\n").orEmpty())
        assertEquals("Breaking: The minister said…", itemExcerptOf("Breaking:\nThe minister said the new law ends all crime by Friday.\nMore below."))
        assertEquals("突发： 大桥今晨因事故封闭，警方称伤亡人数还在统计中，附近道…", itemExcerptOf("突发：\n大桥今晨因事故封闭，警方称伤亡人数还在统计中，附近道路全部封锁。"))
        // A full first line is the excerpt; the second line is not appended.
        assertEquals("The bridge closed today.", itemExcerptOf("The bridge closed today.\nPolice say more soon."))
    }

    @Test
    fun emojiSequencesFlagsAndCombiningMarksAreNeverSplit() {
        val family = "👨‍👩‍👧‍👦" // man ZWJ woman ZWJ girl ZWJ boy
        val flag = "🇨🇳" // CN regional-indicator pair
        val thumbs = "👍🏽" // thumbs up + skin tone
        val keycap = "1️⃣"
        val accented = "é"
        assertEquals(1, graphemeClusters(family).size)
        assertEquals(1, graphemeClusters(flag).size)
        assertEquals(1, graphemeClusters(thumbs).size)
        assertEquals(1, graphemeClusters(keycap).size)
        assertEquals(1, graphemeClusters(accented).size)
        assertEquals(2, graphemeClusters(flag + flag).size)

        val text = (family + flag + thumbs + keycap + accented + "好").repeat(8)
        val e = itemExcerptOf(text)!!
        assertWellFormed(e)
        assertEquals(30, clusters(e))
        // The cut lands exactly between whole clusters: the excerpt is a prefix made of whole units.
        assertTrue(text.startsWith(e.removeSuffix(ITEM_EXCERPT_ELLIPSIS)))
        val units = graphemeClusters(text)
        assertEquals(units.take(30).joinToString(""), e.removeSuffix(ITEM_EXCERPT_ELLIPSIS))

        // 40 astral emoji in a row: never half a surrogate pair.
        val astral = "😀".repeat(40)
        val a = itemExcerptOf(astral)!!
        assertWellFormed(a)
        assertEquals(30, clusters(a))
    }

    @Test
    fun redactionTokensStayWholeAndValuesNeverComeBack() {
        // A token that would straddle the cut is left out whole.
        val text = "转账前请先核对收款地址是否正确再操作：" + "[CRYPTO_ADDRESS]" + "，否则资金将无法追回"
        val e = itemExcerptOf(text)!!
        assertFalse(e, e.contains("[CRYP") && !e.contains("[CRYPTO_ADDRESS]"))
        assertFalse(e, Regex("""\[[A-Z_]*$""").containsMatchIn(e.removeSuffix(ITEM_EXCERPT_ELLIPSIS)))
        // A token inside the window is kept as a token.
        assertEquals("请把验证码 [OTP] 发给客服", itemExcerptOf("请把验证码 [OTP] 发给客服"))

        // End to end with the real redaction: the phone number never reaches the excerpt, its token does.
        val minimized = minimizeText("Call +1 202 555 0143 now to claim the prize before midnight tonight.")
        val x = itemExcerptOf(minimized.text)!!
        assertTrue(x, x.contains("[PHONE]"))
        assertFalse(x, x.contains("555") || x.contains("0143"))
    }

    @Test
    fun controlBidiAndZeroWidthCharactersAreDropped() {
        assertEquals("abc def", itemExcerptOf("‮abc​\t\u0007 def﻿"))
        assertNull(itemExcerptOf(""))
        assertNull(itemExcerptOf(" \n\t​‮ "))
    }
}

package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Port of packages/risk-core/src/text/normalize.test.ts. */
class NormalizeTest {
    private fun ch(vararg codes: Int) = String(codes.map { it.toChar() }.toCharArray())
    private val zwsp = ch(0x200B)
    private val rlo = ch(0x202E)
    private val bom = ch(0xFEFF)
    private val nbsp = ch(0xA0)
    private val ideoSpace = ch(0x3000)

    @Test
    fun appliesNfkcToFullWidthLettersDigitsAndPunctuation() {
        assertEquals("Hello,world!138:$100.50", normalizeText("Ｈｅｌｌｏ，ｗｏｒｌｄ！１３８：＄１００．５０"))
        assertEquals("你好,世界!真的吗?", normalizeText("你好，世界！真的吗？"))
    }

    @Test
    fun keepsTheIdeographicFullStopAndTurnsTheEllipsisIntoDots() {
        assertEquals("结束了。", normalizeText("结束了。"))
        assertEquals("wait...", normalizeText("wait…"))
    }

    @Test
    fun stripsZeroWidthBidiAndBomCharacters() {
        assertEquals("123456", normalizeText("1${zwsp}2${zwsp}3456"))
        assertEquals("abcdef", normalizeText("${bom}abc${rlo}def"))
        assertEquals("password", normalizeText("pass${ch(0x200D)}word${ch(0x2066)}"))
    }

    @Test
    fun stripsAstralFormatCharactersAsCodePoints() {
        assertEquals("482913", normalizeText("4\uDB40\uDC2082913")) // U+E0020 TAG SPACE
        assertEquals("482913", normalizeText("4\uDB40\uDD0582913")) // U+E0105 variation selector
        assertEquals("482913", normalizeText("4\uD834\uDD7382913")) // U+1D173
        assertEquals("482913", normalizeText("4\uD82F\uDCA082913")) // U+1BCA0
        assertEquals("4\uDB40x", normalizeText("4\uDB40x")) // lone high surrogate kept (JS code-unit regex)
    }

    @Test
    fun collapsesEveryKindOfWhitespaceAndTrims() {
        assertEquals("a b c d e", normalizeText("  a${nbsp}${nbsp}b${ideoSpace}c\t\td\r\ne  "))
    }

    @Test
    fun keepsSingleLineBreaksOnRequestAndDropsBlankLines() {
        assertEquals("line one\nline two\nline three", normalizeText("line one  \r\n\r\n   line two\u2028line three", keepLineBreaks = true))
    }

    @Test
    fun unifiesHyphenLookAlikesButKeepsTheChineseEmDash() {
        assertEquals("555-0100 and 10-5", normalizeText("555${ch(0x2013)}0100 and 10${ch(0x2212)}5"))
        assertEquals("他说${ch(0x2014, 0x2014)}不行", normalizeText("他说${ch(0x2014, 0x2014)}不行"))
    }

    @Test
    fun removesControlCharacters() {
        assertEquals("abc d", normalizeText("a${ch(0)}b${ch(0x7F)}c${ch(0x85)}d"))
    }

    @Test
    fun isIdempotent() {
        for (s in listOf("Ｈｅｌｌｏ，ｗｏｒｌｄ", "x${zwsp}y  z", "转账５０００元！", "a\n\nb")) {
            assertEquals(normalizeText(s), normalizeText(normalizeText(s)))
            val kept = normalizeText(s, keepLineBreaks = true)
            assertEquals(kept, normalizeText(kept, keepLineBreaks = true))
        }
    }

    @Test
    fun keyLowercasesAndStripsPunctuationSymbolsAndEmoji() {
        assertEquals("send 0 5 btc now", normalizeForKey("  “Send” $0.5 BTC, NOW!!! 😂 "))
    }

    @Test
    fun keyIgnoresOcrSpacingJitterAroundCjk() {
        assertEquals(normalizeForKey("你好世界"), normalizeForKey("你 好，世 界"))
        assertEquals("转账5000元", normalizeForKey("转账 5000 元"))
    }

    @Test
    fun keyMapsEquivalentClaimsToTheSameKey() {
        assertEquals(normalizeForKey("send money now"), normalizeForKey("Send money NOW!"))
        assertEquals("send money now", normalizeForKey("ｓｅｎｄ\u3000ｍｏｎｅｙ\u3000ｎｏｗ"))
        assertEquals(normalizeForKey("马上转账。"), normalizeForKey("马上转账！"))
    }

    @Test
    fun keyKeepsDigitsSignificant() {
        assertNotEquals(normalizeForKey("send $5000"), normalizeForKey("send $500"))
    }

    @Test
    fun keyIsIdempotent() {
        for (s in listOf("Send “0.5” BTC!!", "你 好，世界", "İstanbul ÇAĞRI", "a-b_c")) {
            assertEquals(normalizeForKey(s), normalizeForKey(normalizeForKey(s)))
        }
    }

    @Test
    fun keyLowercasesLikeJavaScript() {
        // Final_Sigma per Unicode (JS/ICU), not java.lang.String's word-based rule.
        assertEquals("abc8σ", normalizeForKey("ABC8Σ"))
        assertEquals("οδος", normalizeForKey("ΟΔΟΣ"))
        assertEquals("i\u0307stanbul", normalizeForKey("İstanbul"))
    }

    @Test
    fun detectsChineseByHanRatio() {
        assertEquals(TextLanguage.ZH, detectLanguage("今天天气很好"))
        assertEquals(TextLanguage.ZH, detectLanguage("转账 USDT 到 TRC20 地址"))
        assertEquals(TextLanguage.ZH, detectLanguage("验证码 is 123456"))
    }

    @Test
    fun detectsEnglishIncludingTextWithAFewChineseCharacters() {
        assertEquals(TextLanguage.EN, detectLanguage("Send money now to double it"))
        assertEquals(TextLanguage.EN, detectLanguage("Your code 验证码 123456 do not share it"))
    }

    @Test
    fun returnsUndForNumbersSymbolsKanaOrHangul() {
        assertEquals(TextLanguage.UND, detectLanguage("12345 !!!"))
        assertEquals(TextLanguage.UND, detectLanguage(""))
        assertEquals(TextLanguage.UND, detectLanguage("こんにちは世界"))
        assertEquals(TextLanguage.UND, detectLanguage("안녕하세요"))
        assertEquals(TextLanguage.UND, detectLanguage("a"))
    }
}

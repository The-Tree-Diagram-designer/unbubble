package com.cognitivefirewall.android.core.text

import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/text/segment.test.ts. */
class SegmentTest {
    @Test
    fun recognizesButtonsCountersAndTimestamps() {
        for (line in listOf(
            "Like", "Share", "Like · Reply · 3h", "12K views", "1.2M likes · 3,400 comments", "3 hours ago", "10:32 PM", "0:45 / 3:20",
            "2026-10-15", "See more", "Not interested", "点赞", "转发", "点赞 1.2万", "3.4万次播放", "5分钟前", "10月15日", "已关注",
            "评论 300 · 收藏", "10w+", "···",
        )) {
            assertTrue(line, isUiChrome(line))
        }
    }

    @Test
    fun keepsRealContentThatMerelyContainsChromeWords() {
        for (line in listOf("Share this with everyone now!", "Like and subscribe for free money", "转发这条消息就能领红包", "Send $500", "3 hours to double your money", "BTC")) {
            assertEquals(line, false, isUiChrome(line))
        }
    }

    @Test
    fun neverTreatsLongLinesAsChrome() {
        assertEquals(false, isUiChrome("like ".repeat(30)))
    }

    @Test
    fun splitsEnglishWithAbbreviationDecimalAndUrlGuards() {
        assertEquals(
            listOf("Dr. Smith said the U.S. economy grew 3.5% in 2024.", "Is that true?", "Yes... maybe not."),
            splitSentences("Dr. Smith said the U.S. economy grew 3.5% in 2024. Is that true? Yes... maybe not."),
        )
        assertEquals(listOf("Visit www.example.com today.", "It is free!"), splitSentences("Visit www.example.com today. It is free!"))
        assertEquals(listOf("J. Smith wins.", "\"Really?\" she asked."), splitSentences("J. Smith wins. \"Really?\" she asked."))
    }

    @Test
    fun splitsChineseAndKeepsClosingQuotes() {
        assertEquals(
            listOf("专家说这个药三天治好癌症。", "马上购买!", "真的吗?", "“是的。”", "好"),
            splitSentences("专家说这个药三天治好癌症。马上购买!真的吗?“是的。”好"),
        )
    }

    @Test
    fun doesNotSplitNumberedListsOrLowercaseContinuations() {
        assertEquals(listOf("Step 1. open the app and wait"), splitSentences("Step 1. open the app and wait"))
    }

    @Test
    fun dropsUiChromeLinesAndSplitsSentences() {
        val text = "Like · Reply · 3h\nBREAKING: Scientists confirm the miracle cure. It works in 24 hours!\n12K views\nShare"
        assertEquals(listOf("BREAKING: Scientists confirm the miracle cure.", "It works in 24 hours!"), splitClaims(text, TextLanguage.EN))
    }

    @Test
    fun joinsOcrWrappedLinesOfOneSentence() {
        assertEquals(
            listOf("If you invest $100 today you will receive $1000 tomorrow guaranteed."),
            splitClaims("If you invest $100 today you will\nreceive $1000 tomorrow guaranteed."),
        )
        assertEquals(listOf("专家说这个药三天治好癌症。"), splitClaims("专家说这个药\n三天治好癌症。"))
    }

    @Test
    fun mergesTinyFragmentsIntoANeighbour() {
        assertEquals(listOf("Wow. This is an amazing investment. Act now!"), splitClaims("Wow. This is an amazing investment. Act now!", TextLanguage.EN))
        assertEquals(
            listOf("专家说这个药三天治好癌症。", "马上购买! 限时优惠,今天下单立减500元。"),
            splitClaims("点赞 1.2万\n转发\n专家说这个药三天治好癌症。马上购买！限时优惠，今天下单立减500元。\n10月15日\n3分钟前", TextLanguage.ZH),
        )
    }

    @Test
    fun detectsTheLanguageWhenNotGiven() {
        assertEquals(listOf("好。今天的天气非常好,适合出门散步。"), splitClaims("好。今天的天气非常好，适合出门散步。"))
    }

    @Test
    fun capsEveryClaimOnWordBoundaries() {
        val long = "word ".repeat(MAX_ENVELOPE_TEXT_CHARS / 5 + 100) + "end."
        val claims = splitClaims(long)
        assertTrue(claims.size > 1)
        for (c in claims) assertTrue(c.length <= MAX_ENVELOPE_TEXT_CHARS)
        assertEquals(long.trim(), claims.joinToString(" "))
        val zh = "这是一个很长的句子".repeat(30)
        for (c in splitClaims(zh, TextLanguage.ZH, maxChars = 50)) assertTrue(c.length <= 50)
    }

    @Test
    fun neverSplitsASurrogatePairAtAHardCut() {
        val astral = "𠀀".repeat(60) // U+20000 x 60, no spaces or commas
        for (c in splitClaims(astral, TextLanguage.ZH, maxChars = 25)) {
            assertTrue(c.length <= 25)
            assertTrue(!c.first().isLowSurrogate() && !c.last().isHighSurrogate())
        }
    }

    @Test
    fun passesRedactionTokensThroughAndDropsContentFreeInput() {
        assertEquals(
            listOf("Send the [OTP] to [PHONE] now.", "They will refund you today."),
            splitClaims("Send the [OTP] to [PHONE] now. They will refund you today."),
        )
        assertEquals(emptyList<String>(), splitClaims("😂😂😂 !!!"))
        assertEquals(emptyList<String>(), splitClaims("Like\nShare\n3h"))
        assertEquals(emptyList<String>(), splitClaims(""))
    }
}

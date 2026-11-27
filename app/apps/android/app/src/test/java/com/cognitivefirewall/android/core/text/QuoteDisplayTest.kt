package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Test

/** Cases from real pages on a phone: whole-sentence quotes and full-width punctuation in Chinese. */
class QuoteDisplayTest {
    private fun quote(full: String, part: String): String { val i = full.indexOf(part); return QuoteDisplay.of(full, i, i + part.length) }

    @Test fun aChineseSentenceBrokenAcrossLinesIsQuotedWhole() {
        val full = "3.嗓子異常\n這種嗓子幹癢和感冒不同,\n不會紅腫疼痛,卻是病毒進入\n呼吸道的早期警報。\n4.全身酸痛"
        assertEquals("這種嗓子幹癢和感冒不同，不會紅腫疼痛，卻是病毒進入呼吸道的早期警報。", quote(full, "不會紅腫疼痛,卻是病毒進入"))
    }

    @Test fun anEnglishSentenceCutAtAParenthesisIsQuotedWhole() {
        val full = "Key points:\nGinger turmeric latte combines curcumin (turmeric\n) and gingerols (ginger) to reduce joint pain. Next one."
        assertEquals("Ginger turmeric latte combines curcumin (turmeric ) and gingerols (ginger) to reduce joint pain.", quote(full, "Ginger turmeric latte combines curcumin (turmeric"))
    }

    @Test fun aLeadingCommaIsDropped() {
        val full = "偏方大全。\n,乳腺癌:猕猴桃根75g,水1000毫升,煎三小时以上。"
        assertEquals("乳腺癌：猕猴桃根75g，水1000毫升，煎三小时以上。", quote(full, ",乳腺癌:猕猴桃根75g,水1000毫升,煎三小时以上。"))
    }

    @Test fun aCompleteSentenceStaysAsItIs() {
        val full = "First. Doctors say vitamin C cures cancer. Last."
        assertEquals("Doctors say vitamin C cures cancer.", quote(full, "Doctors say vitamin C cures cancer."))
        assertEquals("医生证实，每天吃十克维生素C就能治好晚期癌症。", quote("医生证实,每天吃十克维生素C就能治好晚期癌症。", "医生证实,每天吃十克维生素C就能治好晚期癌症。"))
    }

    @Test fun englishPunctuationStaysAscii() {
        assertEquals("Prices rose 3.5%, says the report: buy now!", QuoteDisplay.fixPunctuation("Prices rose 3.5%, says the report: buy now!"))
    }

    @Test fun aRunawaySpanFallsBackToTheLocatedPart() {
        val long = "x".repeat(400)
        val full = long + " middle part " + long
        assertEquals("middle part", quote(full, "middle part"))
    }
}

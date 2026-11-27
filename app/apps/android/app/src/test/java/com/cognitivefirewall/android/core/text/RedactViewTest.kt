package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/text/redact-view.test.ts. */
class RedactViewTest {
    @Test
    fun joinsLinesDropsOcrSpacesInsideCjkWordsAndKeepsEverythingElse() {
        assertEquals("code is 482913", detectionView("code is\n482913").text)
        assertEquals("密码：x 验证码", detectionView("密 码：x\n验证\n码").text)
        assertEquals("验证码 482913", detectionView("验证码 482913").text)
        assertEquals("plain ascii", detectionView("plain ascii").text)
    }

    @Test
    fun foldsForeignDecimalDigitsAndDropsMarksAfterAsciiAlphanumericsOnly() {
        assertEquals("482 482 482", detectionView("٤٨٢ ४८२ ๔๘๒").text)
        assertEquals("48x", detectionView("4\u03328\u20E3x\u0336").text)
        assertEquals("\u0301a", detectionView("\u0301a").text)
    }

    @Test
    fun foldsLookAlikesOnlyInsideWordsThatAlsoHaveAsciiLetters() {
        assertEquals("Password code", detectionView("Раssword соdе").text)
        assertEquals("Код Ромео", detectionView("Код Ромео").text)
    }

    @Test
    fun mapsViewRangesBackToSourceRangesIncludingDroppedCharacters() {
        val src = "x 密 码 4\u03328\u0332 y"
        val view = detectionView(src)
        assertEquals("x 密码 48 y", view.text)
        assertEquals(view.text.length + 1, view.map.size)
        val start = view.text.indexOf("48")
        val r = toSourceRange(view, src, TextRange(start, start + 2))
        assertEquals("4\u03328\u0332", src.substring(r.start, r.end))
        val kw = view.text.indexOf("密码")
        val k = toSourceRange(view, src, TextRange(kw, kw + 2))
        assertEquals("密 码", src.substring(k.start, k.end))
    }

    @Test
    fun keepsSurrogatesAsCodeUnitsWithA1To1Map() {
        val src = "a😂 b\n𠀀 c"
        val view = detectionView(src)
        assertEquals("a😂 b 𠀀 c", view.text)
        assertEquals((0..src.length).toList(), view.map.toList())
    }

    /**
     * The table is Unicode 17 and is used instead of the runtime's data. Every BMP `Nd` code point
     * this JVM knows must be in it (Java 17 has Unicode 13, so the reverse can only hold for
     * blocks assigned by then), and every table digit the JVM knows must be a decimal digit.
     */
    @Test
    fun digitZerosCoverEveryBmpDecimalDigitOfThisRuntime() {
        for (c in 0..0xFFFF) {
            val type = Character.getType(c)
            if (type == Character.DECIMAL_DIGIT_NUMBER.toInt()) assertTrue(c.toString(16), decimalDigitValue(c) >= 0)
            if (decimalDigitValue(c) >= 0 && type != Character.UNASSIGNED.toInt()) {
                assertEquals(c.toString(16), Character.DECIMAL_DIGIT_NUMBER.toInt(), type)
                assertEquals(c.toString(16), Character.digit(c, 10), decimalDigitValue(c))
            }
        }
        assertEquals(DIGIT_ZEROS.sorted(), DIGIT_ZEROS.toList())
    }

    @Test
    fun isCombiningMarkMatchesOnlyCombiningMarksOrUnassignedCodePoints() {
        for (c in 0..0xFFFF) {
            if (!isCombiningMark(c)) continue
            val t = Character.getType(c).toByte()
            assertTrue(
                c.toString(16),
                t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK || t == Character.COMBINING_SPACING_MARK || t == Character.UNASSIGNED,
            )
        }
    }
}

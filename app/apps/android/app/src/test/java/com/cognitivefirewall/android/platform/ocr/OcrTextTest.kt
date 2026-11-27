package com.cognitivefirewall.android.platform.ocr

import com.cognitivefirewall.android.platform.capture.IntRect
import com.cognitivefirewall.android.platform.subtitle.OcrLine
import org.junit.Assert.assertEquals
import org.junit.Test

/** Whole-image OCR text in reading order (window screenshots, recording frames, manual images). */
class OcrTextTest {
    private fun l(left: Int, top: Int, right: Int, bottom: Int, text: String, c: Float = 0.9f) = OcrLine(IntRect(left, top, right, bottom), text, c)

    @Test
    fun rowsTopToBottomAndBoxesLeftToRightWithinARow() {
        val lines = listOf(
            l(300, 102, 500, 140, "world"), // same row as "Hello", detected slightly lower but sorted first by top otherwise
            l(20, 100, 280, 138, "Hello"),
            l(20, 200, 400, 240, "第二行"),
            l(420, 205, 600, 238, "继续"),
            l(20, 300, 300, 330, "line 3"),
        )
        assertEquals("Hello world\n第二行继续\nline 3", OcrText.assemble(lines))
    }

    @Test
    fun mixedScriptsAreSpacedOnlyAtLatinBoundariesAndBlankLinesDropped() {
        val lines = listOf(l(0, 0, 100, 40, "价格"), l(110, 0, 200, 40, "100 USD"), l(210, 0, 300, 40, "  "), l(0, 50, 100, 90, "OK"))
        assertEquals("价格 100 USD\nOK", OcrText.assemble(lines))
        assertEquals("", OcrText.assemble(emptyList()))
    }

    @Test
    fun qualityIsTheMeanConfidenceOfReadLines() {
        assertEquals(0.0, OcrText.quality(emptyList()), 0.0)
        assertEquals(0.75, OcrText.quality(listOf(l(0, 0, 1, 1, "a", 0.5f), l(0, 0, 1, 1, "b", 1.0f), l(0, 0, 1, 1, " ", 0.1f))), 1e-6)
    }
}

package com.cognitivefirewall.android.platform.ocr

import com.cognitivefirewall.android.core.text.isCjkCodeUnit
import com.cognitivefirewall.android.platform.subtitle.OcrLine

/**
 * Whole-image OCR text (window screenshots, recording frames, manual images): recognized lines in reading order. Pure,
 * JVM-tested (OcrTextTest). A line whose vertical centre lies within the first line of the current row joins that row (left to right,
 * joined by a space unless both sides are CJK); rows run top to bottom, one per output line. Memory only.
 */
internal object OcrText {
    fun assemble(lines: List<OcrLine>): String {
        val rows = ArrayList<MutableList<OcrLine>>()
        var bandTop = 0
        var bandBottom = -1
        for (line in lines.filter { it.text.isNotBlank() }.sortedWith(compareBy<OcrLine> { it.box.top }.thenBy { it.box.left })) {
            if (rows.isNotEmpty() && line.cy in bandTop until bandBottom) {
                rows.last() += line
            } else {
                rows += mutableListOf(line)
                bandTop = line.box.top
                bandBottom = line.box.bottom
            }
        }
        return rows.joinToString("\n") { row ->
            val sorted = row.sortedBy { it.box.left }
            val out = StringBuilder()
            for (l in sorted) {
                val text = l.text.trim()
                if (out.isNotEmpty() && !(isCjkCodeUnit(out.last().code) && isCjkCodeUnit(text.first().code))) out.append(' ')
                out.append(text)
            }
            out.toString()
        }
    }

    /** Mean line confidence, 0..1 (0 when nothing was read): the extraction quality the pipeline gates on. */
    fun quality(lines: List<OcrLine>): Double =
        lines.filter { it.text.isNotBlank() }.map { it.confidence.toDouble() }.takeIf { it.isNotEmpty() }?.average()?.coerceIn(0.0, 1.0) ?: 0.0
}

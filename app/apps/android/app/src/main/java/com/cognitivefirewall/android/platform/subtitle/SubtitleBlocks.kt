package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.platform.capture.IntRect
import kotlin.math.abs

/** Same-frame geometry only. No learned region, text repetition, or display-duration selection. */
object SubtitleBlocks {
    fun adjacent(a: IntRect, b: IntRect): Boolean {
        if (a.isEmpty || b.isEmpty) return false
        val h = maxOf(a.height, b.height).toDouble()
        if (minOf(a.height, b.height) < h * 0.55) return false
        val gap = b.top - a.bottom
        if (b.top <= a.top || gap < -h * 0.15 || gap > h * 0.8) return false
        val overlap = minOf(a.right, b.right) - maxOf(a.left, b.left)
        if (overlap < minOf(a.width, b.width) * 0.8) return false
        // Centre OR either edge alignment keeps a short centred / left- / right-aligned tail.
        return minOf(abs(a.left - b.left).toDouble(), abs(a.right - b.right).toDouble(),
            abs((a.left + a.right) / 2.0 - (b.left + b.right) / 2.0)) <= h * 0.75
    }

    fun merge(lines: List<OcrLine>): List<OcrLine> {
        val blocks = ArrayList<MutableList<OcrLine>>()
        for (line in lines.sortedWith(compareBy({ it.box.top }, { it.box.left }))) {
            // Use the last physical row, never the expanding union height, to avoid bridging distant text.
            val block = blocks.filter { adjacent(it.last().box, line.box) }
                .minByOrNull { line.box.top - it.last().box.bottom }
            if (block == null) blocks += mutableListOf(line) else block += line
        }
        return blocks.map { rows ->
            OcrLine(IntRect(rows.minOf { it.box.left }, rows.minOf { it.box.top },
                rows.maxOf { it.box.right }, rows.maxOf { it.box.bottom }),
                SubtitleText.repairEnglishSpacing(SubtitleText.joinLines(rows.map { it.text })),
                rows.minOf { it.confidence }, rows.sumOf { it.lineCount })
        }
    }
}

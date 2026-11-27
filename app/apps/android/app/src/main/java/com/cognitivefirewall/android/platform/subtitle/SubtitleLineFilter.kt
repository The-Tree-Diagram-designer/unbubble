package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.platform.capture.IntRect
import kotlin.math.abs

/** Fixed per-line geometry and local pixels only. Never learns or selects a subtitle region. */
object SubtitleLineFilter {
    enum class Rejection { CORNER, HEADLINE, CLIPPED_SIDE, LARGE_NON_TEXT, LOW_CONTRAST_CORNER, UI }

    fun reason(line: OcrLine, video: IntRect, ui: List<IntRect> = emptyList()): Rejection? {
        if (video.isEmpty || line.box.isEmpty) return null
        val b = line.box
        val x = (line.cx - video.left).toDouble() / video.width
        val y = (line.cy - video.top).toDouble() / video.height
        val w = b.width.toDouble() / video.width
        val h = b.height.toDouble() / video.height
        // Only tight UI bounds supplied by the guarded read; never a match-parent text container.
        if (ui.any { it.area <= video.area * 0.15 && (it.intersect(b)?.area ?: 0) >= b.area * 0.65 }) return Rejection.UI
        if (h > 0.16 && b.width < b.height * 2) return Rejection.LARGE_NON_TEXT
        val corner = (y < 0.15 || y > 0.93) && abs(x - 0.5) > 0.20 && w < 0.35
        if (corner) return Rejection.CORNER
        if ((y < 0.25 || y > 0.9) && abs(x - 0.5) > 0.25 && w < 0.35 &&
            line.contrast?.let { it < 35 } == true) return Rejection.LOW_CONTRAST_CORNER
        // A broad title above the picture's central content. Raised central subtitles remain eligible.
        if (y < 0.22 && w >= 0.35) return Rejection.HEADLINE
        // Entry/exit fragments of horizontal overlays. No requirement that text repeat across a video.
        if (y < 0.65 && abs(x - 0.5) > 0.20 &&
            (b.left <= video.left + video.width * 0.01 || b.right >= video.right - video.width * 0.01)) return Rejection.CLIPPED_SIDE
        return null
    }

    fun keep(lines: List<OcrLine>, video: IntRect, ui: List<IntRect> = emptyList()): List<OcrLine> =
        lines.filter { reason(it, video, ui) == null }
}

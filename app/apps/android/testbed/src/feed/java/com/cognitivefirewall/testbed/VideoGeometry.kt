package com.cognitivefirewall.testbed

/** Numeric geometry only, shared by readiness and subtitle preflight. */
object VideoGeometry {
    /** Keep Douyin subtitles left of the measured right-hand controls, regardless of density/font scale. */
    fun subtitleRight(video: List<Int>, ui: List<List<Int>>): Int {
        val middle = video[0] + (video[2] - video[0]) / 2
        return ui.filter { it[0] >= middle && it[2] > it[0] }
            .minOfOrNull { it[0] - 16 }?.coerceAtMost(video[2]) ?: video[2]
    }

    fun orientationMatches(landscape: Boolean, orientation: Int, width: Int, height: Int): Boolean =
        width > 0 && height > 0 && orientation == (if (landscape) 2 else 1) &&
            (if (landscape) width > height else height > width)

    /** 0 OK, 1 malformed, 2 outside video, 3 UI overlap. No text is needed to diagnose a failure. */
    fun subtitleFailure(video: List<Int>, subtitle: List<Int>, ui: List<List<Int>>): Int {
        if (video.size != 4 || subtitle.size != 4 || ui.any { it.size != 4 }) return 1
        if (subtitle[2] <= subtitle[0] || subtitle[3] <= subtitle[1] ||
            subtitle[0] < video[0] || subtitle[1] < video[1] || subtitle[2] > video[2] || subtitle[3] > video[3]) return 2
        return if (ui.any { overlaps(it, subtitle) }) 3 else 0
    }

    fun overlaps(a: List<Int>, b: List<Int>): Boolean =
        minOf(a[2], b[2]) > maxOf(a[0], b[0]) && minOf(a[3], b[3]) > maxOf(a[1], b[1])

    fun subtitleVisible(video: List<Int>, subtitle: List<Int>, ui: List<List<Int>>): Boolean =
        subtitleFailure(video, subtitle, ui) == 0
}

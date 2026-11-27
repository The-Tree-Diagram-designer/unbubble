package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
/*
 * DEBUG-ONLY subtitle-OCR experimental arm: "is a video playing here?" when the video surface itself is not in the
 * accessibility tree (the service does not request not-important views, so a plain SurfaceView / TextureView is pruned).
 * A known video app in front is a strong signal; a large area with very little accessible text and no image nodes is a
 * likely video; combined with media class names / content descriptions, playback controls, full-screen windows and frame
 * changes between two cheap screenshots. Pure, JVM-tested. Starting weights, UNVERIFIED on real apps.
 */

/** Structural cues of one screen. Booleans and counts only: no text is kept. */
data class ScreenCues(
    val packageName: String,
    /** A SurfaceView / TextureView / VideoView / PlayerView node covering at least 12 % of the window. */
    val videoClassNode: Boolean,
    /** A large node whose content description or view id says video / player / 视频 / 播放器. */
    val videoDescription: Boolean,
    /** A SeekBar, or a node whose description / view id says play, pause, seek, full screen, 播放, 暂停, 进度, 全屏. */
    val playbackControls: Boolean,
    /** Image nodes covering at least 20 % of the window (a photo, not a video). */
    val largeImage: Boolean,
    /** Accessible characters on screen. */
    val textChars: Int,
    /** The app window covers the whole display. */
    val fullScreen: Boolean,
    /** Share of a tiny thumbnail of the window that changed since the previous cheap screenshot (null = not measured yet). */
    val frameChange: Double?,
)

data class VideoVerdict(val video: Boolean, val score: Int, val reasons: List<String>)

object VideoHeuristic {
    /** Video apps whose foreground is a strong signal (not selectable for the arm: the arm reads only the testbed). */
    val KNOWN_VIDEO_APPS: Set<String> = setOf(
        "com.google.android.youtube", "tv.danmaku.bili", "com.bilibili.app.in", "com.ss.android.ugc.aweme", "com.ss.android.ugc.aweme.lite",
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.xingin.xhs", "com.smile.gifmaker", "com.kuaishou.nebula",
        "com.twitter.android", "com.sina.weibo",
    )

    const val THRESHOLD: Int = 4

    /** Little accessible text: fewer than this many characters on the whole screen. */
    const val SPARSE_TEXT_CHARS: Int = 160

    /** A frame change above this share of thumbnail pixels means moving pictures. */
    const val MOVING: Double = 0.03

    fun judge(c: ScreenCues): VideoVerdict {
        var score = 0
        val why = ArrayList<String>()
        fun add(points: Int, reason: String) {
            score += points
            why += "$reason${if (points >= 0) "+" else ""}$points"
        }
        if (c.packageName in KNOWN_VIDEO_APPS) add(3, "known_app")
        if (c.videoClassNode) add(3, "video_node")
        if (c.videoDescription) add(2, "video_desc")
        if (c.playbackControls) add(2, "controls")
        if (c.textChars < SPARSE_TEXT_CHARS && !c.largeImage) add(1, "sparse_text")
        if (c.largeImage) add(-2, "large_image")
        if (c.fullScreen) add(1, "full_screen")
        when {
            c.frameChange == null -> Unit
            c.frameChange >= MOVING -> add(2, "moving")
            else -> add(-2, "static")
        }
        return VideoVerdict(score >= THRESHOLD, score, why)
    }

    /** Share of pixels whose luma changed by more than [delta] between two thumbnails of the same size (else null). */
    fun frameChange(a: Thumb?, b: Thumb, delta: Int = 20): Double? {
        if (a == null || a.width != b.width || a.height != b.height || b.luma.isEmpty()) return null
        var n = 0
        for (i in b.luma.indices) if (kotlin.math.abs(a.luma[i] - b.luma[i]) > delta) n++
        return n.toDouble() / b.luma.size
    }
}

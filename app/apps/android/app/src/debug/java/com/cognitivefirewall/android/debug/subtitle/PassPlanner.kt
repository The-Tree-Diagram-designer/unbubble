package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.capture.IntRect

/*
 * DEBUG-ONLY subtitle-OCR experimental arm: when the video changed. Pure, JVM-tested.
 */

/** What makes "the same video": app, window, window bounds (orientation) and the video surface (16 px grid). */
data class VideoIdentity(val packageName: String, val windowId: Int, val window: IntRect, val video: IntRect) {
    val landscape: Boolean get() = window.width > window.height

    fun sameVideo(o: VideoIdentity?): Boolean =
        o != null && o.packageName == packageName && o.windowId == windowId && o.window == window && q(o.video) == q(video)

    private fun q(r: IntRect): IntRect = IntRect(Math.floorDiv(r.left, 16), Math.floorDiv(r.top, 16), Math.floorDiv(r.right, 16), Math.floorDiv(r.bottom, 16))

    /** Why [o] (the previous identity) is not this video, for the log. */
    fun changeReason(o: VideoIdentity?): String = when {
        o == null -> "first"
        o.packageName != packageName || o.windowId != windowId -> "window"
        o.window != window -> if (o.landscape != landscape) "orientation" else "window_bounds"
        else -> "video_surface"
    }
}

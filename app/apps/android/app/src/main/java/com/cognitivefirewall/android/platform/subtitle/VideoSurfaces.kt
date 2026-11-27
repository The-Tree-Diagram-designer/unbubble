package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.platform.accessibility.MediaMarks
import com.cognitivefirewall.android.platform.accessibility.RegionNode
import com.cognitivefirewall.android.platform.capture.IntRect

/** The video surface of a window: the largest on-screen SurfaceView / TextureView / video-like native node. Pure. */
object VideoSurfaces {
    /** The class-name rule lives with the media placeholders (MediaMarks, in ScreenTextWalk.kt) so both use one list. */
    fun looksLikeVideo(className: String?): Boolean = MediaMarks.looksLikeVideo(className)

    fun find(nodes: List<RegionNode>, window: IntRect, minWindowFraction: Double = 0.12, minSidePx: Int = 160): IntRect? {
        if (window.isEmpty) return null
        val minArea = (window.area * minWindowFraction).toLong()
        return nodes.asSequence()
            .filter { it.visibleToUser && !it.web && looksLikeVideo(it.className) }
            .mapNotNull { it.bounds.intersect(window) }
            .filter { it.width >= minSidePx && it.height >= minSidePx && it.area >= minArea }
            .maxByOrNull { it.area }
    }


}

/**
 * Step 1: if the app exposes the caption as ACCESSIBLE TEXT, read it and do no pixel
 * work. A caption node is recognized by a fixed rule on its class name or view id (caption / subtitle / 字幕, e.g. a
 * player's SubtitleView), never by repetition or duration. Pure part; the Android walk is in NodeCues.readCaptions.
 */
object CaptionNodes {
    private val CAPTION = Regex("(?i)caption|subtitle|字幕")

    fun isCaptionNode(className: String?, viewId: String?): Boolean =
        CAPTION.containsMatchIn(className.orEmpty()) || CAPTION.containsMatchIn(viewId.orEmpty())

    /** Read text only after visibility, sensitivity, geometry and the fixed name rule have passed. */
    fun readLine(
        bounds: IntRect, video: IntRect, className: String?, viewId: String?,
        visible: Boolean, password: Boolean, editable: Boolean, text: () -> CharSequence?,
    ): Pair<IntRect, String>? {
        if (!visible || password || editable || !bounds.intersects(video) || !isCaptionNode(className, viewId)) return null
        val value = text()?.toString()?.takeIf { it.isNotBlank() } ?: return null
        return bounds to value
    }

    /** A non-empty accessible caption read consumes this tick; capture must remain lazy. */
    fun readOrCapture(found: List<Pair<IntRect, String>>, consume: (List<OcrLine>) -> Unit, capture: () -> Unit) {
        val captions = lines(found)
        if (captions.isNotEmpty()) consume(captions) else capture()
    }

    /** Caption nodes top to bottom, as one OCR-like line each (confidence 1: the text is exact). */
    fun lines(found: List<Pair<IntRect, String>>): List<OcrLine> =
        found.filter { it.second.isNotBlank() }.sortedBy { it.first.top }.map { (b, t) -> OcrLine(b, t, 1f) }
}

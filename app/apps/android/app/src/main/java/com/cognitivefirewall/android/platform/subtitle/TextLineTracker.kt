package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.platform.capture.IntRect
import kotlin.math.abs
import kotlin.math.max

/*
 * Shared subtitle text tracker: no subtitle region is ever designated
 * by repetition rate or display duration (that is the method of claim 1 of US12236696B2 as we read it; an engineering
 * reading, not a legal opinion). Instead every recognized line inside the video surface is kept and de-duplicated at the
 * TEXT level over time, after joining adjacent aligned rows in the SAME frame into complete subtitle blocks:
 *  - a line whose text is the same or nearly the same as a line already on screen (or finished moments ago) is that line;
 *  - a line seen again at a horizontally shifted position is moving text (danmaku) and is dropped;
 *  - a FIXED geometric prior tags a line "caption-like" (centre in the bottom band of the video area and roughly centred
 *    horizontally); it only orders lines and lets caption-like lines be reported at once — it never selects a region;
 *  - other lines are reported after a second sighting without movement (or when they leave the screen), once each;
 *    static lines (a watermark, a headline bar) are therefore reported once, like any other line.
 * Pure, JVM-tested (TextLineTrackerTest). Memory only; nothing here is sent anywhere.
 */

data class TrackerConfig(
    /** Same line: key similarity at least this. */
    val sameText: Double = 0.8,
    /** Moving: similar text (at least this) shifted horizontally by max(px, fraction × video width). */
    val movingText: Double = 0.6,
    val movingMinShiftPx: Int = 20,
    val movingMinShiftFraction: Double = 0.02,
    /** A finished line that reappears within this long is the same line again (OCR miss, flicker), not a new one. */
    val reactivateMs: Long = 15_000,
    /** Fixed prior: caption-like = centre y in the bottom [captionBand] of the video, centre x within ±[captionCenter] × width. */
    val captionBand: Double = 0.40,
    val captionCenter: Double = 0.20,
) {
    fun scaled(s: Int): TrackerConfig = if (s == 1) this else copy(reactivateMs = reactivateMs * s)
}

class TrackedLine internal constructor(
    val id: Int,
    text: String,
    key: String,
    confidence: Double,
    val firstSeen: Long,
    box: IntRect,
    captionLike: Boolean,
    lineCount: Int = 1,
) {
    var lineCount: Int = lineCount
        private set
    var captionLike: Boolean = captionLike
        internal set
    var text: String = text
        private set
    var key: String = key
        private set
    var confidence: Double = confidence
        private set
    var lastSeen: Long = firstSeen
        internal set
    var box: IntRect = box
        private set
    var readings: Int = 1
        private set
    var reported: Boolean = false
        internal set
    var moving: Boolean = false
        internal set
    internal var finalized: Boolean = false

    internal fun update(l: OcrLine, k: String, t: Long) {
        lastSeen = maxOf(lastSeen, t)
        readings++
        box = l.box
        // A complete multi-row reading survives a partial OCR frame; then prefer confidence and length.
        val losesContent = l.lineCount < lineCount && k.length < key.length
        val moreComplete = l.lineCount > lineCount && k.length > key.length
        if (!losesContent && (moreComplete || l.confidence > confidence ||
            (l.confidence.toDouble() == confidence && k.length > key.length))) {
            text = l.text
            key = k
            confidence = l.confidence.toDouble()
            lineCount = l.lineCount
        }
    }

    fun toFinal(): FinalLine = FinalLine(id, text, confidence, firstSeen, lastSeen, readings)

    override fun toString(): String = "TrackedLine($id, chars=${text.length}, caption=$captionLike, reported=$reported, moving=$moving)"
}

/** What one frame produced: lines to report now, lines that just left the screen, and how much was dropped. */
class TrackerEvents(val reported: List<TrackedLine>, val finished: List<TrackedLine>, val moving: Int, val outside: Int, val reactivated: Int)

class TextLineTracker(private val c: TrackerConfig = TrackerConfig()) {
    private val active = ArrayList<TrackedLine>()
    private val recent = ArrayDeque<TrackedLine>()
    private var nextId = 1

    val activeLines: List<TrackedLine> get() = active

    fun captionLike(line: OcrLine, video: IntRect): Boolean {
        if (video.isEmpty) return false
        val bandTop = video.bottom - c.captionBand * video.height
        val centred = abs(line.cx - (video.left + video.right) / 2.0) <= c.captionCenter * video.width
        return line.cy >= bandTop && line.cy < video.bottom && centred
    }

    /** One OCR'd frame of the video area: [lines] in screen pixels (UI text already masked or dropped). */
    fun onFrame(t: Long, video: IntRect, lines: List<OcrLine>): TrackerEvents {
        val reported = ArrayList<TrackedLine>()
        val seen = HashSet<TrackedLine>()
        var moving = 0
        var outside = 0
        var reactivated = 0
        val minShift = max(c.movingMinShiftPx.toDouble(), c.movingMinShiftFraction * video.width)
        val inside = ArrayList<OcrLine>()
        for (l in lines) {
            if (l.cx < video.left || l.cx >= video.right || l.cy < video.top || l.cy >= video.bottom) {
                outside++
                continue
            }
            if (SubtitleText.key(l.text).isEmpty()) continue
            // Preserve existing text-level duplicate suppression before grouping physical rows.
            if (inside.none { SubtitleText.similarText(it.text, l.text) >= c.sameText }) inside += l
        }
        // Form a complete cue before text tracking, short-text gating, reporting and segment assembly.
        for (l in SubtitleBlocks.merge(inside)) {
            val k = SubtitleText.key(l.text)
            if (k.isEmpty()) continue
            // Multiple OCR boxes for the same text in this frame are still one text-level line.
            val duplicate = seen.firstOrNull { SubtitleText.similarity(it.key, k) >= c.sameText }
            if (duplicate != null) continue
            // Same text already on screen (text level; position only decides "moving").
            val match = active.filter { it !in seen &&
                (SubtitleText.similarity(it.key, k) >= c.sameText ||
                    (abs((it.box.top + it.box.bottom) / 2 - l.cy) <= max(it.box.height, l.box.height) &&
                        (SubtitleText.similarity(it.key, k) >= c.movingText ||
                            (minOf(it.key.length, k.length) >= 3 && (it.key.contains(k) || k.contains(it.key)))))) }
                .maxByOrNull { SubtitleText.similarity(it.key, k) }
            if (match != null) {
                val shifted = abs(match.box.let { (it.left + it.right) / 2 } - l.cx) >= minShift &&
                    abs(match.box.let { (it.top + it.bottom) / 2 } - l.cy) <= max(match.box.height, l.box.height)
                if (shifted) {
                    match.moving = true
                    match.update(l, k, t)
                    seen += match
                    moving++
                    continue
                }
                if (SubtitleText.similarity(match.key, k) >= c.sameText) {
                    match.update(l, k, t)
                    match.captionLike = captionLike(l, video)
                    seen += match
                    if (!match.reported && !match.moving) {
                        match.reported = true // second sighting, not moving
                        reported += match
                    }
                    continue
                }
            }
            // A line that left the screen moments ago and is back: the same line, not a new one.
            val again = recent.lastOrNull { !it.moving && t - it.lastSeen <= c.reactivateMs && SubtitleText.similarity(it.key, k) >= c.sameText }
            if (again != null) {
                recent.remove(again)
                again.update(l, k, t)
                again.captionLike = captionLike(l, video)
                active += again
                seen += again
                reactivated++
                continue
            }
            val n = TrackedLine(nextId++, l.text, k, l.confidence.toDouble(), t, l.box, captionLike(l, video), l.lineCount)
            active += n
            seen += n
            if (n.captionLike) {
                n.reported = true
                reported += n
            }
        }
        // The frame was recognized: lines not in it have left the screen.
        val finished = ArrayList<TrackedLine>()
        val iter = active.iterator()
        while (iter.hasNext()) {
            val a = iter.next()
            if (a in seen) continue
            iter.remove()
            finish(a, reported, finished)
        }
        return TrackerEvents(reported, finished, moving, outside, reactivated)
    }

    /** The video area did not change: every line on screen is still there and none of them moved. */
    fun onUnchanged(t: Long): List<TrackedLine> {
        val reported = ArrayList<TrackedLine>()
        for (a in active) {
            a.lastSeen = maxOf(a.lastSeen, t)
            if (!a.reported && !a.moving) {
                a.reported = true
                reported += a
            }
        }
        return reported
    }

    /** Video change, leaving, stop: everything on screen finishes now. Returns (reported now, finished). */
    fun flush(): Pair<List<TrackedLine>, List<TrackedLine>> {
        val reported = ArrayList<TrackedLine>()
        val finished = ArrayList<TrackedLine>()
        for (a in active) finish(a, reported, finished)
        active.clear()
        return reported to finished
    }

    fun reset() {
        active.clear()
        recent.clear()
    }

    private fun finish(a: TrackedLine, reported: MutableList<TrackedLine>, finished: MutableList<TrackedLine>) {
        if (a.moving) return // danmaku: dropped, never reported (if it was, the log shows it as moving)
        if (!a.reported) {
            // Seen once and gone: report it now (a short line) — once.
            a.reported = true
            reported += a
        }
        if (!a.finalized) {
            a.finalized = true
            finished += a
        }
        recent.addLast(a)
        while (recent.size > 32) recent.removeFirst()
    }
}

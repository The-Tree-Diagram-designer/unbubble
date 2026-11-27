package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import com.cognitivefirewall.android.platform.capture.IntRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextLineTrackerTest {
    private val video = IntRect(0, 0, 1080, 2400)

    private fun centred(text: String, cy: Int, w: Int = 600, conf: Float = 0.9f) = OcrLine(IntRect(540 - w / 2, cy - 30, 540 + w / 2, cy + 30), text, conf)

    private fun at(text: String, left: Int, cy: Int, w: Int = 240) = OcrLine(IntRect(left, cy - 20, left + w, cy + 20), text, 0.9f)

    @Test
    fun aCaptionLikeLineIsReportedAtOnceAndOnlyOnce() {
        val t = TextLineTracker()
        val e1 = t.onFrame(1_000, video, listOf(centred("镇上一共挂了两千四百盏灯笼", 1900)))
        assertEquals(1, e1.reported.size)
        assertTrue(e1.reported.single().captionLike)
        assertTrue(t.onFrame(2_000, video, listOf(centred("镇上一共挂了两千四百盏灯笼", 1900, conf = 0.95f))).reported.isEmpty())
        assertTrue(t.onUnchanged(2_500).isEmpty())
        val e3 = t.onFrame(3_000, video, listOf(centred("其中有一半是居民自己做的", 1900)))
        assertEquals(listOf("其中有一半是居民自己做的"), e3.reported.map { it.text })
        val done = e3.finished.single()
        assertEquals(1_000L, done.firstSeen)
        assertEquals(2_500L, done.lastSeen)
        assertEquals(2, done.readings)
    }

    @Test
    fun noRegionIsLearned_aCaptionAnywhereIsStillKept() {
        // The same text tracker keeps lines wherever they are: a caption in the upper half is kept (just not caption-like).
        val t = TextLineTracker()
        val e1 = t.onFrame(1_000, video, listOf(centred("The river is half a metre higher.", 900)))
        assertTrue("not caption-like: reported after a second sighting", e1.reported.isEmpty())
        val e2 = t.onFrame(2_000, video, listOf(centred("The river is half a metre higher.", 900)))
        assertEquals(1, e2.reported.size)
        assertFalse(e2.reported.single().captionLike)
    }

    @Test
    fun staticLinesAreReportedOnceAndMovingTextIsDropped() {
        val t = TextLineTracker()
        val reported = ArrayList<String>()
        for (i in 0..3) {
            val e = t.onFrame(1_000L + i * 1_000, video, listOf(at("@雾栖小剧场", 820, 108, w = 200), at("前方高能", 900 - i * 260, 600)))
            reported += e.reported.map { it.text }
        }
        assertEquals(listOf("@雾栖小剧场"), reported)
        assertTrue(t.activeLines.single { it.text == "前方高能" }.moving)
        val (more, finished) = t.flush()
        assertTrue(more.isEmpty())
        assertEquals(listOf("@雾栖小剧场"), finished.map { it.text })
    }

    @Test
    fun aLineSeenOnceIsReportedWhenItLeaves() {
        val t = TextLineTracker()
        assertTrue(t.onFrame(1_000, video, listOf(centred("Short line up top", 700))).reported.isEmpty())
        val e = t.onFrame(2_000, video, emptyList())
        assertEquals(listOf("Short line up top"), e.reported.map { it.text })
        assertEquals(1, e.finished.size)
    }

    @Test
    fun anOcrMissDoesNotDuplicateALine() {
        val t = TextLineTracker()
        t.onFrame(1_000, video, listOf(centred("Entry is free and you do not need to book.", 1900)))
        t.onFrame(2_000, video, emptyList()) // OCR missed it once
        val e = t.onFrame(3_000, video, listOf(centred("Entry is free, and you do not need to book", 1900)))
        assertTrue(e.reported.isEmpty())
        assertEquals(1, e.reactivated)
    }

    @Test
    fun theCaptionPriorIsFixedGeometry() {
        val t = TextLineTracker()
        assertTrue(t.captionLike(centred("x", 2000), video))
        assertFalse(t.captionLike(centred("x", 1300), video)) // above the bottom 40 %
        assertFalse(t.captionLike(at("x", 40, 2000), video)) // far from the centre
        assertEquals(30_000L, TrackerConfig().scaled(2).reactivateMs)
    }

    @Test
    fun accessibleCaptionNodesAreFoundByAFixedNameRule() {
        assertTrue(CaptionNodes.isCaptionNode("androidx.media3.ui.SubtitleView", null))
        assertTrue(CaptionNodes.isCaptionNode("android.widget.TextView", "com.example:id/caption_text"))
        assertTrue(CaptionNodes.isCaptionNode(null, "com.example:id/字幕"))
        assertFalse(CaptionNodes.isCaptionNode("android.widget.TextView", "com.example:id/title"))
        val lines = CaptionNodes.lines(listOf(IntRect(0, 200, 10, 220) to "second", IntRect(0, 100, 10, 120) to "first", IntRect(0, 0, 1, 1) to " "))
        assertEquals(listOf("first", "second"), lines.map { it.text })
    }

    @Test
    fun nearIdenticalTextAtDifferentHeightsIsOneLineWithTheBestReading() {
        val t = TextLineTracker()
        val original = t.onFrame(1000, video, listOf(centred("The town has two thousand lanterns", 900, conf = 0.6f)))
        assertTrue(original.reported.isEmpty())
        val next = t.onFrame(2000, video, listOf(centred("The town has two thousand lanterns!", 1900, conf = 0.95f)))
        assertEquals(1, t.activeLines.size)
        assertEquals("The town has two thousand lanterns!", next.reported.single().text)
        assertTrue(next.reported.single().captionLike)
        assertTrue(t.onFrame(3000, video, listOf(centred("The town has two thousand lanterns!", 1900))).reported.isEmpty())
        assertEquals(0.95f.toDouble(), t.flush().second.single().confidence, 0.0)
    }

    @Test
    fun duplicateBoxesAndReappearingTextNeverFinalizeTwice() {
        val t = TextLineTracker()
        val text = "Entry is free and you do not need to book."
        assertEquals(1, t.onFrame(1000, video, listOf(centred(text, 1900), centred(text, 1800))).reported.size)
        assertEquals(1, t.onFrame(2000, video, emptyList()).finished.size)
        val again = t.onFrame(3000, video, listOf(centred(text, 900)))
        assertEquals(1, again.reactivated)
        assertTrue(again.reported.isEmpty())
        assertTrue(t.onFrame(4000, video, emptyList()).finished.isEmpty())
        assertTrue(t.flush().second.isEmpty())
    }

    @Test
    fun horizontallyMovingTextInEitherDirectionNeverFinalizes() {
        for (direction in listOf(-1, 1)) {
            val t = TextLineTracker()
            t.onFrame(1000, video, listOf(at("前方高能", 400, 600)))
            val moving = t.onFrame(2000, video, listOf(at("前方高能", 400 + direction * 100, 600)))
            assertEquals(1, moving.moving)
            assertTrue(moving.reported.isEmpty())
            assertTrue(t.onUnchanged(3000).isEmpty())
            assertTrue(t.onFrame(4000, video, emptyList()).finished.isEmpty())
            assertTrue(t.flush().second.isEmpty())
        }
    }

    @Test
    fun bottomFortyPercentUsesVideoCoordinatesAndOnlyTagsLines() {
        val t = TextLineTracker()
        val offsetVideo = IntRect(100, 200, 1100, 1200)
        fun line(cx: Int, cy: Int) = OcrLine(IntRect(cx - 50, cy - 10, cx + 50, cy + 10), "位置标记", 0.9f)
        assertFalse(t.captionLike(line(600, 799), offsetVideo))
        assertTrue(t.captionLike(line(600, 800), offsetVideo))
        assertTrue(t.captionLike(line(400, 1000), offsetVideo))
        assertFalse(t.captionLike(line(399, 1000), offsetVideo))
        assertFalse(t.captionLike(line(600, 1200), offsetVideo))
        // Top, corner and bottom text all survive; the fixed prior only changes their tag.
        val lines = listOf(line(600, 400).copy(text = "顶部标题"), line(200, 1000).copy(text = "角落水印"), line(600, 1000))
        t.onFrame(1000, offsetVideo, lines)
        assertEquals(3, t.flush().second.size)
    }
}

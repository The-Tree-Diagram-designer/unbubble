package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import com.cognitivefirewall.android.platform.capture.IntRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM inputs only: no Android node stubs, screenshots, recognizer or device. */
class NewDefaultTest {
    private val video = IntRect(100, 200, 1100, 1200)
    private val captionBox = IntRect(300, 1000, 900, 1060)

    @Test
    fun accessibleCaptionsAreReadExactlyAndBypassPixelCapture() {
        var reads = 0
        val found = listOfNotNull(CaptionNodes.readLine(
            captionBox, video, "androidx.media3.ui.SubtitleView", null,
            visible = true, password = false, editable = false,
        ) { reads++; "镇上有 2400 盏灯。" })
        var captured = false
        val tracker = TextLineTracker()
        CaptionNodes.readOrCapture(found, consume = { lines ->
            assertEquals("镇上有 2400 盏灯。", lines.single().text)
            assertEquals(1f, lines.single().confidence, 0f)
            assertEquals(captionBox, lines.single().box)
            assertEquals(1, tracker.onFrame(1000, video, lines).reported.size)
        }, capture = { captured = true })
        assertEquals(1, reads)
        assertFalse(captured)
    }

    @Test
    fun excludedNodesNeverReadTextAndMissingCaptionsUsePixels() {
        fun read(visible: Boolean = true, password: Boolean = false, editable: Boolean = false,
                 box: IntRect = captionBox, id: String = "player:id/CAPTION") =
            CaptionNodes.readLine(box, video, "TextView", id, visible, password, editable) {
                error("excluded node text must not be read")
            }
        assertEquals(null, read(visible = false))
        assertEquals(null, read(password = true))
        assertEquals(null, read(editable = true))
        assertEquals(null, read(box = IntRect(0, 0, 10, 10)))
        assertEquals(null, read(id = "player:id/title"))
        var captures = 0
        CaptionNodes.readOrCapture(listOf(captionBox to "  "), consume = { error("no caption") }, capture = { captures++ })
        assertEquals(1, captures)
    }

    @Test
    fun unchangedWholeVideoSkipsOcrAndAnyNewSizeNeedsRecognition() {
        val first = Thumb(100, 100, IntArray(10_000) { 80 })
        assertTrue(VideoFrameChange.compare(null, first).changed)
        assertFalse(VideoFrameChange.compare(first, Thumb(100, 100, first.luma.copyOf())).changed)
        assertTrue(VideoFrameChange.compare(first, Thumb(100, 50, IntArray(5_000) { 80 })).changed)
        assertTrue(VideoFrameChange.compare(first, Thumb(100, 100, IntArray(10_000) { 120 })).changed)
        // No edges in either frame; whole-frame changes must still trigger OCR.
        val changedText = first.luma.copyOf().apply { for (i in 0 until 100) this[i] = 240 }
        assertTrue(VideoFrameChange.compare(first, Thumb(100, 100, changedText)).changed)
        assertFalse(VideoFrameChange.compare(first, Thumb(100, 100, IntArray(10_000) { 82 })).changed)
    }

    @Test
    fun uiDeduplicationNeedsMatchingTextAndSubstantialOverlap() {
        val ui = IntRect(500, 800, 1000, 900)
        val inside = OcrLine(IntRect(600, 820, 800, 880), "author", 0.9f)
        val partial = OcrLine(IntRect(480, 780, 520, 830), "partial", 0.9f)
        val adjacent = OcrLine(IntRect(500, 900, 900, 950), "touches edge", 0.9f)
        val caption = OcrLine(captionBox, "镇上挂起灯笼", 0.9f)
        val kept = UiOcclusion(fallback = listOf(UiText(ui, "author"))).keep(listOf(inside, partial, adjacent, caption))
        assertEquals(listOf(partial, adjacent, caption), kept)
        val tracker = TextLineTracker()
        tracker.onFrame(1000, video, kept)
        assertEquals(setOf("partial", "touches edge", "镇上挂起灯笼"), tracker.flush().second.map { it.text }.toSet())
    }
}

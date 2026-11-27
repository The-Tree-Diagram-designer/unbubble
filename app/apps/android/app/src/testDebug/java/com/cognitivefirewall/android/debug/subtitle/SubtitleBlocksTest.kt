package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import com.cognitivefirewall.android.platform.capture.IntRect
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SubtitleBlocksTest {
    private val video = IntRect(0, 0, 1080, 2400)
    private fun row(text: String, left: Int = 100, top: Int = 1800, width: Int = 880, conf: Float = 0.9f) =
        OcrLine(IntRect(left, top, left + width, top + 50), text, conf)

    @Test
    fun shortTailIsMergedBeforeReportingGatingAndSegmentsEvenWhenPriorIsFalse() {
        for (top in listOf(500, 1800)) {
            val tracker = TextLineTracker()
            val input = listOf(row("it.", 510, top + 60, 60), row("There is a first aid point right next to", top = top))
            val events = tracker.onFrame(1000, video, input)
            assertEquals(1, tracker.activeLines.size)
            val block = tracker.activeLines.single()
            assertEquals("There is a first aid point right next to it.", block.text)
            assertEquals(2, block.lineCount)
            assertEquals(IntRect(100, top, 980, top + 110), block.box)
            assertEquals(if (top == 1800) 1 else 0, events.reported.size)
            assertTrue(GarbleGate.check(block.text, block.confidence).pass)
            assertFalse(GarbleGate.check("it.", 0.9).pass)
            val finished = tracker.onFrame(2000, video, emptyList()).finished.single()
            val assembler = SegmentAssembler()
            assembler.onLine(finished.toFinal())
            assertEquals(listOf(block.text), assembler.flush()!!.lines)
        }
    }

    @Test
    fun supportsLeftRightAndCentreAlignedTailsAndThreeRows() {
        for (left in listOf(100, 510, 920)) {
            val merged = SubtitleBlocks.merge(listOf(row("A subtitle continues"), row("on.", left, 1860, 60)))
            assertEquals("A subtitle continues on.", merged.single().text)
        }
        assertEquals("上行中行尾行", SubtitleBlocks.merge(listOf(row("尾行", top = 1920),
            row("上行"), row("中行", top = 1860))).single().text)
    }

    @Test
    fun distantWatermarkSideBySideTextOverlapsAndDifferentSizesStaySeparate() {
        val main = row("A complete caption")
        for (other in listOf(row("watermark", 800, 100, 200), row("side", 1000, 1860, 60),
            row("far below", top = 1970), row("overlap", top = 1810),
            OcrLine(IntRect(500, 1860, 580, 1880), "small", 0.9f))) {
            assertEquals(2, SubtitleBlocks.merge(listOf(main, other)).size)
        }
        // A third row must be adjacent to the physical second row, not the union of rows 1 and 2.
        assertEquals(2, SubtitleBlocks.merge(listOf(main, row("second", top = 1860), row("distant", top = 1990))).size)
    }

    @Test
    fun differentFramesNeverMergeAndOutsideRowsCannotBridgeABlock() {
        val tracker = TextLineTracker()
        tracker.onFrame(1000, video, listOf(row("The main caption")))
        val e = tracker.onFrame(2000, video, listOf(row("it.", 510, 1860, 60)))
        assertEquals("The main caption", e.finished.single().text)
        assertEquals("it.", tracker.activeLines.single().text)
        val outside = tracker.onFrame(3000, video, listOf(row("outside", top = 2500)))
        assertEquals(1, outside.outside)
    }

    @Test
    fun fullReadingSurvivesAHigherConfidencePartialFrameAndDeduplicatesNormally() {
        val tracker = TextLineTracker()
        val full = listOf(row("There is a first aid point right next to", conf = 0.8f), row("it.", 510, 1860, 60, 0.8f))
        assertEquals(1, tracker.onFrame(1000, video, full).reported.size)
        assertTrue(tracker.onFrame(2000, video, listOf(full.first().copy(confidence = 0.99f))).reported.isEmpty())
        assertEquals("There is a first aid point right next to it.", tracker.activeLines.single().text)
        assertTrue(tracker.onFrame(3000, video, full).reported.isEmpty())
        // A recognizer may later emit the entire block as one line; keep its better reading.
        val reflow = row("There is a first aid point right next to it.", conf = 0.99f)
        assertTrue(tracker.onFrame(4000, video, listOf(reflow)).reported.isEmpty())
        assertEquals(0.99f.toDouble(), tracker.activeLines.single().confidence, 0.0)
        assertEquals(1, tracker.flush().second.size)
    }

    @Test
    fun repairsOnlyAuditedEnglishSpacesAndKeepsLowConfidenceGating() {
        val block = SubtitleBlocks.merge(listOf(row("He says the craft is easy, the patience"),
            row("isnot.", 460, 1860, 160, 0.2f))).single()
        assertEquals("He says the craft is easy, the patience is not.", block.text)
        assertFalse(GarbleGate.check(block.text, block.confidence.toDouble()).pass)
        val vectors = sequenceOf(File("../tools/subtitle-arm/spacing-vectors.tsv"),
            File("tools/subtitle-arm/spacing-vectors.tsv"), File("apps/android/tools/subtitle-arm/spacing-vectors.tsv"))
            .first { it.isFile }.readLines().filter { it.isNotEmpty() }
        for (vector in vectors) {
            val (input, expected) = vector.split('\t')
            assertEquals(input, expected, SubtitleText.repairEnglishSpacing(input))
        }
    }
}

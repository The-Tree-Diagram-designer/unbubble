package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.platform.capture.IntRect
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SubtitleLineFilterTest {
    private val video = IntRect(0, 0, 1000, 1000)
    private fun line(box: IntRect, text: String = "sample caption") = OcrLine(box, text, .95f)

    @Test fun sharedOfflineVectors() {
        val vectors = sequenceOf(File("tools/subtitle-arm/filter-vectors.tsv"), File("../tools/subtitle-arm/filter-vectors.tsv"),
            File("apps/android/tools/subtitle-arm/filter-vectors.tsv")).first { it.isFile }
        fun rect(value: String) = value.split(',').map(String::toInt).let { IntRect(it[0], it[1], it[2], it[3]) }
        for (row in vectors.readLines().filter { it.isNotBlank() && !it.startsWith('#') }) {
            val cells = row.split('\t')
            val l = line(rect(cells[2])).copy(contrast = cells[3].toIntOrNull())
            assertEquals(cells[0], cells[4], SubtitleLineFilter.reason(l, rect(cells[1]))?.name ?: "KEEP")
        }
    }

    @Test fun tightUiBoundsDropOcrButContainerBoundsDoNot() {
        val l = line(IntRect(350, 750, 650, 800))
        assertEquals(SubtitleLineFilter.Rejection.UI, SubtitleLineFilter.reason(l, video, listOf(l.box)))
        assertNull(SubtitleLineFilter.reason(l, video, listOf(video)))
        assertNull(SubtitleLineFilter.reason(l, video, listOf(IntRect(0, 0, 50, 50))))
    }

    @Test fun sameLineNeverBecomesARejectionThroughRepetitionOrElapsedTime() {
        val l = line(IntRect(300, 350, 700, 400))
        repeat(1000) { assertNull(SubtitleLineFilter.reason(l, video)) }
    }

    @Test fun partialHorizontalReadIsRecognizedAsMotion() {
        val tracker = TextLineTracker()
        tracker.onFrame(1000, video, listOf(line(IntRect(600, 350, 900, 390), "moving words here")))
        val e = tracker.onFrame(2000, video, listOf(line(IntRect(300, 350, 600, 390), "words here")))
        assertEquals(1, e.moving)
        assertTrue(tracker.flush().second.isEmpty())
    }

    @Test fun uiTextWithSmallOcrErrorStillNeedsSpatialOverlap() {
        val l = line(IntRect(100, 800, 400, 850), "Subscriber5")
        assertTrue(UiOcclusion(fallback = listOf(UiText(l.box, "Subscribers"))).keep(listOf(l)).isEmpty())
        assertEquals(listOf(l), UiOcclusion(fallback = listOf(UiText(IntRect(0, 0, 100, 50), "Subscribers"))).keep(listOf(l)))
    }
}

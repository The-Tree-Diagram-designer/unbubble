package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import com.cognitivefirewall.android.platform.capture.IntRect
import org.junit.Assert.assertEquals
import org.junit.Test

class UiOcclusionTest {
    @Test fun wideAuthorNodeDoesNotEraseCenteredSubtitleAndUiIsNotReportedTwice() {
        val ui = UiOcclusion(fallback = listOf(UiText(IntRect(40, 670, 2180, 749), "Author")))
        val author = OcrLine(IntRect(40, 680, 200, 720), "Author", 1f)
        val subtitle = OcrLine(IntRect(500, 649, 1800, 712), "A burned in subtitle", 1f)
        val elsewhere = OcrLine(IntRect(500, 300, 800, 350), "Author", 1f)
        assertEquals(emptyList<IntRect>(), ui.masks)
        assertEquals(listOf(subtitle, elsewhere), ui.keep(listOf(author, subtitle, elsewhere)))
    }

    @Test fun maskRatioClipsAndCountsUnionWithoutDoubleCounting() {
        val crop = IntRect(0, 0, 100, 100)
        val boxes = listOf(IntRect(-10, 0, 60, 50), IntRect(40, 0, 100, 50), IntRect(200, 200, 300, 300))
        assertEquals(0.5, UiOcclusion.fraction(boxes, crop), 0.00001)
        assertEquals(0.0, UiOcclusion.fraction(boxes, IntRect(0, 0, 0, 0)), 0.0)
    }
}

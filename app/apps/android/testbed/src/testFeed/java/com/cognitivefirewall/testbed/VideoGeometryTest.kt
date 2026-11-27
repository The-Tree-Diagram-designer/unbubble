package com.cognitivefirewall.testbed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoGeometryTest {
    @Test fun pixelPortraitV1ReservesTheRightRailBeforeWrappingSubtitles() {
        val video = listOf(0, 0, 1080, 2400)
        // Pixel-sized right rail; a 17-character, 54px line reaches into its last button.
        val ui = listOf(listOf(897, 1382, 1044, 1531), listOf(40, 1943, 860, 2210))
        val oldSubtitle = listOf(81, 1513, 999, 1592)
        assertEquals(3, VideoGeometry.subtitleFailure(video, oldSubtitle, ui))
        val right = VideoGeometry.subtitleRight(video, ui)
        assertEquals(881, right)
        // Even a wrapped block filling the available width plus 8px preflight padding stays clear.
        assertTrue(VideoGeometry.subtitleVisible(video, listOf(53, 1450, 827, 1592), ui))
        assertEquals(1080, VideoGeometry.subtitleRight(video, listOf(ui[1])))
    }

    @Test fun rightRailReservationUsesMeasuredCoordinatesAcrossWindowSizes() {
        assertEquals(580, VideoGeometry.subtitleRight(listOf(20, 30, 740, 1470), listOf(listOf(596, 500, 710, 1000))))
        assertEquals(868, VideoGeometry.subtitleRight(listOf(20, 30, 1100, 2190), listOf(listOf(884, 500, 1070, 1000))))
        assertEquals(1156, VideoGeometry.subtitleRight(listOf(20, 30, 1460, 2910), listOf(listOf(1172, 500, 1430, 1000))))
    }

    @Test fun failureCodesDistinguishMalformedOverflowAndUiOverlap() {
        val video = listOf(0, 0, 1080, 2400)
        assertEquals(1, VideoGeometry.subtitleFailure(video, listOf(1, 2), emptyList()))
        assertEquals(2, VideoGeometry.subtitleFailure(video, listOf(0, 2390, 100, 2410), emptyList()))
        assertEquals(0, VideoGeometry.subtitleFailure(video, listOf(100, 100, 500, 200), emptyList()))
    }

    @Test fun configurationAndActualWindowMustBothMatch() {
        assertTrue(VideoGeometry.orientationMatches(false, 1, 1080, 2400))
        assertTrue(VideoGeometry.orientationMatches(true, 2, 2400, 1080))
        assertFalse(VideoGeometry.orientationMatches(false, 1, 2400, 1080))
        assertFalse(VideoGeometry.orientationMatches(false, 2, 1080, 2400))
        assertFalse(VideoGeometry.orientationMatches(true, 2, 0, 1080))
    }

    @Test fun pixelWatchOverflowAndOverlayFailBeforePlayback() {
        val video = listOf(0, 0, 2279, 1080)
        assertFalse(VideoGeometry.subtitleVisible(video, listOf(582, 1192, 1697, 1255), emptyList()))
        val full = listOf(0, 0, 2400, 1080)
        assertFalse(VideoGeometry.subtitleVisible(full, listOf(500, 693, 1800, 756), listOf(listOf(40, 682, 2180, 755))))
        assertTrue(VideoGeometry.subtitleVisible(full, listOf(500, 369, 1800, 432), listOf(listOf(40, 682, 2180, 755))))
        assertTrue(VideoGeometry.subtitleVisible(listOf(0, 0, 1080, 607), listOf(100, 500, 980, 570), listOf(listOf(0, 607, 1080, 700))))
    }
}

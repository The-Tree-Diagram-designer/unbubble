package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoHeuristicTest {
    private fun cues(
        pkg: String = "com.example.app",
        videoClass: Boolean = false,
        desc: Boolean = false,
        controls: Boolean = false,
        image: Boolean = false,
        chars: Int = 400,
        full: Boolean = false,
        change: Double? = null,
    ) = ScreenCues(pkg, videoClass, desc, controls, image, chars, full, change)

    @Test
    fun aKnownVideoAppWithMovingPicturesIsVideoEvenWithLotsOfText() {
        val v = VideoHeuristic.judge(cues(pkg = "com.google.android.youtube", change = 0.2))
        assertTrue(v.reasons.toString(), v.video)
    }

    @Test
    fun sparseTextFullScreenAndMovingPicturesIsVideoWithoutAnyNode() {
        assertTrue(VideoHeuristic.judge(cues(chars = 80, full = true, change = 0.12)).video)
        // Static: not a video (a paused frame or a still image).
        assertFalse(VideoHeuristic.judge(cues(chars = 80, full = true, change = 0.0)).video)
    }

    @Test
    fun aTextFeedOrAPhotoIsNotVideo() {
        assertFalse(VideoHeuristic.judge(cues(chars = 900, full = true, change = 0.0)).video)
        assertFalse(VideoHeuristic.judge(cues(chars = 40, image = true, full = true, change = 0.0)).video)
        // An unknown app scrolling a feed (frames change) with lots of text stays below the threshold.
        assertFalse(VideoHeuristic.judge(cues(chars = 900, full = true, change = 0.4)).video)
    }

    @Test
    fun playerNodesAndControlsAreStrongCues() {
        assertTrue(VideoHeuristic.judge(cues(videoClass = true, change = 0.1)).video)
        assertTrue(VideoHeuristic.judge(cues(desc = true, controls = true)).video)
        assertEquals(VideoHeuristic.THRESHOLD, VideoHeuristic.judge(cues(desc = true, controls = true)).score)
    }

    @Test
    fun frameChangeNeedsTwoThumbnailsOfTheSameSize() {
        val a = Thumb(2, 2, intArrayOf(0, 0, 0, 0))
        val b = Thumb(2, 2, intArrayOf(0, 100, 0, 100))
        assertNull(VideoHeuristic.frameChange(null, b))
        assertNull(VideoHeuristic.frameChange(Thumb(1, 1, intArrayOf(0)), b))
        assertEquals(0.5, VideoHeuristic.frameChange(a, b)!!, 1e-9)
    }

    @Test
    fun detectModeParses() {
        val s = ArmCommand.parse(mapOf("cmd" to "start", "arm" to "D", "run" to "d1", "detect" to "heuristic"), setOf("com.cognitivefirewall.testbed")) as ArmCommand.Start
        assertEquals(Arm.DETECT, s.config.arm)
        assertEquals(Detect.HEURISTIC, s.config.detect)
        assertEquals(ArmCommand.Invalid("detect"), ArmCommand.parse(mapOf("cmd" to "start", "arm" to "N", "run" to "d1", "detect" to "x"), setOf("com.cognitivefirewall.testbed")))
        assertFalse(s.config.arm.ocr)
    }
}

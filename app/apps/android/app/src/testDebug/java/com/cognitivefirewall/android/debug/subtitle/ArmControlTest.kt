package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import com.cognitivefirewall.android.platform.capture.IntRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArmControlTest {
    private val testbed = setOf("com.cognitivefirewall.testbed")

    private fun parse(vararg kv: Pair<String, Any?>) = ArmCommand.parse(mapOf(*kv), testbed)

    @Test
    fun startNeedsAKnownArmARunIdAndAnAllowedInterval() {
        val s = parse("cmd" to "start", "arm" to "N", "run" to "r1", "interval_ms" to 2000) as ArmCommand.Start
        assertEquals(Arm.N, s.config.arm)
        assertEquals(2_000L, s.config.intervalMs)
        assertEquals("com.cognitivefirewall.testbed", s.config.packageName)
        assertEquals(Engine.V6_TINY, s.config.engine) // ML Kit (zh, dual) removed; the product's engine is the default
        assertEquals(ArmCommand.Invalid("interval_ms"), parse("cmd" to "start", "arm" to "N", "run" to "r1", "interval_ms" to 500))
        assertEquals(ArmCommand.Invalid("arm"), parse("cmd" to "start", "arm" to "X", "run" to "r1"))
        assertEquals(ArmCommand.Invalid("run"), parse("cmd" to "start", "arm" to "A", "run" to "../etc"))
        assertEquals(Engine.V6_SMALL, (parse("cmd" to "start", "arm" to "A", "run" to "r1", "engine" to "v6-small") as ArmCommand.Start).config.engine)
        for (gone in listOf("zh", "dual")) assertEquals(ArmCommand.Invalid("engine"), parse("cmd" to "start", "arm" to "A", "run" to "r1", "engine" to gone))
        assertEquals(1_000L, (parse("cmd" to "start", "arm" to "0", "run" to "r1", "interval_ms" to "1000") as ArmCommand.Start).config.intervalMs)
    }

    @Test
    fun onlyTheTestbedCanBeRead() {
        assertEquals(ArmCommand.Invalid("pkg"), parse("cmd" to "start", "arm" to "A", "run" to "r1", "pkg" to "com.ss.android.ugc.aweme"))
        assertEquals(ArmCommand.Invalid("pkg"), parse("cmd" to "start", "arm" to "A", "run" to "r1", "pkg" to "com.google.android.youtube"))
        assertEquals(setOf("com.cognitivefirewall.testbed"), SubtitleArm.ALLOWED_PACKAGES)
    }

    @Test
    fun marksStopAndUnknownCommands() {
        assertEquals(ArmCommand.Mark("V1", true), parse("cmd" to "mark", "id" to "V1", "phase" to "start"))
        assertEquals(ArmCommand.Warmup("V1"), parse("cmd" to "warmup", "id" to "V1"))
        assertEquals(ArmCommand.Invalid("id"), parse("cmd" to "warmup", "id" to "../etc"))
        assertEquals(ArmCommand.Invalid("phase"), parse("cmd" to "mark", "id" to "V1", "phase" to "middle"))
        assertEquals(ArmCommand.Stop, parse("cmd" to "stop"))
        assertEquals(ArmCommand.Invalid("cmd"), parse("cmd" to "send"))
        assertEquals(ArmCommand.Invalid("cmd"), parse())
    }

    @Test
    fun theOldStripArmsAreGoneAndTimeScaleStretchesTheTimings() {
        assertEquals(ArmCommand.Invalid("arm"), parse("cmd" to "start", "arm" to "B", "run" to "r1"))
        assertEquals(ArmCommand.Invalid("arm"), parse("cmd" to "start", "arm" to "C", "run" to "r1"))
        val s = parse("cmd" to "start", "arm" to "N", "run" to "r1", "timescale" to 5) as ArmCommand.Start
        assertTrue(s.config.arm.ocr && s.config.arm.skipUnchanged)
        assertFalse(Arm.A.skipUnchanged)
        assertFalse(Arm.BASELINE.ocr)
        assertEquals(5_000L, s.config.tickMs)
        assertEquals(ArmCommand.Invalid("timescale"), parse("cmd" to "start", "arm" to "N", "run" to "r1", "timescale" to 20))
        assertEquals(125_000L, SegmentConfig().scaled(5).maxSpanMs)
        assertEquals(75_000L, TrackerConfig().scaled(5).reactivateMs)
    }

    @Test
    fun videoIdentityNamesTheChange() {
        val v = VideoIdentity("p", 7, IntRect(0, 0, 1080, 2400), IntRect(0, 0, 1080, 2400))
        assertTrue(v.sameVideo(v.copy(video = IntRect(0, 3, 1080, 2400))))
        assertEquals("first", v.changeReason(null))
        assertEquals("orientation", v.copy(window = IntRect(0, 0, 2400, 1080)).changeReason(v))
        assertEquals("window", v.copy(windowId = 8).changeReason(v))
        assertEquals("video_surface", v.copy(video = IntRect(0, 63, 1080, 671)).changeReason(v))
    }

    @Test
    fun jsonlEscapesStrings() {
        val s = Jsonl().put("text", "a\"b\\c\n雾栖\u0001").put("n", 3).put("x", 0.5).put("ok", true).putStrings("l", listOf("x", "y")).build()
        assertEquals("{\"text\":\"a\\\"b\\\\c\\n雾栖\\u0001\",\"n\":3,\"x\":0.5,\"ok\":true,\"l\":[\"x\",\"y\"]}", s)
    }
}

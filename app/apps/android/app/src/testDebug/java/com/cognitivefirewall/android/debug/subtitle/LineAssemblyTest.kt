package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineAssemblyTest {
    private fun line(id: Int, text: String, first: Long, last: Long) = FinalLine(id, text, 0.9, first, last, 1)

    @Test
    fun segmentsCloseAfterAboutTwentyFiveSecondsAndCarryThePreviousTail() {
        val s = SegmentAssembler()
        var seg: Segment? = null
        var t = 0L
        var i = 0
        while (seg == null) {
            seg = s.onLine(line(i, "第${i}句字幕内容", t, t + 2_500))
            t += 3_000
            i++
        }
        assertTrue(seg.end - seg.start >= 25_000)
        assertTrue(seg.background.isEmpty())
        assertNull(s.onLine(line(99, "下一段的第一句", t, t + 2_000)))
        val next = s.flush()!!
        assertEquals(listOf("下一段的第一句"), next.lines)
        assertEquals(seg.lines.takeLast(2), next.background)
        assertTrue("each segment once", s.flush() == null)
    }

    @Test
    fun aLongPauseOrManySentencesCloseASegment() {
        val s = SegmentAssembler()
        assertNull(s.onLine(line(1, "Hi everyone, welcome back", 0, 2_000)))
        assertNull(s.onTick(5_000))
        val paused = s.onTick(8_100)
        assertEquals(listOf("Hi everyone, welcome back"), paused!!.lines)
        val t = SegmentAssembler()
        assertNull(t.onLine(line(1, "One.", 0, 1_000)))
        assertNull(t.onLine(line(2, "Two.", 1_000, 2_000)))
        assertNull(t.onLine(line(3, "Three.", 2_000, 3_000)))
        assertEquals(4, t.onLine(line(4, "Four.", 3_000, 4_000))!!.lines.size)
    }

    @Test
    fun garbleGateIsFormOnly() {
        assertTrue(GarbleGate.check("The river is half a metre higher than last month.", 0.9).pass)
        assertTrue(GarbleGate.check("桥下的河水比上个月涨了半米", 0.8).pass)
        assertEquals(listOf("low_confidence"), GarbleGate.check("桥下的河水比上个月涨了半米", 0.2).reasons)
        assertTrue("symbols" in GarbleGate.check("#@!~ ^^ ** // a", 0.9).reasons)
        assertTrue("broken_tokens" in GarbleGate.check("T h e r iver i s h a lf", 0.9).reasons)
        assertTrue("too_short" in GarbleGate.check("嗯", 0.9).reasons)
        assertTrue("mixed_script" in GarbleGate.check("桥a下 的b河 水", 0.9).reasons)
    }

    @Test
    fun textKeysIgnoreWidthCaseSpacesAndPunctuation() {
        assertEquals(SubtitleText.key("前方高能！"), SubtitleText.key("前方 高能"))
        assertEquals("helloworld2026", SubtitleText.key("Hello, ＷＯＲＬＤ ２０２６!"))
        assertEquals("今天天气好 Good day", SubtitleText.joinLines(listOf("今天天气好", "Good day")))
        assertEquals("今天天气好真的", SubtitleText.joinLines(listOf("今天天气好", "真的")))
    }
}

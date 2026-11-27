package com.cognitivefirewall.android.debug.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class StripChangeTest {
    private val w = 1080
    private val h = 140

    private fun gray(v: Int): Int = (0xFF shl 24) or (v.coerceIn(0, 255) shl 16) or (v.coerceIn(0, 255) shl 8) or v.coerceIn(0, 255)

    /**
     * A strip of a moving video: a smooth gradient that shifts with [phase], grain noise from [seed], and "glyphs" = white bars
     * with a black outline at the given x positions (a crude stand-in for a subtitle line).
     */
    private fun strip(glyphs: List<Int>, phase: Int, seed: Int, glyphWidth: Int = 26): IntArray {
        val r = Random(seed)
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) px[y * w + x] = gray(110 + (45 * kotlin.math.sin((x + phase) / 170.0)).toInt() + r.nextInt(-18, 19))
        for (gx in glyphs) {
            for (y in 40 until 100) for (x in gx - 4 until gx + glyphWidth + 4) if (x in 0 until w) px[y * w + x] = gray(0)
            for (y in 44 until 96) for (x in gx until gx + glyphWidth) if (x in 0 until w) px[y * w + x] = gray(250)
        }
        return px
    }

    private val lineA = (0 until 14).map { 200 + it * 48 }
    private val lineB = (0 until 11).map { 260 + it * 52 + (it % 3) * 9 }

    private fun thumb(px: IntArray) = StripChange.thumbOf(px, w, h)

    @Test
    fun thumbnailIsTinyAndBoxFiltered() {
        val t = thumb(strip(lineA, 0, 1))
        assertTrue(t.height in 28..35)
        assertEquals(1080 / 5, t.width)
    }

    @Test
    fun theSameSubtitleOverAMovingNoisyBackgroundIsUnchanged() {
        val ref = thumb(strip(lineA, 0, 1))
        val v = StripChange.compare(ref, thumb(strip(lineA, 40, 2)))
        assertFalse("distance ${v.distance}", v.changed)
        assertFalse(v.blank)
    }

    @Test
    fun aNewSubtitleIsAChange() {
        val ref = thumb(strip(lineA, 0, 1))
        val v = StripChange.compare(ref, thumb(strip(lineB, 30, 3)))
        assertTrue("distance ${v.distance}", v.changed)
        assertFalse(v.blank)
    }

    @Test
    fun aSubtitleThatDisappearsIsBlankAndOneThatAppearsIsAChange() {
        val withText = thumb(strip(lineA, 0, 1))
        val empty = thumb(strip(emptyList(), 10, 4))
        val gone = StripChange.compare(withText, empty)
        assertTrue(gone.changed)
        assertTrue("no ink ⇒ no OCR needed", gone.blank)
        val stillEmpty = StripChange.compare(empty, thumb(strip(emptyList(), 60, 5)))
        assertFalse(stillEmpty.changed)
        assertTrue(stillEmpty.blank)
        val appeared = StripChange.compare(empty, withText)
        assertTrue(appeared.changed)
        assertFalse(appeared.blank)
    }

    /** Small glyphs inside a dark background box (the box's edges dominate the edge map). */
    private fun boxed(glyphs: List<Int>, phase: Int, seed: Int): IntArray {
        val px = strip(emptyList(), phase, seed)
        for (y in 50 until 92) for (x in 180 until 900) px[y * w + x] = gray(35)
        for (gx in glyphs) for (y in 60 until 82) for (x in gx until gx + 14) if (x in 0 until w) px[y * w + x] = gray(245)
        return px
    }

    @Test
    fun aNewLineInTheSameBackgroundBoxIsAChange() {
        val a = (0 until 20).map { 200 + it * 34 }
        val b = (0 until 20).map { 217 + it * 34 }
        val ref = thumb(boxed(a, 0, 1))
        assertFalse("same boxed line", StripChange.compare(ref, thumb(boxed(a, 30, 2))).changed)
        val v = StripChange.compare(ref, thumb(boxed(b, 30, 3)))
        assertTrue("distance ${v.distance}, text change ${v.textChange}", v.changed)
    }

    @Test
    fun noReferenceOrAnotherSizeMeansRecognize() {
        val cur = thumb(strip(lineA, 0, 1))
        assertTrue(StripChange.compare(null, cur).changed)
        val other = StripChange.thumbOf(strip(lineA, 0, 1).copyOf(w * 120), w, 120)
        assertTrue(StripChange.compare(other, cur).changed)
    }
}

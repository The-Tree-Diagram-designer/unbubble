package com.cognitivefirewall.android.core.reading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 1.5 s dwell, its start and every reset. Fictional keys only; the gate never sees text. */
class DwellGateTest {
    private val k1 = "key-one"
    private val k2 = "key-two"

    @Test fun qualifiesAtExactly1500msFromTheFirstReadAndOnlyOnce() {
        val g = DwellGate()
        val a = g.onObservation(k1, 0)
        assertEquals(DwellPhase.PENDING, a.phase); assertEquals(0L, a.startAt); assertEquals(1_500L, a.nextCheckAt)
        assertFalse(g.onObservation(k1, 1_499).qualifiedNow)
        val q = g.onObservation(k1, 1_500)
        assertTrue(q.qualifiedNow); assertEquals(DwellPhase.DWELLED, q.phase); assertEquals(1_500L, q.dwellMs); assertNull(q.nextCheckAt)
        val later = g.onObservation(k1, 2_300)
        assertFalse("one analysis per dwell", later.qualifiedNow); assertEquals(DwellPhase.DWELLED, later.phase)
    }

    @Test fun aScrollRestartsTheCountFromTheScrollEventAndTheNextReadAdoptsItsKey() {
        val g = DwellGate()
        g.onObservation(k1, 0); g.onObservation(k1, 1_000)
        g.onScroll(1_200)
        assertEquals(DwellPhase.RESET, g.phase)
        val s = g.onObservation(k2, 1_800)
        assertEquals("start = the scroll event", 1_200L, s.startAt); assertEquals(600L, s.dwellMs)
        assertEquals(DwellResetCause.SCROLL, s.lastReset)
        assertFalse(g.onObservation(k2, 2_699).qualifiedNow)
        assertTrue(g.onObservation(k2, 2_700).qualifiedNow)
    }

    @Test fun continuousScrollingNeverQualifies() {
        val g = DwellGate()
        var t = 0L
        while (t < 6_000) {
            g.onScroll(t)
            assertFalse(g.onObservation("k$t", t + 250).qualifiedNow)
            t += 300
        }
    }

    @Test fun aTextChangeInPlaceRestartsAtTheReadThatSawIt() {
        val g = DwellGate()
        g.onObservation(k1, 0); g.onObservation(k1, 800)
        val c = g.onObservation(k2, 1_600)
        assertEquals(1_600L, c.startAt); assertEquals(DwellResetCause.TEXT_CHANGED, c.lastReset)
        assertFalse(g.onObservation(k2, 3_099).qualifiedNow)
        assertTrue(g.onObservation(k2, 3_100).qualifiedNow)
    }

    @Test fun aWindowChangeRestartsTheCountButTheSameWindowDoesNot() {
        val g = DwellGate()
        g.onWindow("w7:news", 0)
        g.onObservation(k1, 100)
        g.onWindow("w7:news", 900) // same window again: no reset
        assertTrue(g.onObservation(k1, 1_500).qualifiedNow)
        g.onWindow("w8:news", 2_000)
        val s = g.onObservation(k2, 2_200)
        assertEquals(2_000L, s.startAt); assertEquals(DwellResetCause.WINDOW, s.lastReset)
        assertTrue(g.onObservation(k2, 3_500).qualifiedNow)
    }

    @Test fun aBlindSpotLongerThan3sRestartsEvenWithTheSameKey() {
        val g = DwellGate()
        g.onObservation(k1, 0)
        val s = g.onObservation(k1, 3_500)
        assertEquals(3_500L, s.startAt); assertEquals(DwellResetCause.GAP, s.lastReset); assertFalse(s.qualifiedNow)
        assertTrue(g.onObservation(k1, 5_000).qualifiedNow)
    }

    @Test fun leaveForgetsEverything() {
        val g = DwellGate()
        g.onObservation(k1, 0)
        g.leave()
        assertEquals(DwellPhase.IDLE, g.phase)
        val s = g.onObservation(k1, 1_600)
        assertEquals("starts fresh, not from 0", 1_600L, s.startAt); assertFalse(s.qualifiedNow)
    }

    @Test fun settledMeansNoScrollWithin600ms() {
        val g = DwellGate()
        g.onScroll(1_000)
        assertFalse(g.onObservation(k1, 1_599).settled)
        assertTrue(g.onObservation(k1, 1_600).settled)
        assertTrue("no scroll ever = settled", DwellGate().onObservation(k1, 5).settled)
    }

    @Test fun scrollingBackToTheSameContentEarnsANewDwell() {
        val g = DwellGate()
        g.onObservation(k1, 0)
        assertTrue(g.onObservation(k1, 1_500).qualifiedNow)
        g.onScroll(2_000)
        g.onObservation(k1, 2_700)
        assertTrue("new (key, start) pair", g.onObservation(k1, 3_500).qualifiedNow)
    }

    @Test fun stabilityKeyIgnoresDigitChurnButNotWords() {
        val a = ReadingFingerprint.stabilityKey("虚构小镇的水车 3 分钟前 赞 12")
        val b = ReadingFingerprint.stabilityKey("虚构小镇的水车 4 分钟前 赞 15")
        val c = ReadingFingerprint.stabilityKey("虚构小镇的风车 4 分钟前 赞 15")
        assertEquals(a, b); assertNotEquals(a, c)
        assertFalse("a hash, not the text", a.contains("水车"))
    }

    @Test fun customConfigIsHonoured() {
        val g = DwellGate(DwellConfig(minDwellMs = 2_000, scrollSettleMs = 100, maxObservationGapMs = 10_000))
        g.onObservation(k1, 0)
        assertFalse(g.onObservation(k1, 1_999).qualifiedNow)
        assertTrue(g.onObservation(k1, 2_000).qualifiedNow)
    }
}

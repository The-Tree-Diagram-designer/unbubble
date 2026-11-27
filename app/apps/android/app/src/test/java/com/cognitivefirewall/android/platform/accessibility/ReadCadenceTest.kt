package com.cognitivefirewall.android.platform.accessibility

import android.view.accessibility.AccessibilityEvent
import com.cognitivefirewall.android.core.gating.DEFAULT_ELIGIBILITY_CONFIG
import com.cognitivefirewall.android.core.gating.EligibilityStateKind
import com.cognitivefirewall.android.core.gating.EligibilityTracker
import com.cognitivefirewall.android.core.gating.VisibilityObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scheduling rules of the event-driven reading companion. Pure: a fake monotonic
 * clock drives [ReadCadence] exactly like CfAccessibilityService does (fire the timer at nextAt(), read, report the
 * item key), and the real eligibility reducer checks that the reads it schedules are enough for an item to qualify.
 */
class ReadCadenceTest {
    @Test fun productionArticleReadsWaitForTheScrollToSettlePastTheOldFiveSecondCap() {
        val cadence = ReadCadence(ReadCadence.Config(requireScrollSettle = true))
        cadence.onPermittedForeground("com.example.article", 0)
        cadence.onContentEvent("com.example.article", scroll = true, now = 0)
        cadence.onContentEvent("com.example.article", scroll = true, now = 4_900)
        assertNull(cadence.reasonAt(5_000))
        assertEquals(5_500L, cadence.nextAt())
        cadence.onContentEvent("com.example.article", scroll = true, now = 5_400)
        assertNull(cadence.reasonAt(5_999))
        assertEquals(ReadCadence.Reason.EVENT, cadence.reasonAt(6_000))
    }
    private val pkg = "com.example.feed"
    private val other = "com.example.other"

    /** Drives the cadence like the service: a timer at nextAt(); a read reports [keyAt]; busy = pipeline processing. */
    private inner class Sim(val cadence: ReadCadence = ReadCadence(), var busy: () -> Boolean = { false }) {
        val reads = mutableListOf<Long>()
        val reasons = mutableListOf<ReadCadence.Reason>()
        val eligibility = EligibilityTracker()
        val outcomes = mutableListOf<EligibilityStateKind>()
        var now = 0L
        var keyAt: (Long) -> String? = { "item-A" }
        private var readsSinceEnter = 0

        fun enter(at: Long, p: String = pkg) {
            runUntil(at)
            if (p != cadence.activePackage) readsSinceEnter = 0
            cadence.onPermittedForeground(p, at)
        }

        fun event(at: Long, scroll: Boolean = false, p: String = pkg): Boolean {
            runUntil(at)
            return cadence.onContentEvent(p, scroll, at)
        }

        fun leave(at: Long) {
            runUntil(at)
            cadence.leave()
            eligibility.reset()
        }

        /** Fires every due timer up to [until] (inclusive), in time order. */
        fun runUntil(until: Long) {
            while (true) {
                val at = cadence.nextAt() ?: break
                if (at > until) break
                now = maxOf(now, at)
                val reason = cadence.reasonAt(now) ?: error("nextAt() $at but nothing due at $now")
                if (reason == ReadCadence.Reason.KEEP_FRESH && !busy()) {
                    cadence.onPipelineIdle()
                    continue
                }
                reasons += reason
                reads += now
                val key = keyAt(now)
                if (key != null) {
                    // ReadingCompanion: the first read after entering an app is not yet "foreground stable".
                    val r = eligibility.observe(
                        VisibilityObservation(key, 1.0, true, false, foregroundStable = readsSinceEnter > 0, offscreenPreload = false, secureOrBlackFrame = false, overlayOrShadeVisible = false, at = now),
                    )
                    outcomes += r.state
                }
                readsSinceEnter++
                cadence.onRead(now, key)
            }
            now = maxOf(now, until)
        }
    }

    @Test
    fun nothingIsScheduledWithoutAPermittedAppAndForeignEventsAreIgnored() {
        val c = ReadCadence()
        assertNull(c.nextAt())
        assertFalse(c.wantsContentEvents)
        assertFalse("no permitted app: content events are ignored", c.onContentEvent(pkg, scroll = false, now = 10))
        assertNull(c.nextAt())
        c.onPermittedForeground(pkg, 100)
        assertTrue(c.wantsContentEvents)
        val first = c.nextAt()!!
        assertFalse("another package's events never schedule anything", c.onContentEvent(other, scroll = true, now = 120))
        assertFalse(c.onContentEvent(null, scroll = false, now = 130))
        assertEquals(first, c.nextAt())
        c.leave()
        assertNull("leaving (other app, screen off, pause, gates closed) cancels everything", c.nextAt())
        assertFalse(c.wantsContentEvents)
        assertNull(c.reasonAt(10_000))
    }

    @Test
    fun enteringAPermittedAppReadsOnceAfterTheDebounceThenFollowsTheItemUntilItQualifiesAndStops() {
        val s = Sim()
        s.enter(1_000)
        s.runUntil(600_000) // ten static minutes
        val cfg = ReadCadence.Config()
        assertEquals("first read after the debounce", 1_000 + cfg.debounceMs, s.reads.first())
        assertTrue("the item qualified", EligibilityStateKind.QUALIFIED in s.outcomes)
        assertEquals("qualified exactly at the last dwell read", EligibilityStateKind.QUALIFIED, s.outcomes.last())
        assertTrue("a static screen costs a handful of reads, not one per second: ${s.reads}", s.reads.size <= 4)
        // Old behaviour for comparison: one structure read per 1 s tick = 600 reads in the same ten minutes.
        assertTrue(s.reads.zipWithNext { a, b -> b - a }.all { it < DEFAULT_ELIGIBILITY_CONFIG.maxContentAgeMs })
    }

    @Test
    fun aBurstOfContentEventsIsDebouncedIntoOneRead() {
        val s = Sim()
        s.enter(0)
        s.runUntil(10_000) // settled on item-A
        val settledReads = s.reads.size
        s.keyAt = { "item-A" } // the burst does not change our item (e.g. a like counter elsewhere)
        for (t in 20_000L..20_300L step 50) assertTrue(s.event(t))
        s.runUntil(20_699)
        assertEquals("no read while the burst is still settling", settledReads, s.reads.size)
        s.runUntil(30_000)
        assertEquals("exactly one read for the whole burst (same item ⇒ no new follow-ups)", settledReads + 1, s.reads.size)
        assertEquals(20_300 + ReadCadence.Config().debounceMs, s.reads.last())
    }

    @Test
    fun continuousChurnStillReadsButAtMostEveryMaxEventWait() {
        val s = Sim()
        s.enter(0)
        s.runUntil(10_000)
        val before = s.reads.size
        s.keyAt = { "item-A" }
        // An animation changes content every 100 ms for 10 s: the debounce alone would never fire.
        var t = 10_000L
        while (t < 20_000L) {
            s.event(t)
            t += 100
        }
        val cfg = ReadCadence.Config()
        val during = s.reads.filter { it in 10_000L until 20_000L }
        assertTrue("churn still gets reads: $during", during.isNotEmpty())
        assertTrue("…but at most one per maxEventWait: $during", during.size <= (10_000 / cfg.maxEventWaitMs).toInt() + 1)
        assertTrue(s.reads.size > before)
    }

    @Test
    fun rapidScrollingIsNotReadUntilTheScrollingStops() {
        val s = Sim()
        s.enter(0)
        s.runUntil(10_000)
        val before = s.reads.size
        var n = 0
        s.keyAt = { "post-${it / 1_000}" } // every scroll position shows another post
        // Scroll events every 150 ms for 3 s (rapid scrolling).
        var t = 10_000L
        while (t <= 13_000L) {
            s.event(t, scroll = true)
            t += 150
            n++
        }
        assertEquals("no read during rapid scrolling", before, s.reads.count { it <= 13_000L })
        s.runUntil(13_000 + ReadCadence.Config().scrollQuietMs)
        assertEquals("one read once the scrolling settled", before + 1, s.reads.size)
        assertTrue(n > 15)
    }

    @Test
    fun endlessScrollingIsStillReadAtMostEveryMaxScrollWait() {
        val s = Sim()
        s.enter(0)
        s.runUntil(10_000)
        val cfg = ReadCadence.Config()
        s.keyAt = { "post-$it" }
        var t = 10_000L
        while (t < 40_000L) {
            s.event(t, scroll = true)
            t += 200
        }
        val during = s.reads.filter { it in 10_000L until 40_000L }
        assertTrue("bounded: $during", during.size <= 2 * (30_000 / cfg.maxScrollWaitMs).toInt() + 2)
    }

    @Test
    fun aNewItemAfterScrollingGetsDwellAlignedFollowUpsAndQualifies() {
        val s = Sim()
        s.enter(0)
        s.keyAt = { if (it < 20_000) "item-A" else "item-B" }
        s.runUntil(19_000)
        val qualifiedBefore = s.outcomes.count { it == EligibilityStateKind.QUALIFIED }
        s.event(20_000, scroll = true)
        s.runUntil(60_000)
        val qualifiedAfter = s.outcomes.count { it == EligibilityStateKind.QUALIFIED }
        assertEquals("item-B qualified too", qualifiedBefore + 1, qualifiedAfter)
        val bReads = s.reads.filter { it >= 20_000 }
        assertTrue("item-B: first read + follow-ups, then quiet: $bReads", bReads.size in 2..4)
        assertTrue(bReads.zipWithNext { a, b -> b - a }.all { it < DEFAULT_ELIGIBILITY_CONFIG.maxContentAgeMs })
    }

    @Test
    fun keepFreshReadsOnlyWhileThePipelineIsBusyAndBounded() {
        var busyUntil = 9_000L
        val s = Sim()
        s.busy = { s.now < busyUntil }
        s.enter(0)
        s.runUntil(60_000)
        val keepFresh = s.reasons.count { it == ReadCadence.Reason.KEEP_FRESH }
        assertTrue("kept fresh while the relay request was in flight: ${s.reads}", keepFresh >= 2)
        assertTrue("no read after the pipeline went idle", s.reads.last() < busyUntil + ReadCadence.Config().keepFreshMs)
        assertTrue(
            "gaps stay inside the coordinator's continuity window while busy",
            s.reads.zipWithNext { a, b -> b - a }.all { it < DEFAULT_ELIGIBILITY_CONFIG.maxContentAgeMs },
        )
        // A pipeline that never goes idle (hung request) is not kept fresh forever.
        busyUntil = Long.MAX_VALUE
        val s2 = Sim()
        s2.busy = { true }
        s2.enter(0)
        s2.runUntil(600_000)
        assertTrue("bounded by maxKeepFreshMs: ${s2.reads.size}", s2.reads.last() <= ReadCadence.Config().maxKeepFreshMs + 5_000)
    }

    @Test
    fun readsAreNeverCloserThanTheMinimumInterval() {
        val s = Sim()
        s.enter(0)
        s.keyAt = { "k$it" } // every read sees a new key (worst case for follow-ups)
        var t = 0L
        while (t < 30_000) {
            s.event(t)
            t += 37
        }
        s.runUntil(40_000)
        val minGap = s.reads.zipWithNext { a, b -> b - a }.minOrNull() ?: Long.MAX_VALUE
        assertTrue("min gap $minGap", minGap >= ReadCadence.Config().minIntervalMs)
    }

    @Test
    fun leavingDropsPendingWorkAndReenteringStartsOver() {
        val s = Sim()
        s.enter(0)
        s.event(5_000)
        s.leave(5_100) // e.g. the screen went off or another app came to the front
        val n = s.reads.size
        s.runUntil(60_000)
        assertEquals("nothing runs after leaving", n, s.reads.size)
        s.enter(70_000)
        s.runUntil(80_000)
        assertTrue("re-entering reads again", s.reads.size > n)
        assertEquals(70_000 + ReadCadence.Config().debounceMs, s.reads[n])
    }

    @Test
    fun switchingToAnotherPermittedAppRestartsTheCadenceForThatApp() {
        val c = ReadCadence()
        c.onPermittedForeground(pkg, 0)
        c.onRead(400, "a")
        c.onPermittedForeground(other, 500)
        assertEquals(other, c.activePackage)
        assertFalse("the previous app's events no longer count", c.onContentEvent(pkg, false, 600))
        assertTrue(c.onContentEvent(other, false, 600))
    }

    @Test
    fun noItemIsRetriedABoundedNumberOfTimesThenReadsWaitForAnEvent() {
        val s = Sim()
        s.keyAt = { null } // no text and no media region in the permitted window
        s.enter(0)
        s.runUntil(600_000)
        assertEquals("first read + maxEmptyRetries", 1 + ReadCadence.Config().maxEmptyRetries, s.reads.size)
        s.event(700_000)
        s.runUntil(800_000)
        assertEquals("a new event re-arms the retries", 2 + 2 * ReadCadence.Config().maxEmptyRetries, s.reads.size)
    }

    /** Regression: a freshly launched app was read before its feed existed and then never again. */
    @Test
    fun aWindowStillLayingOutIsRetriedAndItsItemThenQualifies() {
        val s = Sim()
        s.keyAt = { if (it < 1_000) null else "item-A" } // the first read races the app's first layout
        s.enter(0)
        s.runUntil(60_000)
        assertTrue("qualified after the retry: ${s.reads} ${s.outcomes}", EligibilityStateKind.QUALIFIED in s.outcomes)
    }

    @Test
    fun theConfigKeepsObservationGapsInsideTheContinuityWindow() {
        val cfg = ReadCadence.Config()
        assertTrue(cfg.dwellFollowUpMs < DEFAULT_ELIGIBILITY_CONFIG.maxContentAgeMs)
        assertTrue(cfg.keepFreshMs < DEFAULT_ELIGIBILITY_CONFIG.maxContentAgeMs)
        assertTrue(cfg.dwellSpanMs >= DEFAULT_ELIGIBILITY_CONFIG.minDwellMs)
        assertTrue(cfg.enterDwellSpanMs >= cfg.dwellFollowUpMs + DEFAULT_ELIGIBILITY_CONFIG.minDwellMs)
        assertTrue(runCatching { ReadCadence.Config(dwellFollowUpMs = 3_000) }.isFailure)
    }

    @Test
    fun contentEventsAreSubscribedOnlyWhileWanted() {
        val metadata = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED
        val on = ContentEventSubscription.eventTypes(metadata, wantContent = true)
        assertEquals(metadata or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED, on)
        assertEquals(metadata, ContentEventSubscription.eventTypes(on, wantContent = false))
        assertEquals("metadata events are never dropped", metadata, ContentEventSubscription.eventTypes(0, wantContent = false))
        assertTrue(ContentEventSubscription.isContentEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED))
        assertTrue(ContentEventSubscription.isContentEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
        assertFalse(ContentEventSubscription.isContentEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        assertFalse(ContentEventSubscription.isContentEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    }
}

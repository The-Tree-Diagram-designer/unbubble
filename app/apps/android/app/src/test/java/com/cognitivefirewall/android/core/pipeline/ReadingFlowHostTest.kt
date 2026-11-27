package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.SentencePosition
import com.cognitivefirewall.android.core.reading.ReadingPipeline
import com.cognitivefirewall.android.core.reading.ReadingReminder
import com.cognitivefirewall.android.core.reading.ReadingUnit
import com.cognitivefirewall.android.core.reading.UnitAnalyzer
import com.cognitivefirewall.android.core.reading.UnitJudgment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reading flow's host (lazy build on a ready model, the authorizer, the hold decision, the text-free memory
 * round trip, clear) and the redaction-only constructor of [RedactedRead]. A scripted analyzer, invented texts only.
 */
class ReadingFlowHostTest {
    private val salt = "test-salt-0123456789abcdef"
    private val app = "org.example.feed"
    private val a = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。"
    /** What the flow sees of [a]: redaction normalizes the text (full-width punctuation and the like). */
    private val aN = RedactedRead.redact(app, null, a, 0)!!.read.visibleText.trim()

    private var ready = true
    private var now = 0L
    private var calls = 0
    private val sunk = ArrayList<ReadingReminder>()
    private val afterReads = ArrayList<Long>()
    private var released = 0
    private var dropped = 0
    private val saved = ArrayList<ReadingMemorySnapshot>()
    private var memoryCleared = 0

    private val analyzer = UnitAnalyzer { unit: ReadingUnit ->
        calls++
        val at = unit.text.indexOf(aN)
        val vs = if (at < 0) emptyList() else listOf(ClaimVerdict(ClaimVerdictKind.NUDGE, 0, 1, ClaimScope.MAIN_CLAIM,
            SentencePosition(1, "s01", at, at + aN.length, false), aN, 5, "nudge.unsourced_claim", null, true, true))
        UnitJudgment(vs, if (vs.isEmpty()) "no_nudge" else "nudge", 1, 1_000_000, false)
    }

    private val delivery = object : ReadingDelivery {
        override fun afterRead(holdMs: Long) { afterReads.add(holdMs) }
        override fun releaseHeld() { released++ }
        override fun dropHeld() { dropped++ }
    }

    private val memory = object : ReadingMemory {
        override fun save(snapshot: ReadingMemorySnapshot) { saved.add(snapshot) }
        override fun clear() { memoryCleared++ }
    }

    private fun host(restore: ReadingMemorySnapshot? = null) = ReadingFlowHost(
        modelReady = { ready },
        open = { ports -> ReadingPipeline(ports = ports, analyzer = analyzer, sink = { sunk.add(it) }, salt = salt, wallClock = { 5_000_000L }) },
        delivery = delivery,
        mono = { now },
        memory = memory,
        restore = restore,
    )

    private fun read(text: String, at: Long) = RedactedRead.redact(app, null, text, at, container = "w1:list")!!

    private val yes: (String) -> Boolean = { true }

    @Test fun noModelMeansNoPipelineAndNoAnalysis() {
        ready = false
        val h = host()
        assertFalse(h.available)
        h.onRead(read(a, 0), yes); h.onRead(read(a, 1_600), yes)
        assertNull(h.current); assertEquals(0, calls); assertTrue(afterReads.isEmpty())
    }

    @Test fun aDwelledReadIsAnalysedOnceDeliveredAtOnceAndRemembered() {
        val h = host()
        h.onRead(read(a, 0), yes)
        now = 1_500
        h.onRead(read(a, 1_500), yes)
        assertEquals(1, calls); assertEquals(1, sunk.size)
        assertEquals(listOf(0L), afterReads) // no scroll: notify as soon as the unit is judged
        val last = saved.last()
        assertEquals(1, last.seen.size); assertEquals(1, last.delivered.size)
        assertTrue("text-free memory", last.delivered.none { it.contains("水车") } && last.toString().none { it == '水' })
    }

    @Test fun aScrollDuringTheModelRunHoldsTheNotification() {
        val h = host()
        h.onRead(read(a, 0), yes)
        h.noteEvent(ReadingEvent.SCROLL, 1_550) // the user scrolls on while the model runs (queued behind the read)
        now = 1_600
        h.onRead(read(a, 1_500), yes)
        assertEquals(listOf(ReadingFlowHost.MAX_HOLD_MS), afterReads)
        // the next settled read (≥ 600 ms after the scroll) releases it; so does leaving the app
        val before = released
        h.onRead(read(a, 2_300), yes)
        assertTrue(released > before)
        val beforeLeave = released
        h.onEvent(ReadingEvent.LEAVE, 2_400)
        assertEquals(beforeLeave + 1, released)
    }

    @Test fun theAuthorizerIsAskedAndANoMeansNothingIsAnalysed() {
        val h = host()
        val asked = ArrayList<String>()
        val no: (String) -> Boolean = { asked += it; false }
        h.onRead(read(a, 0), no); h.onRead(read(a, 1_500), no)
        assertEquals(0, calls); assertTrue(asked.isNotEmpty() && asked.all { it == app })
        // outside a read the ports say no (nothing can be presented between reads)
        assertFalse(h.authorized(app))
    }

    @Test fun restoredKeysKeepTheSameSentenceFromBeingRemindedAgain() {
        val first = host()
        first.onRead(read(a, 0), yes); now = 1_500; first.onRead(read(a, 1_500), yes)
        val snapshot = saved.last()
        sunk.clear(); afterReads.clear()
        // a new process: same install salt, restored memory
        val second = host(restore = snapshot)
        second.onRead(read("（另一屏）$a", 10_000), yes); now = 11_500; second.onRead(read("（另一屏）$a", 11_500), yes)
        assertEquals(2, calls) // a different unit is analysed...
        assertTrue("...but the same sentence is not reminded twice", sunk.isEmpty())
        assertTrue(second.current!!.seen.entries().map { it.key }.containsAll(snapshot.seen.map { it.key }))
    }

    @Test fun clearDropsHeldNotificationsTheMemoryAndTheStore() {
        val h = host()
        h.onRead(read(a, 0), yes); now = 1_500; h.onRead(read(a, 1_500), yes)
        h.clear()
        assertEquals(1, dropped); assertEquals(1, memoryCleared)
        assertEquals(0, h.current!!.seen.size); assertTrue(h.current!!.deliveredKeys().isEmpty())
    }

    @Test fun aDwelledOcrReadIsAnalysedOnceFromOneCall() {
        val h = host()
        now = 9_000
        h.onDwelledRead(RedactedRead.redact(app, null, a, 9_000, container = "ocr:k1")!!, yes)
        assertEquals(1, calls); assertEquals(1, sunk.size)
    }

    @Test fun invalidateRebuildsThePipelineAndCarriesTheMemoryOver() {
        val h = host()
        h.onRead(read(a, 0), yes); now = 1_500; h.onRead(read(a, 1_500), yes)
        val old = h.current
        h.invalidate()
        h.onRead(read(a, 20_000), yes)
        assertNotNull(h.current); assertTrue(old !== h.current)
        assertEquals(1, h.current!!.deliveredKeys().size)
    }

    @Test fun redactedReadRedactsAndRefusesSensitiveScreens() {
        val r = RedactedRead.redact(app, "联系 13812345678", "请发邮件到 someone@example.com 或打 13812345678。$a", 0)!!
        assertFalse(r.read.visibleText.contains("13812345678")); assertFalse(r.read.visibleText.contains("someone@example.com"))
        assertFalse(r.read.title!!.contains("13812345678")); assertTrue(r.redactions >= 3)
        assertFalse("toString has no text", r.toString().contains("邮件"))
        assertNull(RedactedRead.redact(app, null, "   ", 0))
        assertNull("a bank screen is never read", RedactedRead.redact(app, null, "Checking ****1234\nAvailable balance $2,500.00\nRecent transactions\n10/12 Coffee -4.50\n10/11 Payroll +3,000.00", 0))
        assertNull("nor a sensitive title", RedactedRead.redact(app, "Code 482913 is your Example code\nUse 771204 as your verification code", a, 0))
    }
}

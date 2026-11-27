package com.cognitivefirewall.android.core.reading

import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.SentencePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reading flow end to end with a scripted analyzer (no model): privacy gate, dwell, sessions, hold / release, power,
 *  seen reuse, de-duplication, counters. Fictional texts only. */
class ReadingPipelineTest {
    private val salt = "test-salt-0123456789abcdef"
    private val app = "org.example.news"
    private val a = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。"
    private val b = "公告还称，停转是因为河道里的淤泥让水位下降了百分之四十。"
    private val c = "镇长认为，这个办法能让全镇的用水量减少一半。"

    private var allowed = true
    private var power: PowerHint? = null
    private val delivered = ArrayList<ReadingReminder>()
    private var calls = 0

    /** Nudges every target sentence present in the unit; [scam] adds a POST verdict; [unlocated] adds a sentence-less nudge. */
    private inner class Scripted(val targets: List<String>, val scam: Boolean = false, val unlocated: Boolean = false, val fake: Boolean = false, val nanos: Long = 150_000_000) : UnitAnalyzer {
        override fun analyze(unit: ReadingUnit): UnitJudgment {
            calls++
            val vs = ArrayList<ClaimVerdict>()
            if (scam) vs.add(ClaimVerdict(ClaimVerdictKind.SCAM_VERIFY, null, 1, ClaimScope.POST, null, null, null, "scam.verify", null, null, false))
            targets.forEachIndexed { i, t ->
                val at = unit.text.indexOf(t)
                if (at >= 0) vs.add(ClaimVerdict(ClaimVerdictKind.NUDGE, i, targets.size, ClaimScope.MAIN_CLAIM,
                    SentencePosition(i + 1, "s0${i + 1}", at, at + t.length, false), t, 5, "nudge.unsourced_claim", null, true, i == 0))
            }
            if (unlocated) vs.add(ClaimVerdict(ClaimVerdictKind.NUDGE, 0, 1, ClaimScope.INCIDENTAL_SENTENCE, null, null, 5, "nudge.incidental_level5", null, true, true))
            return UnitJudgment(vs, if (vs.isEmpty()) "no_nudge" else "nudge", 1, nanos, false, fake)
        }
    }

    private fun pipeline(analyzer: UnitAnalyzer) = ReadingPipeline(
        ports = object : ReadingPorts {
            override fun authorized(appId: String) = allowed
            override fun power() = power
        },
        analyzer = analyzer, sink = { delivered.add(it) }, salt = salt, wallClock = { 1_000_000L },
    )

    private fun read(text: String, at: Long, title: String? = "虚构青石镇水车停转的说明", full: String? = null, appId: String = app) =
        ScreenRead(appId, title, text, full, "w7:list", at = at)

    @Test fun noAuthorizedSessionMeansNothingIsAnalysed() {
        allowed = false
        val p = pipeline(Scripted(listOf(a)))
        p.onRead(read(a, 0, title = null)); p.onRead(read(a, 1_600, title = null))
        assertEquals(0, calls); assertTrue(delivered.isEmpty())
        assertEquals(2L, p.counters.get("skipped_not_authorized")); assertEquals(DwellPhase.IDLE, p.dwell.phase)
    }

    @Test fun aFeedItemIsJudgedAfterTheDwellAndShownAtOnceAndOnlyOnce() {
        val p = pipeline(Scripted(listOf(a)))
        assertNull(p.onRead(read(a, 0, title = null)).judgment)
        val o = p.onRead(read(a, 1_500, title = null))
        assertEquals(1, calls); assertEquals(1, o.delivered.size); assertEquals(a, delivered.single().verdict.sentenceText)
        // scroll away and back: a new dwell, the same text -> the seen memory answers, the reminder is not repeated
        p.onScroll(2_000)
        p.onRead(read(a, 2_700, title = null))
        val again = p.onRead(read(a, 3_500, title = null))
        assertTrue(again.reused); assertEquals(1, calls); assertEquals(1, delivered.size)
        assertEquals(1L, p.counters.get("skipped_seen")); assertEquals(1L, p.counters.get("reminders_deduped"))
    }

    @Test fun anArticleIsReJudgedWhenANewClaimScrollsIn() {
        val p = pipeline(Scripted(listOf(b)))
        p.onRead(read(a, 0)); p.onRead(read(a, 1_500))
        assertEquals(1, calls); assertTrue(delivered.isEmpty())
        p.onScroll(2_000)
        val o = p.onRead(read(b, 2_700)) // settled (700 ms after the scroll), no new 1.5 s needed in the session
        assertEquals(2, calls); assertEquals(b, o.delivered.single().verdict.sentenceText)
        assertEquals(1L, p.counters.get("sessions_opened")); assertEquals(1L, p.counters.get("stitch_appends"))
    }

    @Test fun aVerdictOnASentenceNotYetOnScreenWaitsForIt() {
        val p = pipeline(Scripted(listOf(c)))
        val body = listOf(a, b, c).joinToString("\n")
        p.onRead(read(a, 0, full = body)); p.onRead(read(a, 1_500, full = body))
        assertEquals(1, calls); assertTrue("c is judged but not on screen yet", delivered.isEmpty())
        assertEquals(1L, p.counters.get("reminders_held"))
        p.onScroll(2_000)
        p.onRead(read(b, 2_700, full = body))
        assertTrue(delivered.isEmpty())
        p.onScroll(3_000)
        val o = p.onRead(read(c, 3_700, full = body))
        assertEquals(c, o.delivered.single().verdict.sentenceText); assertEquals(1, calls)
        assertEquals(1L, p.counters.get("reminders_released"))
    }

    @Test fun heldVerdictsAreDroppedWhenTheSessionEnds() {
        val p = pipeline(Scripted(listOf(c)))
        val body = listOf(a, b, c).joinToString("\n")
        p.onRead(read(a, 0, full = body)); p.onRead(read(a, 1_500, full = body))
        p.onRead(read(c, 2_000, appId = "org.example.other", title = null))
        assertTrue(delivered.isEmpty()); assertEquals(1L, p.counters.get("reminders_dropped_unseen"))
        assertEquals(1L, p.counters.get("sessions_ended_app"))
    }

    @Test fun scamIsShownAtOnceAndAnUnlocatedVerdictWaitsForTheWholeUnit() {
        val p = pipeline(Scripted(emptyList(), scam = true, unlocated = true))
        val body = listOf(a, b).joinToString("\n")
        p.onRead(read(a, 0, full = body))
        val o = p.onRead(read(a, 1_500, full = body))
        assertEquals(listOf(ClaimVerdictKind.SCAM_VERIFY), o.delivered.map { it.verdict.kind })
        p.onScroll(2_000)
        val o2 = p.onRead(read(b, 2_700, full = body))
        assertEquals(ClaimScope.INCIDENTAL_SENTENCE, o2.delivered.single().verdict.scope)
    }

    @Test fun powerSavingPausesJudgmentsWithoutUsingTheCap() {
        val p = pipeline(Scripted(listOf(a)))
        power = PowerHint(batterySaver = true, levelPct = 60)
        p.onRead(read(a, 0)); p.onRead(read(a, 1_500))
        assertEquals(0, calls); assertEquals(1L, p.counters.get("skipped_power"))
        power = PowerHint(batterySaver = true, levelPct = 60, charging = true)
        p.onRead(read(a, 2_500))
        assertEquals("charging overrides Battery Saver", 1, calls)
        power = PowerHint(userSaver = true, charging = true)
        p.onScroll(3_000); p.onRead(read(b, 3_700))
        assertEquals("the user's own switch always pauses", 1, calls)
        power = PowerHint(levelPct = 10); p.onScroll(4_000); p.onRead(read(c, 4_700)); assertEquals(1, calls)
        power = PowerHint(hot = true); p.onScroll(5_000); p.onRead(read(c, 5_700)); assertEquals(1, calls)
        power = PowerHint(hot = true, charging = true); p.onScroll(6_000); p.onRead(read(c, 6_700)); assertEquals("heat pauses while charging", 1, calls)
        power = null; p.onScroll(7_000); p.onRead(read(c, 7_700)); assertEquals("back to normal: the paused claims are judged", 2, calls)
    }

    @Test fun fakeResultsAreMarked() {
        val p = pipeline(Scripted(listOf(a), fake = true))
        p.onRead(read(a, 0, title = null)); p.onRead(read(a, 1_500, title = null))
        assertTrue(delivered.single().fake); assertEquals(1L, p.counters.get("reminders_fake")); assertEquals(1L, p.counters.get("analysis_fake"))
    }

    @Test fun consentLostBeforeDeliveryMeansNothingIsShown() {
        val p = pipeline(object : UnitAnalyzer {
            override fun analyze(unit: ReadingUnit): UnitJudgment { allowed = false; return Scripted(listOf(a)).analyze(unit) }
        })
        p.onRead(read(a, 0, title = null)); p.onRead(read(a, 1_500, title = null))
        assertTrue(delivered.isEmpty())
    }

    @Test fun energyCountersAreCountsOnly() {
        val p = pipeline(Scripted(listOf(a)))
        p.onRead(read(a, 0, title = null)); p.onRead(read(a, 1_500, title = null))
        val snap = p.counters.snapshot()
        assertEquals(ReadingCounters.NAMES, snap.keys.toList())
        assertEquals(1L, snap["model_calls"]); assertEquals(150L, snap["model_ms_total"]); assertEquals(1L, snap["model_ms_le_200"])
        assertEquals(1L, snap["analyses"]); assertEquals(2L, snap["observations"]); assertEquals(1L, snap["dwell_qualified"])
        assertEquals(1L, snap["skipped_not_dwelled"])
        assertThrows(IllegalArgumentException::class.java) { p.counters.count("text:$a") }
        p.counters.decodeFlag("something_new", 2); assertEquals(2L, p.counters.get("decode_other"))
    }

    @Test fun aFictionSiteIsNeverAnalysed() {
        val p = pipeline(Scripted(listOf(a)))
        val onSite = { at: Long -> ScreenRead("com.android.chrome", null, a, null, "w1", host = "www.jjwxc.net", at = at) }
        p.onRead(onSite(0)); p.onRead(onSite(1_600))
        assertEquals(0, calls); assertEquals(2L, p.counters.get("skipped_literature_site")); assertEquals(DwellPhase.IDLE, p.dwell.phase)
        val other = { at: Long -> ScreenRead("com.android.chrome", null, a, null, "w1", host = "news.example.com", at = at) }
        p.onRead(other(2_000)); p.onRead(other(3_500))
        assertEquals("other sites are read as usual", 1, calls)
    }

    @Test fun aSessionThatScoresAsFictionStaysSkipped() {
        val p = pipeline(Scripted(listOf(a)))
        val chapter = "第十二章 渡口\n他说：“走吧。”\n“再等等，”她说。\n他问：“船呢？”\n“快到了，”她低声道。\n$a"
        p.onRead(read(chapter, 0, title = "虚构小说")); p.onRead(read(chapter, 1_500, title = "虚构小说"))
        assertEquals(0, calls); assertEquals(1L, p.counters.get("skipped_literature_text"))
        p.onScroll(2_000)
        p.onRead(read(b, 2_700, title = "虚构小说")) // no cue on this screen, but the session is fiction
        assertEquals(0, calls); assertEquals(2L, p.counters.get("skipped_literature_text")); assertTrue(delivered.isEmpty())
    }

    @Test fun clearForgetsTheSeenMemoryAndDeduplication() {
        val p = pipeline(Scripted(listOf(a)))
        p.onRead(read(a, 0, title = null)); p.onRead(read(a, 1_500, title = null))
        p.clear()
        assertEquals(0, p.seen.size)
        p.onRead(read(a, 10_000, title = null)); p.onRead(read(a, 11_500, title = null))
        assertEquals(2, calls); assertEquals(2, delivered.size)
        assertFalse(delivered.any { it.toString().contains("水车") })
    }
}

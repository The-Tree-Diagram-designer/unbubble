package com.cognitivefirewall.android.ui.reminder

import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.SearchLead
import com.cognitivefirewall.android.core.contracts.SentencePosition
import com.cognitivefirewall.android.core.reading.ReadingReminder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ClaimVerdict (reading flow) -> ReminderPostUi (screens): the hand-over layer. Fictional sentences only. */
class ReadingRemindersTest {
    private val body = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。\n公告还称，停转是因为河道里的淤泥让水位下降了百分之四十。\n镇长认为，这个办法能让全镇的用水量减少一半。"
    private val s1 = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。"
    private val s2 = "公告还称，停转是因为河道里的淤泥让水位下降了百分之四十。"
    private val s3 = "镇长认为，这个办法能让全镇的用水量减少一半。"

    private fun at(s: String, index: Int): SentencePosition {
        val i = body.indexOf(s)
        return SentencePosition(index, "s%02d".format(index), i, i + s.length, false)
    }

    private fun nudge(s: String, claim: Int, impact: String = "med_drugs", level: Int = 5, f7: String = "L_none", f9: String = "none", f2: String = "asserts_own") =
        ClaimVerdict(ClaimVerdictKind.NUDGE, claim, 3, ClaimScope.MAIN_CLAIM, at(s, claim + 1), s, level, "nudge.unsourced_claim", null, true, claim == 0,
            impact = impact, f2 = f2, f7 = f7, f8 = "not_specific", f9 = f9)

    private fun trace(s: String, claim: Int, lead: SearchLead, f8: String) =
        ClaimVerdict(ClaimVerdictKind.NEEDS_TRACE, claim, 3, ClaimScope.MAIN_CLAIM, at(s, claim + 1), s, 4, "trace." + lead.name.lowercase(), lead, true, false,
            impact = "act_on_rules_or_vote", f2 = "asserts_own", f7 = "L_none", f8 = f8, f9 = "none")

    private val scamVerify = ClaimVerdict(ClaimVerdictKind.SCAM_VERIFY, null, 1, ClaimScope.POST, null, null, null, "scam.verify", SearchLead.PUBLIC_CHANNEL, null, false)
    private val scamWarning = ClaimVerdict(ClaimVerdictKind.SCAM_WARNING, null, 1, ClaimScope.POST, null, null, null, "scam.warning", null, null, false)
    private val incidental = ClaimVerdict(ClaimVerdictKind.NUDGE, 0, 1, ClaimScope.INCIDENTAL_SENTENCE, null, null, 5, "nudge.incidental_level5", null, true, true, impact = "ordinary_choice")

    private fun post(vararg v: ClaimVerdict, fake: Boolean = false) =
        ReadingReminderAdapter.post(v.toList(), "rd_s1_1500_0", "org.example.news", "Example News", 1_700_000_000_000L, "p1", fake)

    @Test fun aNudgeBecomesOneItemWithItsConsequenceAndFactLine() {
        val r = post(nudge(s1, 0))
        val p = r.post!!
        val item = p.claims.single()
        assertEquals(ReminderKind.NUDGE, item.kind)
        assertEquals(s1, item.sentence)
        assertEquals(ConsequenceKey.C1, item.consequence) // F6a med_drugs, carried by the new ClaimVerdict.impact
        assertEquals(ReasonKey.R1H, item.reason) // F7 L_none on a health consequence
        assertEquals(5, item.level)
        assertFalse("never the SP3 line on an ordinary post", item.authorOwnSide)
        assertEquals("org.example.news", p.appPackage); assertEquals("Example News", p.appLabel); assertEquals("p1", p.sessionId)
        assertFalse(p.sample); assertFalse(p.whoRight); assertFalse(r.scamWarning); assertTrue(r.dropped.isEmpty())
    }

    @Test fun theUiRowRulesReadTheCarriedFacts() {
        assertEquals(ReasonKey.R2, post(nudge(s1, 0, impact = "hostility", level = 4, f9 = "generalised")).post!!.claims.single().reason)
        assertEquals(ReasonKey.R4, post(nudge(s1, 0, impact = "hostility", level = 4, f7 = "L_hearsay")).post!!.claims.single().reason)
        assertEquals(ReasonKey.R12, post(nudge(s1, 0, impact = "own_money", level = 4, f2 = "unsourced_news")).post!!.claims.single().reason)
    }

    @Test fun traceVerdictsBecomeLookUpItemsWithClueFreeRows() {
        assertEquals(LookUpKey.T3, post(trace(s2, 1, SearchLead.PUBLIC_RECORD, "public_record_expected")).post!!.claims.single().lookUp)
        assertEquals(LookUpKey.T1N, post(trace(s2, 1, SearchLead.NAMED_SOURCE, "named_primary_source")).post!!.claims.single().lookUp)
        assertEquals(LookUpKey.T1N, post(trace(s2, 1, SearchLead.NAMED_REPORT, "not_specific")).post!!.claims.single().lookUp)
        assertEquals(LookUpKey.T6, post(trace(s2, 1, SearchLead.SHOWN_ORIGINAL, "not_specific")).post!!.claims.single().lookUp)
        assertEquals(LookUpKey.T5, post(trace(s2, 1, SearchLead.ATTRIBUTION, "attribution_doubt")).post!!.claims.single().lookUp)
        val item = post(trace(s2, 1, SearchLead.PUBLIC_RECORD, "public_record_expected")).post!!.claims.single()
        assertNull("no clue text from the model", item.clue)
        assertTrue(item.searchTerms!!.isNotBlank())
    }

    @Test fun nudgesComeFirstInPostOrderThenLookUpItems() {
        val p = post(trace(s1, 0, SearchLead.PUBLIC_RECORD, "public_record_expected"), nudge(s3, 2), nudge(s2, 1)).post!!
        assertEquals(listOf(s2, s3, s1), p.claims.map { it.sentence })
        assertEquals(listOf(ReminderKind.NUDGE, ReminderKind.NUDGE, ReminderKind.LOOK_UP), p.claims.map { it.kind })
    }

    @Test fun whatTheUiCannotMarkIsCountedNotShown() {
        val r = post(incidental, scamVerify)
        assertNull(r.post)
        assertEquals(mapOf(ReadingReminderAdapter.NO_SENTENCE to 1, ReadingReminderAdapter.PAY_CHECK_NO_SENTENCE to 1), r.dropped)
        val unlocated = nudge(s1, 0).copy(sentence = SentencePosition(1, "s01", -1, -1, false), sentenceText = null)
        assertNull(post(unlocated).post)
    }

    @Test fun aScamWarningGoesToTheAlertAndCarriesNoFactItems() {
        val r = post(scamWarning, nudge(s1, 0))
        assertTrue(r.scamWarning); assertNull(r.post)
        assertEquals(mapOf(ReadingReminderAdapter.UNDER_SCAM_WARNING to 1), r.dropped)
    }

    @Test fun moreThanThreeItemsKeepTheUisPickAndCountTheRest() {
        val extra = nudge(s1, 0).copy(claimIndex = 3, sentence = at(s1, 4))
        val r = post(nudge(s1, 0), nudge(s2, 1), nudge(s3, 2), extra.copy(kind = ClaimVerdictKind.NEEDS_TRACE, searchLead = SearchLead.PUBLIC_RECORD, f8 = "public_record_expected"))
        assertEquals(3, r.post!!.claims.size)
        assertEquals(mapOf(ReadingReminderAdapter.OVER_MAX_ITEMS to 1), r.dropped)
    }

    @Test fun fakeModelResultsAreSamplePosts() {
        val r = post(nudge(s1, 0), fake = true)
        assertTrue(r.fake); assertTrue(r.post!!.sample)
    }

    @Test fun theCollectorMakesOnePostPerAnalysedReadAndKeepsIdsUnique() {
        var now = 1_700_000_000_000L
        val c = ReadingReminderCollector(appLabel = { if (it == "org.example.news") "Example News" else null }, sessionPrefix = "p9s", wallClock = { now })
        assertTrue(c.drain().isEmpty())
        c.deliver(ReadingReminder(nudge(s1, 0), "org.example.news", 4L, fake = false, at = 1_500))
        c.deliver(ReadingReminder(nudge(s2, 1), "org.example.news", 4L, fake = false, at = 1_500))
        c.deliver(ReadingReminder(nudge(s3, 2), "org.example.other", null, fake = true, at = 9_000))
        val first = c.drain()
        assertEquals(2, first.size)
        val a = first[0].post!!; val b = first[1].post!!
        assertEquals(2, a.claims.size); assertEquals("p9s4", a.sessionId); assertEquals("Example News", a.appLabel); assertEquals(now, a.seenAtMs); assertFalse(a.sample)
        assertEquals(1, b.claims.size); assertNull(b.sessionId); assertNull(b.appLabel); assertTrue(b.sample)
        assertTrue(c.drain().isEmpty())
        // The same read's held item, released by a later read: a further post of the same session, never the same id.
        now += 5_000
        c.deliver(ReadingReminder(nudge(s3, 2), "org.example.news", 4L, fake = false, at = 1_500))
        val later = c.drain().single().post!!
        assertEquals("p9s4", later.sessionId); assertNotEquals(a.id, later.id); assertEquals(now, later.seenAtMs)
        assertTrue(listOf(a.id, b.id, later.id).all { it.matches(Regex("[A-Za-z0-9_-]{1,48}")) })
    }

    @Test fun noTextInWhatCanReachALog() {
        val r = post(nudge(s1, 0))
        assertFalse(r.toString().contains("青石镇"))
        assertFalse(nudge(s1, 0).toString().contains("青石镇"))
    }
}

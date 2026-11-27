package com.cognitivefirewall.android.ui.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The law-program → reminder-screen mapping. Mock inputs only. */
class ReminderMapperTest {
    private val s = "降压药血压正常了就停掉，没关系。"

    private fun claim(
        verdict: String = "nudge",
        sentence: String = s,
        order: Int = 1,
        level: Int? = 5,
        impact: String? = "med_drugs",
        f2: String? = null,
        f7: String? = "L_none",
        f8: String? = null,
        f9: String? = null,
        incidental: Boolean = false,
        clue: String? = null,
        own: Boolean = false,
        located: Boolean = true,
    ) = ClaimJudgment(
        verdict, sentence, if (located) TextSpan(0, sentence.length) else null, order, level, impact, f2, f7, f8, f9, incidental,
        clue = clue, authorOwnSide = own,
    )

    private fun post(vararg claims: ClaimJudgment, pay: PayCheckJudgment? = null, whoRight: Boolean = false) =
        PostJudgment("p1", "com.example.app", "Example", 1_000L, claims.toList(), pay, whoRight)

    @Test
    fun reasonRowFollowsTheCandidatesSixSteps() {
        val m = LawReminderMapper
        assertEquals(ReasonKey.R7, m.reasonFor(claim(incidental = true, f9 = "generalised")))
        assertEquals(ReasonKey.R2, m.reasonFor(claim(impact = "hostility", level = 4, f9 = "generalised", f7 = "L_hearsay")))
        assertEquals(ReasonKey.R2P, m.reasonFor(claim(f9 = "generalised")))
        assertEquals(ReasonKey.R3H, m.reasonFor(claim(f7 = "L_scope_exceeded")))
        assertEquals(ReasonKey.R3, m.reasonFor(claim(impact = "own_money", level = 4, f7 = "L_scope_exceeded")))
        assertEquals(ReasonKey.R4, m.reasonFor(claim(f7 = "L_hearsay")))
        assertEquals(ReasonKey.R5, m.reasonFor(claim(f7 = "L_speaker_only")))
        assertEquals(ReasonKey.R6, m.reasonFor(claim(f7 = "L_unseen_media")))
        assertEquals(ReasonKey.R8, m.reasonFor(claim(f7 = "L_media_relay")))
        assertEquals(ReasonKey.R9, m.reasonFor(claim(f7 = "L_vague_study")))
        assertEquals(ReasonKey.R10, m.reasonFor(claim(f7 = "L_self_serving")))
        assertEquals(ReasonKey.R11, m.reasonFor(claim(f7 = "L_self_citation")))
        assertEquals(ReasonKey.R14, m.reasonFor(claim(f8 = "named_weak_source", f2 = "unsourced_news")))
        assertEquals(ReasonKey.R12, m.reasonFor(claim(impact = "govt_misdeed", level = 4, f2 = "unsourced_news")))
        assertEquals(ReasonKey.R13, m.reasonFor(claim(impact = "govt_misdeed", level = 4, f2 = "doubting_forward")))
        assertEquals(ReasonKey.R1H, m.reasonFor(claim()))
        assertEquals(ReasonKey.R1A, m.reasonFor(claim(impact = "first_aid_escape")))
        assertEquals(ReasonKey.R1A, m.reasonFor(claim(impact = "physical_danger")))
        assertEquals(ReasonKey.R1, m.reasonFor(claim(impact = "act_on_rules_or_vote", level = 4)))
        // F7 missing falls to the last row (R1: every other case lands there).
        assertEquals(ReasonKey.R1, m.reasonFor(claim(impact = "own_money", level = 4, f7 = null)))
    }

    @Test
    fun consequenceIsTextKeyOnlyAndTheIncidentalSentenceUsesC6() {
        assertEquals(ConsequenceKey.C1, ConsequenceKey.forImpact("med_drugs"))
        assertEquals(ConsequenceKey.C13, ConsequenceKey.forImpact("panic_or_target"))
        assertNull("below level 4 never nudges", ConsequenceKey.forImpact("extra_care"))
        assertNull(ConsequenceKey.forImpact(null))
        val p = LawReminderMapper.map(post(claim(incidental = true, impact = "own_money", level = 4)))!!
        assertEquals(ConsequenceKey.C6, p.claims.single().consequence)
        assertEquals(ReasonKey.R7, p.claims.single().reason)
        assertEquals(5, p.claims.single().level)
        assertTrue(ConsequenceKey.entries.all { it.level in 4..5 })
    }

    @Test
    fun atMostThreeItemsNudgesFirstThenLookUpThenPayCheckInPostOrder() {
        val p = LawReminderMapper.map(
            post(
                claim(verdict = "needs_trace", sentence = "A trace.", order = 1, f8 = "named_primary_source", clue = "Report X"),
                claim(sentence = "A level-4 nudge.", order = 2, level = 4, impact = "own_money"),
                claim(sentence = "A level-5 nudge.", order = 3),
                claim(sentence = "Another level-4 nudge.", order = 4, level = 4, impact = "hostility"),
                claim(verdict = "no_nudge", sentence = "Nothing.", order = 5),
                pay = PayCheckJudgment("Pay here.", TextSpan(0, 9), 6, name = "Shop"),
            ),
        )!!
        assertEquals(3, p.claims.size)
        // Kept: the three nudges (level 5 first); the pay check and the trace drop out. Shown in post order.
        assertEquals(listOf("A level-4 nudge.", "A level-5 nudge.", "Another level-4 nudge."), p.claims.map { it.sentence })
        val q = LawReminderMapper.map(
            post(
                claim(verdict = "needs_trace", sentence = "A trace.", order = 1, f8 = "named_primary_source", clue = "Report X"),
                claim(sentence = "A nudge.", order = 3),
                pay = PayCheckJudgment("Pay here.", TextSpan(0, 9), 2, name = "Shop"),
            ),
        )!!
        assertEquals(listOf(ReminderKind.NUDGE, ReminderKind.LOOK_UP, ReminderKind.PAY_CHECK), q.claims.map { it.kind })
    }

    @Test
    fun nothingMarkableMeansNothingShown() {
        assertNull("SP5: no sentence", LawReminderMapper.map(post(claim(sentence = "  "))))
        assertNull("SP5: not found on screen", LawReminderMapper.map(post(claim(located = false))))
        assertNull("no nudge, no trace", LawReminderMapper.map(post(claim(verdict = "no_nudge"), claim(verdict = "not_judged"))))
    }

    @Test
    fun onlyLookUpItemsGetSearchTermsAndClueKeys() {
        val p = LawReminderMapper.map(
            post(
                claim(),
                claim(verdict = "needs_trace", sentence = "国家卫健委2024年3月印发的《高血压防治指南》里也这么写。", order = 2, f8 = "named_primary_source", clue = "国家卫健委《高血压防治指南》"),
            ),
        )!!
        val nudge = p.claims.first { it.kind == ReminderKind.NUDGE }
        val look = p.claims.first { it.kind == ReminderKind.LOOK_UP }
        assertNull(nudge.searchTerms)
        assertEquals(LookUpKey.T1, look.lookUp)
        assertEquals("国家卫健委《高血压防治指南》", look.clue)
        assertEquals("国家卫健委 高血压防治指南 2024年3月", look.searchTerms)
        assertEquals(ConsequenceKey.C1, look.consequence)
        assertEquals(LookUpKey.T1N, LawReminderMapper.lookUpFor(claim(verdict = "needs_trace", f8 = "named_primary_source")))
        assertEquals(LookUpKey.T3, LawReminderMapper.lookUpFor(claim(verdict = "needs_trace", f8 = "public_record_expected")))
        assertEquals(LookUpKey.T5, LawReminderMapper.lookUpFor(claim(verdict = "needs_trace", f8 = "attribution_doubt")))
        assertEquals(LookUpKey.T4, LawReminderMapper.lookUpFor(claim(verdict = "needs_trace", f7 = "L_unseen_media", clue = "the video")))
    }

    @Test
    fun payCheckNeverRepeatsNumbersAndHasNoSearchButton() {
        val sentence = "Help the sick kids! Call 555-201-7788 and pay by Venmo."
        val p = LawReminderMapper.map(post(pay = PayCheckJudgment(sentence, TextSpan(0, sentence.length), 1, contactOnly = true)))!!
        val item = p.claims.single()
        assertEquals(ReminderKind.PAY_CHECK, item.kind)
        assertEquals(PayCheckKey.S4, item.payCheck)
        assertNull("no search button", item.searchTerms)
        assertNull(item.consequence)
        assertFalse("the number is not kept", item.sentence.contains("7788"))
        assertTrue(HIDDEN_VALUE_TOKEN.containsMatchIn(item.sentence))
        assertEquals("Help the sick kids! Call 〔号码已隐去〕 and pay by Venmo.", displaySentence(item.sentence, "〔号码已隐去〕"))
        val named = LawReminderMapper.map(post(pay = PayCheckJudgment("Donate to Hope Fund now.", TextSpan(0, 24), 1, name = "Hope Fund")))!!.claims.single()
        assertEquals(PayCheckKey.S2, named.payCheck)
        assertEquals("Hope Fund", named.payName)
        val unnamed = LawReminderMapper.map(post(pay = PayCheckJudgment("Donate now.", TextSpan(0, 11), 1)))!!.claims.single()
        assertEquals("without a name S4 applies", PayCheckKey.S4, unnamed.payCheck)
    }

    @Test
    fun whoRightPostsMarkThePostersOwnClaim() {
        val p = LawReminderMapper.map(post(claim(sentence = "我说降压药吃到血压正常就能停", own = true), whoRight = true))!!
        assertTrue(p.whoRight)
        assertTrue(p.claims.single().authorOwnSide)
    }

    @Test
    fun aHighlightSurvivesOnlyWhenTheSentenceWasKeptAsIs() {
        val c = ClaimJudgment("nudge", s, TextSpan(3, 3 + s.length), 1, 5, "med_drugs", f7 = "L_none", highlight = TextSpan(0, 3))
        assertEquals(TextSpan(0, 3), LawReminderMapper.map(post(c))!!.claims.single().highlight)
        val withNumber = "Call 555-201-7788 now, the pills are useless."
        val d = ClaimJudgment("nudge", withNumber, TextSpan(0, withNumber.length), 1, 5, "med_drugs", f7 = "L_none", highlight = TextSpan(0, 4))
        assertNull(LawReminderMapper.map(post(d))!!.claims.single().highlight)
    }

    @Test
    fun noTextInToStringAndModelInvariantsHold() {
        val p = LawReminderMapper.map(post(claim()))!!
        assertFalse(p.toString().contains("降压药"))
        assertFalse(claim().toString().contains("降压药"))
        assertNotNull(runCatching { ReminderClaimUi("x", ReminderKind.NUDGE, "s", searchTerms = "q", reason = ReasonKey.R1) }.exceptionOrNull())
        assertNotNull(runCatching { ReminderClaimUi("x", ReminderKind.PAY_CHECK, "s", payCheck = PayCheckKey.S4, consequence = ConsequenceKey.C1) }.exceptionOrNull())
        val one = p.claims.single()
        assertNotNull(runCatching { p.copy(claims = listOf(one, one.copy(id = "b"), one.copy(id = "c"), one.copy(id = "d"))) }.exceptionOrNull())
    }
}

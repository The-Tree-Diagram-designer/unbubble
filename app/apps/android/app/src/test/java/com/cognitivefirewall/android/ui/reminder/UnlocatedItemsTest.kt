package com.cognitivefirewall.android.ui.reminder

import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.SearchLead
import com.cognitivefirewall.android.core.contracts.SentencePosition
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Items without a locatable sentence (case B) exist only on the manual result card; automatic reminders keep
 * the rule "no locatable sentence → not shown". Fictional sentences only.
 */
class UnlocatedItemsTest {
    private val s = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。"
    private val nowhere = SentencePosition(1, "s01", -1, -1, false)

    private fun nudgeV(located: Boolean) = ClaimVerdict(
        ClaimVerdictKind.NUDGE, 0, 2, ClaimScope.MAIN_CLAIM, if (located) SentencePosition(1, "s01", 0, s.length, false) else nowhere,
        if (located) s else null, 5, "nudge.unsourced_claim", null, true, true,
        impact = "med_drugs", f2 = "asserts_own", f7 = "L_none", f8 = "not_specific", f9 = "none",
    )

    private fun traceV() = ClaimVerdict(
        ClaimVerdictKind.NEEDS_TRACE, 1, 2, ClaimScope.MAIN_CLAIM, nowhere, null, 4, "trace.named_report", SearchLead.NAMED_REPORT, true, false,
        impact = "act_on_rules_or_vote", f2 = "asserts_own", f7 = "L_none", f8 = "named_primary_source", f9 = "none",
    )

    private val incidental = ClaimVerdict(ClaimVerdictKind.NUDGE, 0, 1, ClaimScope.INCIDENTAL_SENTENCE, null, null, 5, "nudge.incidental_level5", null, true, true, impact = "ordinary_choice")
    private val scamVerify = ClaimVerdict(ClaimVerdictKind.SCAM_VERIFY, null, 1, ClaimScope.POST, null, null, null, "scam.verify", SearchLead.PUBLIC_CHANNEL, null, false)

    @Test
    fun theAutomaticPathStillDropsEveryUnlocatedItem() {
        val r = ReadingReminderAdapter.post(listOf(nudgeV(false), traceV(), incidental, scamVerify), "rd_1", "org.example.news", null, 1L, "p1", false)
        assertNull("nothing to notify or keep", r.post)
        assertEquals(mapOf(ReadingReminderAdapter.NO_SENTENCE to 3, ReadingReminderAdapter.PAY_CHECK_NO_SENTENCE to 1), r.dropped)
        // The mapper itself, fed an unlocated claim directly, still shows nothing.
        val c = ReadingReminderAdapter.claimJudgment(nudgeV(false))!!
        assertNull(LawReminderMapper.map(PostJudgment("p", null, null, 1L, listOf(c))))
    }

    @Test
    fun unlocatedItemIsOnlyForUnlocatedNonIncidentalNudgesAndLookUps() {
        val m = LawReminderMapper
        assertNull("located → the normal path", m.unlocatedItem(ReadingReminderAdapter.claimJudgment(nudgeV(true))!!, "a"))
        assertNull("incidental → case C", m.unlocatedItem(ReadingReminderAdapter.claimJudgment(incidental)!!, "b"))
        assertNull(m.unlocatedItem(ClaimJudgment("no_nudge", "", null, 0, level = 3), "c"))
        val n = m.unlocatedItem(ReadingReminderAdapter.claimJudgment(nudgeV(false))!!, "d")!!
        assertEquals(ConsequenceKey.C1, n.consequence)
        assertEquals(ReasonKey.R1H, n.reason)
        val t = m.unlocatedItem(ReadingReminderAdapter.claimJudgment(traceV())!!, "e")!!
        assertEquals(LookUpKey.T1N, t.lookUp)
        assertNull(t.searchTerms)
    }

    @Test
    fun lookItUpWithoutASentenceNeedsAClue() {
        val c = ClaimJudgment("needs_trace", "", null, 0, level = 4, impact = "act_on_rules_or_vote", f8 = "named_primary_source", clue = "《青石镇水车管理办法》")
        val t = LawReminderMapper.unlocatedItem(c, "x")!!
        assertEquals(LookUpKey.T1, t.lookUp)
        assertNotNull(t.searchTerms)
        assertTrue(t.searchTerms!!.contains("青石镇水车管理办法"))
    }

    /** The sentence-free model is used only by the manual card and its renderer, never by the notification or record code. */
    @Test
    fun onlyTheManualCardUsesUnlocatedItems() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main/java").isDirectory }
        val base = File(root, "src/main/java/com/cognitivefirewall/android")
        val users = base.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.readText().let { it.contains("UnlocatedItemUi") || it.contains("unlocatedItem(") || it.contains("UnlocatedReminderItems") } }
            .map { it.relativeTo(base).path }
            .toSet()
        val allowed = setOf(
            "ui/reminder/ReminderUi.kt", "ui/reminder/ReminderMapper.kt", "ui/reminder/ReminderDetailScreen.kt",
            "ui/manual/ManualVerdicts.kt", "ui/manual/ManualResult.kt", "ui/manual/ManualAnalysisScreen.kt",
        )
        assertTrue("unexpected users: ${users - allowed}", (users - allowed).isEmpty())
        // Not serializable: it can never be written to the reminder record.
        val ui = File(base, "ui/reminder/ReminderUi.kt").readText()
        assertTrue(!ui.substringBefore("data class UnlocatedItemUi").trimEnd().endsWith("@Serializable"))
    }
}

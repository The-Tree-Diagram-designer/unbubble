package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.IncidentalSentence
import com.cognitivefirewall.android.core.contracts.SentencePosition
import com.cognitivefirewall.android.core.reading.ReadingSessionTracker
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.StitchConfig
import com.cognitivefirewall.android.freetier.OnDeviceUnitAnalyzer
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.text.Sentences
import com.cognitivefirewall.android.ui.reminder.ConsequenceKey
import com.cognitivefirewall.android.ui.reminder.ReadingReminderAdapter
import com.cognitivefirewall.android.ui.reminder.ReasonKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The F10 sentence pointer (student-manifest-2 minor 1) on the FAKE student's
 * fixed outputs (made-up facts, fictional sentences): the incidental level-5 sentence is placed only at or above the kit's
 * threshold and never on the claim's own sentence; below it, with the pointer disabled, or without a pointer it stays unlocated
 * as before; a placed sentence reaches the reminder screens like any level-5 nudge (C6 / R7).
 */
class F10PointerTest {
    private val law = LawProgram118(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText()))
    private val base = MultiClaimSpec.fromLawPack(law.pack)
    private fun spec(rule: MultiClaimSpec.F10Rule?) = MultiClaimSpec(base.postHeads, base.claimHeads, f10 = rule, trainedFactsSchema = law.pack.schema)
    private val sentences = listOf("虚构标题", "虚构第一句。", "虚构第二句。", "虚构第三句。")

    private val samples = """{"samples": [
 {"name": "incidental_weak", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "opinion", "F6a": "ordinary_choice", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "yes_unsupported", "F10s": 3, "F10weak": true}]},
 {"name": "incidental_on_own_sentence", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "opinion", "F6a": "ordinary_choice", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "yes_unsupported", "F10s": 1}]},
 {"name": "main_and_incidental", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "med_drugs", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "yes_unsupported", "F10s": 2}]},
 {"name": "incidental_relayed", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "opinion", "F6a": "ordinary_choice", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "yes_relayed_named", "F10s": 2}]}
]}"""

    private fun judged(s: MultiClaimSpec, sample: String, custom: Boolean = false): MultiClaimDecoder.Judged {
        val d = MultiClaimDecoder(s, law)
        val enc = FakeStudentModel.encode(sentences)
        val fake = if (custom) FakeStudentModel(s, samples, sample) else FakeStudentModel(s).with(sample)
        return d.judge(d.decode(fake.run(enc), enc, "zh"))
    }
    private fun located(j: Int) = ClaimVerdicts.Located(SentencePosition(j, MultiClaimDecoder.keyOf(j), j * 10, j * 10 + 5, j == 0), "fixture-$j")
    private fun verdicts(j: MultiClaimDecoder.Judged): List<ClaimVerdict> = ClaimVerdicts.of(j, ::located)

    @Test fun aSurePointerPlacesTheIncidentalSentence() {
        val j = judged(spec(MultiClaimSpec.F10Rule(0.9)), "incidental_level5")
        val inc = j.decoded.claims[0].incidental
        assertEquals(IncidentalSentence.LOCATED, inc.state); assertEquals(3, inc.sentence); assertTrue(inc.p > 0.99)
        val v = verdicts(j).single()
        assertEquals(ClaimScope.INCIDENTAL_SENTENCE, v.scope); assertEquals(5, v.level); assertEquals("nudge.incidental_level5", v.reasonKey)
        assertEquals(3, v.sentence!!.index); assertEquals("fixture-3", v.sentenceText); assertEquals(IncidentalSentence.LOCATED, v.incidentalSentence)
        assertFalse("the claim's own sentence is not the incidental one", v.sentence!!.index == j.decoded.claims[0].sentence)
    }

    @Test fun belowTheThresholdDisabledOrOnTheOwnSentenceItStaysUnlocated() {
        val weak = judged(spec(MultiClaimSpec.F10Rule(0.9)), "incidental_weak", custom = true)
        assertEquals(IncidentalSentence.NOT_LOCATED, weak.decoded.claims[0].incidental.state)
        assertEquals(3, weak.decoded.claims[0].incidental.sentence); assertTrue(weak.decoded.claims[0].incidental.p < 0.5)
        val vw = verdicts(weak).single()
        assertNull(vw.sentence); assertNull(vw.sentenceText); assertEquals(IncidentalSentence.NOT_LOCATED, vw.incidentalSentence)
        // the same weak pointer passes a low threshold (the threshold is the only gate)
        assertEquals(IncidentalSentence.LOCATED, judged(spec(MultiClaimSpec.F10Rule(0.3)), "incidental_weak", custom = true).decoded.claims[0].incidental.state)
        // threshold null = disabled by the preregistered rule: never placed, however sure
        val off = judged(spec(MultiClaimSpec.F10Rule(null)), "incidental_level5")
        assertEquals(IncidentalSentence.NOT_LOCATED, off.decoded.claims[0].incidental.state); assertNull(verdicts(off).single().sentence)
        // F10 names ANOTHER sentence than the claim's: a pointer on the claim's own sentence is not shown
        val own = judged(spec(MultiClaimSpec.F10Rule(0.9)), "incidental_on_own_sentence", custom = true)
        assertEquals(IncidentalSentence.NOT_LOCATED, own.decoded.claims[0].incidental.state); assertNull(verdicts(own).single().sentence)
    }

    @Test fun aKitWithoutThePointerBehavesAsBefore() {
        val j = judged(base, "incidental_level5")
        assertNull(j.decoded.claims[0].incidental.sentence)
        assertEquals(IncidentalSentence.NO_POINTER, j.decoded.claims[0].incidental.state)
        val v = verdicts(j).single()
        assertNull(v.sentence); assertEquals(IncidentalSentence.NO_POINTER, v.incidentalSentence)
        // every other sample decodes exactly as without the rule (the pointer touches nothing else)
        for (name in FakeStudentModel(base).names) {
            val a = verdicts(judged(base, name)); val b = verdicts(judged(spec(MultiClaimSpec.F10Rule(0.9)), name))
            if (name == "incidental_level5") continue
            assertEquals(name, a.map { it.copy(incidentalSentence = null) }, b.map { it.copy(incidentalSentence = null) })
        }
    }

    @Test fun aMainNudgeWithItsIncidentalSentenceGetsASecondItemWhenPlaced() {
        val j = judged(spec(MultiClaimSpec.F10Rule(0.9)), "main_and_incidental", custom = true)
        val vs = verdicts(j)
        val main = vs.first()
        assertEquals(ClaimScope.MAIN_CLAIM, main.scope); assertEquals(1, main.sentence!!.index)
        assertTrue("the law reminds the incidental sentence together with the claim", main.alsoIncidentalLevel5)
        assertEquals(IncidentalSentence.LOCATED, main.incidentalSentence)
        val inc = vs[1]
        assertEquals(2, vs.size); assertEquals(ClaimScope.INCIDENTAL_SENTENCE, inc.scope); assertEquals(ClaimVerdictKind.NUDGE, inc.kind)
        assertEquals(2, inc.sentence!!.index); assertEquals(5, inc.level); assertEquals("nudge.incidental_level5", inc.reasonKey); assertFalse(inc.deciding)
        assertTrue(inc.reasonKey in ClaimVerdict.REASON_KEYS)
        // without the pointer: the main item only, as before
        val plain = verdicts(judged(spec(null), "main_and_incidental", custom = true))
        assertEquals(1, plain.size); assertEquals(IncidentalSentence.NO_POINTER, plain.single().incidentalSentence)
    }

    @Test fun aRelayedIncidentalSentenceIsPlacedForItsLookUpItem() {
        val vs = verdicts(judged(spec(MultiClaimSpec.F10Rule(0.9)), "incidental_relayed", custom = true))
        val t = vs.single { it.scope == ClaimScope.INCIDENTAL_SENTENCE }
        assertEquals(ClaimVerdictKind.NEEDS_TRACE, t.kind); assertEquals(2, t.sentence!!.index); assertEquals(IncidentalSentence.LOCATED, t.incidentalSentence)
    }

    @Test fun endToEndThePlacedSentenceBecomesALevel5Reminder() {
        val s = spec(MultiClaimSpec.F10Rule(0.9))
        val body = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。\n公告还称，停转是因为河道里的淤泥让水位下降了百分之四十。\n虚构的说法：停转期间直接喝河水也完全安全。"
        val unit = ReadingSessionTracker(StitchConfig(), "test-salt-0123456789abcdef", Sentences::splitSentences)
            .onRead(ScreenRead("org.example.news", "虚构青石镇水车停转的说明", body, at = 1_500), dwellQualified = true, settled = true).unit!!
        val a = OnDeviceUnitAnalyzer(MultiClaimDecoder(s, law), SentenceEncoder { FakeStudentModel.encode(it) }, FakeStudentModel(s).with("incidental_level5"))
        val v = a.analyze(unit).verdicts.single()
        assertEquals(ClaimScope.INCIDENTAL_SENTENCE, v.scope); assertNotNull(v.sentence)
        val third = "虚构的说法：停转期间直接喝河水也完全安全。"
        assertEquals(third, unit.text.substring(v.sentence!!.start, v.sentence!!.end)); assertEquals(third, v.sentenceText)
        val r = ReadingReminderAdapter.post(listOf(v), "rd_t", "org.example.news", null, 1L, "s1", fake = true)
        val item = r.post!!.claims.single()
        assertTrue(item.incidental); assertEquals(ConsequenceKey.C6, item.consequence); assertEquals(ReasonKey.R7, item.reason); assertEquals(5, item.level)
        assertEquals(third, item.sentence); assertTrue(r.dropped.isEmpty()); assertEquals(0, r.incidentalNotLocated)
        // the same unit with a weak pointer: not shown, counted for the unlocated wording
        val weak = OnDeviceUnitAnalyzer(MultiClaimDecoder(s, law), SentenceEncoder { FakeStudentModel.encode(it) }, FakeStudentModel(s, samples, "incidental_weak")).analyze(unit).verdicts
        val rw = ReadingReminderAdapter.post(weak, "rd_w", "org.example.news", null, 1L, "s1", fake = true)
        assertNull(rw.post); assertEquals(mapOf(ReadingReminderAdapter.NO_SENTENCE to 1), rw.dropped); assertEquals(1, rw.incidentalNotLocated)
    }
}

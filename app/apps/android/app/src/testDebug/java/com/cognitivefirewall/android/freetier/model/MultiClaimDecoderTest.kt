package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.SearchLead
import com.cognitivefirewall.android.core.contracts.SentencePosition
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder.Flag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Multi-claim decoding (STUDENT-05 layout) -> law v3.33 claims form -> ClaimVerdict, on the FAKE student's fixed outputs (made-up
 * facts; the fake never reads text). Covers 0 / 1 / 2 / 3 claims, the pointer out of range, count vs slots, duplicates, doubt.
 */
class MultiClaimDecoderTest {
    private val law = LawProgram118(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText()))
    private val spec = MultiClaimSpec.fromLawPack(law.pack)
    private val decoder = MultiClaimDecoder(spec, law)
    private val fake = FakeStudentModel(spec)
    private val sentences = listOf("虚构标题", "虚构第一句。", "虚构第二句。", "虚构第三句。")

    private fun judged(sample: String, s: List<String> = sentences): MultiClaimDecoder.Judged {
        val enc = FakeStudentModel.encode(s)
        return decoder.judge(decoder.decode(fake.with(sample).run(enc), enc, "zh"))
    }
    private fun located(j: Int) = ClaimVerdicts.Located(SentencePosition(j, MultiClaimDecoder.keyOf(j), j * 10, j * 10 + 5, j == 0), "fixture-$j")
    private fun verdicts(j: MultiClaimDecoder.Judged): List<ClaimVerdict> = ClaimVerdicts.of(j, ::located)

    @Test fun theSpecPairsOnlyWithTheSameOptionTables() {
        spec.requirePairsWith(law.pack)
        val bad = MultiClaimSpec(spec.postHeads, spec.claimHeads.map { if (it.fact == "F8") MultiClaimSpec.Head("F8", it.classes.reversed()) else it })
        assertThrows(IllegalArgumentException::class.java) { MultiClaimDecoder(bad, law) }
        assertEquals(listOf(8, 5, 19, 11, 6, 3, 6), spec.claimHeads.map { it.classes.size })
    }

    @Test fun oneClaimNudgedWithItsSentence() {
        val j = judged("one_nudge_l5")
        assertNull(j.error); assertEquals(1, j.decoded.claims.size); assertEquals("nudge", j.verdict)
        assertEquals("s01", j.decoded.claims[0].facts["F4"]); assertEquals(1, j.decoded.claims[0].sentence)
        val v = verdicts(j).single()
        assertEquals(ClaimVerdictKind.NUDGE, v.kind); assertEquals(ClaimScope.MAIN_CLAIM, v.scope)
        assertEquals(1, v.sentence!!.index); assertEquals("fixture-1", v.sentenceText); assertEquals(5, v.level)
        assertEquals("nudge.unsourced_claim", v.reasonKey); assertTrue(v.deciding); assertEquals(true, v.authorOwnSide)
        assertEquals(0, v.claimIndex); assertEquals(1, v.claimCount); assertFalse(v.unsure)
        assertTrue(v.reasonKey in ClaimVerdict.REASON_KEYS)
    }

    @Test fun twoClaimsEachJudgedOnItsOwn() {
        val j = judged("two_claims_nudge_second")
        assertEquals(2, j.decoded.claims.size); assertEquals("nudge", j.verdict)
        val v = verdicts(j).single()
        assertEquals(1, v.claimIndex); assertEquals(2, v.sentence!!.index); assertEquals(4, v.level)
        assertEquals("nudge.rumor_or_hearsay", v.reasonKey); assertTrue("the nudged claim decides the post", v.deciding)
    }

    @Test fun threeClaimsNudgeTraceAndNothing() {
        val j = judged("three_claims_mixed")
        assertEquals(3, j.decoded.claims.size); assertEquals("nudge", j.verdict)
        val vs = verdicts(j)
        assertEquals(listOf(ClaimVerdictKind.NUDGE, ClaimVerdictKind.NEEDS_TRACE), vs.map { it.kind })
        assertEquals("nudge.overgeneralization", vs[0].reasonKey); assertEquals(1, vs[0].sentence!!.index)
        assertEquals(SearchLead.NAMED_SOURCE, vs[1].searchLead); assertEquals("trace.named_source", vs[1].reasonKey)
        assertEquals(2, vs[1].sentence!!.index); assertEquals(1, vs[1].claimIndex); assertEquals(5, vs[1].level)
        assertTrue(vs.all { it.claimCount == 3 })
    }

    @Test fun zeroClaimSlotsGiveNoVerdict() {
        val j = judged("zero_slots")
        assertNotNull(j.decoded.error); assertNull(j.verdict); assertTrue(verdicts(j).isEmpty())
    }

    @Test fun aPointerOutOfRangeKeepsTheVerdictButNotTheSentence() {
        val j = judged("pointer_out_of_range")
        val c = j.decoded.claims.single()
        assertTrue(Flag.POINTER_OUT_OF_RANGE in c.flags); assertNull(c.sentence); assertFalse(c.facts.containsKey("F4"))
        assertEquals("nudge", j.verdict)
        val v = verdicts(j).single()
        assertNull(v.sentence); assertNull(v.sentenceText)
    }

    @Test fun aPointerRowOfTheWrongLengthIsOutOfRange() {
        val enc = FakeStudentModel.encode(sentences)
        val out = fake.with("one_nudge_l5").run(enc)
        val short = StudentModelOutput(out.post, out.claims, out.pointer.map { it.copyOf(it.size - 1) }, out.count)
        val d = decoder.decode(short, enc, "zh")
        assertTrue(Flag.POINTER_OUT_OF_RANGE in d.flags); assertNull(d.claims[0].sentence)
    }

    @Test fun moreClaimsCountedThanSlotsUsesTheSlotsPresent() {
        val j = judged("count_exceeds_slots")
        assertEquals(3, j.decoded.countPredicted); assertEquals(2, j.decoded.claims.size)
        assertTrue(Flag.COUNT_EXCEEDS_SLOTS in j.decoded.flags)
        assertEquals("nudge", j.verdict)
    }

    @Test fun slotsBeyondTheCountAreIgnored() {
        val j = judged("count_below_slots")
        assertEquals(1, j.decoded.claims.size)
        assertEquals("the level-5 claim in slot 2 is beyond the count", "no_nudge", j.verdict)
        assertTrue(verdicts(j).isEmpty())
    }

    @Test fun noMainClaimSentence() {
        val j = judged("no_main_claim")
        val c = j.decoded.claims.single()
        assertEquals(MultiClaimDecoder.NONE, c.sentence); assertEquals("none", c.facts["F4"]); assertTrue(Flag.NO_CLAIM_SENTENCE in c.flags)
        assertTrue(verdicts(j).isEmpty())
    }

    @Test fun scamChannelIsPostLevel() {
        val check = verdicts(judged("scam_check")).single()
        assertEquals(ClaimVerdictKind.SCAM_VERIFY, check.kind); assertEquals(ClaimScope.POST, check.scope)
        assertEquals(SearchLead.PUBLIC_CHANNEL, check.searchLead); assertNull(check.sentence); assertNull(check.claimIndex)
        val strong = judged("scam_strong")
        assertEquals("scam_warning", strong.verdict)
        assertEquals(listOf(ClaimVerdictKind.SCAM_WARNING), verdicts(strong).map { it.kind })
    }

    @Test fun anIncidentalLevel5SentenceHasNoPointer() {
        val j = judged("incidental_level5")
        assertEquals("nudge", j.verdict)
        val v = verdicts(j).single()
        assertEquals(ClaimScope.INCIDENTAL_SENTENCE, v.scope); assertNull(v.sentence); assertEquals(5, v.level)
        assertEquals("nudge.incidental_level5", v.reasonKey)
    }

    @Test fun twoSlotsOnOneSentenceAreKeptAndCounted() {
        val j = judged("duplicate_pointer")
        assertTrue(Flag.DUPLICATE_POINTER in j.decoded.flags)
        assertEquals(listOf(1, 1), j.decoded.claims.map { it.sentence })
        assertEquals(2, verdicts(j).size)
    }

    @Test fun aNearEdgeEvidenceFactThatWouldFlipTheVerdictIsUnsure() {
        val j = judged("unsure_evidence")
        assertEquals("nudge", j.verdictDoubtOff)
        assertEquals(listOf("F7"), j.unsureClaims[0])
        assertEquals("G2.13 追加款第三项: unsure evidence -> no nudge", "no_nudge", j.verdict)
        assertTrue(verdicts(j).isEmpty())
        // without the doubt layer the same output nudges
        val plain = MultiClaimDecoder(MultiClaimSpec.fromLawPack(law.pack, doubt = null), law)
        val enc = FakeStudentModel.encode(sentences)
        assertEquals("nudge", plain.judge(plain.decode(fake.with("unsure_evidence").run(enc), enc, "zh")).verdict)
    }

    @Test fun aHeadOfTheWrongSizeIsADecodeError() {
        val enc = FakeStudentModel.encode(sentences)
        val out = fake.with("one_nudge_l5").run(enc)
        val bad = StudentModelOutput(out.post + ("F1" to FloatArray(3)), out.claims, out.pointer, out.count)
        assertNotNull(decoder.decode(bad, enc, "zh").error)
        assertNotNull(decoder.decode(StudentModelOutput(out.post, out.claims, out.pointer, FloatArray(2)), enc, "zh").error)
    }

    @Test fun f6aThresholdsPickTheLevelGroupFirst() {
        val h = spec.claimHeads.first { it.fact == "F6a" }
        val p = DoubleArray(h.classes.size)
        p[h.classes.indexOf("ordinary_choice")] = 0.5; p[h.classes.indexOf("hostility")] = 0.2; p[h.classes.indexOf("med_drugs")] = 0.3
        fun pick(t4: Double, t5: Double) = h.classes[decoder.f6aWithThresholds(h, p, MultiClaimSpec.F6aThresholds(t4, t5))]
        assertEquals("med_drugs", pick(0.3, 0.5))
        assertEquals("hostility", pick(0.3, 0.7))
        assertEquals("ordinary_choice", pick(0.6, 0.5))
    }

    @Test fun f6aThresholdsApplyPerLanguage() {
        val th = MultiClaimDecoder(MultiClaimSpec.fromLawPack(law.pack, f6aThresholds = mapOf("zh" to MultiClaimSpec.F6aThresholds(0.999, 0.5))), law)
        val enc = FakeStudentModel.encode(sentences)
        val out = fake.with("one_nudge_l5").run(enc)
        assertEquals("zh: p4 below 0.999 -> below level 4", "no_nudge", th.judge(th.decode(out, enc, "zh")).verdict)
        assertEquals("en has no thresholds: argmax", "nudge", th.judge(th.decode(out, enc, "en")).verdict)
    }

    @Test fun sentenceKeys() {
        assertEquals("h00", MultiClaimDecoder.keyOf(0)); assertEquals("s01", MultiClaimDecoder.keyOf(1)); assertEquals("s12", MultiClaimDecoder.keyOf(12))
    }

    @Test fun theFakeSaysItIsFake() {
        assertTrue(fake.fake); assertTrue(fake.id.contains("FAKE"))
        assertTrue(fake.names.containsAll(listOf("one_nudge_l5", "zero_slots", "pointer_out_of_range")))
        val v = verdicts(judged("one_nudge_l5")).single()
        assertFalse("toString leaves the sentence out", v.toString().contains("fixture-1"))
    }
}

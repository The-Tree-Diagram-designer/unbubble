package com.cognitivefirewall.android.freetier

import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.reading.ReadingSessionTracker
import com.cognitivefirewall.android.core.reading.ReadingUnit
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.StitchConfig
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.model.FakeStudentModel
import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder
import com.cognitivefirewall.android.freetier.model.MultiClaimSpec
import com.cognitivefirewall.android.freetier.model.Segmentation
import com.cognitivefirewall.android.freetier.model.Segments
import com.cognitivefirewall.android.freetier.model.SentenceEncoder
import com.cognitivefirewall.android.freetier.model.StudentModel
import com.cognitivefirewall.android.freetier.model.StudentModelOutput
import com.cognitivefirewall.android.freetier.runtime.ForwardRule
import com.cognitivefirewall.android.freetier.runtime.Layer2Source
import com.cognitivefirewall.android.freetier.runtime.LayerMode
import com.cognitivefirewall.android.freetier.runtime.LayerReason
import com.cognitivefirewall.android.freetier.runtime.LayerStatus
import com.cognitivefirewall.android.freetier.runtime.StudentLayer
import com.cognitivefirewall.android.freetier.text.EncodedPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * seg-1 segmented judging on the phone: a long zh unit is judged whole + in windows with slots all3 and merged; short,
 * English and no-block units read exactly as before (count head, one model call). FAKE student (made-up facts, it never reads the
 * text: the stand-in below answers by the sentence list it was given), fictional synthetic texts.
 */
class SegmentedAnalyzerTest {
    private val law = LawProgram118(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText()))
    private val zhSeg = Segmentation(mapOf("zh" to Segmentation.Lang(2000, 400, 2, "all3", 24), "en" to null), "FT05-SEG-01")
    private fun spec(seg: Segmentation?) = MultiClaimSpec.fromLawPack(law.pack, segmentation = seg)
    private val salt = "test-salt-0123456789abcdef"

    // made-up claim rows (the FakeStudentModel sample format)
    private fun claim(f4: Int, impact: String) =
        """{"F4": $f4, "F2": "asserts_own", "F3": "fact", "F6a": "$impact", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"}"""
    /** Output rows = the claims given ("slots"): a real student always fills its 3 slots, the fake's empty rows would be read by all3. */
    private fun sample(count: Int, vararg claims: String) =
        """{"samples": [{"name": "s", "count": $count, "slots": ${claims.size}, "F1": "yes", "F5": "none", "claims": [${claims.joinToString(",")}]}]}"""
    private val quiet = { _: List<String> -> sample(1, claim(1, "ordinary_choice")) }

    private val marker = "虚构的青石镇公告说镇上的水车从下个月起每天只转六个小时。"
    private val marker4 = "虚构的公告还说镇上的人把积蓄都换成了水车股份才不会亏钱。"

    /** Where a marker sentence is in a student sentence list (matched on a key, the list is in model-input writing). */
    private fun at(s: List<String>, key: String) = s.indexOfFirst { it.contains(key) }
    private val fillers = "甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉戌亥"

    /** [n] distinct sentences of [len] characters (+ the full stop), [extra] inserted at their positions. */
    private fun zhBody(n: Int, len: Int, extra: Map<Int, String> = emptyMap()): String {
        val out = ArrayList<String>()
        for (i in 0 until n) { extra[i]?.let(out::add); out.add(fillers[i % fillers.length].toString().repeat(len) + "。") }
        return out.joinToString("\n")
    }

    private fun unit(title: String?, body: String): ReadingUnit = ReadingSessionTracker(StitchConfig(), salt, com.cognitivefirewall.android.freetier.text.Sentences::splitSentences)
        .onRead(ScreenRead("org.example.news", title, body, at = 1_500), dwellQualified = true, settled = true).unit!!

    /** A FAKE student that answers each input with [answer] (sample JSON) of the sentence list it got; every input is recorded. */
    private class Scripted(private val spec: MultiClaimSpec, private val answer: (List<String>) -> String) {
        val inputs = ArrayList<List<String>>()
        private var last: List<String> = emptyList()
        val encoder = SentenceEncoder { s -> last = s; inputs.add(s); FakeStudentModel.encode(s) }
        val model = object : StudentModel {
            override val id = "FAKE-seg-test"; override val fake = true
            override fun run(item: EncodedPost): StudentModelOutput = FakeStudentModel(spec, answer(last), "s").run(item)
        }
    }

    private fun analyzer(s: Scripted, spec: MultiClaimSpec, gate: () -> Boolean = { true }, layer2: Layer2Source? = null, forward: ForwardRule = ForwardRule()) =
        OnDeviceUnitAnalyzer(StudentLayer("l1", s.encoder, s.model, MultiClaimDecoder(spec, law)), layer2, forward, { 0L }, null, gate)

    /** Nudge at [marker] (level 5) wherever it is in the input; quiet elsewhere. */
    private val nudgeAtMarker = { s: List<String> -> at(s, "青石镇").let { if (it > 0) sample(1, claim(it, "med_drugs")) else sample(1, claim(1, "ordinary_choice")) } }

    @Test fun aLongZhUnitNudgesThroughAWindow() {
        val sp = spec(zhSeg)
        val st = Scripted(sp, nudgeAtMarker)
        val u = unit("虚构的长文标题", zhBody(20, 120, mapOf(11 to marker)))
        val j = analyzer(st, sp).analyze(u)
        val whole = st.inputs[0]
        assertTrue("the whole unit is long", Segments.postChars(whole) > 2000)
        // the whole unit already contains the marker: answer quiet for it so only a window can nudge
        val st2 = Scripted(sp) { s -> if (s.size == whole.size) quiet(s) else nudgeAtMarker(s) }
        val j2 = analyzer(st2, sp).analyze(u)
        val ws = Segments.windowsOf(whole, 400, 2)
        assertTrue(ws.size >= 2)
        assertEquals("whole + every window, one call each", 1 + ws.size, j2.modelCalls)
        assertEquals(ws.map { Segments.windowInput(whole, it) }, st2.inputs.drop(1))
        assertTrue("every window keeps the headline slot", st2.inputs.drop(1).all { it[0] == whole[0] })
        assertEquals("nudge", j2.postVerdict)
        val v = j2.verdicts.single()
        assertEquals(ClaimVerdictKind.NUDGE, v.kind); assertEquals(5, v.level)
        val p = v.sentence!!
        assertEquals("the window's sentence is placed on the unit", at(whole, "青石镇"), p.index)
        assertEquals(marker, u.text.substring(p.start, p.end))
        assertEquals(1, j2.flags["seg_pieces"]); assertEquals(ws.size, j2.flags["seg_windows"]); assertEquals(1, j2.flags["seg_from_window"])
        // with the whole unit nudging too, the whole unit wins the tie (same level) and no window is the source
        assertEquals("nudge", j.postVerdict); assertNull(j.flags["seg_from_window"]); assertEquals(at(whole, "青石镇"), j.verdicts.single().sentence!!.index)
    }

    /** seg-guard-266: with window_nudge_min_level 5 a level-4 window nudge is left out (counted); the whole unit's
     *  level-4 nudge still counts; without the field the level-4 window nudges as before. */
    @Test fun theWindowGuardLeavesLevel4WindowNudgesOut() {
        val guardedSeg = Segmentation(zhSeg.byLang, zhSeg.prereg, windowNudgeMinLevel = 5)
        val nudge4 = { whole: Boolean -> { s: List<String> ->
            val i4 = at(s, "积蓄")
            if ((s.size > 10) != whole || i4 <= 0) quiet(s) else sample(1, claim(i4, "own_money"))
        } }
        val u = unit("虚构的长文标题", zhBody(20, 120, mapOf(9 to marker4)))
        // only windows nudge (level 4)
        val old = analyzer(Scripted(spec(zhSeg), nudge4(false)), spec(zhSeg)).analyze(u)
        assertEquals("no field: the level-4 window nudges", "nudge", old.postVerdict); assertEquals(4, old.verdicts.single().level)
        assertNull(old.flags["seg_window_guarded"])
        val g = analyzer(Scripted(spec(guardedSeg), nudge4(false)), spec(guardedSeg)).analyze(u)
        assertTrue("guarded: no reminder from a level-4 window", g.verdicts.none { it.kind == ClaimVerdictKind.NUDGE })
        assertTrue(g.postVerdict != "nudge"); assertNull(g.flags["seg_from_window"]); assertTrue((g.flags["seg_window_guarded"] ?: 0) >= 1)
        // the whole unit nudging at level 4 still nudges with the guard
        val w = analyzer(Scripted(spec(guardedSeg), nudge4(true)), spec(guardedSeg)).analyze(u)
        assertEquals("nudge", w.postVerdict); assertEquals(4, w.verdicts.single().level); assertNull(w.flags["seg_window_guarded"])
        // a level-5 window still wins with the guard
        val five = analyzer(Scripted(spec(guardedSeg), nudgeAtMarker.let { f -> { s: List<String> -> if (s.size > 10) quiet(s) else f(s) } }), spec(guardedSeg))
            .analyze(unit("虚构的长文标题", zhBody(20, 120, mapOf(11 to marker))))
        assertEquals("nudge", five.postVerdict); assertEquals(5, five.verdicts.single().level); assertEquals(1, five.flags["seg_from_window"])
    }

    @Test fun theHighestLevelWinsThenTheEarliestWindow() {
        val sp = spec(zhSeg)
        val probe = MultiClaimDecoder(sp, law)
        assertEquals(5, probe.levelOfImpact("med_drugs")); assertEquals(4, probe.levelOfImpact("own_money"))
        val st = Scripted(sp) { s ->
            val i5 = at(s, "青石镇"); val i4 = at(s, "积蓄")
            when {
                s.size > 10 -> quiet(s)
                i5 > 0 -> sample(1, claim(i5, "med_drugs"))
                i4 > 0 -> sample(1, claim(i4, "own_money"))
                else -> quiet(s)
            }
        }
        val u = unit("虚构的长文标题", zhBody(24, 120, mapOf(3 to marker4, 18 to marker)))
        val j = analyzer(st, sp).analyze(u)
        val v = j.verdicts.single()
        assertEquals("level 5 in a later window beats level 4 in an earlier one", 5, v.level)
        assertEquals(marker, u.text.substring(v.sentence!!.start, v.sentence!!.end))
    }

    @Test fun all3ReadsEverySlotAndDropsARepeatedSentence() {
        val sp = spec(zhSeg)
        // count head says 1; slot 1 repeats slot 0's sentence (dropped); slot 2 is a level-5 claim on another sentence
        val st = Scripted(sp) { s ->
            val i = at(s, "青石镇")
            if (s.size > 10 && i > 0) sample(1, claim(1, "ordinary_choice"), claim(1, "med_drugs"), claim(i, "med_drugs")) else quiet(s)
        }
        val u = unit("虚构的长文标题", zhBody(20, 120, mapOf(11 to marker)))
        val j = analyzer(st, sp).analyze(u)
        assertEquals("slot 3 (not counted by the count head) nudges", "nudge", j.postVerdict)
        assertEquals(marker, j.verdicts.single().let { u.text.substring(it.sentence!!.start, it.sentence!!.end) })
        assertEquals(1, j.flags["duplicate_pointer"])
        // decoder level: the same output, count head vs all3
        val dec = MultiClaimDecoder(sp, law)
        val sents = listOf("t", "a。", "b。", "c。")
        val out = FakeStudentModel(sp, sample(1, claim(1, "ordinary_choice"), claim(1, "med_drugs"), claim(3, "med_drugs")), "s").run(FakeStudentModel.encode(sents))
        val count = dec.decode(out, FakeStudentModel.encode(sents), "zh")
        val all3 = dec.decode(out, FakeStudentModel.encode(sents), "zh", allSlots = true)
        assertEquals(listOf(1), count.claims.map { it.sentence })
        assertEquals(listOf(1, 3), all3.claims.map { it.sentence }); assertEquals(listOf(0, 2), all3.claims.map { it.slot })
        assertTrue(MultiClaimDecoder.Flag.DUPLICATE_POINTER in all3.flags)
        assertEquals(listOf("s01", "s03"), all3.claims.map { it.facts["F4"] })
        // two "none" slots: the second is dropped as a repeat too
        val none = FakeStudentModel(sp, sample(1, claim(-1, "nothing"), claim(-1, "med_drugs"), claim(2, "ordinary_choice")), "s").run(FakeStudentModel.encode(sents))
        assertEquals(listOf("none", "s02"), dec.decode(none, FakeStudentModel.encode(sents), "zh", allSlots = true).claims.map { it.facts["F4"] })
    }

    @Test fun shortEnglishAndNoBlockUnitsReadAsBefore() {
        // slot 2 nudges but the count head says 1: the plain reading never sees it
        val answer = { s: List<String> -> sample(1, claim(1, "ordinary_choice"), claim(2, "med_drugs")) }
        fun check(sp: MultiClaimSpec, u: ReadingUnit, why: String) {
            val st = Scripted(sp, answer)
            val j = analyzer(st, sp).analyze(u)
            assertEquals("$why: one call", 1, j.modelCalls); assertEquals(why, "no_nudge", j.postVerdict); assertNull(why, j.flags["seg_pieces"])
            val plain = Scripted(spec(null), answer)
            val j0 = analyzer(plain, spec(null)).analyze(u)
            assertEquals(why, j0.postVerdict, j.postVerdict); assertEquals(why, j0.verdicts.size, j.verdicts.size); assertEquals(why, j0.flags, j.flags)
        }
        check(spec(zhSeg), unit("虚构标题", zhBody(8, 120)), "a short zh unit")
        val en = (0 until 24).joinToString("\n") { "This fictional sentence number ${'A' + it} talks about the made-up water wheel of a made-up town for a while." }
        val enUnit = unit("A fictional headline", en)
        assertTrue(Segments.postChars(listOf(enUnit.title!!) + en.split("\n")) > 2000)
        check(spec(zhSeg), enUnit, "a long en unit (en null)")
        check(spec(null), unit("虚构的长文标题", zhBody(20, 120)), "a long zh unit without the block")
    }

    @Test fun theWindowCapAndTheMemoryGate() {
        val capped = Segmentation(mapOf("zh" to Segmentation.Lang(2000, 400, 2, "all3", 3)), "FT05-SEG-01")
        val sp = spec(capped)
        val u = unit("虚构的长文标题", zhBody(20, 120, mapOf(17 to marker)))
        val st = Scripted(sp) { s -> if (s.size > 10) quiet(s) else nudgeAtMarker(s) }
        val j = analyzer(st, sp).analyze(u)
        val made = Segments.windowsOf(st.inputs[0], 400, 2).size
        assertTrue(made > 3)
        assertEquals("whole + the first 3 windows", 4, j.modelCalls); assertEquals(made - 3, j.flags["seg_windows_capped"])
        assertEquals("the marker is beyond the cap: no nudge", "no_nudge", j.postVerdict)
        // the gate says no after two windows: the rest is skipped, the whole-unit answer stands, nothing is invented
        val sp2 = spec(zhSeg)
        var asked = 0
        val st2 = Scripted(sp2) { s -> if (s.size > 10) quiet(s) else nudgeAtMarker(s) }
        val j2 = analyzer(st2, sp2, gate = { ++asked <= 2 }).analyze(u)
        val all = Segments.windowsOf(st2.inputs[0], 400, 2).size
        assertEquals(3, j2.modelCalls); assertEquals(all - 2, j2.flags["seg_windows_skipped"]); assertEquals("no_nudge", j2.postVerdict)
        assertFalse(j2.failed)
    }

    @Test fun theCascadeRunsPerUnit() {
        val sp = spec(zhSeg)
        val st = Scripted(sp) { s -> if (s.size > 10) quiet(s) else nudgeAtMarker(s) }
        val l2model = Scripted(sp, quiet)
        var acquired = 0; var released = 0
        val l2 = object : Layer2Source {
            override fun acquire(): StudentLayer { acquired++; return StudentLayer("l2", l2model.encoder, l2model.model, MultiClaimDecoder(sp, law)) }
            override fun release() { released++ }
            override val status = LayerStatus(LayerMode.TWO_LAYERS, LayerReason.OK, null, 0, null)
        }
        val u = unit("虚构的长文标题", zhBody(20, 120, mapOf(11 to marker)))
        // tau above 1: only a unit whose layer-1 verdict is not quiet is forwarded (the window(s) holding the marker)
        val j = analyzer(st, sp, layer2 = l2, forward = ForwardRule(1.1)).analyze(u)
        val ws = Segments.windowsOf(st.inputs[0], 400, 2)
        val withMarker = ws.count { w -> at(Segments.windowInput(st.inputs[0], w), "青石镇") > 0 }
        assertTrue(withMarker >= 1)
        assertEquals(withMarker, j.flags["l2_forwarded"]); assertEquals(withMarker, l2model.inputs.size); assertEquals(withMarker, j.flags["l2_used"])
        assertTrue("layer 2 sees the window, not the whole unit", l2model.inputs.all { it.size < st.inputs[0].size })
        assertEquals("layer 2's quiet answer replaces layer 1's nudge on that window", "no_nudge", j.postVerdict)
        assertEquals(1, acquired); assertEquals(1, released)
        assertEquals(1 + ws.size + withMarker, j.modelCalls)
    }

}

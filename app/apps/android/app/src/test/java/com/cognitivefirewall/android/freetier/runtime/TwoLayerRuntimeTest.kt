package com.cognitivefirewall.android.freetier.runtime

import com.cognitivefirewall.android.core.reading.ReadingSessionTracker
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.StitchConfig
import com.cognitivefirewall.android.freetier.OnDeviceUnitAnalyzer
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.model.FakeStudentModel
import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder
import com.cognitivefirewall.android.freetier.model.SentenceEncoder
import com.cognitivefirewall.android.freetier.model.StudentManifest2
import com.cognitivefirewall.android.freetier.model.StudentModel
import com.cognitivefirewall.android.freetier.model.StudentModelOutput
import com.cognitivefirewall.android.freetier.text.EncodedPost
import com.cognitivefirewall.android.freetier.text.ModelInput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The two-layer runtime with FAKE students behind scripted ONNX sessions (made-up outputs; nothing reads text): the ONNX feeds and
 * output layout, the low-memory rule, layer 2 on demand and released after each unit, the forward rule FWD-1, layer 2's verdict replacing layer 1's, and every way layer 2 can be missing (layer 1 stands).
 */
class TwoLayerRuntimeTest {
    private val law = LawProgram118(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText()))
    private val m1 = StudentManifest2.parse(File("src/test/resources/freetier/manifest2/student-manifest-2.l1-base.final.json").readText())
    private val m2 = StudentManifest2.parse(File("src/test/resources/freetier/manifest2/student-manifest-2.l2-merged.final.json").readText())
    private val spec1 = m1.spec()
    private val spec2 = m2.spec()
    private val dec1 = MultiClaimDecoder(spec1, law)
    private val dec2 = MultiClaimDecoder(spec2, law)
    private val encoder = SentenceEncoder { FakeStudentModel.encode(it) }

    private fun layer(name: String, m: StudentManifest2, sample: String, session: ScriptedSession = ScriptedSession(FakeStudentModel(m.spec()).with(sample))) =
        StudentLayer(name, encoder, OnnxStudentModel(m, session, fake = true), if (m.layer == 1) dec1 else dec2)

    private fun unit(body: String) = ReadingSessionTracker(StitchConfig(), "test-salt-0123456789abcdef", ModelInput::splitSentences)
        .onRead(ScreenRead("org.example.news", "虚构标题", body, at = 1_500), dwellQualified = true, settled = true).unit!!

    private val s1 = "虚构的公告说，镇上的水车从下个月起每天只转六个小时。"
    private val s2 = "公告还称，停转是因为河道里的淤泥让水位下降了百分之四十。"

    // ------------------------------------------------------------------------------------------------ ONNX feeds / outputs
    @Test fun feedsAndOutputsFollowTheExportLayout() {
        val session = ScriptedSession(FakeStudentModel(spec1).with("two_claims_nudge_second"))
        val model = OnnxStudentModel(m1, session, fake = true)
        val enc = FakeStudentModel.encode(listOf("虚构标题", s1, s2))
        val out = model.run(enc)
        val f = session.seenFeeds.single()
        assertEquals(listOf("input_ids", "attention_mask", "start_mask"), f.keys.toList())
        assertArrayEquals(enc.ids.map { it.toLong() }.toLongArray(), (f.getValue("input_ids") as Feed.Int64).data)
        assertTrue((f.getValue("attention_mask") as Feed.Int64).data.all { it == 1L })
        val sm = f.getValue("start_mask") as Feed.Bool // the manifest says bool
        assertEquals(enc.starts.toList(), sm.data.indices.filter { sm.data[it] })
        assertArrayEquals(longArrayOf(1, enc.ids.size.toLong()), sm.shape)
        val want = FakeStudentModel(spec1).with("two_claims_nudge_second").run(enc)
        assertEquals(3, out.pointer.size); assertEquals(enc.ids.size + 1, out.pointer[0].size)
        for (k in want.claims.keys) for (s in 0 until 3) assertArrayEquals(want.claims.getValue(k)[s], out.claims.getValue(k)[s], 0f)
        assertArrayEquals(want.count, out.count, 0f)
    }

    @Test fun singleClaimGraphsReadAsOneSlotAndWrongShapesThrow() {
        val enc = FakeStudentModel.encode(listOf("虚构标题", s1))
        val full = ScriptedSession.tensorsOf(FakeStudentModel(spec1).with("one_nudge_l5").run(enc), enc.ids.size)
        val legacy = full.mapValues { (n, t) -> if (t.shape.size == 3) FloatTensor(longArrayOf(1, t.shape[2]), t.data.copyOfRange(0, t.shape[2].toInt())) else t }
        val o = OnnxStudentModel.convert(legacy, m1, enc.ids.size)
        assertEquals(1, o.pointer.size); assertEquals(1, o.claims.getValue("F2").size)
        val bad = full + ("logits_F8" to FloatTensor(longArrayOf(1, 3, 5), FloatArray(15)))
        assertThrows(RuntimeException::class.java) { OnnxStudentModel.convert(bad, m1, enc.ids.size) }
        assertThrows(IllegalStateException::class.java) { OnnxStudentModel.convert(full - "count_logits", m1, enc.ids.size) }
    }

    @Test fun anInt64StartMaskWhenTheManifestSaysSo() {
        val json = File("src/test/resources/freetier/manifest2/student-manifest-2.l1-base.final.json").readText().replace("\"bool [B,T] true at the sentence markers\"", "\"int64 [B,T]\"")
        val m = StudentManifest2.parse(json)
        val session = ScriptedSession(FakeStudentModel(spec1).with("one_nudge_l5"))
        OnnxStudentModel(m, session, fake = true).run(FakeStudentModel.encode(listOf("h", s1)))
        assertTrue(session.seenFeeds.single().getValue("start_mask") is Feed.Int64)
    }

    // ------------------------------------------------------------------------------------------------ the memory rule
    @Test fun lowMemoryPhonesRunLayerOneOnly() {
        val p = LayerPolicy()
        assertEquals(LayerReason.LOW_RAM_DEVICE, p.deviceStatus(Mem.phone(8.0, 4.0, lowRam = true), true).reason)
        assertEquals(LayerReason.TOTAL_MEMORY_BELOW, p.deviceStatus(Mem.phone(3.8, 2.0), true).reason) // a 4 GB phone
        assertEquals(LayerMode.TWO_LAYERS, p.deviceStatus(Mem.phone(5.6, 2.5), true).mode) // a 6 GB phone
        assertEquals(LayerMode.TWO_LAYERS, p.deviceStatus(Mem.phone(7.6, 3.0), true).mode) // an 8 GB phone (Pixel 8a)
        assertEquals(LayerReason.MEMORY_UNKNOWN, p.deviceStatus(null, true).reason)
        assertEquals(LayerReason.NO_LAYER2, p.deviceStatus(Mem.phone(7.6, 3.0), false).reason)
        val peak = LayerPolicy.defaultPeak(597_000_000L)
        assertEquals(1_492_500_000L, peak)
        assertTrue(p.mayLoadNow(Mem.phone(7.6, 3.0), peak))
        assertFalse("free memory short right now", p.mayLoadNow(Mem.phone(7.6, 1.9), peak))
        assertFalse("the system says memory is low", p.mayLoadNow(Mem.phone(7.6, 3.0, low = true), peak))
    }

    @Test fun layerTwoLoadsOnDemandAndIsReleasedAfterUse() {
        val mem = FixedMemory(Mem.phone(7.6, 3.0))
        val stats = ModelRunStats()
        val sessions = ArrayList<ScriptedSession>()
        val l2 = OnDemandLayer2(LayerPolicy(), mem, 1_500_000_000L, { ScriptedSession(FakeStudentModel(spec2).with("no_main_claim")).also { sessions.add(it) }.let { layer("l2", m2, "", it) } }, stats)
        assertEquals(LayerMode.TWO_LAYERS, l2.status.mode)
        assertTrue(l2.acquire() != null && l2.loaded)
        l2.release()
        assertFalse(l2.loaded); assertTrue("the session is closed when released", sessions.single().closed)
        mem.mem = Mem.phone(7.6, 1.5)
        assertNull(l2.acquire()); assertEquals(1L, stats.snapshot()["l2_skipped_memory"])
        assertEquals(1L, stats.snapshot()["l2_loads"]); assertEquals(1L, stats.snapshot()["l2_releases"])
        // a phone in layer-1-only mode never loads it
        val small = OnDemandLayer2(LayerPolicy(), FixedMemory(Mem.phone(3.8, 2.0)), 1L, { error("must not load") }, stats)
        assertEquals(LayerReason.TOTAL_MEMORY_BELOW, small.status.reason); assertNull(small.acquire())
        // a load failure is counted and shown, and the next unit tries again
        var fail = true
        val flaky = OnDemandLayer2(LayerPolicy(), FixedMemory(Mem.phone(7.6, 3.0)), 1L, { if (fail) throw IllegalStateException("no ORT") else layer("l2", m2, "no_main_claim") }, stats)
        assertNull(flaky.acquire()); assertEquals(LayerReason.LAYER2_LOAD_FAILED, flaky.status.reason)
        fail = false
        assertTrue(flaky.acquire() != null); assertEquals(LayerReason.OK, flaky.status.reason)
    }

    @Test fun keepAliveUnloadsAfterIdle() {
        var now = 0L
        val l2 = OnDemandLayer2(LayerPolicy(), FixedMemory(Mem.phone(7.6, 3.0)), 1L, { layer("l2", m2, "no_main_claim") }, null, keepAliveMs = 60_000, clock = { now })
        l2.acquire(); l2.release(); assertTrue(l2.loaded)
        now = 30_000; l2.trim(); assertTrue(l2.loaded)
        now = 61_000; l2.trim(); assertFalse(l2.loaded)
    }

    // ------------------------------------------------------------------------------------------------ the cascade
    private fun analyzer(l1Sample: String, l2: Layer2Source?, stats: ModelRunStats? = null, tau: Double = ForwardRule.PROVISIONAL_TAU) =
        OnDeviceUnitAnalyzer(layer("l1", m1, l1Sample), l2, ForwardRule(tau), stats = stats)

    private fun onDemand(sample: String, mem: DeviceMemory? = Mem.phone(7.6, 3.0), stats: ModelRunStats? = null, made: MutableList<ScriptedSession> = ArrayList()) =
        OnDemandLayer2(LayerPolicy(), FixedMemory(mem), 1_000_000_000L, { ScriptedSession(FakeStudentModel(spec2).with(sample)).also { made.add(it) }.let { layer("l2", m2, sample, it) } }, stats)

    @Test fun layerTwoConfirmsOrOverrulesLayerOne() {
        val stats = ModelRunStats()
        val made = ArrayList<ScriptedSession>()
        val j = analyzer("one_nudge_l5", onDemand("no_main_claim", stats = stats, made = made), stats).analyze(unit("$s1\n$s2"))
        assertEquals("layer 2 says no main claim (F3 no_claim -> not judged): its verdict wins", "not_judged", j.postVerdict)
        assertTrue(j.verdicts.isEmpty()); assertEquals(2, j.modelCalls); assertEquals(1, j.flags["l2_used"]); assertTrue(j.fake)
        assertTrue("released after the unit", made.single().closed)
        val keep = analyzer("one_nudge_l5", onDemand("one_nudge_l5")).analyze(unit("$s1\n$s2"))
        assertEquals("nudge", keep.postVerdict); assertEquals(s1, keep.verdicts.single().sentenceText)
        val snap = stats.snapshot()
        assertEquals(1L, snap["l1_runs"]); assertEquals(1L, snap["l2_runs"]); assertEquals(1L, snap["l2_used"]); assertEquals(1L, snap["units"])
        assertTrue(snap.getValue("model_l1_ns") >= 0 && snap.getValue("analyze_ns") > 0)
    }

    @Test fun layerOneStandsWhenLayerTwoIsMissing() {
        // low-memory phone: layer 1 only
        val small = analyzer("one_nudge_l5", onDemand("no_main_claim", mem = Mem.phone(3.8, 2.0)))
        val j = small.analyze(unit("$s1\n$s2"))
        assertEquals("nudge", j.postVerdict); assertEquals(1, j.modelCalls); assertEquals(1, j.flags["l2_unavailable"])
        assertEquals(LayerMode.LAYER1_ONLY, small.layerStatus!!.mode)
        // memory short at that moment
        assertEquals("nudge", analyzer("one_nudge_l5", onDemand("no_main_claim", mem = Mem.phone(7.6, 1.2))).analyze(unit("$s1\n$s2")).postVerdict)
        // no layer 2 installed
        val none = analyzer("one_nudge_l5", NoLayer2())
        assertEquals("nudge", none.analyze(unit("$s1\n$s2")).postVerdict); assertEquals(LayerReason.NO_LAYER2, none.layerStatus!!.reason)
        // layer 2 throws while running: counted, layer 1 stands
        val broken = object : Layer2Source {
            override val status = LayerPolicy().deviceStatus(Mem.phone(7.6, 3.0), true)
            override fun acquire() = StudentLayer("l2", encoder, object : StudentModel {
                override val id = "broken"; override val fake = true
                override fun run(item: EncodedPost): StudentModelOutput = throw IllegalStateException("gone")
            }, dec2)
            override fun release() {}
        }
        val b = analyzer("one_nudge_l5", broken).analyze(unit("$s1\n$s2"))
        assertEquals("nudge", b.postVerdict); assertEquals(1, b.flags["l2_failed"]); assertEquals(2, b.modelCalls)
    }

    @Test fun quietLowScoreUnitsStayOnLayerOne() {
        val made = ArrayList<ScriptedSession>()
        val j = analyzer("no_main_claim", onDemand("one_nudge_l5", made = made)).analyze(unit("$s1\n$s2"))
        assertEquals("not_judged", j.postVerdict); assertEquals(1, j.modelCalls); assertTrue(made.isEmpty())
        assertNull(j.flags["l2_forwarded"])
        // tau 0: everything goes to layer 2
        val all = analyzer("no_main_claim", onDemand("one_nudge_l5"), tau = 0.0).analyze(unit("$s1\n$s2"))
        assertEquals("nudge", all.postVerdict); assertEquals(2, all.modelCalls)
    }

    @Test fun forwardScoreReadsTheLevelFourMassAndTheScamSignal() {
        val enc = FakeStudentModel.encode(listOf("h", s1))
        fun judged(sample: String) = dec1.judge(dec1.decode(FakeStudentModel(spec1).with(sample).run(enc), enc, "zh"))
        val rule = ForwardRule(0.5)
        // the manifest's temperatures (1.3-1.4 here) soften the fake's logits: p4 ~0.98 for med_drugs, ~0.04 for nothing
        assertTrue(rule.score(judged("one_nudge_l5"), dec1) > 0.9) // med_drugs is level 5
        assertTrue(rule.score(judged("no_main_claim"), dec1) < 0.1)
        assertTrue(rule.score(judged("scam_check"), dec1) > 0.9) // F5 check
        assertTrue(rule.wants(judged("scam_check"), dec1)); assertFalse(rule.wants(judged("no_main_claim"), dec1))
        assertEquals(0.4, ForwardRule.of(m1).tau, 1e-12); assertEquals(ForwardRule.PROVISIONAL_TAU, ForwardRule.of(null).tau, 0.0)
    }

    @Test fun layerTwoIsAcquiredOncePerUnit() {
        var acquires = 0; var releases = 0
        val counting = object : Layer2Source {
            override val status = LayerPolicy().deviceStatus(Mem.phone(7.6, 3.0), true)
            override fun acquire(): StudentLayer { acquires++; return layer("l2", m2, "one_nudge_l5") }
            override fun release() { releases++ }
        }
        // a long post the presplitter cuts into several pieces, every piece forwarded (tau 0)
        val long = (1..60).joinToString("\n") { "虚构的第${it}句话说，青石镇的水车会在下个月停转很长一段时间，原因据说是河道淤积。" }
        val j = analyzer("one_nudge_l5", counting, tau = 0.0).analyze(unit(long))
        assertEquals(1, acquires); assertEquals(1, releases)
        assertEquals(j.flags["l2_forwarded"], j.flags["l2_used"])
    }
}

package com.cognitivefirewall.android.freetier

import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram
import com.cognitivefirewall.android.freetier.law.factsOf
import com.cognitivefirewall.android.freetier.model.FactDecoder
import com.cognitivefirewall.android.freetier.model.StudentManifest
import com.cognitivefirewall.android.freetier.text.MmBertEncoder
import com.cognitivefirewall.android.freetier.text.MmBertTokenizer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/** The free tier's model side: the decoder's doubt rule against the JS reference, the risk mapping, the transport, the analyzer. */
class FreeTierPipelineTest {
    private val law = LawProgram(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.21.json").readText()))
    private val manifest = StudentManifest.parse(File("src/main/assets/freetier/student-manifest.json").readText())
    private val decoder = FactDecoder(manifest, law)

    /** The reference verdictOf (evaluate.mjs) over STUDENT-02 small's 2,228 exam1 answers (scripts/ondevice/decoder-golden.mjs). */
    @Test fun decoderMatchesTheReferenceDoubtRule() {
        var n = 0; var bad = 0; val ex = mutableListOf<String>()
        GZIPInputStream(javaClass.classLoader!!.getResourceAsStream("freetier/decoder-golden-student02-small.jsonl.gz")!!).bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val r = Json.parseToJsonElement(line).jsonObject
                val probs = r["probs"]!!.jsonObject.mapValues { (_, a) -> a.jsonArray.map { it.jsonPrimitive.content.toDouble() }.toDoubleArray() }
                val v = decoder.decodeProbabilities(probs, doubleArrayOf(1.0))
                val want = r["verdict"]!!.let { if (it is JsonNull) null else it.jsonPrimitive.content }
                val wantOff = r["verdict_doubt_off"]!!.let { if (it is JsonNull) null else it.jsonPrimitive.content }
                val wantUnsure = r["unsure"]!!.jsonArray.map { it.jsonPrimitive.content }
                val wantNear = r["near_edge"]!!.jsonArray.map { it.jsonPrimitive.content }
                val wantReason = r["reason_zh"]!!.let { if (it is JsonNull) null else it.jsonPrimitive.content }
                n++
                if (v.verdict != want || v.verdictDoubtOff != wantOff || v.unsure != wantUnsure || v.nearEdge != wantNear || v.decision?.reasonZh != wantReason) {
                    bad++; if (ex.size < 5) ex.add("want $want/$wantOff $wantUnsure got ${v.verdict}/${v.verdictDoubtOff} ${v.unsure}")
                }
            }
        }
        println("decoder parity: $n items, $bad mismatches")
        assertEquals(2228, n)
        assertEquals(ex.joinToString("\n"), 0, bad)
    }

    @Test fun pointerTiesGoToTheEarlierCandidate() {
        val probs = manifest.heads.associate { h -> h.fact to DoubleArray(h.classes.size) { if (it == 0) 0.9 else 0.1 / (h.classes.size - 1) } }
        assertEquals(-1, decoder.decodeProbabilities(probs, doubleArrayOf(0.4, 0.4, 0.2)).mainClaimSentence)
        assertEquals(1, decoder.decodeProbabilities(probs, doubleArrayOf(0.2, 0.3, 0.5)).mainClaimSentence)
    }

    @Test fun everyVerdictMapsToAValidRiskAndOnlyNudgeOrScamPresents() {
        val base = factsOf("F1" to "yes", "F2" to "asserts_own", "F3" to "fact", "F5" to "none", "F6a" to "med_drugs", "F7" to "L_none", "F8" to "not_specific", "F9" to "none", "F10" to "none")
        for (v in listOf("nudge", "scam_warning", "no_nudge", "needs_trace", "not_judged", "scam_verify", null)) {
            val risk = OnDeviceRisk.risk(v, base, "student02-small-int8", "law-program-1.6+law-v3.21", 40, UiLocale.EN_US)
            assertTrue("$v: ${risk.validate()}", risk.validate().isEmpty())
            val presents = risk.nudgeTier == NudgeTier.EPISTEMIC_NUDGE || risk.nudgeTier == NudgeTier.SCAM_ALERT
            assertEquals("$v", v == "nudge" || v == "scam_warning", presents)
            // law v3.33's verification prompt (scam_verify) presents nothing yet and is no abstention (no UI for it)
            if (v == "scam_verify") assertEquals(false, risk.abstained)
        }
        assertEquals(law.decide(base).verdict, "nudge") // a sanity anchor: level-5 medication claim without evidence
    }

    @Test fun transportCachesOneAnalysisAndFailsClosedWithoutAModel() = runTest {
        var calls = 0
        val analyzer = OnDeviceAnalyzer { _, _ -> calls++; OnDeviceResult("nudge", factsOf("F1" to "yes", "F2" to "asserts_own", "F3" to "fact"), 5, "m", "r") }
        var installed: OnDeviceAnalyzer? = null
        val t = OnDeviceScanTransport({ installed != null }, { installed })
        assertEquals(false, t.available)
        installed = analyzer
        assertEquals(true, t.available)
        val sw = TierSwitchTransport(none = com.cognitivefirewall.android.app.NoAnalysisEngine, onDevice = t, tier = { AnalysisTier.ON_DEVICE })
        assertEquals(true, sw.available)
        // the NONE tier (release, and debug by default) is the no-analysis engine: never available
        assertEquals(false, TierSwitchTransport(none = com.cognitivefirewall.android.app.NoAnalysisEngine, onDevice = t, tier = { AnalysisTier.NONE }).available)
        assertEquals(0, calls)
    }

    /** End to end on the JVM with the real tokenizer (git-ignored asset) and a fake student: text -> verdict. */
    @Test fun analyzerRunsEndToEndWithAFakeStudent() {
        val bin = File("src/debug/assets/freetier/${manifest.tokenizerFile}")
        assumeTrue("tokenizer asset absent", bin.isFile)
        val tok = bin.inputStream().use { MmBertTokenizer.load(it) }
        val pick = mapOf("F1" to "yes", "F2" to "asserts_own", "F3" to "fact", "F5" to "none", "F6a" to "med_drugs", "F7" to "L_none", "F8" to "not_specific", "F9" to "none", "F10" to "none")
        val runner = StudentRunner { item ->
            FactDecoder.RawOutput(manifest.heads.associate { h -> h.fact to FloatArray(h.classes.size) { if (h.classes[it] == pick[h.fact]) 5f else 0f } }, FloatArray(1 + item.ids.size) { if (it == 1 + item.starts.last()) 3f else -1e4f })
        }
        val a = FreeTierAnalyzer(manifest, law, MmBertEncoder(tok, manifest.maxLen), runner)
        val r = a.analyzePost("Stop taking your blood pressure pills. Doctors are hiding that garlic cures it.", "en")
        assertEquals("nudge", r.verdict)
        assertEquals(1, r.pieces.size)
        assertEquals(r.chosen.sentences.size - 1, r.chosen.verdict.mainClaimSentence)
        assertTrue(a.rubricVersion.length <= 64)
    }

    private val NL = 10.toChar().toString()

    @Test fun gateCachesDebouncesAndPausesOnBattery() {
        var now = 0L
        val g = FreeTierGate(FreeTierGateConfig(minIntervalMs = 1000, maxRunsPerMinute = 3, batteryFloorPct = 15), clock = { now })
        val ok = PowerState(batterySaver = false, levelPct = 80, charging = false)
        val k = g.key("a post", "en")
        assertTrue(g.check(k, "a post", ok) is FreeTierGate.Decision.Run)
        g.remember(k, OnDeviceResult("no_nudge", factsOf(), 1, "m", "r"))
        assertTrue(g.check(k, "a post", ok) is FreeTierGate.Decision.Cached) // never judged twice
        val k2 = g.key("another", "en")
        assertEquals("debounce", (g.check(k2, "another", ok) as FreeTierGate.Decision.Skip).reason)
        now += 1000
        assertEquals("battery_saver", (g.check(k2, "another", PowerState(true, 80, false)) as FreeTierGate.Decision.Skip).reason)
        assertEquals("battery_low", (g.check(k2, "another", PowerState(false, 14, false)) as FreeTierGate.Decision.Skip).reason)
        assertTrue(g.check(k2, "another", PowerState(false, 14, true)) is FreeTierGate.Decision.Run) // charging: runs
        now += 1000; assertTrue(g.check(g.key("c", null), "c", ok) is FreeTierGate.Decision.Run)
        now += 1000; assertEquals("rate", (g.check(g.key("d", null), "d", ok) as FreeTierGate.Decision.Skip).reason)
        assertEquals("sponsored", (g.check(g.key("Sponsored" + NL + "Buy now", null), "Sponsored" + NL + "Buy now", ok) as FreeTierGate.Decision.Skip).reason)
    }
}

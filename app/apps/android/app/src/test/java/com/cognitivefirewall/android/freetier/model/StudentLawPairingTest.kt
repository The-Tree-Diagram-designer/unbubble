package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.freetier.FreeTierAnalyzer
import com.cognitivefirewall.android.freetier.StudentRunner
import com.cognitivefirewall.android.freetier.law.LawEngine
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.text.MmBertEncoder
import com.cognitivefirewall.android.freetier.text.MmBertTokenizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * A student may only be paired with a law pack that reads the labeling guide it was trained on (manifest trained_on): the
 * shipped STUDENT-02 small (facts-schema.v2.0 / law v3.21) pairs with law-pack-v3.21 and is refused with law-pack-v3.22
 * (facts-schema.v2.1, which redefines F5 / F6a and the F1 / F8 help). A v2.1-trained manifest is the reverse. The launch law
 * v3.33 (law-program-1.18, facts-schema.v2.9.4) likewise pairs only with a v2.9.4-trained model.
 */
class StudentLawPairingTest {
    private val shippedText = File("src/main/assets/freetier/student-manifest.json").readText()
    private val shipped = StudentManifest.parse(shippedText)
    private fun law(mode: String) = LawProgram(LawPack.parse(File("src/main/assets/freetier/law-pack-$mode.json").readText()))
    private val v321 = law("v3.21")
    private val v322 = law("v3.22")
    private val v333 = LawEngine.load(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText()))

    /** The shipped manifest as if its model had been trained on facts-schema.v2.9.4 / the launch law v3.33 (the next student). */
    private val v294Text = shippedText
        .replace("\"facts_schema\": \"facts-schema.v2.0\"", "\"facts_schema\": \"facts-schema.v2.9.4\"")
        .replace("\"law\": \"v3.21\"", "\"law\": \"v3.33\"")
        .replace("\"law_pack\": \"law-pack-v3.21.json\"", "\"law_pack\": \"law-pack-v3.33.json\"")

    /** The shipped manifest as if its model had been trained on facts-schema.v2.1 / law v3.22 (e.g. STUDENT-04). */
    private val v21Text = shippedText
        .replace("\"facts_schema\": \"facts-schema.v2.0\"", "\"facts_schema\": \"facts-schema.v2.1\"")
        .replace("\"law\": \"v3.21\"", "\"law\": \"v3.22\"")
        .replace("\"law_pack\": \"law-pack-v3.21.json\"", "\"law_pack\": \"law-pack-v3.22.json\"")

    @Test fun theShippedPairIsStampedAndAccepted() {
        assertEquals("facts-schema.v2.0", shipped.trainedFactsSchema)
        assertEquals("v3.21", shipped.trainedLaw)
        assertEquals("law-pack-v3.21.json", shipped.lawPack)
        assertEquals(shipped.trainedFactsSchema, v321.pack.schema)
        shipped.requirePairsWith(v321.pack)
        FactDecoder(shipped, v321) // constructs
    }

    @Test fun theShippedModelIsRefusedWithTheV322Pack() {
        val e = assertThrows(IllegalArgumentException::class.java) { shipped.requirePairsWith(v322.pack) }
        assertTrue(e.message, e.message!!.contains("facts-schema.v2.0") && e.message!!.contains("facts-schema.v2.1") && e.message!!.contains("refusing"))
        assertThrows(IllegalArgumentException::class.java) { FactDecoder(shipped, v322) }
    }

    /** The analyzer (what the app loads) refuses the mismatched pair; the swapped pair (v2.1 model + v3.22 pack) runs end to
     *  end with a fake student. Needs the real tokenizer (git-ignored asset). */
    @Test fun theAnalyzerRefusesAMismatchAndRunsTheSwappedPair() {
        val bin = File("src/debug/assets/freetier/${shipped.tokenizerFile}")
        assumeTrue("tokenizer asset absent", bin.isFile)
        val tok = bin.inputStream().use { MmBertTokenizer.load(it) }
        val pick = mapOf("F1" to "yes", "F2" to "asserts_own", "F3" to "fact", "F5" to "none", "F6a" to "med_drugs", "F7" to "L_none", "F8" to "not_specific", "F9" to "none", "F10" to "none")
        val runner = StudentRunner { item ->
            FactDecoder.RawOutput(shipped.heads.associate { h -> h.fact to FloatArray(h.classes.size) { if (h.classes[it] == pick[h.fact]) 5f else 0f } }, FloatArray(1 + item.ids.size) { if (it == 1 + item.starts.last()) 3f else -1e4f })
        }
        val e = assertThrows(IllegalArgumentException::class.java) { FreeTierAnalyzer(shipped, v322, MmBertEncoder(tok, shipped.maxLen), runner) }
        assertTrue(e.message, e.message!!.contains("refusing"))
        val m = StudentManifest.parse(v21Text)
        val a = FreeTierAnalyzer(m, v322, MmBertEncoder(tok, m.maxLen), runner)
        val r = a.analyzePost("Stop taking your blood pressure pills. Doctors are hiding that garlic cures it.", "en")
        assertEquals("nudge", r.verdict)
        assertEquals("v3.22", r.chosen.verdict.decision!!.toJson()["law"].toString().trim('"'))
        assertEquals("law-program-1.6+law-v3.22", a.rubricVersion)
    }

    @Test fun aV21TrainedModelPairsWithV322AndIsRefusedWithV321() {
        val m = StudentManifest.parse(v21Text)
        assertEquals("facts-schema.v2.1", m.trainedFactsSchema)
        assertEquals("v3.22", m.trainedLaw)
        assertEquals("law-pack-v3.22.json", m.lawPack)
        m.requirePairsWith(v322.pack)
        FactDecoder(m, v322)
        val e = assertThrows(IllegalArgumentException::class.java) { FactDecoder(m, v321) }
        assertTrue(e.message, e.message!!.contains("facts-schema.v2.1") && e.message!!.contains("facts-schema.v2.0"))
    }

    /** The launch law v3.33 reads facts-schema.v2.9.4: the shipped STUDENT-02 (v2.0) is refused with it, a v2.9.4-trained
     *  model pairs with it (and is refused with v3.21). The shipped manifest stays on v3.21 until such a model exists. */
    @Test fun theLaunchLawPairsOnlyWithAV294TrainedModel() {
        assertTrue(v333 is LawProgram118)
        assertEquals(LawEngine.LAUNCH_LAW, v333.mode)
        assertEquals("facts-schema.v2.9.4", v333.pack.schema)
        val e = assertThrows(IllegalArgumentException::class.java) { FactDecoder(shipped, v333) }
        assertTrue(e.message, e.message!!.contains("facts-schema.v2.0") && e.message!!.contains("facts-schema.v2.9.4") && e.message!!.contains("refusing"))
        val m = StudentManifest.parse(v294Text)
        assertEquals("v3.33", m.trainedLaw)
        assertEquals(LawEngine.LAUNCH_LAW_PACK, m.lawPack)
        m.requirePairsWith(v333.pack)
        FactDecoder(m, v333)
        assertThrows(IllegalArgumentException::class.java) { FactDecoder(m, v321) }
    }

    /** The decoder on the launch law: argmax facts -> decide(); near-edge facts whose runner-up changes the verdict class ->
     *  decideUnsure() of law-program-1.18 (G2.13 追加款第三项); the v3.33 verdicts (scam_verify) come through unchanged. */
    @Test fun theDecoderRunsTheLaunchLaw() {
        val m = StudentManifest.parse(v294Text)
        val d = FactDecoder(m, v333)
        /** argmax = pick; for a fact in [soft] the top is 0.55 (near the edge) and the given runner-up 0.35. */
        fun probs(pick: Map<String, String>, soft: Map<String, String> = emptyMap()) = m.heads.associate { h ->
            val i = h.classes.indexOf(pick[h.fact]); require(i >= 0) { "${h.fact}=${pick[h.fact]}" }
            val j = soft[h.fact]?.let { h.classes.indexOf(it) } ?: -1
            val rest = if (j >= 0) 0.10 / (h.classes.size - 2) else 0.03 / (h.classes.size - 1)
            h.fact to DoubleArray(h.classes.size) { k -> if (j >= 0) (if (k == i) 0.55 else if (k == j) 0.35 else rest) else if (k == i) 0.97 else rest }
        }
        val nudge = mapOf("F1" to "yes", "F2" to "asserts_own", "F3" to "fact", "F5" to "none", "F6a" to "med_drugs", "F7" to "L_none", "F8" to "not_specific", "F9" to "none", "F10" to "none")
        val a = d.decodeProbabilities(probs(nudge), doubleArrayOf(1.0))
        assertEquals("nudge", a.verdict)
        assertEquals("law-program-1.18", a.decision!!.toJson()["program"].toString().trim('"'))
        assertEquals("v3.33", a.decision!!.toJson()["law"].toString().trim('"'))
        val check = d.decodeProbabilities(probs(nudge + ("F3" to "opinion") + ("F5" to "check")), doubleArrayOf(1.0))
        assertEquals("scam_verify", check.verdict) // the reader's verification prompt (law clause G2.12), not a nudge
        val shaky = d.decodeProbabilities(probs(nudge, soft = mapOf("F2" to "reports_no_stance")), doubleArrayOf(1.0))
        assertEquals(listOf("F2"), shaky.nearEdge)
        assertEquals(listOf("F2"), shaky.unsure)
        assertEquals("nudge", shaky.verdictDoubtOff)
        assertEquals("no_nudge", shaky.verdict) // an OWN doubt: no nudge, also at level 5 (law clause G2.13)
    }

    @Test fun aManifestWithoutTrainingStampsIsRefused() {
        val start = shippedText.indexOf(" \"trained_on\": {")
        val end = shippedText.indexOf(" },\n", start) + 4
        assertTrue(start > 0 && end > start)
        val e = assertThrows(IllegalStateException::class.java) { StudentManifest.parse(shippedText.removeRange(start, end)) }
        assertTrue(e.message, e.message!!.contains("trained_on"))
    }
}

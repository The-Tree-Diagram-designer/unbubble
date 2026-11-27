package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File
import kotlin.math.ln

/**
 * f6a-class-1, the per-class F6a tau4 (rule_2_class_tau4): after the
 * language F6a thresholds have decoded F6a = v, a class tau4 for v in the item's language demotes v to the most probable value
 * below level 4 when p4 < tau; it fires only for that value and language, p4 >= tau keeps v, and a kit without the block decodes
 * exactly as before. FAKE outputs only (made-up facts); the F6a row of the one claim is replaced by fixed probabilities.
 */
class F6aClassThresholdTest {
    private val law = LawProgram118(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText()))
    private val base = MultiClaimSpec.fromLawPack(law.pack)
    private val f6a = base.claimHeads.first { it.fact == "F6a" }
    private val sentences = listOf("虚构标题", "虚构第一句。", "虚构第二句。")
    private val samples = """{"samples": [
 {"name": "l4_claim", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "own_money", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"}]}
]}"""

    private fun spec(cls: MultiClaimSpec.F6aClassRule?, th: Map<String, MultiClaimSpec.F6aThresholds> = emptyMap()) =
        MultiClaimSpec(base.postHeads, base.claimHeads, doubt = null, f6aThresholds = th, trainedFactsSchema = law.pack.schema, f6aClass = cls)

    /** own_money (level 4) 0.5, med_drugs (level 5) 0.1, ordinary_choice (below 4) 0.4: argmax own_money, p4 = 0.6. */
    private val probs = mapOf("own_money" to 0.5, "med_drugs" to 0.1, "ordinary_choice" to 0.4)

    private fun run(s: MultiClaimSpec, lang: String, p: Map<String, Double> = probs): MultiClaimDecoder.Judged {
        val d = MultiClaimDecoder(s, law)
        val enc = FakeStudentModel.encode(sentences)
        val out = FakeStudentModel(s, samples, "l4_claim").run(enc)
        val row = FloatArray(f6a.classes.size) { i -> p[f6a.classes[i]]?.let { ln(it).toFloat() } ?: -40f }
        val claims = out.claims.toMutableMap()
        claims["F6a"] = listOf(row) + out.claims.getValue("F6a").drop(1)
        return d.judge(d.decode(StudentModelOutput(out.post, claims, out.pointer, out.count, out.f10Pointer), enc, lang))
    }
    private fun f6aOf(j: MultiClaimDecoder.Judged) = j.decoded.claims.single().facts["F6a"]

    private fun rule(vararg e: Pair<String, Map<String, Double>>) = MultiClaimSpec.F6aClassRule(mapOf(*e))

    @Test fun theFixtureLevels() {
        val d = MultiClaimDecoder(base, law)
        assertEquals(4, d.levelOfImpact("own_money")); assertEquals(5, d.levelOfImpact("med_drugs"))
        assertEquals(true, d.levelOfImpact("ordinary_choice") < 4); assertEquals(4, d.levelOfImpact("hostility"))
        val j = run(spec(null), "zh")
        assertEquals("own_money", f6aOf(j)); assertEquals("nudge", j.verdict)
    }

    @Test fun demotesOnlyThatValueInThatLanguage() {
        val s = spec(rule("zh" to mapOf("own_money" to 0.7)))
        val zh = run(s, "zh")
        assertEquals("zh: p4 0.6 < 0.7 -> the best value below level 4", "ordinary_choice", f6aOf(zh)); assertNotEquals("nudge", zh.verdict)
        assertEquals("zh-Hans reads the zh key", "ordinary_choice", f6aOf(run(s, "zh-Hans")))
        assertEquals("en has no class tau", "own_money", f6aOf(run(s, "en"))); assertEquals("nudge", run(s, "en").verdict)
        val other = spec(rule("zh" to mapOf("hostility" to 0.99), "en" to mapOf("med_drugs" to 0.99)))
        assertEquals("a tau for another value does nothing", "own_money", f6aOf(run(other, "zh")))
        assertEquals("own_money", f6aOf(run(other, "en")))
    }

    @Test fun p4AtOrAboveTheClassTauKeepsTheValue() {
        assertEquals("own_money", f6aOf(run(spec(rule("zh" to mapOf("own_money" to 0.55))), "zh")))
        val d = MultiClaimDecoder(spec(null), law)
        val p = DoubleArray(f6a.classes.size) { i -> probs[f6a.classes[i]] ?: 0.0 }
        val v = f6a.classes.indexOf("own_money")
        assertEquals("p4 == tau keeps", v, d.f6aClassDemote(f6a, p, v, 0.6))
        assertEquals(f6a.classes.indexOf("ordinary_choice"), d.f6aClassDemote(f6a, p, v, 0.6001))
    }

    @Test fun theDemotionIsTheFirstMaximumBelowLevel4() {
        val below = f6a.classes.filter { MultiClaimDecoder(base, law).levelOfImpact(it) < 4 }
        val a = below[0]; val b = below[1]
        val p = mapOf("own_money" to 0.5, b to 0.25, a to 0.25)
        assertEquals("tie: the earlier option", a, f6aOf(run(spec(rule("zh" to mapOf("own_money" to 0.9))), "zh", p)))
    }

    @Test fun runsAfterTheLanguageThresholds() {
        // language t4 0.3, t5 argmax: own_money stays; the class tau then demotes it
        val th = mapOf("zh" to MultiClaimSpec.F6aThresholds(0.3, null))
        assertEquals("own_money", f6aOf(run(spec(null, th), "zh")))
        assertEquals("ordinary_choice", f6aOf(run(spec(rule("zh" to mapOf("own_money" to 0.7)), th), "zh")))
        // language t5 0.1 picks med_drugs (p5 / p4 = 0.17): a tau on own_money no longer applies, one on med_drugs does
        val th5 = mapOf("zh" to MultiClaimSpec.F6aThresholds(0.3, 0.1))
        assertEquals("med_drugs", f6aOf(run(spec(rule("zh" to mapOf("own_money" to 0.99)), th5), "zh")))
        assertEquals("ordinary_choice", f6aOf(run(spec(rule("zh" to mapOf("med_drugs" to 0.7)), th5), "zh")))
        assertEquals("med_drugs", f6aOf(run(spec(rule("zh" to mapOf("med_drugs" to 0.5)), th5), "zh")))
    }

    @Test fun aKitWithoutTheBlockDecodesAsBefore() {
        val dists = listOf(probs, mapOf("hostility" to 0.45, "ordinary_choice" to 0.35, "med_drugs" to 0.2), mapOf("med_drugs" to 0.9, "own_money" to 0.1))
        for (p in dists) for (lang in listOf("zh", "en")) {
            val old = run(spec(null), lang, p); val off = run(spec(rule("ja" to mapOf("own_money" to 0.99, "hostility" to 0.99, "med_drugs" to 0.99))), lang, p)
            assertEquals(old.decoded.claims.single().facts, off.decoded.claims.single().facts)
            val r0 = old.decoded.claims.single().readings.first { it.fact == "F6a" }; val r1 = off.decoded.claims.single().readings.first { it.fact == "F6a" }
            assertEquals(r0.value, r1.value); assertEquals(r0.top, r1.top, 0.0); assertEquals(r0.runnerUp, r1.runnerUp)
            assertEquals(old.verdict, off.verdict)
        }
    }
}

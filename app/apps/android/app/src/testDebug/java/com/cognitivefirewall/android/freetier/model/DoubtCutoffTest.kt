package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * doubt-cut-1, the dev-calibrated per-language doubt cut-off (reference
 * s05-doubt.mjs / s05-score.mjs judgeFacts): the decoder reads the cut-off of the item's language, null = off (plain decide),
 * a language not in the map and older kits keep 0.65. FAKE outputs only (made-up facts), the same sample as TraceRuleTest:
 * after trace-1 at 0.7 the level-4 F8 is not_specific with p ≈ 0.25 and its runner-up named_weak_source changes the verdict class.
 */
class DoubtCutoffTest {
    private val law = LawProgram118(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText()))
    private val base = MultiClaimSpec.fromLawPack(law.pack)
    private val golden = Json.parseToJsonElement(File("src/test/resources/freetier/trace-threshold-golden.json").readText()).jsonObject
    private val triggers: Map<Int, Map<String, Set<String>>> = golden["triggers"]!!.jsonObject.entries.associate { (k, v) ->
        (if (k == "level_4") 4 else 5) to v.jsonObject.entries.associate { (f, vs) -> f to vs.jsonArray.map { it.jsonPrimitive.content }.toSet() }
    }
    private fun spec(doubt: MultiClaimSpec.Doubt?) = MultiClaimSpec(base.postHeads, base.claimHeads, doubt = doubt, trainedFactsSchema = law.pack.schema,
        trace = MultiClaimSpec.TraceRule(mapOf("zh" to 0.7, "en" to 0.7), triggers))
    private val sentences = listOf("虚构标题", "虚构第一句。", "虚构第二句。")
    private val samples = """{"samples": [
 {"name": "thin_weak_source_l4", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "own_money", "F7": "L_none", "F8": "named_weak_source", "F9": "none", "F10": "none", "near": {"F8": "not_specific"}}]}
]}"""

    private fun judged(doubt: MultiClaimSpec.Doubt?, lang: String): MultiClaimDecoder.Judged {
        val s = spec(doubt)
        val d = MultiClaimDecoder(s, law)
        val enc = FakeStudentModel.encode(sentences)
        return d.judge(d.decode(FakeStudentModel(s, samples, "thin_weak_source_l4").run(enc), enc, lang))
    }

    @Test fun olderKitsKeep065ForEveryLanguage() {
        for (lang in listOf("zh", "en", "zh-Hans", null)) {
            val j = judged(MultiClaimSpec.Doubt(), lang ?: "en")
            assertEquals("nudge", j.verdictDoubtOff); assertEquals("needs_trace", j.verdict); assertEquals(listOf("F8"), j.unsureClaims[0])
        }
    }

    @Test fun offForALanguageIsThePlainReading() {
        val d = MultiClaimSpec.Doubt(byLang = mapOf("zh" to null, "en" to 0.65))
        val zh = judged(d, "zh")
        assertEquals("zh off: nothing is unsure", "nudge", zh.verdict); assertTrue(zh.unsureClaims.all { it.isEmpty() }); assertTrue(zh.unsureTop.isEmpty())
        assertEquals(zh.verdictDoubtOff, zh.verdict)
        assertEquals("zh-TW reads the zh key", "nudge", judged(d, "zh-TW").verdict)
        assertEquals("en keeps 0.65", "needs_trace", judged(d, "en").verdict)
    }

    @Test fun theCutoffOfTheItemsLanguageDecides() {
        val d = MultiClaimSpec.Doubt(byLang = mapOf("zh" to 0.2, "en" to 0.3))
        assertEquals("zh 0.2 < p ≈ 0.25: not near the edge", "nudge", judged(d, "zh").verdict)
        assertEquals("en 0.3 >= p ≈ 0.25: unsure", "needs_trace", judged(d, "en").verdict)
        val partial = MultiClaimSpec.Doubt(byLang = mapOf("zh" to 0.2))
        assertEquals("a language not in the map: choice_top_max 0.65", "needs_trace", judged(partial, "en").verdict)
        assertEquals(0.65, partial.cutoff("en")!!, 1e-12); assertEquals(0.2, partial.cutoff("zh")!!, 1e-12)
        assertNull(MultiClaimSpec.Doubt(byLang = mapOf("en" to null)).cutoff("en"))
    }

    @Test fun noDoubtBlockStaysThePlainReading() {
        val j = judged(null, "zh")
        assertEquals("nudge", j.verdict); assertEquals(j.verdictDoubtOff, j.verdict)
    }

    @Test fun refusals() {
        assertThrows(IllegalArgumentException::class.java) { MultiClaimSpec.Doubt(byLang = mapOf("zh" to 1.0)) }
        assertThrows(IllegalArgumentException::class.java) { MultiClaimSpec.Doubt(byLang = mapOf("en" to 0.0)) }
        assertEquals(MultiClaimSpec.Doubt.RULE, "doubt-cut-1")
    }
}

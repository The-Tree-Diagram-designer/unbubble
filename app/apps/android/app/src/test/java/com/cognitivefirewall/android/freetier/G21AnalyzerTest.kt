package com.cognitivefirewall.android.freetier

import com.cognitivefirewall.android.freetier.law.CompilationSplitter
import com.cognitivefirewall.android.freetier.law.LawEngine
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram
import com.cognitivefirewall.android.freetier.model.FactDecoder
import com.cognitivefirewall.android.freetier.model.StudentManifest
import com.cognitivefirewall.android.freetier.text.MmBertEncoder
import com.cognitivefirewall.android.freetier.text.MmBertTokenizer
import com.cognitivefirewall.android.freetier.text.Post
import com.cognitivefirewall.android.freetier.text.Presplit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The G2.1 compilation splitter (g21-split-1.1) in the analyzer: law v3.22 (a v2.1-trained manifest + law-pack-v3.22) and the
 * launch law v3.33 (a v2.9.4-trained manifest + law-pack-v3.33) split a compilation into
 * items, each judged on its own with the background in its headline slot, results per item; law v3.21 (the shipped pair) keeps
 * the pre-split path and never runs the splitter. Needs the real tokenizer (git-ignored asset); the student is a fake whose
 * k-th call returns the k-th fact set.
 */
class G21AnalyzerTest {
    private val shippedText = File("src/main/assets/freetier/student-manifest.json").readText()
    private val shipped = StudentManifest.parse(shippedText)
    private val v21 = StudentManifest.parse(
        shippedText.replace("\"facts_schema\": \"facts-schema.v2.0\"", "\"facts_schema\": \"facts-schema.v2.1\"")
            .replace("\"law\": \"v3.21\"", "\"law\": \"v3.22\"").replace("\"law_pack\": \"law-pack-v3.21.json\"", "\"law_pack\": \"law-pack-v3.22.json\""),
    )
    /** A v2.9.4-trained manifest (the next student) for the launch law v3.33. */
    private val v294 = StudentManifest.parse(
        shippedText.replace("\"facts_schema\": \"facts-schema.v2.0\"", "\"facts_schema\": \"facts-schema.v2.9.4\"")
            .replace("\"law\": \"v3.21\"", "\"law\": \"v3.33\"").replace("\"law_pack\": \"law-pack-v3.21.json\"", "\"law_pack\": \"law-pack-v3.33.json\""),
    )
    private fun law(mode: String) = LawProgram(LawPack.parse(File("src/main/assets/freetier/law-pack-$mode.json").readText()))
    private val v333 = LawEngine.load(LawPack.parse(File("src/main/assets/freetier/${LawEngine.LAUNCH_LAW_PACK}").readText()))
    private val nudge = mapOf("F1" to "yes", "F2" to "asserts_own", "F3" to "fact", "F5" to "none", "F6a" to "med_drugs", "F7" to "L_none", "F8" to "not_specific", "F9" to "none", "F10" to "none")
    private val opinion = nudge + ("F3" to "opinion")

    private fun tokenizer(): MmBertTokenizer {
        val bin = File("src/debug/assets/freetier/${shipped.tokenizerFile}")
        assumeTrue("tokenizer asset absent", bin.isFile)
        return bin.inputStream().use { MmBertTokenizer.load(it) }
    }

    /** k-th call -> picks[k % size]; records the calls. */
    private class Fake(val m: StudentManifest, val picks: List<Map<String, String>>) : StudentRunner {
        var calls = 0
        override fun run(item: com.cognitivefirewall.android.freetier.text.EncodedPost): FactDecoder.RawOutput {
            val pick = picks[calls++ % picks.size]
            return FactDecoder.RawOutput(m.heads.associate { h -> h.fact to FloatArray(h.classes.size) { if (h.classes[it] == pick[h.fact]) 5f else 0f } }, FloatArray(1 + item.ids.size) { if (it == 1 + item.starts.last()) 3f else -1e4f })
        }
    }

    private val compilation = listOf(
        "2025年1月1日",
        "谣言：某市地铁明天起全线停运？",
        "真相：近日有网民发布消息称某市地铁全线停运，经当地交通部门核实，地铁运营正常。",
        "科普：冬季取暖要注意，这些误区别再信了",
        "详情：天气转冷，很多人开始使用取暖设备。专家提醒，取暖器不要和其他大功率电器共用插座。",
        "通报：一网民编造某地爆炸谣言被依法查处",
        "详情：近日，某地网民为博取流量编造爆炸谣言，警方依法对其作出行政处罚。",
    ).joinToString("\n")

    @Test fun lawV322SplitsACompilationAndJudgesEachItemOnItsOwn() {
        val tok = tokenizer()
        val fake = Fake(v21, listOf(opinion, nudge, opinion))
        val a = FreeTierAnalyzer(v21, law("v3.22"), MmBertEncoder(tok, v21.maxLen), fake)
        val r = a.analyzePost(compilation, "zh", headline = "今日辟谣（2025年1月1日）", id = "p1")
        assertNotNull(r.g21)
        val g = r.g21!!
        assertTrue(g.reason, g.split)
        assertEquals(3, r.pieces.size)
        assertEquals(3, fake.calls) // one student run per item
        assertTrue(r.split)
        assertEquals(g.reason, r.why)
        assertEquals(listOf("p1#p1", "p1#p2", "p1#p3"), r.pieces.map { it.piece.id })
        for (p in r.pieces) assertEquals("今日辟谣（2025年1月1日）\n2025年1月1日", p.piece.headline) // title + lead = background
        assertEquals(g.items.map { it.text }, r.pieces.map { it.piece.text })
        assertEquals(listOf<Boolean?>(true, true, null), r.pieces.map { it.endConfirmed })
        assertEquals(listOf("no_nudge", "nudge", "no_nudge"), r.pieces.map { it.verdict.verdict }) // results per item
        assertEquals("nudge", r.verdict)
        assertEquals("p1#p2", r.chosen.piece.id)
        assertEquals("v3.22", r.chosen.verdict.decision!!.toJson()["law"].toString().trim('"'))
        assertEquals("law-program-1.6+law-v3.22", a.rubricVersion) // stamps unchanged
    }

    @Test fun theLaunchLawSplitsACompilationAndJudgesEachItemOnItsOwn() {
        assertTrue(CompilationSplitter.appliesTo(v333.mode))
        val tok = tokenizer()
        val fake = Fake(v294, listOf(opinion, nudge, opinion))
        val a = FreeTierAnalyzer(v294, v333, MmBertEncoder(tok, v294.maxLen), fake)
        val r = a.analyzePost(compilation, "zh", headline = "今日辟谣（2025年1月1日）", id = "p1")
        val g = r.g21!!
        assertTrue(g.reason, g.split)
        assertEquals(3, r.pieces.size)
        assertEquals(listOf("g21:marker:label"), r.pieces.map { it.piece.piece!!.kind }.distinct())
        assertEquals(listOf("no_nudge", "nudge", "no_nudge"), r.pieces.map { it.verdict.verdict })
        assertEquals("v3.33", r.chosen.verdict.decision!!.toJson()["law"].toString().trim('"'))
        assertEquals("law-program-1.18+law-v3.33", a.rubricVersion)
    }

    @Test fun lawV322WithoutACompilationFallsBackToThePreSplit() {
        val tok = tokenizer()
        val a = FreeTierAnalyzer(v21, law("v3.22"), MmBertEncoder(tok, v21.maxLen), Fake(v21, listOf(nudge)))
        val text = "Stop taking your blood pressure pills. Doctors are hiding that garlic cures it."
        val r = a.analyzePost(text, "en")
        assertEquals(false, r.g21!!.split)
        assertEquals("no item structure", r.g21!!.reason)
        assertEquals(1, r.pieces.size)
        assertEquals(Presplit.presplit(Post("post", "en", null, text)).why, r.why)
        assertNull(r.pieces[0].endConfirmed)
        assertEquals("nudge", r.verdict)
    }

    @Test fun lawV321NeverRunsTheSplitter() {
        val tok = tokenizer()
        val fake = Fake(shipped, listOf(opinion, nudge, opinion))
        val a = FreeTierAnalyzer(shipped, law("v3.21"), MmBertEncoder(tok, shipped.maxLen), fake)
        val r = a.analyzePost(compilation, "zh", headline = "今日辟谣（2025年1月1日）", id = "p1")
        assertNull(r.g21)
        val pre = Presplit.presplit(Post("p1", "zh", "今日辟谣（2025年1月1日）", compilation))
        assertEquals(pre.split, r.split)
        assertEquals(pre.why, r.why)
        assertEquals(pre.pieces.map { it.id to it.text }, r.pieces.map { it.piece.id to it.piece.text })
        assertEquals(pre.pieces.map { it.headline }, r.pieces.map { it.piece.headline })
        assertTrue(r.pieces.all { it.endConfirmed == null })
        assertEquals("law-program-1.6+law-v3.21", a.rubricVersion)
        assertTrue(!CompilationSplitter.appliesTo(law("v3.21").mode))
    }
}

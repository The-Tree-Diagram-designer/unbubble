package com.cognitivefirewall.android.freetier.text

import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.reading.ReadingSessionTracker
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.StitchConfig
import com.cognitivefirewall.android.core.text.RedactionKind
import com.cognitivefirewall.android.core.text.normalizeText
import com.cognitivefirewall.android.core.text.redactSensitive
import com.cognitivefirewall.android.freetier.OnDeviceUnitAnalyzer
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.model.FakeStudentModel
import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder
import com.cognitivefirewall.android.freetier.model.MultiClaimSpec
import com.cognitivefirewall.android.freetier.model.SentenceEncoder
import com.cognitivefirewall.android.freetier.text.FreeTierFixtures.strings
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * cf-model-input-1 on the phone against the training path. The golden (src/test/resources/freetier/model-input-golden.json,
 * synthetic texts) was written by the JS reference: privacy.ts minimizeText (verbatim copy, checked against data-collect's file),
 * then sentences.mjs sentencesOf and norm-input-1.mjs normalizeSentence per sentence.
 */
class ModelInputTest {
    private val rows = FreeTierFixtures.read("model-input-golden.json").jsonObject["rows"]!!.jsonArray.map { it.jsonObject }

    /** Known, documented differences of the phone path (ModelInput KDoc): NFKC before the collector's rules (fullwidth URL), the
     *  "…" NFKC writes as "..." before a capital, ASCII ! ? typed between CJK characters, a fullwidth ？ between Latin words. */
    private val knownGaps = setOf("ＵＲＬ ｗｗｗ．ｅｘａｍｐｌｅ．ｃｏｍ", "Wait… The end.", "你好!这里是ASCII感叹号?后面是中文", "line one\nline two？line three")

    @Test fun theCollectorRulesMatchMinimizeText() {
        val bad = rows.mapNotNull { r ->
            val text = r["text"]!!.jsonPrimitive.content
            val want = r["minimized"]!!.jsonPrimitive.content
            val got = ModelInput.minimizeOnly(text).text.trim()
            if (got != want) "${text.take(40)}: got '$got' want '$want'" else null
        }
        assertTrue("minimizeText differs:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** The whole phone path (NFKC by the host's redaction, then prepare -> sentences -> normalizeSentence) == the training path. */
    @Test fun thePhonePathGivesTheTrainingSentences() {
        var same = 0
        val bad = ArrayList<String>()
        for (r in rows) {
            val text = r["text"]!!.jsonPrimitive.content
            val want = r["train"]!!.strings()
            val screen = normalizeText(text, keepLineBreaks = true)
            val got = Sentences.sentencesOf(null, ModelInput.prepare(screen).text).map(ModelInput::normalizeSentence)
            if (got == want) same++ else if (text !in knownGaps) bad.add("${text.take(40)}: got $got want $want")
        }
        assertTrue("phone path differs:\n" + bad.joinToString("\n"), bad.isEmpty())
        assertEquals(rows.size - knownGaps.size, same)
    }

    @Test fun everyPhoneTokenBecomesATrainingPlaceholder() {
        for (k in RedactionKind.entries) {
            val out = ModelInput.prepare("before ${k.token} after").text
            assertFalse("${k.token} left in", out.contains(k.token))
            assertTrue(out, Regex("""\[redacted-(email|number|id|account|url|ip)]""").containsMatchIn(out))
        }
        // through the real phone redaction
        val red = redactSensitive("请把验证码 482913 发到 13800138000，或者写信给 a.b@example.com").text
        val out = ModelInput.prepare(red).text
        assertFalse(out, Regex("""\[[A-Z_]+]""").containsMatchIn(out))
        assertTrue(out, out.contains(ModelInput.NUMBER) && out.contains(ModelInput.EMAIL))
    }

    @Test fun rangesMapBackToTheScreenText() {
        val screen = "第一句没有占位。打给[PHONE]，看 https://news.example.com/a?id=9 这里！最后一句。"
        val m = ModelInput.prepare(screen)
        assertTrue(m.text, m.text.contains("[redacted-number]") && m.text.contains("[link:news.example.com]"))
        val sents = Sentences.splitSentences(m.text)
        assertEquals(3, sents.size)
        val at = m.text.indexOf(sents[1])
        val r = m.originalRange(at, at + sents[1].length)!!
        assertEquals("打给[PHONE]，看 https://news.example.com/a?id=9 这里！", screen.substring(r.first, r.last + 1))
        val ph = m.text.indexOf("[redacted-number]")
        assertEquals("[PHONE]", screen.substring(m.originalRange(ph, ph + 3)!!.let { it.first..it.last }))
        assertTrue(ModelInput.prepare("plain text, nothing to map.").unchanged)
    }

    @Test fun fullwidthTerminatorsComeBackOnlyNextToCjk() {
        assertEquals("真的吗？我不信！", ModelInput.restoreCjkTerminators("真的吗?我不信!"))
        assertEquals("Is it true? Yes!", ModelInput.restoreCjkTerminators("Is it true? Yes!"))
        assertEquals("abc?中文", ModelInput.restoreCjkTerminators("abc?中文"))
        assertEquals("数字123！然后", ModelInput.restoreCjkTerminators("数字123!然后"))
        assertEquals("(笑)！好的", ModelInput.restoreCjkTerminators("(笑)!好的"))
        assertEquals("多个？？真的？！", ModelInput.restoreCjkTerminators("多个??真的?!"))
        assertEquals(listOf("真的吗?", "我不信!"), ModelInput.splitSentences("真的吗?我不信!"))
        assertEquals(listOf("真的吗?我不信!"), Sentences.splitSentences("真的吗?我不信!"))
    }

    @Test fun normalizeSentenceIsNormInput1() {
        assertEquals("[image] 图片 说明 ABC123", ModelInput.normalizeSentence("[images:12]\u3000图片\u00A0 说明\u200B ＡＢＣ１２３ "))
        assertEquals("a - b", ModelInput.normalizeSentence("a – b"))
    }

    @Test fun hosts() {
        assertEquals("[link:www.example.com]", ModelInput.linkOf("www.Example.com/x"))
        assertEquals("[link:host.example.net]", ModelInput.linkOf("https://user:pw@host.example.net:8443/p"))
        assertEquals(ModelInput.URL, ModelInput.linkOf("https://host:port/"))
        assertEquals("[link:10.1.2.3]", ModelInput.linkOf("http://10.1.2.3/x"))
        assertEquals(ModelInput.URL, ModelInput.linkOf("http://a.example.999/x"))
        assertEquals("[link:xn--fsqu00a.xn--0zwm56d]", ModelInput.linkOf("https://例子.测试/路径"))
    }

    /** OnDeviceUnitAnalyzer: the model gets the training writing, the reminder names the SCREEN sentence (placeholder and link
     *  as the user saw them). FAKE student (made-up facts; it does not read the text). */
    @Test fun theAnalyzerLocatesTheScreenSentence() {
        val law = LawProgram118(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText()))
        val spec = MultiClaimSpec.fromLawPack(law.pack)
        val seen = ArrayList<List<String>>()
        val enc = SentenceEncoder { s -> seen.add(s); FakeStudentModel.encode(s) }
        val a = OnDeviceUnitAnalyzer(MultiClaimDecoder(spec, law), enc, FakeStudentModel(spec).with("one_nudge_l5"))
        val s1 = "虚构的公告说，打[PHONE]或访问 https://fake.example.org/notice?id=1 就能领到补贴！"
        val s2 = "虚构的第二句没有链接。"
        val unit = ReadingSessionTracker(StitchConfig(), "test-salt-0123456789abcdef", ModelInput::splitSentences)
            .onRead(ScreenRead("org.example.news", "虚构标题", "$s1\n$s2", at = 1_500), dwellQualified = true, settled = true).unit!!
        val j = a.analyze(unit)
        val v = j.verdicts.single()
        assertEquals(ClaimVerdictKind.NUDGE, v.kind)
        assertEquals(s1, v.sentenceText)
        assertEquals(s1, unit.text.substring(v.sentence!!.start, v.sentence!!.end))
        assertEquals(listOf("虚构标题", "虚构的公告说,打[redacted-number]或访问 [link:fake.example.org] 就能领到补贴!", s2), seen.single())
    }
}

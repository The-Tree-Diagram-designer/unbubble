package com.cognitivefirewall.android.freetier.runtime

import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.reading.ReadingSessionTracker
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.StitchConfig
import com.cognitivefirewall.android.core.text.redactSensitive
import com.cognitivefirewall.android.freetier.model.FakeStudentModel
import com.cognitivefirewall.android.freetier.model.StudentManifest2
import com.cognitivefirewall.android.freetier.text.MmBertEncoder
import com.cognitivefirewall.android.freetier.text.MmBertTokenizer
import com.cognitivefirewall.android.freetier.text.ModelInput
import com.cognitivefirewall.android.freetier.text.Qwen3Encoder
import com.cognitivefirewall.android.freetier.text.Qwen3Tokenizer
import com.cognitivefirewall.android.freetier.text.Sentences
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * THE WHOLE PHONE CHAIN WITH STAND-INS (all FAKE): screen text (redacted by the phone) -> cf-model-input-1 -> the real tokenizer
 * code (stand-in vocabularies in the real file formats) -> layer 1 (FAKE student behind a scripted ONNX session, real feeds /
 * outputs) -> FWD-1 -> layer 2 (loaded on demand from its files, FAKE student) -> decode -> law program v3.33 -> ClaimVerdict
 * placed in the screen text. StudentRuntime.load runs every file check on stand-in files (dummy model bytes matching the fixture
 * manifests, stand-in tokenizer sha256 patched into the app blocks). Results are labelled fake; nothing here is a model result.
 */
class EndToEndStandInTest {
    @get:Rule val tmp = TemporaryFolder()

    private val law = File("src/main/assets/freetier/law-pack-v3.33.json").readText()
    private val m1Json = File("src/test/resources/freetier/manifest2/student-manifest-2.l1-base.final.json").readText()
    private val m2Json = File("src/test/resources/freetier/manifest2/student-manifest-2.l2-merged.final.json").readText()
    private val tok1 = StandInTokenizers.mmbertBin()
    private val tok2 = StandInTokenizers.qwen3Bin()

    /** Dummy model files with the exact bytes the fixture manifests were generated from (make_manifests.py dummy()). */
    private fun files(): Pair<StudentRuntime.LayerFiles, StudentRuntime.LayerFiles> {
        val d = tmp.newFolder("freetier05")
        val f1 = File(d, "student05-l1-base.int8wo.onnx").apply { writeBytes("fake-onnx-student05-l1-base.int8wo.onnx".toByteArray()) }
        val f2 = File(d, "student05-l2-merged.int8dyn.onnx").apply { writeBytes("fake-onnx-student05-l2-merged.int8dyn.onnx".toByteArray()) }
        File(d, f2.name + ".data").writeBytes("fake-data-student05-l2-merged.int8dyn.onnx".toByteArray())
        val j1 = m1Json.replace("0".repeat(64), StandInTokenizers.sha256(tok1)).replace("197d4cc5406ee12cc50c8b5511f2393cc32d9db321545979ce041c1199178356",
            MmBertTokenizer.load(tok1.inputStream()).sourceSha256)
        val j2 = m2Json.replace("1".repeat(64), StandInTokenizers.sha256(tok2))
        return StudentRuntime.LayerFiles(j1, { tok1.inputStream() }, f1) to StudentRuntime.LayerFiles(j2, { tok2.inputStream() }, f2)
    }

    private val s1Screen = "虚构的公告说，打 13800138000 或访问 https://fake.example.org/notice?id=1 就能领到补贴！"
    private val s2Screen = "公告还称，停转是因为河道里的淤泥让水位下降了百分之四十。"

    private fun unit(redactedBody: String) = ReadingSessionTracker(StitchConfig(), "test-salt-0123456789abcdef", ModelInput::splitSentences)
        .onRead(ScreenRead("org.example.news", "虚构标题", redactedBody, at = 1_500), dwellQualified = true, settled = true).unit!!

    @Test fun textToClaimVerdictThroughBothLayers() {
        val (l1, l2) = files()
        val spec = StudentManifest2.parse(l1.manifestJson).spec()
        // layer 1 (FAKE) nudges sentence 1; layer 2 (FAKE) answers with two claims and nudges sentence 2
        val sessions = ScriptedSessions(mapOf(l1.modelFile.name to FakeStudentModel(spec).with("one_nudge_l5"), l2.modelFile.name to FakeStudentModel(spec).with("two_claims_nudge_second")))
        val stats = ModelRunStats(object : MemorySampler { override fun residentBytes() = 123_456_789L })
        val rt = StudentRuntime.load(law, l1, l2, sessions, FixedMemory(Mem.phone(7.6, 3.0)), stats = stats, markFake = true)
        assertEquals(LayerMode.TWO_LAYERS, rt.status.mode); assertNull(rt.layer2Problem)
        assertEquals(1, sessions.opened.size) // layer 2 is not loaded until a unit needs it

        val screen = redactSensitive("$s1Screen\n$s2Screen").text // the phone's privacy layer first
        assertTrue(screen.contains("[PHONE]"))
        val u = unit(screen)
        val j = rt.analyzer().analyze(u)

        assertTrue("stand-ins are labelled fake", j.fake)
        assertEquals("nudge", j.postVerdict); assertEquals(2, j.modelCalls); assertEquals(1, j.flags["l2_used"])
        val v = j.verdicts.single { it.kind == ClaimVerdictKind.NUDGE }
        val s2 = screen.lines()[1] // the sentence as the reading flow holds it (after the phone's redaction / NFKC)
        // The quote shows the whole sentence with full-width punctuation in Chinese (QuoteDisplay);
        // the position still points at the model sentence's span.
        assertEquals("layer 2's claim (sentence 2) is the reminder", com.cognitivefirewall.android.core.text.QuoteDisplay.fixPunctuation(s2), v.sentenceText)
        assertEquals(s2, u.text.substring(v.sentence!!.start, v.sentence!!.end))
        assertEquals(2, sessions.opened.size); assertTrue("layer 2 released after the unit", sessions.opened[1].closed)

        // the sessions got the real tokenizers' ids of the training writing of the sentences
        val prepared = ModelInput.prepare(u.text)
        val model = listOf(ModelInput.normalizeSentence(u.title!!)) + Sentences.splitSentences(prepared.text).map(ModelInput::normalizeSentence)
        assertTrue(model[1].contains("[redacted-number]") && model[1].contains("[link:fake.example.org]"))
        val want1 = MmBertEncoder(MmBertTokenizer.load(tok1.inputStream())).encode(model)
        assertArrayEquals(want1.ids.map { it.toLong() }.toLongArray(), (sessions.opened[0].seenFeeds.single().getValue("input_ids") as Feed.Int64).data)
        val q = Qwen3Tokenizer.load(tok2.inputStream())
        val want2 = Qwen3Encoder(q, 151644, 151643, 198).encode(model)
        assertArrayEquals(want2.ids.map { it.toLong() }.toLongArray(), (sessions.opened[1].seenFeeds.single().getValue("input_ids") as Feed.Int64).data)
        assertEquals(198, want2.ids[want2.starts[0]])

        val snap = stats.snapshot()
        for (k in listOf("units", "l1_runs", "l2_runs", "l2_used", "l2_loads", "l2_releases")) assertEquals(k, 1L, snap[k])
        for (k in listOf("tokenize_l1_ns", "tokenize_l2_ns", "model_l1_ns", "model_l2_ns", "decode_ns", "law_ns", "analyze_ns", "tokens_l1", "tokens_l2")) assertTrue(k, snap.getValue(k) > 0)
        assertEquals(123_456_789L, snap["rss_max_bytes"])
        rt.close()
        assertTrue(sessions.opened[0].closed)
    }

    @Test fun aLowMemoryPhoneRunsLayerOneAndSaysSo() {
        val (l1, l2) = files()
        val spec = StudentManifest2.parse(l1.manifestJson).spec()
        val sessions = ScriptedSessions(mapOf(l1.modelFile.name to FakeStudentModel(spec).with("one_nudge_l5"), l2.modelFile.name to FakeStudentModel(spec).with("no_main_claim")))
        val rt = StudentRuntime.load(law, l1, l2, sessions, FixedMemory(Mem.phone(3.7, 1.5)))
        assertEquals(LayerMode.LAYER1_ONLY, rt.status.mode); assertEquals(LayerReason.TOTAL_MEMORY_BELOW, rt.status.reason)
        val j = rt.analyzer().analyze(unit(redactSensitive("$s1Screen\n$s2Screen").text))
        assertEquals("nudge", j.postVerdict); assertEquals(1, j.modelCalls); assertEquals(1, sessions.opened.size)
    }

    @Test fun fileChecksRefuseTamperedFiles() {
        val (l1, l2) = files()
        val sessions = ScriptedSessions(emptyMap())
        // a changed layer-2 data file: layer 2 off, reason kept, layer 1 still loads
        File(l2.modelFile.parentFile, l2.modelFile.name + ".data").writeBytes("fake-data-student05-l2-merged.int8dyn.onnX".toByteArray())
        val spec = StudentManifest2.parse(l1.manifestJson).spec()
        val ok = ScriptedSessions(mapOf(l1.modelFile.name to FakeStudentModel(spec).with("one_nudge_l5")))
        val rt = StudentRuntime.load(law, l1, l2, ok, FixedMemory(Mem.phone(7.6, 3.0)))
        assertEquals(LayerReason.NO_LAYER2, rt.status.reason); assertNotNull(rt.layer2Problem)
        // a changed layer-1 model: no runtime at all
        l1.modelFile.writeBytes("fake-onnx-student05-l1-base.int8wo.onnX".toByteArray())
        assertThrows(IllegalArgumentException::class.java) { StudentRuntime.load(law, l1, null, sessions, FixedMemory(Mem.phone(7.6, 3.0))) }
        // a draft manifest is refused
        val draft = StudentRuntime.LayerFiles(File("src/test/resources/freetier/manifest2/student-manifest-2.l1-base.draft.json").readText(), { tok1.inputStream() }, l1.modelFile)
        assertThrows(IllegalArgumentException::class.java) { StudentRuntime.load(law, draft, null, sessions, FixedMemory(null)) }
        // a wrong tokenizer file
        val wrongTok = StudentRuntime.LayerFiles(l1.manifestJson, { tok2.inputStream() }, l1.modelFile)
        assertThrows(IllegalArgumentException::class.java) { StudentRuntime.load(law, wrongTok, null, sessions, FixedMemory(null)) }
    }
}

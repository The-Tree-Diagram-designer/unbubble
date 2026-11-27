package com.cognitivefirewall.android.platform.models

import com.cognitivefirewall.android.core.reading.ReadingSessionTracker
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.StitchConfig
import com.cognitivefirewall.android.freetier.model.FakeStudentModel
import com.cognitivefirewall.android.freetier.model.StudentManifest2
import com.cognitivefirewall.android.freetier.runtime.FixedMemory
import com.cognitivefirewall.android.freetier.runtime.LayerMode
import com.cognitivefirewall.android.freetier.runtime.Mem
import com.cognitivefirewall.android.freetier.runtime.ScriptedSessions
import com.cognitivefirewall.android.freetier.text.ModelInput
import com.cognitivefirewall.android.freetier.text.Qwen3Tokenizer
import com.cognitivefirewall.android.platform.ondevice.BundledStudentRuntime
import com.cognitivefirewall.android.platform.ondevice.StudentRuntimeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * Entry points of the model drop-in (tools/dev/android/drop-in-model.sh). Both SKIP unless the script
 * sets their environment, so the normal gate is unaffected; the script fails when they were skipped.
 *
 * - [buildLayer2CompactTokenizer]: CF_DROPIN_QWEN3_SRC (a kit's layer-2 tokenizer.json) -> CF_DROPIN_QWEN3_OUT (the CFQ3 compact file
 *   the phone loads), with a round trip through [Qwen3Tokenizer.load].
 * - [stagedBundleLoadsThroughTheAppRuntime]: CF_DROPIN_ASSETS = a folder laid out like the APK's assets root (models/student-05/...).
 *   The REAL copy code (AssetModelProvider: sha256 while copying, marker) and the REAL BundledStudentRuntime / two-layer runtime run
 *   on the staged files: manifest FINAL and paired with law v3.33, index student = manifest student, model / data / tokenizer sha256
 *   and size, compact tokenizers with the manifest's special ids, layer-2 checks, the low-memory rule. Only the ONNX session is a
 *   stand-in (no ORT native library on the JVM): FAKE students behind scripted sessions, so no output here is a model result.
 *   CF_DROPIN_ALLOW_FAKE=1 = the rehearsal kit (FAKE students): refused by default, loaded behind the rehearsal opt-in, labelled fake.
 */
class KitDropInTest {
    @get:Rule val tmp = TemporaryFolder()

    private val law = File("src/main/assets/freetier/law-pack-v3.33.json").readText()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test fun buildLayer2CompactTokenizer() {
        val src = System.getenv("CF_DROPIN_QWEN3_SRC")?.let(::File); val out = System.getenv("CF_DROPIN_QWEN3_OUT")?.let(::File)
        assumeTrue("CF_DROPIN_QWEN3_SRC / CF_DROPIN_QWEN3_OUT not set", src != null && out != null)
        val bytes = src!!.readBytes()
        val t = Qwen3Tokenizer.fromTokenizerJson(String(bytes, Charsets.UTF_8), sha(bytes))
        val buf = ByteArrayOutputStream().also { t.writeCompact(it) }.toByteArray()
        val u = Qwen3Tokenizer.load(ByteArrayInputStream(buf))
        assertEquals(sha(bytes), u.sourceSha256)
        for (s in listOf("A made-up sentence for the round trip.", "一个虚构的句子。", "\n")) assertEquals(t.encode(s).toList(), u.encode(s).toList())
        out!!.writeBytes(buf)
        println("DROPIN qwen3 compact: ${buf.size} bytes sha256 ${sha(buf)} from ${sha(bytes)}")
    }

    private class DirAssets(private val root: File) : AssetModelProvider.AssetSource {
        override fun list(dir: String): List<String> = File(root, dir).list()?.sorted().orEmpty()
        override fun open(path: String): InputStream = FileInputStream(File(root, path))
    }

    private fun unit(title: String?, body: String) = ReadingSessionTracker(StitchConfig(), "test-salt-0123456789abcdef", ModelInput::splitSentences)
        .onRead(ScreenRead("org.example.news", title, body, at = 1_500), dwellQualified = true, settled = true).unit!!

    @Test fun stagedBundleLoadsThroughTheAppRuntime() {
        val assets = System.getenv("CF_DROPIN_ASSETS")?.let(::File)
        assumeTrue("CF_DROPIN_ASSETS not set", assets != null)
        val allowFake = System.getenv("CF_DROPIN_ALLOW_FAKE") == "1"
        val source = DirAssets(assets!!)
        val bundle = AssetModelProvider(source, tmp.newFolder("probe"), { Long.MAX_VALUE }).bundle()
        assertNotNull("model-bundle.json missing or invalid (ModelBundle.parse)", bundle); bundle!!
        assertFalse("placeholder bundle", bundle.placeholder)
        val l1 = bundle.layer(ModelLayer.L1)
        assertNotNull("no layer 1 in the bundle", l1); l1!!
        val l2 = bundle.layer(ModelLayer.L2)
        fun manifestOf(layer: BundledLayer) = StudentManifest2.parse(File(assets, "models/${bundle.bundle}/${layer.manifest}").readText())
        val m1 = manifestOf(l1)
        val fake = m1.student.contains("FAKE", ignoreCase = true)
        val students = buildMap {
            put(m1.modelFile!!.file, FakeStudentModel(m1.spec()).with("one_nudge_l5"))
            l2?.let { val m2 = manifestOf(it); put(m2.modelFile!!.file, FakeStudentModel(m2.spec()).with("two_claims_nudge_second")) }
        }
        fun runtime(root: File, mem: FixedMemory, allow: Boolean) =
            AssetModelProvider(source, root, { Long.MAX_VALUE }).let { p -> p to BundledStudentRuntime(p, { law }, { ScriptedSessions(students) }, mem, allowFakeStudent = allow) }

        if (fake && !allowFake) {
            val (_, rt) = runtime(tmp.newFolder("refuse"), FixedMemory(Mem.phone(7.6, 3.0)), false)
            assertNull(rt.open()); assertEquals("bundled layer 1 is a FAKE student", rt.failureDetail)
            return
        }

        // an 8 GB-class phone: both layers copied (sha256 while copying), every file check of the runtime passes
        val t0 = System.nanoTime()
        val (p, rt) = runtime(tmp.newFolder("phone8"), FixedMemory(Mem.phone(7.6, 3.0)), allowFake)
        assertEquals(StudentRuntimeStatus(StudentRuntimeStatus.State.READY, if (l2 != null) 2 else 1), rt.status())
        val parts = rt.open()
        assertNotNull("runtime refused the bundle: ${rt.failureDetail}", parts); parts!!
        val loadMs = (System.nanoTime() - t0) / 1_000_000
        val loaded = rt.runtime!!
        assertNull("layer 2 failed its checks: ${loaded.layer2Problem}", loaded.layer2Problem)
        assertEquals(if (l2 != null) LayerMode.TWO_LAYERS else LayerMode.LAYER1_ONLY, loaded.status.mode)
        assertEquals(fake, parts.fake)
        assertTrue(p.isPrepared(ModelLayer.L1)); if (l2 != null) assertTrue(p.isPrepared(ModelLayer.L2))
        var calls = 0
        for ((title, body) in listOf(
            "Made-up headline" to "A made-up notice says the subsidy arrives next week.\nIt also claims the river level fell by forty percent.",
            "虚构标题" to "虚构的公告说，补贴下周发放。\n公告还称，停转是因为水位下降了百分之四十。",
        )) {
            val j = parts.analyzer.analyze(unit(title, body))
            assertFalse("analysis failed", j.failed); assertEquals(fake, j.fake); assertTrue(j.modelCalls >= 1); calls += j.modelCalls
        }

        // a 4 GB-class phone: layer 1 only, layer 2 never copied
        val (lowP, low) = runtime(tmp.newFolder("phone4"), FixedMemory(Mem.phone(3.7, 1.5)), allowFake)
        assertEquals(1, low.status().layers)
        assertNotNull(low.open())
        assertEquals(LayerMode.LAYER1_ONLY, low.runtime!!.status.mode)
        assertFalse(lowP.isPrepared(ModelLayer.L2))
        println("DROPIN staged bundle OK: version ${bundle.version} layers ${bundle.layers.keys} fake=$fake jvm_copy+load_ms=$loadMs " +
            "two_layer_mode=${loaded.status.mode} model_calls=$calls low_memory_mode=${low.runtime!!.status.mode}/${low.runtime!!.status.reason}")
    }
}

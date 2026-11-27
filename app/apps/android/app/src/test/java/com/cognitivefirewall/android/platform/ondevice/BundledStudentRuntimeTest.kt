package com.cognitivefirewall.android.platform.ondevice

import com.cognitivefirewall.android.app.AppEdition
import com.cognitivefirewall.android.core.reading.ReadingSessionTracker
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.StitchConfig
import com.cognitivefirewall.android.freetier.model.FakeStudentModel
import com.cognitivefirewall.android.freetier.model.StudentManifest2
import com.cognitivefirewall.android.freetier.runtime.FixedMemory
import com.cognitivefirewall.android.freetier.runtime.ForwardRule
import com.cognitivefirewall.android.freetier.runtime.LayerMode
import com.cognitivefirewall.android.freetier.runtime.LayerPolicy
import com.cognitivefirewall.android.freetier.runtime.LayerReason
import com.cognitivefirewall.android.freetier.runtime.Mem
import com.cognitivefirewall.android.freetier.runtime.ModelSessionFactory
import com.cognitivefirewall.android.freetier.runtime.ScriptedSessions
import com.cognitivefirewall.android.freetier.runtime.StandInTokenizers
import com.cognitivefirewall.android.freetier.text.MmBertTokenizer
import com.cognitivefirewall.android.freetier.text.ModelInput
import com.cognitivefirewall.android.platform.models.BundledFile
import com.cognitivefirewall.android.platform.models.BundledLayer
import com.cognitivefirewall.android.platform.models.ModelAssetProvider
import com.cognitivefirewall.android.platform.models.ModelBundle
import com.cognitivefirewall.android.platform.models.ModelLayer
import com.cognitivefirewall.android.platform.models.ModelPrepareResult
import com.cognitivefirewall.android.platform.models.PreparedFile
import com.cognitivefirewall.android.platform.models.PreparedModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.security.MessageDigest

/**
 * The integration seam: StudentRuntime over the two-layer runtime over ModelAssetProvider. All
 * stand-ins (FAKE students behind scripted ONNX sessions, stand-in tokenizers, dummy model bytes matching the fixture
 * manifests, a fake provider over a temp folder); no model result here.
 */
class BundledStudentRuntimeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val law = File("src/main/assets/freetier/law-pack-v3.33.json").readText()
    private val tok1 = StandInTokenizers.mmbertBin()
    private val tok2 = StandInTokenizers.qwen3Bin()
    private val m1 = File("src/test/resources/freetier/manifest2/student-manifest-2.l1-base.final.json").readText()
        .replace("0".repeat(64), StandInTokenizers.sha256(tok1))
        .replace("197d4cc5406ee12cc50c8b5511f2393cc32d9db321545979ce041c1199178356", MmBertTokenizer.load(tok1.inputStream()).sourceSha256)
    private val m2 = File("src/test/resources/freetier/manifest2/student-manifest-2.l2-merged.final.json").readText()
        .replace("1".repeat(64), StandInTokenizers.sha256(tok2))
    private val spec = StudentManifest2.parse(m1).spec()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** A provider over a temp folder laid out as AssetModelProvider prepares it. */
    private inner class FakeProvider(
        val placeholder: Boolean = false,
        val withL2: Boolean = true,
        val l1Result: ((PreparedModel) -> ModelPrepareResult)? = null,
        val l1Manifest: String = m1,
        val l1Student: String = StudentManifest2.parse(l1Manifest).student,
    ) : ModelAssetProvider {
        val root: File = tmp.newFolder()
        val prepared = ArrayList<ModelLayer>()
        val released = ArrayList<ModelLayer>()
        private val content = mapOf(
            ModelLayer.L1 to listOf(
                Triple("l1/manifest.json", "manifest", l1Manifest.toByteArray()),
                Triple("l1/" + StudentManifest2.parse(m1).app!!.tokenizerFile, "tokenizer", tok1),
                Triple("l1/student05-l1-base.int8wo.onnx", "model", "fake-onnx-student05-l1-base.int8wo.onnx".toByteArray()),
            ),
            ModelLayer.L2 to listOf(
                Triple("l2/manifest.json", "manifest", m2.toByteArray()),
                Triple("l2/" + StudentManifest2.parse(m2).app!!.tokenizerFile, "tokenizer", tok2),
                Triple("l2/student05-l2-merged.int8dyn.onnx", "model", "fake-onnx-student05-l2-merged.int8dyn.onnx".toByteArray()),
                Triple("l2/student05-l2-merged.int8dyn.onnx.data", "external_data", "fake-data-student05-l2-merged.int8dyn.onnx".toByteArray()),
            ),
        )

        private fun students(layer: ModelLayer) = if (layer == ModelLayer.L1) l1Student else StudentManifest2.parse(m2).student

        private val bundle = ModelBundle(
            ModelBundle.SCHEMA, "student-05", if (placeholder) "placeholder-0" else "test-1", placeholder, null,
            content.filterKeys { withL2 || it == ModelLayer.L1 }.map { (layer, files) ->
                layer.key to BundledLayer(students(layer), "${layer.key}/manifest.json", files.map { BundledFile(it.first, it.third.size.toLong(), sha(it.third), it.second) })
            }.toMap(),
        )

        override fun bundle(): ModelBundle = bundle

        override fun prepare(layer: ModelLayer, onProgress: ((Long, Long) -> Unit)?): ModelPrepareResult {
            prepared += layer
            val files = content[layer]?.takeIf { withL2 || layer == ModelLayer.L1 } ?: return ModelPrepareResult.NotBundled
            val out = files.map { (path, role, bytes) ->
                val f = File(root, path).apply { parentFile.mkdirs(); writeBytes(bytes) }
                PreparedFile(path, role, f, sha(bytes), bytes.size.toLong())
            }
            val pm = PreparedModel(layer, "student-05", bundle.version, students(layer), File(root, layer.key), out)
            if (layer == ModelLayer.L1) l1Result?.let { return it(pm) }
            return if (placeholder) ModelPrepareResult.Placeholder(pm) else ModelPrepareResult.Ready(pm)
        }

        override fun isPrepared(layer: ModelLayer) = layer in prepared
        override fun release(layer: ModelLayer) { released += layer }
        override fun clear() {}
    }

    private fun sessions() = ScriptedSessions(mapOf(
        "student05-l1-base.int8wo.onnx" to FakeStudentModel(spec).with("one_nudge_l5"),
        "student05-l2-merged.int8dyn.onnx" to FakeStudentModel(spec).with("two_claims_nudge_second"),
    ))

    private fun runtime(
        p: ModelAssetProvider, mem: FixedMemory = FixedMemory(Mem.phone(7.6, 3.0)), s: () -> ModelSessionFactory = { sessions() }, allowFake: Boolean = false,
        policy: LayerPolicy = LayerPolicy(),
    ) = BundledStudentRuntime(p, { law }, s, mem, policy = policy, allowFakeStudent = allowFake)

    // ------------------------------------------------------------------------------------------- editions (APP_LITE_zh.md)
    private val lite = BundledStudentRuntime.editionPolicy(AppEdition.LITE)

    @Test fun theLiteEditionRunsLayerOneByDesignWithoutAProblemOrAMemoryReason() {
        // the lite APK's bundle: layer 1 only (LiteModelAssetsTask left layer 2 out)
        val p = FakeProvider(withL2 = false)
        val rt = runtime(p, policy = lite)
        assertEquals(StudentRuntimeStatus(StudentRuntimeStatus.State.READY, 1), rt.status())
        val parts = rt.open()!!
        assertEquals(listOf(ModelLayer.L1), p.prepared)
        assertEquals(StudentRuntimeStatus(StudentRuntimeStatus.State.READY, 1), rt.status())
        assertEquals(LayerMode.LAYER1_ONLY, rt.runtime!!.status.mode)
        assertEquals(LayerReason.LITE_EDITION, rt.runtime!!.status.reason)
        assertNull("no layer-2 problem in the lite edition", rt.runtime!!.layer2Problem)
        assertNull(rt.failureDetail)
        assertEquals(1, parts.analyzer.analyze(unit()).modelCalls)
    }

    @Test fun theLiteEditionNeverCopiesLayerTwoEvenOnABigPhoneAndDeletesAnOldCopy() {
        // e.g. a full edition installed before (its private layer-2 copy is still on the phone), on an 8 GB phone
        val p = FakeProvider(withL2 = true)
        val rt = runtime(p, FixedMemory(Mem.phone(7.6, 3.0)), policy = lite)
        assertEquals(1, rt.status().layers)
        rt.prepareFiles()
        assertEquals(listOf(ModelLayer.L1), p.prepared)
        assertEquals("the unused layer-2 copy is deleted", listOf(ModelLayer.L2), p.released)
        rt.open()!!
        assertFalse(ModelLayer.L2 in p.prepared)
        assertEquals(LayerReason.LITE_EDITION, rt.runtime!!.status.reason)
        assertEquals(1, rt.status().layers)
    }

    /** Layer 1's final manifest with no `app.forward` (a lite kit's layer 1 may be final without a forward rule). */
    private val m1NoForward: String = run {
        val root = Json.parseToJsonElement(m1).jsonObject
        val app = root.getValue("app").jsonObject
        assertTrue("the fixture carries a forward rule to remove", "forward" in app)
        JsonObject(root + ("app" to JsonObject(app - "forward"))).toString()
    }

    @Test fun theLiteEditionRunsALayerOneManifestWithoutAForwardRule() {
        val parsed = StudentManifest2.parse(m1NoForward)
        assertNull(parsed.app!!.forward)
        parsed.requireFinal() // final without app.forward
        val p = FakeProvider(withL2 = false, l1Manifest = m1NoForward)
        val rt = runtime(p, policy = lite)
        val parts = rt.open()
        assertNotNull("lite runtime loads a layer-1 manifest without app.forward: ${rt.failureDetail}", parts)
        assertEquals(StudentRuntimeStatus(StudentRuntimeStatus.State.READY, 1), rt.status())
        assertEquals(LayerReason.LITE_EDITION, rt.runtime!!.status.reason)
        assertEquals(ForwardRule.PROVISIONAL_TAU, rt.runtime!!.forward.tau, 0.0)
        val j = parts!!.analyzer.analyze(unit())
        assertEquals("layer 1's verdict stands", "nudge", j.postVerdict)
        assertEquals("only layer 1 ran", 1, j.modelCalls)
        assertNull("layer 2 never ran", j.flags["l2_used"])
        // the full edition with this manifest and no layer 2 works the same way (layer 1 only)
        val full = runtime(FakeProvider(withL2 = false, l1Manifest = m1NoForward), policy = BundledStudentRuntime.editionPolicy(AppEdition.FULL))
        assertEquals("nudge", full.open()!!.analyzer.analyze(unit()).postVerdict)
    }

    @Test fun theLiteEditionsReasonWinsOverEveryMemoryReason() {
        for (mem in listOf(Mem.phone(3.7, 1.5), Mem.phone(8.0, 4.0, lowRam = true), null)) {
            val rt = runtime(FakeProvider(withL2 = false), FixedMemory(mem), policy = lite)
            rt.open()!!
            assertEquals("$mem", LayerReason.LITE_EDITION, rt.runtime!!.status.reason)
        }
    }

    @Test fun theFullEditionIsUnchanged() {
        val full = BundledStudentRuntime.editionPolicy(AppEdition.FULL)
        assertFalse(full.liteEdition)
        val both = runtime(FakeProvider(), policy = full)
        both.open()!!
        assertEquals(LayerReason.OK, both.runtime!!.status.reason)
        assertEquals(2, both.status().layers)
        val noL2 = runtime(FakeProvider(withL2 = false), policy = full)
        noL2.open()!!
        assertEquals("a full APK without layer 2 still says so", LayerReason.NO_LAYER2, noL2.runtime!!.status.reason)
        val small = runtime(FakeProvider(), FixedMemory(Mem.phone(3.7, 1.5)), policy = full)
        small.open()!!
        assertEquals(LayerReason.TOTAL_MEMORY_BELOW, small.runtime!!.status.reason)
    }

    /** Layer 1's manifest with its student renamed FAKE-... (as the drop-in rehearsal kit's students are named). */
    private val fakeM1 = Regex("\"student\"\\s*:\\s*\"([^\"]+)\"").find(m1)!!.let { m1.replaceRange(it.groups[1]!!.range, "FAKE-" + it.groupValues[1]) }

    @Test fun aFakeBundleIsRefusedUnlessTheDebugRehearsalAllowsItAndThenEveryResultIsLabelledFake() {
        assertTrue(StudentManifest2.parse(fakeM1).student.startsWith("FAKE-"))
        val refused = runtime(FakeProvider(l1Manifest = fakeM1))
        assertNull(refused.open())
        assertEquals(StudentRuntimeStatus.State.LOAD_FAILED, refused.status().state)
        assertEquals("bundled layer 1 is a FAKE student", refused.failureDetail)

        val rehearsal = runtime(FakeProvider(l1Manifest = fakeM1), allowFake = true)
        val parts = rehearsal.open()!!
        assertTrue(parts.fake)
        assertTrue("a FAKE student's results are labelled fake", parts.analyzer.analyze(unit()).fake)
    }

    private fun unit() = ReadingSessionTracker(StitchConfig(), "test-salt-0123456789abcdef", ModelInput::splitSentences)
        .onRead(ScreenRead("org.example.news", "虚构标题", "虚构的公告说，补贴下周发放。\n公告还称，停转是因为水位下降了百分之四十。", at = 1_500), dwellQualified = true, settled = true).unit!!

    @Test fun aRealBundleIsReadyLoadsBothLayersAndAnalyzes() {
        val p = FakeProvider()
        val rt = runtime(p)
        assertEquals(StudentRuntimeStatus(StudentRuntimeStatus.State.READY, 2), rt.status()) // cheap: nothing copied yet
        assertTrue(p.prepared.isEmpty())
        assertNotNull(rt.open())
        val parts = rt.open()!!
        assertEquals(listOf(ModelLayer.L1, ModelLayer.L2), p.prepared) // copied once, on first use
        assertFalse(parts.fake)
        assertEquals(StudentRuntimeStatus(StudentRuntimeStatus.State.READY, 2), rt.status())
        val j = parts.analyzer.analyze(unit())
        assertEquals("nudge", j.postVerdict)
        assertEquals("layer 1 and layer 2 both ran", 2, j.modelCalls)
    }

    @Test fun aLowMemoryPhoneCopiesAndRunsLayerOneOnly() {
        val p = FakeProvider()
        val rt = runtime(p, FixedMemory(Mem.phone(3.7, 1.5)))
        assertEquals(StudentRuntimeStatus(StudentRuntimeStatus.State.READY, 1), rt.status())
        assertNotNull(rt.open())
        assertEquals(listOf(ModelLayer.L1), p.prepared)
        assertEquals(listOf(ModelLayer.L2), p.released)
        assertEquals(1, rt.status().layers)
        assertEquals(1, rt.open()!!.analyzer.analyze(unit()).modelCalls)
    }

    @Test fun aBundleWithoutLayerTwoRunsLayerOne() {
        val rt = runtime(FakeProvider(withL2 = false))
        assertEquals(1, rt.status().layers)
        assertNotNull(rt.open())
        assertEquals(StudentRuntimeStatus(StudentRuntimeStatus.State.READY, 1), rt.status())
    }

    @Test fun thePlaceholderBundleIsNotReadyAndReadsNothing() {
        val p = FakeProvider(placeholder = true)
        val rt = runtime(p)
        assertEquals(StudentRuntimeStatus(StudentRuntimeStatus.State.NOT_BUNDLED), rt.status())
        assertFalse(rt.status().ready)
        assertNull(rt.open())
        rt.prepareFiles()
        assertTrue("the placeholder is never copied or loaded", p.prepared.isEmpty())
    }

    @Test fun aChecksumMismatchIsReportedAndNotRetried() {
        val p = FakeProvider(l1Result = { ModelPrepareResult.Failed(ModelPrepareResult.Reason.HASH_MISMATCH, "l1/x.onnx") })
        val rt = runtime(p)
        assertNull(rt.open())
        assertEquals(StudentRuntimeStatus(StudentRuntimeStatus.State.CHECKSUM_MISMATCH), rt.status())
        assertNull(rt.open())
        assertEquals("no retry loop on a broken file", 1, p.prepared.size)
    }

    @Test fun noOnnxRuntimeMeansLoadFailed() {
        val rt = runtime(FakeProvider(), s = { throw ClassNotFoundException("ai.onnxruntime.OrtEnvironment") })
        assertNull(rt.open())
        assertEquals(StudentRuntimeStatus.State.LOAD_FAILED, rt.status().state)
        assertTrue(rt.failureDetail!!.startsWith("ClassNotFoundException"))
    }

    @Test fun theIndexStudentMustMatchTheManifest() {
        val rt = runtime(FakeProvider(l1Student = "student05-l1-other"))
        assertNull(rt.open())
        assertEquals(StudentRuntimeStatus.State.LOAD_FAILED, rt.status().state)
    }

    @Test fun copyVerifierTrustsOnlyWhatTheIndexVouchesFor() {
        val d = tmp.newFolder()
        val good = "model bytes".toByteArray()
        val f = File(d, "m.onnx").apply { writeBytes(good) }
        val pm = PreparedModel(ModelLayer.L1, "student-05", "v", "s", d, listOf(PreparedFile("l1/m.onnx", "model", f, sha(good), good.size.toLong())))
        val v = BundledStudentRuntime.CopyVerifier(listOf(pm))
        v.verify(f, sha(good)) // vouched: same path, size and sha256 as the verified copy
        // a sha256 the index does not name is hashed (and fails)
        assertThrows(IllegalArgumentException::class.java) { v.verify(f, "a".repeat(64)) }
        // a file outside the copy is hashed
        val other = File(d, "o.onnx").apply { writeBytes("other".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { v.verify(other, sha(good)) }
        v.verify(other, sha("other".toByteArray()))
    }
}

package com.cognitivefirewall.android.freetier.runtime

import com.cognitivefirewall.android.freetier.OnDeviceUnitAnalyzer
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder
import com.cognitivefirewall.android.freetier.model.SentenceEncoder
import com.cognitivefirewall.android.freetier.model.StudentManifest2
import com.cognitivefirewall.android.freetier.text.MmBertEncoder
import com.cognitivefirewall.android.freetier.text.MmBertTokenizer
import com.cognitivefirewall.android.freetier.text.Qwen3Encoder
import com.cognitivefirewall.android.freetier.text.Qwen3Tokenizer
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/**
 * The two-layer student chain assembled from its files (pure Kotlin; the platform passes ORT, ActivityManager and the files):
 * law pack v3.33 -> layer 1 (student-manifest-2 final, mmBERT compact tokenizer, int8 ONNX, resident; idle unload stays the
 * host's FreeTierGate business) and layer 2 (manifest, Qwen3 compact tokenizer resident (~6 MB), the ~0.6 GB ONNX session ON
 * DEMAND per unit, behind [LayerPolicy]). Every file is checked before use: manifest final + paired with the law pack, model
 * file name / bytes / sha256 (+ the external-data sha256), tokenizer file sha256 and its special ids against the manifest's
 * encoding. A check that fails throws (layer 1) or turns layer 2 off (status NO_LAYER2). [status] is what the settings screen shows.
 */
class StudentRuntime private constructor(
    val law: LawProgram118,
    val layer1: StudentLayer,
    val layer2: Layer2Source,
    val forward: ForwardRule,
    val stats: ModelRunStats,
    /** Why layer 2 is off when it failed its checks (null = it passed or was not given). */
    val layer2Problem: String?,
    private val policy: LayerPolicy,
    private val memory: DeviceMemoryProbe,
) : AutoCloseable {
    val status: LayerStatus get() = layer2.status

    /** The analyzer; segmented windows (seg-1) run only while [windowGate] says memory allows it. */
    fun analyzer(nanoClock: () -> Long = System::nanoTime): OnDeviceUnitAnalyzer = OnDeviceUnitAnalyzer(layer1, layer2, forward, nanoClock, stats, ::windowGate)

    /**
     * The memory gate before each segmented window (seg-1): the per-load rule of layer 2 ([LayerPolicy.mayLoadNow])
     * with no extra model bytes (the window runs on the sessions already loaded): not in the system's low-memory state and free
     * memory above its threshold + the margin. Memory unreadable = no more windows (safe side; the whole-unit answer stands).
     */
    fun windowGate(): Boolean = policy.mayLoadNow(memory.read(), 0L)

    override fun close() { (layer1.model as? AutoCloseable)?.close(); (layer2 as? AutoCloseable)?.close() }

    /** One layer's files: the manifest text, its tokenizer (compact file) and the .onnx (external data next to it). */
    class LayerFiles(val manifestJson: String, val openTokenizer: () -> InputStream, val modelFile: File)

    /** sha256 of model files, computed once per (path, length, mtime) in this process; the host may persist [verified]. */
    open class FileVerifier(private val verified: MutableMap<String, String> = HashMap()) {
        open fun verify(f: File, sha256: String) {
            val key = "${f.absolutePath}|${f.length()}|${f.lastModified()}"
            if (verified[key] == sha256) return
            val got = sha256Of(f)
            require(got == sha256) { "${f.name}: sha256 $got != manifest $sha256" }
            verified[key] = sha256
        }

        companion object {
            fun sha256Of(f: File): String {
                val md = MessageDigest.getInstance("SHA-256")
                f.inputStream().use { s -> val b = ByteArray(1 shl 20); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
                return md.digest().joinToString("") { "%02x".format(it) }
            }
        }
    }

    companion object {
        fun load(
            lawPackJson: String, l1: LayerFiles, l2: LayerFiles?, sessions: ModelSessionFactory, memory: DeviceMemoryProbe,
            policy: LayerPolicy = LayerPolicy(), options: SessionOptions = SessionOptions(), stats: ModelRunStats = ModelRunStats(),
            verifier: FileVerifier = FileVerifier(), keepAliveMs: Long = 0,
            /** Stand-in sessions (tests, debug kits): every result is labelled fake (a student named FAKE-... always is). */
            markFake: Boolean = false,
        ): StudentRuntime {
            val law = LawProgram118(LawPack.parse(lawPackJson))
            val m1 = checkedManifest(l1.manifestJson, 1, law)
            checkModel(m1, l1.modelFile, verifier)
            val enc1 = layer1Encoder(m1, l1.openTokenizer)
            val layer1 = StudentLayer("l1", enc1, model(m1, openChecked(sessions, l1.modelFile, options, m1), markFake), MultiClaimDecoder(m1.spec(), law))
            var problem: String? = null
            val second: Layer2Source = if (l2 == null) NoLayer2(policy, memory.read()) else try {
                val m2 = checkedManifest(l2.manifestJson, 2, law)
                checkModel(m2, l2.modelFile, verifier)
                val enc2 = layer2Encoder(m2, l2.openTokenizer)
                val dec2 = MultiClaimDecoder(m2.spec(), law)
                val peak = m2.app!!.peakBytesEstimate ?: LayerPolicy.defaultPeak(m2.modelFile!!.bytes)
                OnDemandLayer2(policy, memory, peak, { StudentLayer("l2", enc2, model(m2, openChecked(sessions, l2.modelFile, options, m2), markFake), dec2) }, stats, keepAliveMs)
            } catch (e: IllegalArgumentException) { problem = e.message; NoLayer2(policy, memory.read()) } catch (e: IllegalStateException) { problem = e.message; NoLayer2(policy, memory.read()) }
            return StudentRuntime(law, layer1, second, ForwardRule.of(m1), stats, problem, policy, memory)
        }

        private fun model(m: StudentManifest2, s: ModelSession, markFake: Boolean) =
            OnnxStudentModel(m, s, fake = markFake || m.student.contains("FAKE", ignoreCase = true))

        private fun checkedManifest(json: String, layer: Int, law: LawProgram118): StudentManifest2 {
            val m = StudentManifest2.parse(json)
            m.requireFinal()
            require(m.layer == layer) { "manifest ${m.student} is layer ${m.layer}, expected $layer" }
            m.requirePairsWith(law.pack)
            return m
        }

        private fun checkModel(m: StudentManifest2, f: File, verifier: FileVerifier) {
            val spec = m.modelFile!!
            require(f.name == spec.file) { "model file ${f.name} != manifest ${spec.file}" }
            require(f.isFile) { "model file ${f.name} missing" }
            val data = File(f.parentFile, f.name + ".data")
            val bytes = f.length() + (if (spec.externalData) data.length() else 0L)
            require(bytes == spec.bytes) { "${f.name}: $bytes bytes != manifest ${spec.bytes}" }
            verifier.verify(f, spec.sha256)
            if (spec.externalData) { require(data.isFile) { "${data.name} missing" }; verifier.verify(data, m.app!!.dataSha256!!) }
        }

        private fun openChecked(sessions: ModelSessionFactory, f: File, options: SessionOptions, m: StudentManifest2): ModelSession {
            val s = sessions.open(f, options)
            try {
                for (n in StudentManifest2.INPUTS) check(n in s.inputNames) { "model ${m.student} has no input $n" }
                for (n in m.outputNames) check(n in s.outputNames) { "model ${m.student} has no output $n" }
            } catch (e: IllegalStateException) { s.close(); throw e }
            return s
        }

        /** Reads the tokenizer stream while hashing it; checks the file sha256 of the app block. */
        private fun <T> readChecked(open: () -> InputStream, sha256: String, read: (InputStream) -> T): T {
            val md = MessageDigest.getInstance("SHA-256")
            val t = open().use { s -> DigestInputStream(s, md).use { d -> read(d).also { val b = ByteArray(8192); while (d.read(b) >= 0) Unit } } }
            val got = md.digest().joinToString("") { "%02x".format(it) }
            require(got == sha256) { "tokenizer sha256 $got != manifest $sha256" }
            return t
        }

        private fun layer1Encoder(m: StudentManifest2, open: () -> InputStream): SentenceEncoder {
            val app = m.app!!; val e = m.encoding as StudentManifest2.Encoding.Layer1
            val tok = readChecked(open, app.tokenizerSha256) { MmBertTokenizer.load(it) }
            app.tokenizerSourceSha256?.let { require(tok.sourceSha256 == it) { "layer-1 tokenizer built from ${tok.sourceSha256}, manifest wants $it" } }
            val enc = MmBertEncoder(tok, e.maxLen)
            require(enc.clsId == e.clsId && enc.sepId == e.sepId && enc.sentId == e.markerId) {
                "layer-1 ids cls/sep/marker ${enc.clsId}/${enc.sepId}/${enc.sentId} != manifest ${e.clsId}/${e.sepId}/${e.markerId}"
            }
            return SentenceEncoder(enc::encode)
        }

        private fun layer2Encoder(m: StudentManifest2, open: () -> InputStream): SentenceEncoder {
            val app = m.app!!; val e = m.encoding as StudentManifest2.Encoding.Layer2
            val tok = readChecked(open, app.tokenizerSha256) { Qwen3Tokenizer.load(it) }
            app.tokenizerSourceSha256?.let { require(tok.sourceSha256 == it) { "layer-2 tokenizer built from ${tok.sourceSha256}, manifest wants $it" } }
            require(tok.addedTokenId("<|im_start|>") == e.imStart && tok.addedTokenId("<|endoftext|>") == e.eot) { "layer-2 special ids differ from the manifest" }
            require(tok.encode("\n").toList() == listOf(e.nlMarker)) { "layer-2 newline id differs from the manifest (${e.nlMarker})" }
            val enc = Qwen3Encoder(tok, e.imStart, e.eot, e.nlMarker, e.maxLen)
            return SentenceEncoder(enc::encode)
        }
    }
}

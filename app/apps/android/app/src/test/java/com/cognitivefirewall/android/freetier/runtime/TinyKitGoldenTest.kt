package com.cognitivefirewall.android.freetier.runtime

import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder
import com.cognitivefirewall.android.freetier.model.MultiClaimSpec
import com.cognitivefirewall.android.freetier.model.StudentManifest2
import com.cognitivefirewall.android.freetier.text.EncodedPost
import com.cognitivefirewall.android.freetier.text.FreeTierFixtures
import com.cognitivefirewall.android.freetier.text.MmBertEncoder
import com.cognitivefirewall.android.freetier.text.MmBertTokenizer
import com.cognitivefirewall.android.freetier.text.Qwen3Encoder
import com.cognitivefirewall.android.freetier.text.Qwen3Tokenizer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The FAKE tiny random STUDENT-05 kit (real ONNX layout, random weights): its student-manifest-2 drafts parse and pair
 * with the law pack, and the decoder golden / text golden (outputs of the int8 model -> s05_rows.label_row facts) decode
 * to the same facts on the phone side (argmax facts, as label_row: no F6a thresholds there). With the real tokenizer files
 * also present, the text golden's sentences tokenize to the same ids. Skips until local/tiny-s05/ is present.
 * A REAL kit reuses this test: CF_S05_KIT=<dir with its manifest drafts and decoder goldens> (file names are
 * found by pattern: student-manifest-2.l1-*.draft.json, else the final student-manifest-2.l1-*.json (the heads, options and
 * encoding are the same; the goldens are argmax facts, so the final manifest's thresholds play no part), decoder-golden-student05-
 * l1-*.jsonl, text-golden-...). The model drop-in (tools/dev/android/drop-in-model.sh) runs it on the kit it drops in, with the
 * kit's own tokenizers: CF_S05_TOK_L1_BIN (the compact mmBERT file it built) and CF_S05_TOK_L2_JSON (the kit's layer-2
 * tokenizer.json) instead of the files under local/.
 */
class TinyKitGoldenTest {
    private val kit = System.getenv("CF_S05_KIT")?.let { File(it) } ?: File(FreeTierFixtures.local, "tiny-s05")

    /** The one file in [kit] named prefix + "*" + suffix (the arm name in the middle), or a missing file. */
    private fun find(prefix: String, suffix: String): File =
        kit.listFiles().orEmpty().filter { it.name.startsWith(prefix) && it.name.endsWith(suffix) }.singleOrNull() ?: File(kit, "${prefix}MISSING$suffix")
    private val law = LawProgram118(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText()))

    private fun manifest(layer: String): StudentManifest2 {
        val f = find("student-manifest-2.$layer-", ".draft.json").takeIf { it.isFile }
            ?: kit.listFiles().orEmpty().filter { it.name.startsWith("student-manifest-2.$layer-") && it.name.endsWith(".json") && !it.name.endsWith(".draft.json") }.singleOrNull()
            ?: File(kit, "student-manifest-2.$layer-MISSING.json")
        assumeTrue("job app02 output absent: $f", f.isFile)
        return StudentManifest2.parse(f.readText()).also { it.requirePairsWith(law.pack) }
    }

    private fun tensors(o: JsonObject): Map<String, FloatTensor> = o.entries.associate { (n, v) ->
        fun shape(e: kotlinx.serialization.json.JsonElement): List<Long> = if (e is JsonArray) listOf(e.size.toLong()) + (e.firstOrNull()?.let { shape(it) } ?: emptyList()) else emptyList()
        fun flat(e: kotlinx.serialization.json.JsonElement, out: MutableList<Float>) { if (e is JsonArray) e.forEach { flat(it, out) } else out.add(e.jsonPrimitive.float) }
        val vals = ArrayList<Float>(); flat(v, vals)
        n to FloatTensor(shape(v).toLongArray(), vals.toFloatArray())
    }

    private fun factsOf(j: MultiClaimDecoder.Decoded): Map<String, Any> = mapOf(
        "F1" to j.postFacts["F1"]!!, "F5" to j.postFacts["F5"]!!,
        "claims" to j.claims.map { c -> listOf("F4", "F2", "F3", "F6a", "F7", "F8", "F9", "F10").associateWith { c.facts[it] ?: "?" } },
    )

    private fun goldFacts(o: JsonObject): Map<String, Any> = mapOf(
        "F1" to o["F1"]!!.jsonPrimitive.content, "F5" to o["F5"]!!.jsonPrimitive.content,
        "claims" to o["claims"]!!.jsonArray.map { c -> listOf("F4", "F2", "F3", "F6a", "F7", "F8", "F9", "F10").associateWith { c.jsonObject[it]!!.jsonPrimitive.content } },
    )

    private fun decodeGolden(layer: String, kind: String) {
        val m = manifest(layer)
        val f = find("$kind-golden-student05-$layer-", ".jsonl"); assumeTrue("absent: $f", f.isFile)
        val spec = MultiClaimSpec(m.postHeads, m.claimHeads, countTemperature = m.countTemperature, doubt = null, trainedFactsSchema = m.trainedFactsSchema)
        val d = MultiClaimDecoder(spec, law)
        var n = 0; var ties = 0
        for (o in FreeTierFixtures.jsonl(f)) {
            val ids = o["input_ids"]!!.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
            val starts = o["start_positions"]!!.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
            val enc = EncodedPost(ids, starts, false, ids.size, starts.size)
            val out = OnnxStudentModel.convert(tensors(o["outputs"]!!.jsonObject), m, ids.size)
            val dec = d.decode(out, enc, "en")
            val want = goldFacts(o["facts"]!!.jsonObject); val got = factsOf(dec)
            val tied = tiedPointerSlots(o["outputs"]!!.jsonObject, starts)
            if (want != got && tied.isNotEmpty()) {
                // The golden stores the outputs ROUNDED to 5 decimals (app02: np.round(x, 5)) but took its facts from the unrounded
                // ones; when that rounding makes two pointer candidates equal, the argmax is undecidable from the file. Everything
                // except those slots' F4 must still match.
                assertEquals("${o["id"]} (pointer tie in the rounded golden, slots $tied)", withoutF4(want, tied), withoutF4(got, tied)); ties++
            } else assertEquals("${o["id"]}", want, got)
            assertEquals(o["n_claims"]!!.jsonPrimitive.int, dec.claims.size)
            n++
        }
        println("${f.name}: $n rows decode to the golden facts ($ties with a rounding tie in the pointer, F4 of that slot not compared)")
    }

    /** Claim slots whose top two pointer candidates (0 = none, 1 + each sentence start) are equal in the golden's rounded logits. */
    private fun tiedPointerSlots(outputs: JsonObject, starts: IntArray): Set<Int> {
        var e: kotlinx.serialization.json.JsonElement = outputs["ptr_logits"]!!
        while (e is JsonArray && e.size == 1 && e[0] is JsonArray && (e[0] as JsonArray).firstOrNull() is JsonArray) e = e[0] // drop the batch dim
        val slots = (e as JsonArray).map { r -> r.jsonArray.map { it.jsonPrimitive.content.toDouble() } }
        val cand = listOf(0) + starts.map { it + 1 }
        return slots.indices.filter { k -> val v = cand.map { slots[k][it] }.sortedDescending(); v.size > 1 && v[0] == v[1] }.toSet()
    }

    @Suppress("UNCHECKED_CAST")
    private fun withoutF4(f: Map<String, Any>, slots: Set<Int>): Map<String, Any> =
        f + ("claims" to (f["claims"] as List<Map<String, String>>).mapIndexed { i, c -> if (i in slots) c - "F4" else c })

    @Test fun layer1DecoderGolden() = decodeGolden("l1", "decoder")
    @Test fun layer2DecoderGolden() = decodeGolden("l2", "decoder")
    @Test fun layer1TextGoldenFacts() = decodeGolden("l1", "text")
    @Test fun layer2TextGoldenFacts() = decodeGolden("l2", "text")

    /** True when [kit] has a manifest of [layer] (a layer-1-only kit view, drop-in-model.sh --l1-only, has none for l2). */
    private fun hasManifest(layer: String): Boolean = kit.listFiles().orEmpty().any { it.name.startsWith("student-manifest-2.$layer-") && it.name.endsWith(".json") }

    @Test fun textGoldenTokenizesTheSame() {
        val m1 = manifest("l1")
        // Layer 2 only when the kit carries it (app-lite: a layer-1-only kit for the lite edition still checks layer 1's tokenizer).
        val withL2 = hasManifest("l2")
        val bin = System.getenv("CF_S05_TOK_L1_BIN")?.let(::File) ?: File(FreeTierFixtures.local, "mmbert-base/tokenizer.bin")
        val qj = System.getenv("CF_S05_TOK_L2_JSON")?.takeIf { it.isNotEmpty() }?.let(::File) ?: File(FreeTierFixtures.local, "bidirlm/tokenizer.json")
        assumeTrue("tokenizer files of job app01 absent", bin.isFile && (!withL2 || qj.isFile))
        val e1 = (m1.encoding as StudentManifest2.Encoding.Layer1)
        val enc1 = MmBertEncoder(bin.inputStream().use { MmBertTokenizer.load(it) }, e1.maxLen)
        val encoders = mutableListOf("l1" to { s: List<String> -> enc1.encode(s) })
        if (withL2) {
            val e2 = (manifest("l2").encoding as StudentManifest2.Encoding.Layer2)
            val bytes = qj.readBytes()
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val enc2 = Qwen3Encoder(Qwen3Tokenizer.fromTokenizerJson(String(bytes, Charsets.UTF_8), sha), e2.imStart, e2.eot, e2.nlMarker, e2.maxLen)
            encoders += "l2" to { s: List<String> -> enc2.encode(s) }
        }
        for ((layer, enc) in encoders) {
            val tg = find("text-golden-student05-$layer-", ".jsonl"); if (!tg.isFile) continue
            for (o in FreeTierFixtures.jsonl(tg)) {
                val e = enc(o["sentences"]!!.jsonArray.map { it.jsonPrimitive.content })
                assertEquals(o["input_ids"]!!.jsonArray.map { it.jsonPrimitive.int }, e.ids.toList())
                assertEquals(o["start_positions"]!!.jsonArray.map { it.jsonPrimitive.int }, e.starts.toList())
            }
        }
    }
}

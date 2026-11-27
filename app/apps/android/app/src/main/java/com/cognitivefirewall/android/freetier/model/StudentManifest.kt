package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.freetier.law.LawPack
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The fact extractor as a SWAPPABLE asset (free tier): which student, which files (with sha256), the label
 * space (each head's classes in output order), the encoding (sentence marker, special ids, max length), the post-processing
 * (temperatures and additive biases, STUDENT-03 style; identity for STUDENT-02) and the doubt rule. A new student (e.g.
 * STUDENT-03) is a new model file plus a new manifest; no code change unless its head layout changes.
 * The manifest also states what the model was trained against ([trainedFactsSchema], [trainedLaw]): a student gives facts as
 * the labeling guide it learned defines them, so it may only be paired with a law pack that reads the same guide
 * ([requirePairsWith]); a law version that redefines facts needs a student trained on its guide (switch both together).
 * Asset: assets/freetier/student-manifest.json. Pure Kotlin (no Android types).
 * LEGACY (student-manifest-1, single claim, STUDENT-02 / law v3.21): kept only for the old single-claim path (debug
 * FreeTierAnalyzer / OrtStudentRunner, the ScanCoordinator flow). The multi-claim reading flow reads student-manifest-2
 * ([StudentManifest2]); this parser goes away with the old flow.
 */
class StudentManifest private constructor(root: JsonObject) {
    val manifestVersion: String = root.str("manifest")
    val student: String = root.str("student")
    val modelFile: String = root.obj("model").str("file")
    val modelSha256: String = root.obj("model").str("sha256")
    val modelBytes: Long = root.obj("model")["bytes"]!!.jsonPrimitive.content.toLong()
    val quantization: String = root.obj("model").str("quantization")
    val tokenizerFile: String = root.obj("tokenizer").str("file")
    val tokenizerSha256: String = root.obj("tokenizer").str("sha256")
    val tokenizerName: String = root.obj("tokenizer").str("name")
    val labelSpace: String = root.str("label_space")
    /** The labeling guide (facts schema) and the law version of the labels the model was trained on. */
    val trainedFactsSchema: String = root.obj("trained_on").str("facts_schema")
    val trainedLaw: String = root.obj("trained_on").str("law")
    val lawPack: String = root.str("law_pack")
    val presplit: String = root.str("presplit")

    /** Encoding (train_student.py encode_items). */
    val maxLen: Int = root.obj("encoding")["max_len"]!!.jsonPrimitive.int
    val sentenceMarkerId: Int = root.obj("encoding")["sentence_marker_id"]!!.jsonPrimitive.int
    val clsId: Int = root.obj("encoding")["cls_id"]!!.jsonPrimitive.int
    val sepId: Int = root.obj("encoding")["sep_id"]!!.jsonPrimitive.int
    val padId: Int = root.obj("encoding")["pad_id"]!!.jsonPrimitive.int

    /** ONNX graph names. */
    val inputIds: String = root.obj("io").str("input_ids")
    val attentionMask: String = root.obj("io").str("attention_mask")
    val startMask: String = root.obj("io").str("start_mask")
    val pointerOutput: String = root.obj("io").str("ptr_logits")

    /** fact -> its head: classes in output order, ONNX output name, temperature, additive biases per class, yes/no theta. */
    class Head(val fact: String, val classes: List<String>, val output: String, val temperature: Double, val bias: DoubleArray, val yesNoTheta: Double?)
    val heads: List<Head> = root.obj("heads").entries.map { (fact, v) ->
        val o = v.jsonObject
        val classes = o["classes"]!!.jsonArray.map { it.jsonPrimitive.content }
        val bias = DoubleArray(classes.size)
        (o["bias"] as? JsonObject)?.forEach { (c, b) -> val i = classes.indexOf(c); require(i >= 0) { "bias for unknown class $fact.$c" }; bias[i] = b.jsonPrimitive.double }
        Head(fact, classes, o.str("output"), (o["temperature"] as? JsonPrimitive)?.double ?: 1.0, bias, (o["yes_no_theta"] as? JsonPrimitive)?.double)
    }

    /** The doubt rule: near the edge when the top class probability <= [nearEdgeTopMax] (choice heads), or |p - theta| <=
     *  [yesNoBand] for a yes/no head; near-edge facts count as unsure only when the runner-up changes the verdict class
     *  ([unsureNeedsVerdictChange]). Facts in [neverUnsure] are never unsure (F5: G2.13 add. 3 does not resolve the scam check). */
    val nearEdgeTopMax: Double = root.obj("doubt")["choice_top_max"]!!.jsonPrimitive.double
    val yesNoBand: Double = root.obj("doubt")["yes_no_band"]!!.jsonPrimitive.double
    val unsureNeedsVerdictChange: Boolean = root.obj("doubt")["unsure_needs_verdict_change"]!!.jsonPrimitive.content.toBoolean()
    val neverUnsure: List<String> = root.obj("doubt")["never_unsure"]!!.jsonArray.map { it.jsonPrimitive.content }

    init {
        require(manifestVersion == "student-manifest-1") { "unsupported manifest $manifestVersion" }
        require(heads.map { it.fact }.toSet().size == heads.size) { "duplicate head" }
    }

    /** Refuses a law pack whose facts schema is not the one this model was trained on (IllegalArgumentException). */
    fun requirePairsWith(pack: LawPack) {
        require(pack.schema == trainedFactsSchema) {
            "student $student was trained on $trainedFactsSchema (law $trainedLaw) but law pack ${pack.mode} reads ${pack.schema}: " +
                "refusing to pair them (the model gives facts as $trainedFactsSchema defines them; switch the model and the law pack together)"
        }
    }

    companion object {
        fun parse(json: String): StudentManifest = StudentManifest(Json.parseToJsonElement(json).jsonObject)
        private fun JsonObject.str(k: String): String = this[k]?.jsonPrimitive?.content ?: error("manifest: $k missing")
        private fun JsonObject.obj(k: String): JsonObject = this[k]?.jsonObject ?: error("manifest: $k missing")
    }
}

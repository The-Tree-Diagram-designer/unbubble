package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.freetier.law.LawPack
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * student-manifest-2: the swappable description of ONE multi-claim student layer (STUDENT-05, facts-schema.v2.9.4, law v3.33,
 * up to 3 claims). The fields are exactly what the training pipeline's ONNX export writes
 * (`student-manifest-2.<l1|l2>-<arm>.draft.json`), read field by field:
 *   manifest ("student-manifest-2-draft" as exported, "student-manifest-2" once the app block below is added), student, layer,
 *   trained_on {facts_schema, law, law_program, config}, law_pack, input_normalization, tokenizer (the HF name / directory),
 *   encoding (layer 1: marker, marker_id, cls_id, sep_id, pad_id; layer 2: im_start, eot, nl_marker, pad_id, attention, pooling;
 *   both: max_len, layout), onnx {inputs {name: "dtype [shape] ..."}, outputs {name: description}}, post_heads / claim_heads
 *   {fact: {classes, temperature, bias?}} in output order, count {classes, temperature}, pointer {fact, per_slot, none_index,
 *   keys}, max_claims, reading (raw | r0p), f6a_thresholds ({lang: {t4, t5}} or null; a value "argmax" = no threshold),
 *   f6a_threshold_rule, files {key: {file, sha256, bytes, external_data}}.
 * Minor 1 (`manifest_minor`: 1; absent = 0, the "manifest" string stays student-manifest-2 so older apps read the rest): the
 *   optional `f10_pointer` block {fact F10, output f10_ptr_logits, per_slot, none_index 0, threshold (number in (0, 1) or null =
 *   disabled), decided, rule, calibration} of a student with the F10 sentence pointer;
 *   its output joins [outputNames]; a final manifest needs `decided` true ([requireFinal]).
 *
 * Optional `app.trace_threshold` (trace-1): {rule "trace-1", tau {zh, en}
 *   (number in (0, 1) or null = off), triggers {level_4: {F2, F7, F8: [values]}, level_5: {...}}, order, meaning, prereg}; absent
 *   = older kits, decoded exactly as before ([App.trace] null).
 * Optional `app.segmentation` (seg-1): {rule "seg-1", prereg
 *   "FT05-SEG-01", merge "any-nudge-highest-level-whole-first", by_lang {zh: {min_chars, window_chars, overlap_sentences,
 *   slots "all3", max_windows} | null, en: ... | null}}; absent / null = no segmentation ([App.segmentation] null). Layer 1's block
 *   is the one the analyzer reads ([Segmentation]). seg-guard-266 (the segmentation guard rule)
 *   adds the optional `window_nudge_min_level` (integer 4 or 5; absent / null = every window nudge
 *   counts, the old merge).
 * Optional `app.f6a_class_thresholds` (f6a-class-1):
 *   {rule "f6a-class-1", prereg, t4_class {zh: {<F6a value>: number in (0, 1)}, en: {...}}, order}; absent / null, a language
 *   missing or null, or a value missing = no class threshold ([App.f6aClass] null: decoded exactly as before). Keys must be F6a
 *   head options (and, checked by the decoder against the law, values of level 4 / 5).
 *
 * The draft lacks what the phone needs besides the model graph, so a FINAL manifest ("student-manifest-2") also carries an
 * `app` block (written by hand or by the freeze step, never by the export; see [App]): which `files` key ships, the sha256 of
 * the external-data file (the draft's sha256 covers the .onnx only, `R.file_sha256(v)`), the tokenizer file the app loads and
 * its sha256, the doubt rule, and for layer 1 the forward rule to layer 2. A draft parses (tests, the freeze step); the runtime
 * accepts only a final manifest ([requireFinal]).
 *
 * student-manifest-1 ([StudentManifest]) stays for the single-claim STUDENT-02 path only (debug FreeTierAnalyzer /
 * OrtStudentRunner and the old ScanCoordinator flow); the reading flow reads student-manifest-2 only. The v1 parser goes away
 * with that old flow (no v1 file is converted).
 * Pure Kotlin (no Android types). Never holds text.
 */
class StudentManifest2 private constructor(root: JsonObject) {
    val manifestVersion: String = root.str("manifest")
    val draft: Boolean = manifestVersion == DRAFT
    val student: String = root.str("student")
    val layer: Int = root.int("layer")
    val trainedFactsSchema: String = root.obj("trained_on").str("facts_schema")
    val trainedLaw: String = root.obj("trained_on").str("law")
    val trainedLawProgram: String = root.obj("trained_on").str("law_program")
    val trainedConfig: String? = root.obj("trained_on").strOrNull("config")
    val lawPack: String = root.str("law_pack")
    /** e.g. "cf-model-input-1 (product normalizeText + [images:N] -> [image]; ...)"; the app implements cf-model-input-1. */
    val inputNormalization: String = root.str("input_normalization")
    /** The export's tokenizer name: the HF repo (layer 1) or the tokenizer directory on the training machine (layer 2). */
    val tokenizerName: String = root.str("tokenizer")
    val encoding: Encoding = Encoding.of(layer, root.obj("encoding"))
    val inputs: Map<String, TensorSpec> = root.obj("onnx").obj("inputs").entries.associateTo(LinkedHashMap()) { (k, v) -> k to TensorSpec.parse(k, v.jsonPrimitive.content) }
    val outputs: List<String> = root.obj("onnx").obj("outputs").keys.toList()
    val postHeads: List<MultiClaimSpec.Head> = heads(root.obj("post_heads"))
    val claimHeads: List<MultiClaimSpec.Head> = heads(root.obj("claim_heads"))
    /** Heads whose manifest entry has a `bias` block (the r0p reading writes one for each R0P fact). */
    private val biasGiven: Set<String> = (root.obj("post_heads").entries + root.obj("claim_heads").entries).filter { (_, v) -> v.jsonObject["bias"] is JsonObject }.map { it.key }.toSet()
    val countClasses: List<Int> = root.obj("count")["classes"]!!.jsonArray.map { it.jsonPrimitive.intOrNull ?: error("manifest: count class ${it}") }
    val countTemperature: Double = root.obj("count").dbl("temperature") ?: 1.0
    val pointerFact: String = root.obj("pointer").str("fact")
    val pointerPerSlot: Boolean = root.obj("pointer")["per_slot"]?.jsonPrimitive?.booleanOrNull ?: false
    val pointerNoneIndex: Int = root.obj("pointer").int("none_index")
    val maxClaims: Int = root.int("max_claims")
    val reading: String = root.str("reading")
    /** Per language F6a thresholds (empty = argmax everywhere): the s05-score.mjs decision's chosen thresholds. */
    val f6aThresholds: Map<String, MultiClaimSpec.F6aThresholds> = thresholds(root["f6a_thresholds"])
    val f6aThresholdRule: String? = root.strOrNull("f6a_threshold_rule")
    val files: Map<String, FileSpec> = root.obj("files").entries.associateTo(LinkedHashMap()) { (k, v) ->
        val o = v.jsonObject
        k to FileSpec(o.str("file"), o.str("sha256"), o["bytes"]?.jsonPrimitive?.longOrNull ?: error("manifest: files.$k.bytes"), o["external_data"]?.jsonPrimitive?.booleanOrNull ?: false)
    }
    val app: App? = (root["app"] as? JsonObject)?.let { App.of(it, layer) }
    /** `manifest_minor` (absent = 0). 1 = the optional [f10Pointer] block. */
    val manifestMinor: Int = (root["manifest_minor"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.intOrNull ?: error("manifest: manifest_minor ${it.content}") } ?: 0
    /** The F10 sentence pointer (minor 1); null = the student has none (older kits: they keep working unchanged). */
    val f10Pointer: F10Pointer? = (root["f10_pointer"] as? JsonObject)?.let { F10Pointer.of(it) }

    /** The ONNX output names the runner reads, in [StudentModelOutput] order. */
    val outputNames: List<String> get() = postHeads.map { "logits_" + it.fact } + claimHeads.map { "logits_" + it.fact } + listOf(POINTER_OUTPUT, COUNT_OUTPUT) +
        (if (f10Pointer != null) listOf(F10_OUTPUT) else emptyList())

    init {
        require(manifestVersion == FINAL || manifestVersion == DRAFT) { "unsupported manifest $manifestVersion (this parser reads $FINAL / $DRAFT)" }
        require(layer == 1 || layer == 2) { "layer $layer" }
        require(inputNormalization.startsWith(INPUT_NORMALIZATION)) { "input normalisation '$inputNormalization' is not $INPUT_NORMALIZATION" }
        require(postHeads.map { it.fact } == MultiClaimSpec.POST_FACTS) { "post heads ${postHeads.map { it.fact }}" }
        require(claimHeads.map { it.fact } == MultiClaimSpec.CLAIM_FACTS) { "claim heads ${claimHeads.map { it.fact }}" }
        require(maxClaims == MultiClaimSpec.MAX_CLAIMS && countClasses == listOf(1, 2, 3)) { "claims: max $maxClaims, count classes $countClasses" }
        require(pointerFact == "F4" && pointerPerSlot && pointerNoneIndex == 0) { "pointer layout (F4, per slot, none index 0) expected" }
        require(reading == "raw" || reading == "r0p") { "reading $reading" }
        if (reading == "r0p") for (f in MultiClaimSpec.CLAIM_FACTS + MultiClaimSpec.POST_FACTS) if (f in R0P_FACTS) require(f in biasGiven) {
            "reading r0p but head $f carries no bias (-log w / T): the phone would decode the raw reading"
        }
        for (n in outputNames) require(n in outputs) { "ONNX output $n missing from the manifest" }
        for (n in INPUTS) require(n in inputs) { "ONNX input $n missing from the manifest" }
        require(inputs.getValue("input_ids").dtype == "int64" && inputs.getValue("attention_mask").dtype == "int64") { "input_ids / attention_mask must be int64" }
        require(inputs.getValue("start_mask").dtype in setOf("bool", "int64")) { "start_mask must be bool or int64" }
        require(files.isNotEmpty()) { "no model files" }
        require(manifestMinor >= 0) { "manifest_minor $manifestMinor" }
        if (f10Pointer != null) require(manifestMinor >= 1) { "an f10_pointer block needs manifest_minor >= 1 (it is $manifestMinor)" }
        if (app != null) {
            require(app.modelKey in files) { "app.model ${app.modelKey} is not a files key (${files.keys})" }
            if (files.getValue(app.modelKey).externalData) require(app.dataSha256 != null) { "the model has an external-data file: app.data_sha256 is required" }
            if (layer == 2) require(app.forward == null) { "a forward rule belongs to the layer-1 manifest" }
            app.f6aClass?.t4Class?.forEach { (lang, m) ->
                val f6a = claimHeads.first { it.fact == "F6a" }.classes
                for (v in m.keys) require(v in f6a) { "f6a_class_thresholds.t4_class.$lang.$v is not an F6a option" }
            }
        }
    }

    /** The runtime refuses drafts: the draft carries no app block (which file, its .data sha256, the tokenizer file). */
    fun requireFinal(): App {
        require(!draft && app != null) { "student $student: manifest $manifestVersion is a draft; add the app block and set manifest to $FINAL" }
        require(f10Pointer == null || f10Pointer.decided) { "student $student: the F10 pointer threshold is not decided (s05_f10.py decision; s05_export_onnx.py --f10-decision)" }
        return app
    }

    /** The model file the app ships (from [App.modelKey]); null for a draft without an app block. */
    val modelFile: FileSpec? get() = app?.let { files.getValue(it.modelKey) }

    /**
     * Pairing: the law pack must read the guide the student learned (schema), be the law version and
     * program it was scored against, and every head's option table must equal the pack's, item by item (a reordered or extended
     * table would silently decode the wrong option).
     */
    fun requirePairsWith(pack: LawPack) {
        require(pack.schema == trainedFactsSchema) { "student $student trained on $trainedFactsSchema, law pack ${pack.mode} reads ${pack.schema}: refusing to pair them" }
        require(pack.mode == trainedLaw) { "student $student was scored with law $trainedLaw, the law pack is ${pack.mode}" }
        require(pack.program == trainedLawProgram) { "student $student was scored with $trainedLawProgram, the law pack is for ${pack.program}" }
        for (h in postHeads + claimHeads) {
            val table = pack.options[h.fact]?.keys?.toList()
            require(table == h.classes) { "head ${h.fact}: classes ${h.classes} != law pack table $table" }
        }
    }

    /** The decoder's head layout and post-processing from this manifest (temperatures, r0p biases, count, F6a thresholds, doubt). */
    fun spec(): MultiClaimSpec = MultiClaimSpec(
        postHeads = postHeads, claimHeads = claimHeads, maxClaims = maxClaims, countClasses = countClasses, countTemperature = countTemperature,
        doubt = app?.doubt ?: MultiClaimSpec.Doubt(), f6aThresholds = f6aThresholds, trainedFactsSchema = trainedFactsSchema,
        f10 = f10Pointer?.let { MultiClaimSpec.F10Rule(it.threshold) }, trace = app?.trace, segmentation = app?.segmentation,
        f6aClass = app?.f6aClass,
    )

    override fun toString(): String = "StudentManifest2($student, layer $layer, $manifestVersion, reading $reading)"

    /** One ONNX input as the manifest states it ("int64 [B,T]", "bool [B,T] true at the sentence markers"). */
    class TensorSpec(val name: String, val dtype: String, val shape: List<String>) {
        companion object {
            private val RE = Regex("""^\s*(int64|bool|float|int32)\s*\[([A-Za-z0-9+, ]*)]""")
            fun parse(name: String, s: String): TensorSpec {
                val m = RE.find(s) ?: error("manifest: onnx input $name '$s' has no dtype [shape]")
                return TensorSpec(name, m.groupValues[1], m.groupValues[2].split(',').map { it.trim() }.filter { it.isNotEmpty() })
            }
        }
    }

    /**
     * The `f10_pointer` block (minor 1), as the ONNX export writes it: the output (always [F10_OUTPUT], the ptr_logits
     * layout: per slot, index 0 = −1e4, 1 + t = token t), [threshold] (null = disabled: the sentence is never placed) and [decided]
     * (false in a draft exported before the threshold was decided).
     */
    class F10Pointer(val output: String, val threshold: Double?, val decided: Boolean) {
        companion object {
            fun of(o: JsonObject): F10Pointer {
                require(o.strOrNull("fact") == "F10") { "f10_pointer.fact ${o.strOrNull("fact")}" }
                val out = o.str("output")
                require(out == F10_OUTPUT) { "f10_pointer.output $out (want $F10_OUTPUT)" }
                require(o["per_slot"]?.jsonPrimitive?.booleanOrNull == true && (o["none_index"] as? JsonPrimitive)?.intOrNull == 0) { "f10_pointer layout (per slot, none index 0) expected" }
                val t = o["threshold"].let { e -> if (e == null || e is JsonNull) null else (e as? JsonPrimitive)?.doubleOrNull ?: error("f10_pointer.threshold $e") }
                require(t == null || (t > 0.0 && t < 1.0)) { "f10_pointer.threshold $t not in (0, 1)" }
                return F10Pointer(out, t, o["decided"]?.jsonPrimitive?.booleanOrNull ?: false)
            }
        }
    }

    class FileSpec(val file: String, val sha256: String, val bytes: Long, val externalData: Boolean) {
        init { require(file.isNotEmpty() && !file.contains('/') && !file.contains('\\') && !file.contains("..")) { "model file name $file" } }
    }

    /** Layer-specific special ids of the input layout (s05_train_l1.builder_l1 / s05_train_l2.builder_l2 `info`). */
    sealed class Encoding(val maxLen: Int, val padId: Int, val layout: String) {
        /** `[cls] + per sentence ([marker] + tokens) + [sep]` (train_student_qt.encode_items). */
        class Layer1(maxLen: Int, padId: Int, layout: String, val marker: String, val markerId: Int, val clsId: Int, val sepId: Int, val markerAdded: Boolean) : Encoding(maxLen, padId, layout)
        /** `<|im_start|> + per sentence (tokens + "\n") + <|endoftext|>` (bakeoff_common.encode_items). */
        class Layer2(maxLen: Int, padId: Int, layout: String, val imStart: Int, val eot: Int, val nlMarker: Int, val attention: String?, val pooling: String?) : Encoding(maxLen, padId, layout)

        companion object {
            fun of(layer: Int, o: JsonObject): Encoding {
                val maxLen = o.int("max_len"); val pad = o.int("pad_id"); val layout = o.strOrNull("layout") ?: ""
                require(maxLen in 16..8192) { "max_len $maxLen" }
                return if (layer == 1) {
                    require(o["marker_added"]?.jsonPrimitive?.booleanOrNull != true) { "layer 1: the marker was added to the vocabulary (needs a resized embedding the app tokenizer does not know)" }
                    Layer1(maxLen, pad, layout, o.strOrNull("marker") ?: "<unused0>", o.int("marker_id"), o.int("cls_id"), o.int("sep_id"), false)
                } else Layer2(maxLen, pad, layout, o.int("im_start"), o.int("eot"), o.int("nl_marker"), o.strOrNull("attention"), o.strOrNull("pooling"))
            }
        }
    }

    /**
     * The phone half of a final manifest (not written by the export):
     *   "app": {"model": "<files key>", "data_sha256": "<sha256 of <file>.data>" (when external_data),
     *           "tokenizer": {"file": "<asset or private file>", "sha256": "<of that file>", "source_sha256": "<tokenizer.json sha256>"},
     *           "doubt": {"choice_top_max": 0.65, "unsure_needs_verdict_change": true, "never_unsure": ["F5"]} (optional; this default;
     *                     doubt-cut-1 adds "rule": "doubt-cut-1" and "choice_top_max_by_lang": {"zh": <number | null>,
     *                     "en": <number | null>} (null = off); a language not in the map uses choice_top_max),
     *           "peak_bytes_estimate": <bytes> (optional; the memory gate's estimate, default 2.5 x the model bytes),
     *           "forward": {"rule": "fwd-1", "tau": <number>, "share_target": 0.15} (layer 1 only; optional; freetier.runtime.ForwardRule)}
     */
    class App(
        val modelKey: String, val dataSha256: String?, val tokenizerFile: String, val tokenizerSha256: String, val tokenizerSourceSha256: String?,
        val doubt: MultiClaimSpec.Doubt?, val peakBytesEstimate: Long?, val forward: Forward?,
        /** trace-1 (`trace_threshold`, optional); null = absent. */
        val trace: MultiClaimSpec.TraceRule? = null,
        /** seg-1 (`segmentation`, optional); null = absent. */
        val segmentation: Segmentation? = null,
        /** f6a-class-1 (`f6a_class_thresholds`, optional); null = absent. */
        val f6aClass: MultiClaimSpec.F6aClassRule? = null,
    ) {
        class Forward(val rule: String, val tau: Double?, val shareTarget: Double?) {
            companion object {
                /** The only forward rule this app implements (freetier.runtime.ForwardRule). */
                const val FWD_1 = "fwd-1"
            }
        }

        companion object {
            fun of(o: JsonObject, layer: Int): App {
                val tok = o.obj("tokenizer")
                val doubt = (o["doubt"] as? JsonObject)?.let(::doubtRule)
                val fwd = (o["forward"] as? JsonObject)?.let { f -> Forward(f.str("rule"), f.dbl("tau"), f.dbl("share_target")) }
                if (fwd != null) require(fwd.rule == Forward.FWD_1) { "forward rule ${fwd.rule} unknown (this app implements ${Forward.FWD_1})" }
                val seg = when (val e = o["segmentation"]) {
                    null, is JsonNull -> null
                    is JsonObject -> segmentationRule(e)
                    else -> throw IllegalArgumentException("app.segmentation is not an object")
                }
                val cls = when (val e = o["f6a_class_thresholds"]) {
                    null, is JsonNull -> null
                    is JsonObject -> classRule(e)
                    else -> throw IllegalArgumentException("app.f6a_class_thresholds is not an object")
                }
                return App(o.str("model"), o.strOrNull("data_sha256"), tok.str("file"), tok.str("sha256"), tok.strOrNull("source_sha256"), doubt,
                    o["peak_bytes_estimate"]?.jsonPrimitive?.longOrNull, fwd, (o["trace_threshold"] as? JsonObject)?.let(::traceRule), seg, cls)
            }

            /**
             * app.f6a_class_thresholds -> [MultiClaimSpec.F6aClassRule]; refuses another rule, a t4_class that is not an object, a
             * language entry that is neither null nor an object, and a tau that is not a finite number in (0, 1). Whether each key is
             * an F6a option is checked by the manifest ([StudentManifest2] init) and the spec.
             */
            fun classRule(c: JsonObject): MultiClaimSpec.F6aClassRule {
                require(c.strOrNull("rule") == MultiClaimSpec.F6aClassRule.RULE) { "f6a_class_thresholds.rule ${c.strOrNull("rule")} unknown (this app implements ${MultiClaimSpec.F6aClassRule.RULE})" }
                val by = c["t4_class"] as? JsonObject ?: throw IllegalArgumentException("f6a_class_thresholds.t4_class is not an object")
                val langs = by.entries.mapNotNull { (lang, m) ->
                    when (m) {
                        is JsonNull -> null
                        is JsonObject -> lang to m.entries.associate { (v, t) ->
                            val x = (t as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.doubleOrNull
                            require(x != null && x.isFinite() && x > 0.0 && x < 1.0) { "f6a_class_thresholds.t4_class.$lang.$v $t is not a number in (0, 1)" }
                            v to x
                        }
                        else -> throw IllegalArgumentException("f6a_class_thresholds.t4_class.$lang $m")
                    }
                }.toMap()
                return MultiClaimSpec.F6aClassRule(langs)
            }

            /**
             * app.segmentation -> [Segmentation]; refuses another rule / merge / slots, a missing prereg, a by_lang that is not an
             * object, a language entry that is neither null nor an object, numbers that are not positive integers, window_chars >=
             * min_chars and max_windows outside 1..[Segmentation.MAX_WINDOWS_HARD].
             */
            fun segmentationRule(g: JsonObject): Segmentation {
                require(g.strOrNull("rule") == Segmentation.RULE) { "segmentation.rule ${g.strOrNull("rule")} unknown (this app implements ${Segmentation.RULE})" }
                require(g.strOrNull("merge") == Segmentation.MERGE) { "segmentation.merge ${g.strOrNull("merge")} unknown (this app implements ${Segmentation.MERGE})" }
                val prereg = (g["prereg"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IllegalArgumentException("segmentation.prereg missing")
                val by = g["by_lang"] as? JsonObject ?: throw IllegalArgumentException("segmentation.by_lang is not an object")
                val langs = by.entries.associate { (lang, v) ->
                    lang to when (v) {
                        is JsonNull -> null
                        is JsonObject -> {
                            fun posInt(k: String): Int {
                                val p = v[k] as? JsonPrimitive
                                val n = p?.takeIf { !it.isString && it !is JsonNull }?.content?.toIntOrNull()
                                require(n != null && n > 0) { "segmentation.by_lang.$lang.$k ${v[k]} is not a positive integer" }
                                return n
                            }
                            val slots = (v["slots"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IllegalArgumentException("segmentation.by_lang.$lang.slots missing")
                            Segmentation.Lang(posInt("min_chars"), posInt("window_chars"), posInt("overlap_sentences"), slots, posInt("max_windows"))
                        }
                        else -> throw IllegalArgumentException("segmentation.by_lang.$lang $v")
                    }
                }
                val minLevel = when (val m = g["window_nudge_min_level"]) {
                    null, is JsonNull -> null
                    else -> (m as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()?.takeIf { it == 4 || it == 5 }
                        ?: throw IllegalArgumentException("segmentation.window_nudge_min_level $m is not 4 or 5")
                }
                return Segmentation(langs, prereg, minLevel)
            }

            /** app.doubt -> [MultiClaimSpec.Doubt]; the optional per-language map (doubt-cut-1) refuses another rule and a value that
             *  is neither null nor a number in (0, 1). */
            fun doubtRule(d: JsonObject): MultiClaimSpec.Doubt {
                val by = (d["choice_top_max_by_lang"] as? JsonObject)?.let { m ->
                    require(d.strOrNull("rule") == MultiClaimSpec.Doubt.RULE) { "doubt.rule ${d.strOrNull("rule")} unknown (this app implements ${MultiClaimSpec.Doubt.RULE})" }
                    m.entries.associate { (lang, v) ->
                        lang to (if (v is JsonNull) null else (v as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: throw IllegalArgumentException("doubt.choice_top_max_by_lang.$lang $v"))
                    }
                }
                if (by == null) require(d["choice_top_max_by_lang"] == null || d["choice_top_max_by_lang"] is JsonNull) { "doubt.choice_top_max_by_lang is not an object" }
                return MultiClaimSpec.Doubt(d.dbl("choice_top_max") ?: 0.65, d["unsure_needs_verdict_change"]?.jsonPrimitive?.booleanOrNull ?: true,
                    (d["never_unsure"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: listOf("F5"), by ?: emptyMap())
            }

            /** app.trace_threshold -> [MultiClaimSpec.TraceRule]; refuses another rule, a tau outside (0, 1), unknown levels or facts. */
            fun traceRule(t: JsonObject): MultiClaimSpec.TraceRule {
                require(t.strOrNull("rule") == MultiClaimSpec.TraceRule.RULE) { "trace_threshold.rule ${t.strOrNull("rule")} unknown (this app implements ${MultiClaimSpec.TraceRule.RULE})" }
                val tau = t.obj("tau").entries.associate { (lang, v) ->
                    lang to (if (v is JsonNull) null else (v as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: throw IllegalArgumentException("trace_threshold.tau.$lang $v"))
                }
                val levels = t.obj("triggers").entries.associate { (k, v) ->
                    val l = when (k) { "level_4" -> 4; "level_5" -> 5; else -> throw IllegalArgumentException("trace_threshold.triggers.$k") }
                    l to v.jsonObject.entries.associate { (f, vs) -> f to vs.jsonArray.map { it.jsonPrimitive.content }.toSet() }
                }
                return MultiClaimSpec.TraceRule(tau, levels)
            }
        }
    }

    companion object {
        const val FINAL = "student-manifest-2"
        const val DRAFT = "student-manifest-2-draft"
        const val INPUT_NORMALIZATION = "cf-model-input-1"
        const val POINTER_OUTPUT = "ptr_logits"
        const val COUNT_OUTPUT = "count_logits"
        /** The F10 sentence pointer output (minor 1). */
        const val F10_OUTPUT = "f10_ptr_logits"
        val INPUTS = listOf("input_ids", "attention_mask", "start_mask")
        /** s05_rows.R0P_FACTS: the heads the r0p reading de-weights (bias = -log w / T). */
        val R0P_FACTS = setOf("F2", "F6a", "F8", "F9")

        fun parse(json: String): StudentManifest2 = StudentManifest2(Json.parseToJsonElement(json).jsonObject)

        private fun heads(o: JsonObject): List<MultiClaimSpec.Head> = o.entries.map { (fact, v) ->
            val h = v.jsonObject
            val classes = h["classes"]!!.jsonArray.map { it.jsonPrimitive.content }
            val t = h.dbl("temperature") ?: 1.0
            val bias = DoubleArray(classes.size)
            (h["bias"] as? JsonObject)?.forEach { (c, b) ->
                val i = classes.indexOf(c); require(i >= 0) { "bias for unknown class $fact.$c" }
                bias[i] = b.jsonPrimitive.doubleOrNull ?: error("bias $fact.$c")
            }
            MultiClaimSpec.Head(fact, classes, t, bias)
        }

        /** {lang: {t4, t5}}; null / {} = none; a language with null thresholds is skipped; "argmax" -> null (no threshold). */
        private fun thresholds(e: JsonElement?): Map<String, MultiClaimSpec.F6aThresholds> {
            if (e == null || e is JsonNull) return emptyMap()
            return e.jsonObject.entries.mapNotNull { (lang, v) ->
                if (v is JsonNull) return@mapNotNull null
                val o = v.jsonObject
                fun one(k: String): Double? {
                    val p = o[k]?.jsonPrimitive ?: error("f6a_thresholds.$lang.$k missing")
                    if (p.isString) { require(p.content == "argmax") { "f6a_thresholds.$lang.$k = ${p.content}" }; return null }
                    return p.doubleOrNull?.also { require(it in 0.0..1.0) { "f6a_thresholds.$lang.$k = $it" } } ?: error("f6a_thresholds.$lang.$k")
                }
                lang to MultiClaimSpec.F6aThresholds(one("t4"), one("t5"))
            }.toMap()
        }

        private fun JsonObject.str(k: String): String = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: error("manifest: $k missing")
        private fun JsonObject.strOrNull(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        private fun JsonObject.obj(k: String): JsonObject = this[k] as? JsonObject ?: error("manifest: $k missing")
        private fun JsonObject.int(k: String): Int = (this[k] as? JsonPrimitive)?.intOrNull ?: error("manifest: $k missing or not an integer")
        private fun JsonObject.dbl(k: String): Double? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
    }
}

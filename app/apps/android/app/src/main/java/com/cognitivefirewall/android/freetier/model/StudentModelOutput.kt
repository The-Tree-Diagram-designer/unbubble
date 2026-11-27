package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.text.EncodedPost

/**
 * The MODEL LAYER of the multi-claim student (STUDENT-05, facts-schema.v2.9.4, law v3.33; the export's POST_FACTS /
 * CLAIM_FACTS / MAX_CLAIMS): the raw outputs of ONE item, in the ONNX layout
 * the export writes (batch dimension removed):
 *   logits_F1 [4], logits_F5 [3]                       -> [post]
 *   logits_<claim fact> [3, K] for F2 F3 F6a F7 F8 F9 F10 -> [claims] (one row per claim slot, slots in reading order)
 *   ptr_logits [3, 1 + T]                               -> [pointer] (index 0 = "no main claim sentence", 1 + t = token t;
 *                                                          the model sets non-marker tokens to −1e4)
 *   count_logits [3]                                    -> [count] (claim count 1 / 2 / 3)
 *   f10_ptr_logits [3, 1 + T] (optional)                -> [f10Pointer] (STUDENT-05 F10 sentence pointer, student-manifest-2 minor 1:
 *                                                          per claim slot, the claim's incidental level-5 sentence; index 0 and
 *                                                          non-marker tokens −1e4); null for a student without it
 * F6 is not predicted (the law resolves the level from the F6a impact, as for STUDENT-02 / FT-05). Pure Kotlin.
 */
class StudentModelOutput(
    val post: Map<String, FloatArray>,
    val claims: Map<String, List<FloatArray>>,
    val pointer: List<FloatArray>,
    val count: FloatArray,
    val f10Pointer: List<FloatArray>? = null,
) {
    override fun toString(): String = "StudentModelOutput(post=${post.keys}, claims=${claims.keys}, slots=${pointer.size}, count=${count.size}, f10=${f10Pointer?.size})"
}

/** Runs the student on one encoded item (ONNX Runtime on the phone; FakeStudentModel (src/debug, never in release) for debug and tests). */
interface StudentModel {
    /** Model id for records (fits the contract's model id pattern). */
    val id: String
    /** True for a stand-in that does not read the text (results must be labelled as fake wherever they show). */
    val fake: Boolean
    fun run(item: EncodedPost): StudentModelOutput
}

/** Encodes the student's sentence list (MmBertEncoder::encode for the real model; FakeStudentModel.encode (src/debug) for the fake). */
fun interface SentenceEncoder {
    fun encode(sentences: List<String>): EncodedPost
}

/**
 * The head layout and post-processing of a multi-claim student: the classes of each head in output order, temperatures and
 * additive biases (the r0p reading's −log w / T: softmax(z / T + bias)), the claim count classes, the doubt
 * rule and the optional per-language F6a thresholds. A real student's spec comes from its student-manifest-2
 * ([StudentManifest2.spec]); [fromLawPack] (identity post-processing on the law pack's tables) serves the FAKE student and tests.
 * [requirePairsWith] refuses a law pack whose option tables differ.
 */
class MultiClaimSpec(
    val postHeads: List<Head>,
    val claimHeads: List<Head>,
    val maxClaims: Int = MAX_CLAIMS,
    val countClasses: List<Int> = listOf(1, 2, 3),
    val countTemperature: Double = 1.0,
    val countBias: DoubleArray = DoubleArray(countClasses.size),
    /** The doubt rule (manifest `doubt`); null = no doubt layer (plain decide). */
    val doubt: Doubt? = Doubt(),
    /** Per language ("zh" / "en") F6a thresholds; empty = plain argmax. See [F6aThresholds]. */
    val f6aThresholds: Map<String, F6aThresholds> = emptyMap(),
    /** The facts schema and law the student was trained on. */
    val trainedFactsSchema: String = "facts-schema.v2.9.4",
    /** The F10 sentence pointer rule (manifest `f10_pointer`); null = the student has no F10 pointer. See [F10Rule]. */
    val f10: F10Rule? = null,
    /** The trace-vs-nudge line trace-1 (manifest `app.trace_threshold`); null = absent (older kits: the reading without it). See [TraceRule]. */
    val trace: TraceRule? = null,
    /** Segmented judging seg-1 of long units (manifest `app.segmentation`); null = absent (older kits: whole units only).
     *  Read from layer 1's spec by the analyzer. See [Segmentation]. */
    val segmentation: Segmentation? = null,
    /** Per-class F6a tau4 f6a-class-1 (manifest `app.f6a_class_thresholds`); null = absent (older kits: as before).
     *  See [F6aClassRule]. */
    val f6aClass: F6aClassRule? = null,
) {
    class Head(val fact: String, val classes: List<String>, val temperature: Double = 1.0, val bias: DoubleArray = DoubleArray(classes.size)) {
        init { require(classes.isNotEmpty() && bias.size == classes.size && temperature > 0) { "head $fact" } }
    }

    /**
     * STUDENT-02/03 doubt rule applied per claim: a head is near the edge when its top probability
     * ≤ [choiceTopMax]; near-edge facts count as unsure only when the runner-up changes the verdict class
     * ([needsVerdictChange]: the claim's own verdict for claim heads, the post's for post heads); [neverUnsure] never
     * (F5: G2.13 add. 3 does not resolve the scam check).
     *
     * doubt-cut-1 (chosen per language on the dev set; manifest `app.doubt.choice_top_max_by_lang`): [byLang] holds the
     * per-language cut-off ("zh" / "en", the key of
     * [MultiClaimDecoder.langKey]); a null value = off (no head is ever near the edge, the plain decide() reading). A language
     * missing from [byLang] (and every language of an older kit) uses [choiceTopMax] (0.65).
     */
    class Doubt(
        val choiceTopMax: Double = 0.65, val needsVerdictChange: Boolean = true, val neverUnsure: List<String> = listOf("F5"),
        val byLang: Map<String, Double?> = emptyMap(),
    ) {
        init {
            for ((lang, c) in byLang) require(c == null || (c > 0.0 && c < 1.0)) { "doubt cut-off $lang = $c not in (0, 1)" }
        }

        /** The cut-off for a language key ("zh" / "en"); null = off (nothing is unsure). */
        fun cutoff(langKey: String): Double? = if (byLang.containsKey(langKey)) byLang[langKey] else choiceTopMax

        companion object {
            const val RULE = "doubt-cut-1"
        }
    }

    /**
     * The per-language F6a thresholds chosen on the dev set ({t4, t5} per language); null = "argmax" (no threshold at that
     * step). The rule is the scoring script's `f6aWithThresholds`, ported in
     * [MultiClaimDecoder.f6aWithThresholds]. Order on the phone: the thresholds pick
     * the hard F6a first (that is what the dev scoring measured), then the doubt rule looks at that pick; see MultiClaimDecoder.
     */
    class F6aThresholds(val tau4: Double?, val tau5: Double?)

    /**
     * f6a-class-1, the per-class F6a tau4 (chosen per language and class on the dev sets; manifest
     * `app.f6a_class_thresholds`). [t4Class] maps a language key
     * ("zh" / "en", the key of [MultiClaimDecoder.langKey]) to {F6a value: tau}. Per claim, AFTER the language [F6aThresholds] have
     * decoded F6a = v: when v has a tau for the item's language and the claim's p4 < tau (p4 as the language rule's), F6a becomes the
     * most probable value below level 4 (the language rule's demotion); otherwise unchanged. It only demotes. A language or value
     * missing = no class threshold. Ported in [MultiClaimDecoder.f6aClassDemote]; order: after the F6a thresholds, before trace-1.
     */
    class F6aClassRule(val t4Class: Map<String, Map<String, Double>>) {
        init {
            for ((lang, m) in t4Class) for ((v, t) in m) require(t.isFinite() && t > 0.0 && t < 1.0) { "f6a class tau4 $lang.$v = $t not in (0, 1)" }
        }

        /** The class tau of value [v] in language key [langKey]; null = none. */
        fun tau(langKey: String, v: String): Double? = t4Class[langKey]?.get(v)

        companion object {
            const val RULE = "f6a-class-1"
        }
    }

    /**
     * The F10 sentence pointer's threshold (preregistered: the smallest threshold whose held-out post precision is ≥ 0.95 with a
     * one-sided 95% lower bound ≥ 0.90): the incidental
     * level-5 sentence is placed only when the slot's top F10 probability ≥ [threshold]; null = the pointer is disabled (no
     * threshold met the rule), so the sentence is never placed.
     */
    class F10Rule(val threshold: Double?) {
        init { require(threshold == null || (threshold > 0.0 && threshold < 1.0)) { "f10 threshold $threshold" } }
    }

    /**
     * trace-1, the "needs trace (可以去查一下) vs nudge (提醒)" confidence line (chosen per language on the dev set;
     * manifest `app.trace_threshold`). For a
     * claim whose F6a (after the F6a thresholds) has level 4 or 5, each of F2 / F7 / F8 whose decoded value is one of the
     * [triggers] at that level (the values with which law-program-1.18 v3.33 turns the claim's nudge into needs_trace) is kept only
     * when the summed probability of those trigger values p_T ≥ the language's [tau]; otherwise it becomes the most probable
     * non-trigger value of that fact. A language with tau null (or absent) is off: nothing changes. Ported in
     * [MultiClaimDecoder.traceValue]; order: after the F6a thresholds, before the doubt rule.
     */
    class TraceRule(val tau: Map<String, Double?>, val triggers: Map<Int, Map<String, Set<String>>>) {
        init {
            for ((lang, t) in tau) require(t == null || (t > 0.0 && t < 1.0)) { "trace tau $lang = $t not in (0, 1)" }
            require(triggers.keys == setOf(4, 5)) { "trace triggers for levels ${triggers.keys} (want 4 and 5)" }
            for ((l, m) in triggers) require(m.keys.all { it in FACTS } && m.values.all { it.isNotEmpty() }) { "trace triggers level $l: ${m.keys}" }
        }

        /** The trigger values per fact at a claim level; null below 4 (no nudge either way). */
        fun at(level: Int): Map<String, Set<String>>? = if (level >= 5) triggers[5] else if (level == 4) triggers[4] else null

        companion object {
            const val RULE = "trace-1"
            val FACTS = listOf("F2", "F7", "F8")
        }
    }

    val postFacts: List<String> get() = postHeads.map { it.fact }
    val claimFacts: List<String> get() = claimHeads.map { it.fact }

    init {
        require(postFacts == POST_FACTS) { "post heads $postFacts != $POST_FACTS" }
        require(claimFacts == CLAIM_FACTS) { "claim heads $claimFacts != $CLAIM_FACTS" }
        require(maxClaims == MAX_CLAIMS && countClasses == listOf(1, 2, 3) && countBias.size == countClasses.size && countTemperature > 0)
        trace?.triggers?.forEach { (l, m) -> m.forEach { (f, vs) ->
            val classes = claimHeads.first { it.fact == f }.classes
            require(classes.containsAll(vs)) { "trace triggers level $l $f: ${vs - classes.toSet()} not in the head's classes" }
        } }
        f6aClass?.t4Class?.forEach { (lang, m) ->
            val classes = claimHeads.first { it.fact == "F6a" }.classes
            require(classes.containsAll(m.keys)) { "f6a class tau4 $lang: ${m.keys - classes.toSet()} not in the F6a head's classes" }
        }
    }

    fun requirePairsWith(pack: LawPack) {
        require(pack.schema == trainedFactsSchema) { "student trained on $trainedFactsSchema, law pack ${pack.mode} reads ${pack.schema}: refusing to pair them" }
        for (h in postHeads + claimHeads) {
            val table = pack.options[h.fact]?.keys?.toList()
            require(table == h.classes) { "head ${h.fact}: classes ${h.classes} != law pack table $table" }
        }
    }

    companion object {
        /** export.mjs: POST_FACTS, CLAIM_FACTS (the 7 heads shared over the slots), MAX_CLAIMS. */
        val POST_FACTS = listOf("F1", "F5")
        val CLAIM_FACTS = listOf("F2", "F3", "F6a", "F7", "F8", "F9", "F10")
        const val MAX_CLAIMS = 3

        /** Identity post-processing on the law pack's option tables (the guide's order, = the export's heads.json). */
        fun fromLawPack(
            pack: LawPack, doubt: Doubt? = Doubt(), f6aThresholds: Map<String, F6aThresholds> = emptyMap(), trace: TraceRule? = null,
            segmentation: Segmentation? = null, f6aClass: F6aClassRule? = null,
        ): MultiClaimSpec {
            fun head(f: String) = Head(f, pack.options[f]?.keys?.toList() ?: error("law pack has no table for $f"))
            return MultiClaimSpec(POST_FACTS.map(::head), CLAIM_FACTS.map(::head), doubt = doubt, f6aThresholds = f6aThresholds, trainedFactsSchema = pack.schema, trace = trace,
                segmentation = segmentation, f6aClass = f6aClass)
        }
    }
}

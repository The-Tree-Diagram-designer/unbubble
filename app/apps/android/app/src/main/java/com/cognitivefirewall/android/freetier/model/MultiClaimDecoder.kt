package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.core.contracts.IncidentalSentence
import com.cognitivefirewall.android.freetier.law.Facts
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.law.Lv
import com.cognitivefirewall.android.freetier.text.EncodedPost
import kotlin.math.exp

/**
 * From a multi-claim student's raw outputs ([StudentModelOutput]) to the law program's claims-form input and verdict (law v3.33,
 * law-program-1.18, MULTI-1 = G2.1 第 4 追加款第三项: each main claim judged on its own). Inference rule:
 *  1. claim count n = the count head's argmax (1 / 2 / 3); the first n slots are the claims (slots follow reading order);
 *  2. each head: softmax(z / T + bias), argmax (F6a: the per-language thresholds when the spec has them, exactly as
 *     the scoring script's f6aWithThresholds, see [f6aWithThresholds]); F6 is not predicted;
 *  2a. with f6a-class-1 (spec.f6aClass, manifest app.f6a_class_thresholds): when the decoded F6a value has a class
 *     tau4 for the item's language and the claim's p4 is below it, F6a becomes the most probable value below level 4
 *     ([f6aClassDemote]; only demotes); trace-1 below then looks at that value;
 *  2b. with trace-1 (spec.trace, manifest app.trace_threshold): on a claim whose F6a level is 4 or 5, a decoded
 *     F2 / F7 / F8 trigger value whose group probability is below the language's tau becomes the best non-trigger value
 *     ([traceValue]); the doubt rule below then looks at that value;
 *  3. each slot's F4 = the pointer's argmax over [none, token 0 … T−1]: "none" (no main claim sentence), a sentence marker
 *     (sentence j of the input, starts[j]), or anything else = [Flag.POINTER_OUT_OF_RANGE] (a non-marker token or a pointer
 *     row of the wrong length: the claim is still judged, its sentence is unknown);
 *  4. two slots on the same sentence are kept and only counted ([Flag.DUPLICATE_POINTER]);
 *  4b. with the F10 sentence pointer (spec.f10, student-manifest-2 minor 1): each slot's incidental level-5 sentence = the F10
 *     pointer's argmax over the sentence markers, LOCATED only when its probability (softmax over the markers) ≥ the kit's
 *     threshold and it is not the claim's own F4 sentence; otherwise NOT_LOCATED (also when the threshold is null = disabled, or the
 *     row has the wrong length); a student without the pointer gives NO_POINTER ([IncidentalPointer]);
 *  5. the doubt rule per claim ([MultiClaimSpec.Doubt]) -> decideUnsure (G2.13 追加款第三项), plus decide() without doubt; the
 *     cut-off is the item language's (doubt-cut-1: manifest app.doubt.choice_top_max_by_lang; null = off, nothing is
 *     unsure; a language not in the map and older kits: choice_top_max 0.65).
 * Slots "all3" ([decode] allSlots, seg-1 segmented judging, [Segmentation]): instead of step 1 every slot present (up
 * to 3) is a claim, in slot order; a slot whose F4 (step 3: "none", a sentence key; an unknown pointer never repeats) repeats an
 * earlier kept slot's is dropped and counted as [Flag.DUPLICATE_POINTER] (as the training-side segmentation does for 'all3');
 * steps 2-5 unchanged.
 * Edge rules: more claims counted than slots present -> the slots present ([Flag.COUNT_EXCEEDS_SLOTS]; judging fewer claims can
 * only lose a reminder, never make one); no slot at all (or a head's logits of the wrong size) -> no verdict ([Decoded.error]),
 * a quiet failure like any model failure. The program never guesses a fact. Pure Kotlin (no Android types), no text kept.
 */
class MultiClaimDecoder(val spec: MultiClaimSpec, val law: LawProgram118) {
    init {
        spec.requirePairsWith(law.pack)
        spec.f6aClass?.t4Class?.forEach { (lang, m) -> for (v in m.keys) require(levelOfImpact(v) >= 4) { "f6a class tau4 $lang.$v: the value is below level 4 (f6a-class-1 classes are level 4 / 5 values)" } }
    }

    /** Decode anomalies (counters; never text). */
    enum class Flag { COUNT_EXCEEDS_SLOTS, POINTER_OUT_OF_RANGE, DUPLICATE_POINTER, NO_CLAIM_SENTENCE }

    class Reading(val fact: String, val value: String, val top: Double, val runnerUp: String?, val runnerUpP: Double?, val probs: DoubleArray)

    /**
     * One claim slot. [sentence]: index into the item's sentence list (0 = headline slot), [NONE] = the model points at no
     * sentence, null = unknown (pointer out of range). [facts]: the claim's facts in the law's claims form (F4 = its key, absent
     * when unknown).
     */
    class DecodedClaim(
        val slot: Int, val facts: Facts, val readings: List<Reading>, val sentence: Int?, val pointerP: Double, val flags: Set<Flag>,
        val incidental: IncidentalPointer = IncidentalPointer.NO_POINTER,
    )

    /**
     * Where the slot's F10 sentence pointer points: [sentence] = its top sentence (index into the item's sentence list; null when the
     * row was unusable or the student has no pointer), [p] = that sentence's probability among the markers, [state] = whether it may
     * be shown (LOCATED only at p ≥ the kit's threshold). Text-free.
     */
    class IncidentalPointer(val state: IncidentalSentence, val sentence: Int?, val p: Double) {
        /** The sentence to show, or null when it must stay unlocated. */
        val located: Int? get() = sentence?.takeIf { state == IncidentalSentence.LOCATED }

        override fun toString(): String = "IncidentalPointer($state, sentence=$sentence, p=$p)"

        companion object {
            val NO_POINTER = IncidentalPointer(IncidentalSentence.NO_POINTER, null, 0.0)
        }
    }

    class Decoded(
        val postFacts: Facts, val postReadings: List<Reading>, val claims: List<DecodedClaim>, val countPredicted: Int, val countP: Double,
        val flags: Set<Flag>, val error: String?,
        /** The language key the item was decoded with ([langKey]): the doubt cut-off of [judge] is this language's. */
        val langKey: String = MultiClaimDecoder.langKey(null),
    )

    /** The law's answer for a decoded item. [unsure] null = no verdict ([error]). */
    class Judged(
        val decoded: Decoded, val decision: LawProgram118.Decision?, val unsure: LawProgram118.UnsureDecision?,
        val unsureTop: List<String>, val unsureClaims: List<List<String>>, val error: String?,
    ) {
        val verdict: String? get() = unsure?.verdict
        val verdictDoubtOff: String? get() = decision?.verdict
    }

    fun probabilities(head: MultiClaimSpec.Head, logits: FloatArray): DoubleArray {
        require(logits.size == head.classes.size) { "${head.fact}: ${logits.size} logits for ${head.classes.size} classes" }
        return softmax(DoubleArray(logits.size) { logits[it].toDouble() / head.temperature + head.bias[it] })
    }

    /** [lang]: "zh" / "en" (the F6a thresholds are per language); [item]: the encoded input the model ran on; [allSlots]: slots
     *  "all3" (segmented judging) instead of the count head. */
    fun decode(out: StudentModelOutput, item: EncodedPost, lang: String?, allSlots: Boolean = false): Decoded {
        val fail = { why: String -> Decoded(Facts(), emptyList(), emptyList(), 0, 0.0, emptySet(), why, langKey(lang)) }
        if (out.count.size != spec.countClasses.size) return fail("count head: ${out.count.size} logits for ${spec.countClasses.size} classes")
        val countProbs = softmax(DoubleArray(out.count.size) { out.count[it].toDouble() / spec.countTemperature + spec.countBias[it] })
        val ci = argmax(countProbs, -1)
        val predicted = spec.countClasses[ci]
        val postReadings = try {
            spec.postHeads.map { h -> reading(h, probabilities(h, out.post[h.fact] ?: return fail("no logits for ${h.fact}")), lang) }
        } catch (e: IllegalArgumentException) { return fail(e.message ?: "post head") }
        val slots = (spec.claimHeads.map { out.claims[it.fact]?.size ?: 0 } + out.pointer.size).min().coerceAtMost(spec.maxClaims)
        if (slots <= 0) return fail("no claim slots in the model output")
        val flags = LinkedHashSet<Flag>()
        val n = if (allSlots) slots else if (predicted > slots) { flags.add(Flag.COUNT_EXCEEDS_SLOTS); slots } else predicted
        val claims = ArrayList<DecodedClaim>(n)
        val markers = HashMap<Int, Int>().apply { item.starts.forEachIndexed { j, t -> put(t, j) } }
        val keys = HashSet<String>()
        for (s in 0 until n) {
            val (sentence, p, f) = pointer(out.pointer[s], item, markers)
            if (allSlots) {
                val key = when { sentence == NONE -> "none"; sentence != null -> keyOf(sentence); else -> null }
                if (key != null && !keys.add(key)) { flags.add(Flag.DUPLICATE_POINTER); continue }
            }
            val readings = try {
                traced(spec.claimHeads.map { h -> reading(h, probabilities(h, out.claims[h.fact]!![s]), lang) }, lang)
            } catch (e: IllegalArgumentException) { return fail("slot $s: ${e.message}") }
            val facts = Facts()
            for (r in readings) facts[r.fact] = r.value
            when {
                sentence == NONE -> facts["F4"] = "none"
                sentence != null -> facts["F4"] = keyOf(sentence)
            }
            claims.add(DecodedClaim(s, facts, readings, sentence, p, f, incidentalPointer(out.f10Pointer?.getOrNull(s), item, sentence)))
            flags.addAll(f)
        }
        val pointed = claims.mapNotNull { it.sentence?.takeIf { j -> j >= 0 } }
        if (pointed.size != pointed.toSet().size) flags.add(Flag.DUPLICATE_POINTER)
        val postFacts = Facts().apply { for (r in postReadings) put(r.fact, r.value) }
        return Decoded(postFacts, postReadings, claims, predicted, countProbs[ci], flags, null, langKey(lang))
    }

    /** Runs the law program on a decoded item: decide() and decideUnsure() with the doubt rule per claim. */
    fun judge(d: Decoded): Judged {
        if (d.error != null) return Judged(d, null, null, emptyList(), emptyList(), d.error)
        val post = LawProgram118.Post.ofClaims(d.postFacts, d.claims.map { it.facts })
        val base = try { law.decide(post) } catch (e: RuntimeException) {
            return Judged(d, null, null, emptyList(), emptyList(), e.message ?: e.toString())
        }
        val top = ArrayList<String>()
        val per = d.claims.map { ArrayList<String>() }
        val doubt = spec.doubt
        val cut = doubt?.cutoff(d.langKey)                 // null = off for this language (doubt-cut-1): nothing is unsure
        if (doubt != null && cut != null) {
            for (r in d.postReadings) {
                if (r.fact in doubt.neverUnsure || r.top > cut + 1e-9 || r.runnerUp == null) continue
                if (!doubt.needsVerdictChange) { top.add(r.fact); continue }
                val alt = verdictOrNull { law.decide(LawProgram118.Post.ofClaims(Facts(d.postFacts).apply { put(r.fact, r.runnerUp) }, d.claims.map { it.facts })) }
                if (alt != null && FactDecoder.cls(alt) != FactDecoder.cls(base.verdict)) top.add(r.fact)
            }
            d.claims.forEachIndexed { i, c ->
                val own = verdictOrNull { law.decide(LawProgram118.Post.flat(law.claimFacts(post, i))) }
                for (r in c.readings) {
                    if (r.fact in doubt.neverUnsure || r.top > cut + 1e-9 || r.runnerUp == null) continue
                    if (!doubt.needsVerdictChange) { per[i].add(r.fact); continue }
                    val altClaims = d.claims.mapIndexed { k, x -> if (k == i) Facts(x.facts).apply { put(r.fact, r.runnerUp) } else x.facts }
                    val alt = verdictOrNull { law.decide(LawProgram118.Post.flat(law.claimFacts(LawProgram118.Post.ofClaims(d.postFacts, altClaims), i))) }
                    if (alt != null && own != null && FactDecoder.cls(alt) != FactDecoder.cls(own)) per[i].add(r.fact)
                }
            }
        }
        val any = per.any { it.isNotEmpty() }
        val unsure = LawProgram118.Unsure(keys = top + (if (any) listOf("claims") else emptyList()), hasClaims = any, claims = if (any) per.map { it.ifEmpty { null } } else null)
        val u = try { law.decideUnsure(post, unsure) } catch (e: RuntimeException) {
            return Judged(d, base, null, top, per, e.message ?: e.toString())
        }
        return Judged(d, base, u, top, per, null)
    }

    private inline fun verdictOrNull(f: () -> LawProgram118.Decision): String? = try { f().verdict } catch (e: RuntimeException) { null }

    private fun reading(h: MultiClaimSpec.Head, p: DoubleArray, lang: String?): Reading {
        val th = if (h.fact == "F6a") spec.f6aThresholds[langKey(lang)] else null
        val lang1 = if (th != null) f6aWithThresholds(h, p, th) else argmax(p, -1)
        val classTau = if (h.fact == "F6a") spec.f6aClass?.tau(langKey(lang), h.classes[lang1]) else null
        val top = if (classTau != null) f6aClassDemote(h, p, lang1, classTau) else lang1
        val second = if (p.size > 1) argmax(p, top) else -1
        return Reading(h.fact, h.classes[top], p[top], if (second >= 0) h.classes[second] else null, if (second >= 0) p[second] else null, p)
    }

    /**
     * Exact port of the scoring script's `f6aWithThresholds(probs, hard, values, levelOf, t4, t5)`, the rule the dev thresholds
     * were chosen with:
     *   both "argmax" -> hard (the head's argmax); lv(v) = levelOf(v) ?? 0;
     *   p4 = sum of p over options with lv >= 4, p5 = the same for lv >= 5;
     *   gate = t4 argmax ? lv(hard) >= 4 : p4 >= t4;  no gate -> t4 argmax ? hard : the most probable option with lv < 4;
     *   t5 argmax -> lv(hard) >= 4 ? hard : the most probable option with lv >= 4;
     *   five = p4 > 0 && p5 / p4 >= t5 -> the most probable option with (five ? lv >= 5 : lv == 4), else with lv >= 4.
     * `probs` there are the label row's calibrated probabilities as the label rows store them (rounded to 4 decimals,
     * options below 5e-5 dropped unless it is the argmax), so they are rounded the same way here ([labelRowProbs]); the most
     * probable option is the FIRST maximum in option order (argmaxOf's strict >). levelOf = law-program impactLevel(v, v3.33):
     * the level shared by all the impact's items, else undefined (-> 0), never the lowest item level.
     */
    internal fun f6aWithThresholds(h: MultiClaimSpec.Head, p: DoubleArray, th: MultiClaimSpec.F6aThresholds): Int {
        val hard = argmax(p, -1)
        val t4 = th.tau4; val t5 = th.tau5
        if (t4 == null && t5 == null) return hard
        val q = labelRowProbs(p, hard)
        val lv = IntArray(h.classes.size) { levelOfImpact(h.classes[it]) }
        fun best(keep: (Int) -> Boolean): Int? { var b: Int? = null; var bp = -1.0; for (i in q.indices) if (keep(i) && q[i] > bp) { bp = q[i]; b = i }; return b }
        var p4 = 0.0; var p5 = 0.0
        for (i in q.indices) { if (lv[i] >= 4) p4 += q[i]; if (lv[i] >= 5) p5 += q[i] }
        val gate = if (t4 == null) lv[hard] >= 4 else p4 >= t4
        if (!gate) return if (t4 == null) hard else best { lv[it] < 4 } ?: hard
        if (t5 == null) return if (lv[hard] >= 4) hard else best { lv[it] >= 4 } ?: hard
        val five = p4 > 0 && p5 / p4 >= t5
        return best { if (five) lv[it] >= 5 else lv[it] == 4 } ?: best { lv[it] >= 4 } ?: hard
    }

    /**
     * f6a-class-1 on the
     * F6a value [v] the language rule decoded, with its class tau [tau]: p4 = the label-row probabilities ([labelRowProbs], hard =
     * the head's argmax, exactly as [f6aWithThresholds]) summed in option order over the values of level >= 4; p4 >= tau -> v;
     * otherwise the most probable value of level < 4 (FIRST maximum, strict >), or v when there is none. Never raises a level.
     */
    internal fun f6aClassDemote(h: MultiClaimSpec.Head, p: DoubleArray, v: Int, tau: Double): Int {
        val q = labelRowProbs(p, argmax(p, -1))
        val lv = IntArray(h.classes.size) { levelOfImpact(h.classes[it]) }
        var p4 = 0.0
        for (i in q.indices) if (lv[i] >= 4) p4 += q[i]
        if (p4 >= tau) return v
        var b = -1; var bp = -1.0
        for (i in q.indices) if (lv[i] < 4 && q[i] > bp) { bp = q[i]; b = i }
        return if (b >= 0) b else v
    }

    /** trace-1 on one claim's readings (after the F6a thresholds): unchanged when the spec has no rule or the language is off. */
    internal fun traced(readings: List<Reading>, lang: String?): List<Reading> {
        val rule = spec.trace ?: return readings
        val tau = rule.tau[langKey(lang)] ?: return readings
        val f6a = readings.firstOrNull { it.fact == "F6a" } ?: return readings
        val trig = rule.at(levelOfImpact(f6a.value)) ?: return readings
        return readings.map { r ->
            val t = trig[r.fact] ?: return@map r
            if (r.value !in t) return@map r
            val h = spec.claimHeads.first { it.fact == r.fact }
            val v = traceValue(h, r.probs, t, tau)
            if (h.classes[v] == r.value) r else {
                val second = if (r.probs.size > 1) argmax(r.probs, v) else -1
                Reading(r.fact, h.classes[v], r.probs[v], if (second >= 0) h.classes[second] else null, if (second >= 0) r.probs[second] else null, r.probs)
            }
        }
    }

    /**
     * Exact port of the training-side `traceValue(probs, hard, options, trig, tau)`: hard =
     * the head's argmax; not a trigger value -> hard; p_T = the sum of the label-row probabilities ([labelRowProbs]) of the trigger
     * values in option order; p_T ≥ tau -> hard; otherwise the most probable non-trigger option (FIRST maximum, strict >).
     */
    internal fun traceValue(h: MultiClaimSpec.Head, p: DoubleArray, trig: Set<String>, tau: Double): Int {
        val hard = argmax(p, -1)
        if (h.classes[hard] !in trig) return hard
        val q = labelRowProbs(p, hard)
        var pT = 0.0
        for (i in q.indices) if (h.classes[i] in trig) pT += q[i]
        if (pT >= tau) return hard
        var b = -1; var bp = -1.0
        for (i in q.indices) if (h.classes[i] !in trig && q[i] > bp) { bp = q[i]; b = i }
        return if (b >= 0) b else hard
    }

    /** law-program impactLevel(v, mode) ?? 0 (ft05-score.mjs `lv`): the level all the impact's items share, else 0. */
    internal fun levelOfImpact(v: String): Int = (law.impactLevel(v) as? Lv.Of)?.n ?: 0

    /**
     * The F10 pointer row of one slot -> [IncidentalPointer]. [own] = the claim's own F4 sentence (F10 names ANOTHER sentence: a
     * pointer on it stays unlocated). No rule in the spec or no row -> NO_POINTER.
     */
    internal fun incidentalPointer(row: FloatArray?, item: EncodedPost, own: Int?): IncidentalPointer {
        val rule = spec.f10 ?: return IncidentalPointer.NO_POINTER
        if (row == null) return IncidentalPointer.NO_POINTER
        val usable = item.starts.indices.filter { 1 + item.starts[it] < row.size }
        if (row.size != 1 + item.ids.size || usable.isEmpty()) return IncidentalPointer(IncidentalSentence.NOT_LOCATED, null, 0.0)
        val probs = softmax(DoubleArray(usable.size) { row[1 + item.starts[usable[it]]].toDouble() })
        var b = 0
        for (i in probs.indices) if (probs[i] > probs[b]) b = i // ties: the earlier sentence
        val j = usable[b]; val p = probs[b]
        val t = rule.threshold
        val ok = t != null && p >= t && j != own
        return IncidentalPointer(if (ok) IncidentalSentence.LOCATED else IncidentalSentence.NOT_LOCATED, j, p)
    }

    /** The pointer row of one slot -> (sentence index | [NONE] | null = out of range, its probability among the candidates, flags). */
    private fun pointer(row: FloatArray, item: EncodedPost, markers: Map<Int, Int>): Triple<Int?, Double, Set<Flag>> {
        var bi = 0
        for (i in row.indices) if (row[i] > row[bi]) bi = i // ties: the earlier index (none first), as the reference's stable sort
        val usable = item.starts.filter { 1 + it < row.size }
        val cand = DoubleArray(usable.size + 1) { if (it == 0) row[0].toDouble() else row[1 + usable[it - 1]].toDouble() }
        val probs = if (row.isEmpty()) doubleArrayOf(1.0) else softmax(cand)
        val shapeOk = row.size == 1 + item.ids.size
        if (row.isEmpty()) return Triple(null, 0.0, setOf(Flag.POINTER_OUT_OF_RANGE))
        if (bi == 0) return Triple(NONE, probs[0], if (shapeOk) setOf(Flag.NO_CLAIM_SENTENCE) else setOf(Flag.NO_CLAIM_SENTENCE, Flag.POINTER_OUT_OF_RANGE))
        val j = markers[bi - 1]
        if (j == null || !shapeOk) return Triple(null, 0.0, setOf(Flag.POINTER_OUT_OF_RANGE))
        return Triple(j, probs[1 + usable.indexOf(item.starts[j])], emptySet())
    }

    companion object {
        /** [DecodedClaim.sentence] value for "no main claim sentence". */
        const val NONE: Int = -1

        /** The F4 sentence key of sentence j (h00 / sNN / none): the headline slot "h00", body sentence j
         *  "s" + two digits of j. The law program records F4 and never reads its value for a verdict. */
        fun keyOf(j: Int): String = if (j == 0) "h00" else "s" + j.toString().padStart(2, '0')

        /** s05_rows.label_row `probs`: round(p, 4) for every option with p >= 5e-5 or the argmax, others absent (0). */
        fun labelRowProbs(p: DoubleArray, hard: Int): DoubleArray = DoubleArray(p.size) { i ->
            if (p[i] >= 5e-5 || i == hard) Math.round(p[i] * 1e4) / 1e4 else 0.0
        }

        fun langKey(lang: String?): String = if (lang?.lowercase()?.startsWith("zh") == true) "zh" else "en"

        fun softmax(z: DoubleArray): DoubleArray {
            if (z.isEmpty()) return z
            val m = z.max(); var sum = 0.0
            val e = DoubleArray(z.size) { exp(z[it] - m).also { v -> sum += v } }
            for (i in e.indices) e[i] /= sum
            return e
        }

        fun argmax(p: DoubleArray, skip: Int): Int = FactDecoder.argmax(p, skip)
    }
}

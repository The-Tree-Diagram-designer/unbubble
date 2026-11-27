package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.freetier.law.Facts
import com.cognitivefirewall.android.freetier.law.LawEngine
import kotlin.math.abs
import kotlin.math.exp

/**
 * From the student's raw outputs to a verdict (free tier): per-head probabilities (temperature, additive biases), the argmax
 * facts (F6 is not predicted: the impact F6a decides the level, or its lowest level), the F4 main-claim pointer, the doubt
 * rule of the manifest, then the law program: decide() and, for the near-edge facts whose runner-up changes the verdict
 * class, decideUnsure() (G2.13 追加款第三项 for a single answerer). Same rule as the STUDENT-02/03 pre-registrations
 * (the evaluation's verdictOf). Pure Kotlin (no Android types).
 */
class FactDecoder(private val manifest: StudentManifest, private val law: LawEngine) {
    init { manifest.requirePairsWith(law.pack) } // a model only pairs with a law pack that reads the guide it was trained on

    /** Raw outputs of one item: logits per fact (head order of the manifest) and the pointer logits [none, token 0..T-1]. */
    class RawOutput(val logits: Map<String, FloatArray>, val pointerLogits: FloatArray)

    class FactReading(val fact: String, val value: String, val top: Double, val runnerUp: String?, val runnerUpP: Double?, val probs: DoubleArray)

    /** The verdict of one item (a post or one pre-split piece). [verdict] null = the program refused the facts ([error]). */
    class ItemVerdict(
        val verdict: String?, val verdictDoubtOff: String?, val decision: LawEngine.Judgment?, val unsureDecision: LawEngine.Judgment?,
        val facts: Facts, val readings: List<FactReading>, val nearEdge: List<String>, val unsure: List<String>,
        /** F4: index j into sentencesOf(item) (0 = headline slot), or -1 = no main claim sentence; with its probability. */
        val mainClaimSentence: Int, val mainClaimP: Double, val error: String?,
    )

    fun probabilities(head: StudentManifest.Head, logits: FloatArray): DoubleArray {
        require(logits.size == head.classes.size) { "${head.fact}: ${logits.size} logits for ${head.classes.size} classes" }
        val z = DoubleArray(logits.size) { logits[it].toDouble() / head.temperature + head.bias[it] }
        val m = z.max(); var sum = 0.0
        val e = DoubleArray(z.size) { exp(z[it] - m).also { v -> sum += v } }
        for (i in e.indices) e[i] /= sum
        return e
    }

    fun decode(raw: RawOutput, starts: IntArray): ItemVerdict {
        val probs = manifest.heads.associate { h -> h.fact to probabilities(h, raw.logits[h.fact] ?: error("no logits for ${h.fact}")) }
        // F4 pointer: softmax over [none, marker positions]
        val pl = raw.pointerLogits
        val m = pl.max().toDouble(); var sum = 0.0
        for (v in pl) sum += exp(v - m)
        val ptr = DoubleArray(starts.size + 1) { i -> exp((if (i == 0) pl[0] else pl[1 + starts[i - 1]]) - m) / sum }
        return decodeProbabilities(probs, ptr)
    }

    /** From calibrated per-head probabilities and the pointer probabilities [none, sentence 0, 1, …]. */
    fun decodeProbabilities(probs: Map<String, DoubleArray>, pointer: DoubleArray): ItemVerdict {
        val readings = manifest.heads.map { h ->
            val p = probs[h.fact] ?: error("no probabilities for ${h.fact}")
            val top = argmax(p, -1); val second = if (p.size > 1) argmax(p, top) else -1
            FactReading(h.fact, h.classes[top], p[top], if (second >= 0) h.classes[second] else null, if (second >= 0) p[second] else null, p)
        }
        val facts: Facts = LinkedHashMap<String, String?>().apply { for (r in readings) put(r.fact, r.value) }
        // ties go to the earlier candidate (none first), as the reference's stable sort
        var bi = 0
        for (i in pointer.indices) if (pointer[i] > pointer[bi]) bi = i
        val best = Pair(bi - 1, pointer[bi])

        val d = try { law.judge(facts) } catch (e: RuntimeException) {
            return ItemVerdict(null, null, null, null, facts, readings, emptyList(), emptyList(), best.first, best.second, e.message ?: e.toString())
        }
        val near = mutableListOf<String>(); val unsure = mutableListOf<String>()
        for ((h, r) in manifest.heads.zip(readings)) {
            if (h.fact in manifest.neverUnsure) continue
            val isNear = if (h.yesNoTheta != null && r.probs.size == 2) abs(r.probs[0] - h.yesNoTheta) <= manifest.yesNoBand + 1e-9 else r.top <= manifest.nearEdgeTopMax + 1e-9
            if (!isNear || r.runnerUp == null) continue
            near.add(h.fact)
            if (!manifest.unsureNeedsVerdictChange) { unsure.add(h.fact); continue }
            val alt = try { law.judge(LinkedHashMap(facts).apply { put(h.fact, r.runnerUp) }).verdict } catch (e: RuntimeException) { null }
            if (alt != null && cls(alt) != cls(d.verdict)) unsure.add(h.fact)
        }
        val u = law.judgeUnsure(facts, unsure)
        return ItemVerdict(u.verdict, d.verdict, d, u, facts, readings, near, unsure, best.first, best.second, null)
    }

    companion object {
        /** First index of the maximum, skipping [skip] (numpy argmax / the JS reduce: the first maximum wins). */
        fun argmax(p: DoubleArray, skip: Int): Int {
            var bi = -1
            for (i in p.indices) if (i != skip && (bi < 0 || p[i] > p[bi])) bi = i
            return bi
        }
        fun cls(v: String?): String = when (v) { "nudge" -> "N"; "needs_trace" -> "T"; "scam_warning" -> "S"; else -> "X" }
    }
}

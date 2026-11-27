package com.cognitivefirewall.android.freetier.law

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Kotlin port of the reference doubt layer over 3 runs (decideRuns, [VERSION]; G2.13 追加款第三项, G2.13 第 2 追加款
 * 第一、二项). A deciding judgment is UNSURE when the runs do not all give it the same
 * decisive class; the layer enumerates the branches the unsure judgments open and, when they disagree, resolves each unsure
 * judgment to the side the law gives it (tier 1), then direct nudge vs trace (tier 2). The facts are never rewritten; the
 * branch the law takes is returned next to them. Line-for-line with the reference (law-program-1.6), including its JS
 * semantics (JSON-text comparison of fact objects, `Math.min/max` over ranks with null as 0, `[a, b].join('/')`).
 *
 * On the phone the student gives one answer, not three runs; the app uses [LawProgram.decideUnsure] with near-edge facts.
 * This layer is ported so a future 3-sample student (or the server tier) decides exactly like the labeling line.
 */
class DoubtLayer(private val p: LawProgram) {

    class Doubted(val fact: String, val values: List<Any?>, val kind: String) {
        var side: String? = null; var sideCite: String? = null; var kept: List<String?>? = null
        fun toJson(): JsonObject = obj(
            "fact" to s(fact),
            "values" to JsonArray(values.map { v -> if (v is Pair<*, *>) JsonArray(listOf(sn(v.first as String?), sn(v.second as String?))) else sn(v as String?) }),
            "kind" to s(kind), "side" to side?.let { s(it) }, "side_cite" to sideCite?.let { s(it) }, "kept" to kept?.let { strs(it) },
        )
    }

    class Result(val version: String, val rule109: Boolean, val law: String) {
        var verdict: String? = null
        var decision: LawProgram.Decision? = null
        var factsResolved: Facts? = null
        var doubted: List<Doubted> = emptyList()
        var exceptionL5 = false
        var exceptionL5Sentence: Boolean? = null
        var l5Runs: Triple<Int, Int, Int>? = null
        var matters = false
        var classesAll: List<String?> = emptyList()
        var classesTier1: List<String?> = emptyList()
        var resolvedBy: String? = null
        var unstable: MutableList<String> = mutableListOf()
        var relabel: String? = null
        fun toJson(): JsonObject = obj(
            "version" to s(version), "rule_109" to b(rule109), "law" to s(law), "verdict" to sn(verdict),
            "decision" to (decision?.toJson() ?: JsonNull), "facts_resolved" to (factsResolved?.let { factsJson(it) } ?: JsonNull),
            "doubted" to JsonArray(doubted.map { it.toJson() }), "exception_l5" to b(exceptionL5), "matters" to b(matters),
            "classes_all" to strs(classesAll), "classes_tier1" to strs(classesTier1), "resolved_by" to sn(resolvedBy),
            "unstable" to strs(unstable),
            "l5_runs" to l5Runs?.let { (m, s1, nd) -> obj("main" to JsonPrimitive(m), "sentence" to JsonPrimitive(s1), "need" to JsonPrimitive(nd)) },
            "exception_l5_sentence" to exceptionL5Sentence?.let { b(it) },
            "relabel" to relabel?.let { s(it) },
        )
    }

    private class Branch(val facts: Facts, val d: LawProgram.Decision?, val cls: String?)

    private fun classOf(v: String?): String? = when (v) { "nudge" -> "N"; "needs_trace" -> "T"; "scam_warning" -> "S"; "no_nudge", "not_judged" -> "X"; else -> null }
    private fun stakesKey(f: Facts): Pair<String?, String?> = Pair(f["F6a"], f["F6"])
    private fun jsonText(f: Facts): String = factsJson(f).toString()
    /** JS default sort of the class list (String(x) order; null sorts as "null"). */
    private fun jsSort(xs: Collection<String?>): List<String?> = xs.sortedBy { it ?: "null" }
    /** Math.min / Math.max over ranks (null coerces to 0). */
    private fun jsNum(x: Int?): Int = x ?: 0

    fun decideRuns(runFacts: List<Facts?>, majority: Facts?, trace: String?, maxBranches: Double, rule109: Boolean, rules: LawProgram.Rules): Result {
        val s0 = if (rules.doubtingForward && rules.doubtingForwardDoubt) SUPPORT0_F2 + "doubting_forward" else SUPPORT0_F2
        val runs = runFacts.filterNotNull()
        if (runs.size < 3) throw IllegalArgumentException("doubt layer needs 3 valid runs, got ${runs.size} (an incomplete post)")
        val maj: Facts = LinkedHashMap(majority ?: emptyMap())
        val out = Result(if (!rule109) VERSION_10 else VERSION, rule109, p.mode)
        if (!truthy(maj["F5"])) { out.unstable = mutableListOf("F5"); out.resolvedBy = "F5 has no majority (the scam check is not resolved by the doubt layer, G2.13 add. 3)"; return out }

        // unsure judgments and their candidate values (insertion order = DOUBT_FACTS order)
        val cand = LinkedHashMap<String, List<Any?>>()
        for (f in LawProgram.DOUBT_FACTS) {
            if (f == "F6a") {
                val ranks = runs.map { p.stakesRank(it) }
                if (ranks.toSet().size > 1) cand["F6a"] = runs.map { stakesKey(it) }.distinct()
                continue
            }
            val vals = runs.map { it[f] }
            if (vals.any { it == null }) continue
            if (vals.map { p.projection(f, it) }.toSet().size > 1) cand[f] = vals.distinct()
        }
        val doubted = cand.keys.toList()
        val base: Facts = LinkedHashMap(maj)
        if (!truthy(base["F6a"]) && !truthy(base["F6"]) && cand["F6a"] != null) { val (a, bb) = cand["F6a"]!![0] as Pair<*, *>; base["F6a"] = a as String?; base["F6"] = bb as String? }
        for (f in doubted) if (f != "F6a" && !truthy(base[f])) base[f] = cand[f]!![0] as String?
        for (f in p.pack.required) if (!truthy(base[f])) out.unstable.add(f)
        if (out.unstable.isNotEmpty()) { out.resolvedBy = "a deciding fact has no value"; return out }

        fun order(f: String, xs: List<Any?>): List<Any?> {
            val m: Any? = if (f == "F6a") stakesKey(base) else base[f]
            return xs.sortedWith { a, c -> (if (a == m) -1 else 0) - (if (c == m) -1 else 0) }
        }
        fun branches(cands: LinkedHashMap<String, List<Any?>>): List<Branch> {
            val fs = cands.keys.toList(); val res = mutableListOf<Branch>()
            val n = fs.fold(1.0) { acc, f -> acc * cands[f]!!.size }
            if (n > maxBranches) throw IllegalStateException("doubt layer: ${if (n == Math.floor(n) && n < 1e15) n.toLong().toString() else n.toString()} branches")
            fun rec(i: Int, cur: Facts) {
                if (i == fs.size) { val d = p.tryDecide(cur, trace, rules); res.add(Branch(LinkedHashMap(cur), d, d?.let { classOf(it.verdict) })); return }
                val f = fs[i]
                for (v in order(f, cands[f]!!)) {
                    val nx: Facts = LinkedHashMap(cur)
                    if (f == "F6a") { val (a, bb) = v as Pair<*, *>; nx["F6a"] = a as String?; if (truthy(bb as String?)) nx["F6"] = bb else nx.remove("F6") } else nx[f] = v as String?
                    rec(i + 1, nx)
                }
            }
            rec(0, LinkedHashMap(base))
            return res
        }
        val majD = p.tryDecide(maj, trace, rules)
        fun kindOf(f: String, vs: List<String?>): String = when (f) {
            "F1" -> "complete"
            "F2" -> if (vs.any { it in s0 }) "own" else "direct_or_trace"
            "F3" -> "fact_or_opinion"
            "F6a" -> "level_item"
            "F7" -> if (vs.any { p.gradeOf(it) != "L" } || "L_unseen_media" in vs) "evidence" else "direct_or_trace"
            "F9" -> if ("own_event" in vs) "evidence" else "direct_or_trace"
            "F8" -> if ("private_internal" in vs) "channel" else "direct_or_trace"
            "F10" -> if ("yes_reported" in vs) "own" else if ("yes_opinion" in vs) "fact_or_opinion" else if ("yes_supported" in vs) "evidence" else "item_or_role"
            else -> "other"
        }
        // Count the runs that read the claim as a level-5 exception item
        val l5main = runs.count { p.stakesRank(it) == 6 }
        val l5sentence = runs.count { (it["F10"] != null && it["F10"] != "none") || p.stakesRank(it) == 6 }
        out.l5Runs = Triple(l5main, l5sentence, if (rule109) p.pack.l5Majority else 1)
        out.exceptionL5 = if (rule109) l5main >= p.pack.l5Majority else (cand["F6a"]?.any { val (a, bb) = it as Pair<*, *>; p.stakesRank(factsOf("F6a" to a as String?, "F6" to bb as String?)) == 6 } ?: (p.stakesRank(base) == 6))
        out.exceptionL5Sentence = if (rule109) l5sentence >= p.pack.l5Majority else true
        out.doubted = doubted.map { f -> Doubted(f, if (f == "F6a") runs.map { stakesKey(it) } else runs.map { it[f] }, kindOf(f, if (f == "F6a") emptyList() else cand[f]!!.map { it as String? })) }
        val all = if (doubted.isNotEmpty()) branches(cand) else listOf(Branch(base, majD, majD?.let { classOf(it.verdict) }))
        out.classesAll = jsSort(all.map { it.cls }.distinct())
        fun finish(cls: String?, pick: Branch?, by: String): Result {
            out.resolvedBy = by
            val bb = pick ?: all[0]
            out.decision = bb.d; out.factsResolved = bb.facts
            out.verdict = when (cls) { "N" -> "nudge"; "T" -> "needs_trace"; "S" -> "scam_warning"; "X" -> if (majD != null && classOf(majD.verdict) == "X") majD.verdict else "no_nudge"; else -> null }
            if (cls == "X" && out.verdict == "no_nudge" && bb.d != null && bb.d.verdict != "no_nudge") out.relabel = "${bb.d.verdict} -> no_nudge (存疑不提醒，G2.13 追加款第三项：只决定不提醒，不改认定)"
            return out
        }
        if (out.classesAll.size == 1) { val bt = jsonText(base); return finish(out.classesAll[0], all.find { jsonText(it.facts) == bt } ?: all[0], if (doubted.isNotEmpty()) "branches agree" else "no doubt") }
        out.matters = true
        // tier 1: each unsure judgment to its side
        val exc = out.exceptionL5
        val r = LinkedHashMap<String, List<Any?>>()
        for (f in doubted) {
            val xs = cand[f]!!; var keep: List<Any?> = xs; var side: String? = null
            when (f) {
                "F1" -> { keep = xs.filter { it != "yes" }; side = "no_nudge" }
                "F2" -> { val lo0 = xs.filter { it in SUPPORT0_F2 }; val lo = if (lo0.isNotEmpty()) lo0 else xs.filter { it in s0 }; if (lo.isNotEmpty()) { keep = lo; side = "no_nudge" } }
                "F3" -> { val lo = xs.filter { it != "fact" }; if (lo.isNotEmpty()) { keep = lo; side = "no_nudge" } }
                "F6a" -> {
                    val rk = xs.map { val (a, bb) = it as Pair<*, *>; p.stakesRank(factsOf("F6a" to a as String?, "F6" to bb as String?)) }
                    val t = if (exc) rk.maxOf { jsNum(it) } else rk.minOf { jsNum(it) }
                    keep = xs.filterIndexed { i, _ -> rk[i] == t }
                    side = if (exc) "level5_exception" else if (rule109 && l5main > 0) "lower_level (not level 5: $l5main of 3 runs read a level-5 exception item)" else "lower_level"
                }
                "F7" -> { val ev = xs.filter { p.gradeOf(it as String?) != "L" }; val lv = xs.filter { p.gradeOf(it as String?) == "L" }; if (ev.isNotEmpty() && lv.isNotEmpty()) { keep = if (exc) lv else ev; side = if (exc) "level5_exception" else "no_nudge" } }
                "F9" -> if ("own_event" in xs && xs.any { it != "own_event" }) { keep = if (exc) xs.filter { it != "own_event" } else listOf("own_event"); side = if (exc) "level5_exception" else "no_nudge" }
                "F8" -> {
                    if ("private_internal" in xs && xs.any { it in LawProgram.TRACEABLE }) { keep = xs.map { if (it == "private_internal") "public_record_expected" else it }.distinct(); side = "not_presumed_internal" }
                    else if ("private_internal" in xs) { keep = listOf("private_internal"); side = "no_nudge (internal vs no lead: not on the exception list)" }
                }
                "F10" -> {
                    if (("yes_reported" in xs || "yes_opinion" in xs) && "yes_unsupported" in xs) { keep = xs.filter { it != "yes_unsupported" }; side = if ("yes_reported" in xs) "no_nudge (OWN)" else "no_nudge (fact vs opinion)" }
                    else if ("yes_unsupported" in xs && out.exceptionL5Sentence == true) { keep = listOf("yes_unsupported"); side = "level5_exception" }
                    else if ("yes_unsupported" in xs) { keep = xs.filter { it != "yes_unsupported" }; side = "no_nudge (not level 5: $l5sentence of 3 runs read a level-5 sentence)" }
                }
            }
            r[f] = keep
            val dd = out.doubted.first { it.fact == f }
            dd.side = side ?: "tier2"
            if ((f == "F6a" || f == "F10" || f == "F2") && side != null) {
                dd.sideCite = (if (f == "F2") "G2.13 追加款第三项、G2.13 第 2 追加款第二项、G2.2 第 2 追加款" else "G2.13 追加款第三项、G2.13 第 2 追加款第一项") +
                    (if (f == "F6a" && xs.any { (it as Pair<*, *>).first == "hostility" } && xs.any { (it as Pair<*, *>).first == "view_public_affairs" }) "、G2.10 第 2 追加款第一、二项（看不出、拿不准的按较低一边）" else "")
            }
            dd.kept = if (f == "F6a") keep.map { val (a, bb) = it as Pair<*, *>; "${a ?: ""}/${bb ?: ""}" } else keep.map { it as String? }
        }
        val t1 = branches(r)
        out.classesTier1 = jsSort(t1.map { it.cls }.distinct())
        if (out.classesTier1.size == 1) return finish(out.classesTier1[0], t1[0], "tier 1 (each unsure judgment to its side)")
        // tier 2: direct nudge vs trace (and any rest)
        val vClear = maj["F8"] == "named_primary_source" || maj["F8"] == "attribution_doubt"
        val pref = if (exc) (if (vClear) listOf("T", "N", "X", "S") else listOf("N", "T", "X", "S")) else listOf("X", "T", "N", "S")
        val cls = pref.firstOrNull { it in out.classesTier1 }
        return finish(cls, t1.firstOrNull { it.cls == cls }, if (exc) (if (vClear) "tier 2: level-5 exception, but G2.13 add. 2 requires the trace (majority F8 named source)" else "tier 2: level-5 exception, direct nudge") else "tier 2: direct vs trace -> trace / no nudge")
    }

    companion object {
        const val VERSION = "doubt-layer-1.2 (G2.13 追加款第三项, G2.13 第 2 追加款第一、二项; branches over the 3 runs)"
        const val VERSION_10 = "doubt-layer-1.0 (G2.13 追加款第三项; branches over the 3 runs)"
        private val SUPPORT0_F2 = listOf("reports_no_stance", "both_sides", "unclear")
    }
}


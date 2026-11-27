package com.cognitivefirewall.android.freetier.law

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Kotlin port of the launch law program: rulebook v3.33, reference law-program/law-program.mjs (law-program-1.18) in mode
 * 'v3.33' on the option tables of facts-schema.v2.9.4. A PURE function from the deciding facts of one post to a verdict: the
 * conditions ①–⑤, the tracing step, the incidental level-5 sentence (F10), the two output channels (fact_verdict; scam_verdict
 * scam_alert | scam_verify_prompt | none) and their verdicts nudge | no_nudge | not_judged | needs_trace | scam_warning |
 * scam_verify, every one with its articles. Every rule the reference applies in this mode is here: B1–B6 (levels, the level-5
 * exception list, F8 reasons, B5 "一般未查到" -> no nudge, the scam kinds), the verification prompt (V1, V2), W1–W5 (weak named
 * source by level, physical_danger as an exception item, the scam prompt texts), M1–M5 (MULTI-1 several main claims, REPSRC-1
 * reports_named_report, the F10 split with yes_relayed_named and incidental_trace, CTX-1 context-only replies, the cites), the
 * evidence and source cites (N1) and X1–X3 (a level-5 internal matter = no lead, the govt_misdeed level-4 items and their cites;
 * X2 belongs to the 3-run doubt layer). decideUnsure() (G2.13 追加款第三项 for a single answerer, the on-device student) is
 * ported (D17(a), the F5 / F8 pre-resolution, S1, the claims form). The 3-run doubt layer (decideRuns) is NOT ported: the phone
 * has one student run, never three.
 *
 * Acceptance: LawProgram118ParityTest replays the golden law-golden-v3.33.jsonl.gz (the reference's full output JSON, error
 * messages included, for every call) and must match 100%. The data half (option tables, levels, items, grades, exception lists)
 * is the law pack assets/freetier/law-pack-v3.33.json; a later law with the same rules and an equal guide is one more [MODES]
 * entry and pack. Facts follow JS object semantics ([Facts]: insertion order, a null value distinct from an absent key).
 * Pure Kotlin (no Android types).
 */
class LawProgram118(override val pack: LawPack) : LawEngine {
    override val mode: String = pack.mode
    val spec: Mode = MODES[mode] ?: throw IllegalArgumentException("law pack mode $mode: law-program-1.18 implements modes ${MODES.keys.joinToString()}")
    override val program: String get() = PROGRAM_VERSION

    init {
        require(pack.lawVersion == mode) { "law pack law ${pack.lawVersion} != its mode $mode" }
        require(pack.program == PROGRAM_VERSION) { "law pack generated for ${pack.program}, program is $PROGRAM_VERSION" }
        require(pack.lawSha256 == spec.lawSha256) { "law pack law sha256 ${pack.lawSha256} != ${spec.lawSha256} (law $mode)" }
        require(pack.schema == spec.schema) { "law pack for $mode reads ${pack.schema}; law $mode is defined on ${spec.schema}" }
        require(pack.programSourceSha256 == spec.referenceSha256) { "law pack made from reference ${pack.programSourceSha256}, this port follows ${spec.referenceSha256}" }
        require(pack.nudgeLine == NUDGE_LINE) { "nudge line ${pack.nudgeLine}" }
        require(pack.required == REQUIRED) { "required facts ${pack.required}" }
        for (f in listOf("F1", "F2", "F3", "F5", "F6", "F6a", "F7", "F8", "F9", "F10")) require(pack.options.containsKey(f)) { "law pack: no table for $f" }
    }

    /** One enacted law mode of this generation: the law's sha256, the guide whose tables it reads, the JS reference. */
    class Mode(val law: String, val name: String, val lawSha256: String, val schema: String, val referenceSha256: String, val referenceCommit: String)

    /** RULES_V319: decide() reads doubting_forward only (doubting_forward_doubt belongs to the 3-run doubt layer). */
    data class Rules(val doubtingForward: Boolean = true)

    /** A post's facts as the reference reads them: flat, or the MULTI-1 claims form (the post's F1 / F5 in [facts], each main
     *  claim's facts in [claims]; [hasClaims] with [claims] null = a `claims` key that is not an array; a null claim = not an object). */
    class Post(val facts: Facts, val hasClaims: Boolean = false, val claims: List<Facts?>? = null) {
        companion object {
            fun flat(facts: Facts) = Post(facts)
            fun ofClaims(post: Facts, claims: List<Facts?>?) = Post(post, true, claims)
        }
    }

    /** A per-claim option (trace, incidental_trace): absent, one value, or one value (or null) per claim. */
    sealed class PerClaim {
        object None : PerClaim()
        data class One(val value: String) : PerClaim()
        data class Many(val values: List<String?>) : PerClaim()
    }

    /** The unsure judgments of decideUnsure(): the keys of the reference's `unsure` object in order ([keys] includes "claims"
     *  when that key is there); [claims] = unsure.claims (entry i: the keys of claim i, null = none); [hasClaims] with [claims]
     *  null = a `claims` value that is not an array. */
    class Unsure(val keys: List<String> = emptyList(), val hasClaims: Boolean = false, val claims: List<List<String>?>? = null)

    // ------------------------------------------------------------------------------------------------ records
    class Cond(val id: String, val nameZh: String, val articles: MutableList<String>, var status: String = "unset", var whyZh: String = "") {
        var unclear = false
        fun ok(w: String) { status = "satisfied"; whyZh = w }
        fun fail(w: String) { status = "failed"; whyZh = w }
        fun toJson(): JsonObject = obj("id" to s(id), "name_zh" to s(nameZh), "articles" to strs(articles), "status" to s(status), "why_zh" to s(whyZh))
    }

    class Stakes(val level: Int?, val item: String?, val impact: String?, val labelZh: String?, val source: String, val flags: List<String>)

    class Trace(val result: String?, val scamCheck: Boolean, val weakSource: String?, val incidentalResult: String?) {
        var needed = false; var skippedByG213 = false; var whyZh = ""; var shownOriginal = false; var exempt = false; var unseenDoubt = false
        var scamCheckPending = false; var scamCheckResult: String? = null; var repsrc = false
        fun toJson(): JsonObject = obj(
            "needed" to b(needed), "skipped_by_g213" to b(skippedByG213), "why_zh" to s(whyZh), "result" to sn(result), "shown_original" to b(shownOriginal),
            "exempt" to b(exempt), "unseen_doubt" to b(unseenDoubt), "scam_check" to b(scamCheck), "scam_check_pending" to b(scamCheckPending),
            "scam_check_result" to sn(scamCheckResult), "weak_source" to sn(weakSource), "repsrc" to b(repsrc), "incidental_result" to sn(incidentalResult),
        )
    }

    /** One decide() record, as the reference returns it ([multi] / [claims]: the MULTI-1 record of a claims-form post). */
    data class Decision(
        override val verdict: String, val law: String, val schema: String, val nudgeScope: String?, val mainVerdict: String, val factVerdict: String?,
        val scamVerdict: String, val mainFactVerdict: String, val scamTrace: String?, val incidental: Cond, val cited: List<String>, val conditions: List<Cond>,
        val failed: List<String>, val stakesItem: String?, val stakesImpact: String?, val stakesSource: String, val level: Int?, val exceptionL5: Boolean,
        val evidenceGrade: String?, val evidenceOption: String?, val scopeExceeded: Boolean, val unseenMedia: Boolean, val testimony: Boolean, val trace: Trace,
        val decidableWithoutTrace: Boolean, val flags: List<String>, val traceScope: String?, override val reasonZh: String,
        val multi: JsonObject? = null, val claims: JsonArray? = null, val contextOnly: Boolean = false,
    ) : LawEngine.Judgment {
        val firstFailed: String? get() = failed.firstOrNull()
        override fun toJson(): JsonObject = obj(
            "verdict" to s(verdict), "law" to s(law), "program" to s(PROGRAM_VERSION), "schema" to s(schema), "nudge_scope" to sn(nudgeScope),
            "main_verdict" to s(mainVerdict), "fact_verdict" to sn(factVerdict), "scam_verdict" to s(scamVerdict), "main_fact_verdict" to s(mainFactVerdict),
            "scam_trace" to sn(scamTrace), "incidental" to incidental.toJson(), "law_base" to s(law), "pending_applied" to JsonArray(emptyList()),
            "cited" to strs(cited), "conditions" to JsonArray(conditions.map { it.toJson() }), "failed" to strs(failed), "first_failed" to sn(firstFailed),
            "stakes" to obj("item" to sn(stakesItem), "impact" to sn(stakesImpact), "source" to s(stakesSource), "level" to n(level), "nudge_line" to JsonPrimitive(NUDGE_LINE), "exception_l5" to b(exceptionL5)),
            "evidence" to obj("grade" to sn(evidenceGrade), "option" to sn(evidenceOption), "scope_exceeded" to b(scopeExceeded), "unseen_media" to b(unseenMedia), "testimony" to b(testimony)),
            "trace" to trace.toJson(), "decidable_without_trace" to b(decidableWithoutTrace), "flags" to strs(flags), "trace_scope" to sn(traceScope),
            "reason_zh" to s(reasonZh), "multi" to multi, "claims" to claims, "context_only" to (if (contextOnly) b(true) else null),
        )
    }

    /** One decideUnsure() record ([claimOutputs]: the per-claim records of a claims-form post). */
    data class UnsureDecision(
        override val verdict: String, val nudgeScope: String?, val mainVerdict: String, val factVerdict: String?, val scamVerdict: String,
        val mainFactVerdict: String, val incidentalWithdrawn: Boolean, val decision: Decision, val decisionResolved: JsonObject?,
        val unsure: List<String>, val applied: String?, val cites: List<String>, val preResolved: JsonElement,
        val multi: JsonObject? = null, val claims: JsonArray? = null, val claimOutputs: List<UnsureDecision>? = null,
    ) : LawEngine.Judgment {
        override val reasonZh: String? get() = null
        override fun toJson(): JsonObject = obj(
            "verdict" to s(verdict), "nudge_scope" to sn(nudgeScope), "main_verdict" to s(mainVerdict), "fact_verdict" to sn(factVerdict),
            "scam_verdict" to s(scamVerdict), "main_fact_verdict" to s(mainFactVerdict), "incidental_withdrawn" to b(incidentalWithdrawn),
            "decision" to decision.toJson(), "decision_resolved" to (decisionResolved ?: JsonNull), "unsure" to strs(unsure), "applied" to sn(applied),
            "cites" to strs(cites), "pre_resolved" to preResolved, "multi" to multi, "claims" to claims,
            "claim_outputs" to claimOutputs?.let { JsonArray(it.map { o -> o.toJson() }) },
        )
    }

    private val opt = pack.options
    private val exceptionItems = pack.exceptionItems
    private val exceptionImpacts = pack.exceptionImpacts
    private val traceResults = pack.traceResults

    override fun judge(facts: Facts): LawEngine.Judgment = decide(Post.flat(facts))
    override fun judgeUnsure(facts: Facts, unsure: List<String>): LawEngine.Judgment = decideUnsure(Post.flat(facts), Unsure(unsure))

    // ------------------------------------------------------------------------------------------------ tables
    private fun isOption(id: String, v: String?): Boolean = v != null && opt[id]?.containsKey(v) == true

    /** Level of an F6 item ([Lv.Undefined] = not an item). */
    internal fun stakesLevel(item: String?): Lv {
        val o = item?.let { opt["F6"]!![it] } ?: return Lv.Undefined
        return if (!o.levelDefined) Lv.Undefined else Lv.Of(o.level)
    }

    /** Level of an impact when all its items share one level, else [Lv.Undefined]. */
    internal fun impactLevel(impact: String?): Lv {
        val o = impact?.let { opt["F6a"]!![it] } ?: return Lv.Undefined
        val ls = o.items.map { stakesLevel(it) }.distinct()
        return if (ls.size == 1) ls[0] else Lv.Undefined
    }

    /** The reference's resolveStakes; null where it throws (a property of an unknown option). */
    internal fun resolveStakes(facts: Facts): Stakes? {
        val f6 = facts["F6"]; val f6a = facts["F6a"]; val flags = mutableListOf<String>()
        val o6 = opt["F6"]!!; val o6a = opt["F6a"]!!
        if (truthy(f6a)) {
            val imp = o6a[f6a!!]; val il = impactLevel(f6a)
            if (truthy(f6)) {
                imp ?: return null
                if (f6 !in imp.items) flags.add("F6=$f6 is not an item of impact $f6a${if (il != Lv.Undefined) " (the impact decides)" else " (the item decides)"}")
            }
            if (il != Lv.Undefined) {
                imp ?: return null
                return Stakes((il as Lv.Of).n, if (truthy(f6) && f6 in imp.items) f6 else null, f6a, imp.labelZh, "impact", flags)
            }
            if (truthy(f6)) {
                val o = o6[f6!!] ?: return null
                return Stakes((stakesLevel(f6) as? Lv.Of)?.n, f6, f6a, o.labelZh, "item", flags)
            }
            imp ?: return null
            val ls = imp.items.mapNotNull { (stakesLevel(it) as? Lv.Of)?.n }
            flags.add("impact $f6a needs the item (F6) for its level; lowest level used")
            if (ls.isEmpty()) return null // Math.min() of nothing: Infinity (no table of this mode has such an impact)
            return Stakes(ls.min(), null, f6a, imp.labelZh, "impact_lowest", flags)
        }
        val o = f6?.let { o6[it] } ?: return null
        return Stakes((stakesLevel(f6) as? Lv.Of)?.n, f6, null, o.labelZh, "item", flags)
    }

    private fun isExceptionL5(st: Stakes): Boolean = st.level == 5 && (st.impact in exceptionImpacts || st.item in exceptionItems)
    private fun isD17a(facts: Facts): Boolean { val st = resolveStakes(facts) ?: return false; return st.impact == pack.d17aImpact || st.item == pack.d17aItem }

    /** S | P | L of an F7 option (the reference's gradeOf; null = not an option). */
    fun gradeOf(v: String?): String? = v?.let { opt["F7"]!![it]?.grade }

    private fun handled(id: String, v: String): Boolean = when (id) {
        "F7" -> { val g = gradeOf(v); g == "S" || g == "P" || (g == "L" && v in L_CITE) }
        "F6", "F6a" -> true
        else -> HANDLED[id]?.contains(v) ?: false
    }

    /** The reference's validateFacts: the problems of a fact set (empty = valid). The program never guesses a fact. */
    fun validateFacts(facts: Facts?): List<String> {
        val f = facts ?: Facts()
        val bad = mutableListOf<String>()
        fun check(id: String, v: String) { if (!isOption(id, v)) bad.add("$id=$v unknown") else if (!handled(id, v)) bad.add("$id=$v has no rule in $PROGRAM_VERSION (a new option needs a program change)") }
        for (id in REQUIRED) { val v = f[id]; if (!given(v)) bad.add("$id missing") else check(id, v!!) }
        for (id in listOf("F6", "F6a", "F10")) { val v = f[id]; if (given(v)) check(id, v!!) }
        if (!truthy(f["F6"]) && !truthy(f["F6a"])) bad.add("F6 missing (or F6a)")
        if (isOption("F6a", f["F6a"]) && isOption("F6", f["F6"]) && f["F6"] !in opt["F6a"]!![f["F6a"]!!]!!.items) bad.add("F6=${f["F6"]} is not an item of impact F6a=${f["F6a"]} (1.7, S2/S3: an F6/F6a conflict is invalid input; 1.6 let the item decide)")
        return bad
    }

    // ------------------------------------------------------------------------------------------------ decide
    /** The reference's decide(facts, {law, trace, scam_trace, rules, incidental_trace, context_only}). */
    fun decide(post: Post?, trace: PerClaim = PerClaim.None, scamTrace: String? = null, rules: Rules = Rules(), incidentalTrace: PerClaim = PerClaim.None, contextOnly: Boolean = false): Decision {
        if (contextOnly) return decideContextOnly(post)
        if (post != null && post.hasClaims) return decideClaims(post, trace, scamTrace, rules, incidentalTrace)
        return decideOne(post?.facts, flatOption("trace", trace), scamTrace, rules, flatOption("incidental_trace", incidentalTrace))
    }

    /** A per-claim option given to a flat post: its one value; an array is no trace result (the reference's own message). */
    private sealed class FlatOpt { object Absent : FlatOpt(); class Value(val v: String) : FlatOpt(); class Array(val vs: List<String?>) : FlatOpt() }
    private fun flatOption(name: String, o: PerClaim): FlatOpt = when (o) { PerClaim.None -> FlatOpt.Absent; is PerClaim.One -> FlatOpt.Value(o.value); is PerClaim.Many -> FlatOpt.Array(o.values) }

    private fun decideOne(facts: Facts?, traceOpt: FlatOpt, scamTrace: String?, rules: Rules, incOpt: FlatOpt): Decision {
        val bad = validateFacts(facts)
        if (bad.isNotEmpty()) throw IllegalArgumentException("invalid facts: ${bad.joinToString(", ")}")
        facts!!
        val trace: String? = when (traceOpt) {
            FlatOpt.Absent -> null
            is FlatOpt.Value -> traceOpt.v.also { if (it !in traceResults) throw IllegalArgumentException("unknown trace result $it") }
            is FlatOpt.Array -> throw IllegalArgumentException("unknown trace result ${jsJoin(traceOpt.vs)}")
        }
        if (scamTrace != null && scamTrace !in SCAM_TRACE_RESULTS) throw IllegalArgumentException("unknown scam_trace $scamTrace (one of ${SCAM_TRACE_RESULTS.joinToString(", ")})")
        val incidentalTrace: String? = when (incOpt) {
            FlatOpt.Absent -> null
            is FlatOpt.Value -> incOpt.v.also { if (it !in traceResults) throw IllegalArgumentException("unknown incidental_trace $it (one of ${traceResults.joinToString(", ")})") }
            is FlatOpt.Array -> throw IllegalArgumentException("unknown incidental_trace ${jsonOf(incOpt.vs)} (one of ${traceResults.joinToString(", ")})")
        }
        val f1 = facts["F1"]; val f2 = facts["F2"]; val f3 = facts["F3"]; val f5 = facts["F5"]; val f7 = facts["F7"]; val f8in = facts["F8"]; val f9 = facts["F9"]
        val f10 = if (given(facts["F10"])) facts["F10"] else null
        val flags = mutableListOf<String>(); val cited = mutableListOf<String>()

        // scam (G2.12 + add.): a separate check, never a nudge
        val scam = Cond("scam", "诈骗信号（单独警示，不走提醒）", mutableListOf("G2.12", "G2.12 追加款", "G2.12 第 2 追加款", "G2.12 第 3 追加款", "G2.12 第 4 追加款", "G2.12 第 5 追加款", "constitution.5（第五款）"))
        when (f5) {
            "strong" -> { scam.ok(SCAM_STRONG); cited.add("G2.12 第 2 追加款"); cited.add("G2.12 第 3 追加款第一项"); cited.add("G2.12 第 5 追加款第三、四项") }
            "check" -> scam.ok(SCAM_CHECK)
            else -> { scam.status = "not_applicable"; scam.whyZh = "没有诈骗信号" }
        }
        if (scamTrace != null && f5 != "check") flags.add("scam_trace $scamTrace ignored: no pending scam check (F5=$f5)")
        if (f5 == "check" && scamTrace != null) flags.add("scam_trace $scamTrace recorded only: the verification prompt stays")

        // ⑤ complete, ① read to the end
        val c5 = Cond("⑤", "看得全、看得懂", mutableListOf("G1.4", "G1.1 CTX", "G2.2（五）", "G2.2 追加款第三项", "G2.2 第 5 追加款第三项", "G2.2 第 6 追加款第一项"))
        val c1 = Cond("①", "作者表了态或直接断言，而且内容读完了", mutableListOf("G2.2", "G2.4", "G2.6", "G1.1 追加款"))
        when (f1) {
            "missing_media" -> { c5.fail("主要说法本身在看不见的图片、视频或链接里（配图片、视频的帖子，说明文字离开图片、视频就看不懂的也是；说明文字单独看得懂、自成完整说法的照常判断），或只有标题加一句宣布下文的引子（“概述如下：”）而下文不在可见文字里（G1.4、G2.2（五）、G2.2 第 1 追加款第三项、G2.2 第 5 追加款第三项）"); cited.add("G2.2 第 5 追加款第三项") }
            "unreadable" -> { c5.fail("只是片段、标题、标题加链接（含标题加链接之外只多一句只表态的话，或标题之外正文只有一段没写到标题所说之事的导语：帖子表明正文在别处）或乱码，看不懂在说什么（G1.4、G1.1 CTX、G2.2 追加款第三项、G2.2 第 6 追加款第一项）"); cited.add("G2.2 第 6 追加款第一项") }
            "cut_off" -> { c5.fail("主要说法读不懂或停在没写完的转折处（G2.2（二）（四）not_yet、G2.2 追加款第三项）"); c1.fail("内容没读完或停在转折处（G2.2（二）（四）not_yet）") }
            else -> c5.ok("看得全、看得懂")
        }

        val st = resolveStakes(facts)!!
        // W2 (G2.13 第 5 追加款第二项): a weak named source is no source for a level-5 claim, a named source below level 5
        val weakSrc = f8in == "named_weak_source"; val weakL5 = weakSrc && st.level == 5
        val f8 = if (weakSrc) (if (weakL5) "not_specific" else "named_primary_source") else f8in

        // ① position
        val questionOnly = f3 == "question_only"
        var traceForced: String? = null; var repsrc = false
        if (c1.status != "failed") {
            when (f2) {
                "asserts_own" -> c1.ok("作者自己断言或表了态（G2.2（一）（二）；来源不明的传闻、点名媒体转述匿名消息，按 G2.6 及其追加款第二项也算作者自己说的）")
                "stance_by_selection" -> { c1.ok("作者没表态，只引了一方：该来源对主要说法作出实质事实说法（不论带不带态度），或围绕主要说法带指责、评价等态度 → 算作者立场（G2.4（一）、G2.4 第 2 追加款第一项、G2.2 追加款第二项、G2.6 追加款第二项、指导案例 vn-en-1149）"); cited.add("G2.4 第 2 追加款第一项") }
                "reports_no_stance" -> { c1.fail("只报程序性、例行事实（发布、召开、时间、地点、程序、措施本身的内容、例行提醒、办事须知），把事件已经发生归于可识别来源的快讯、通报，新规报道所附制定机关的说明，或中立转述解除警报决定本身，作者没表态（G2.2（三）、G2.2 追加款第一、二项、G2.2 第 3 追加款第二项、G2.4（二）、G2.4 追加款、G2.4 第 2 追加款第一项的封闭清单、指导案例 vn-zh-0242）"); cited.add("G2.4 第 2 追加款第一项") }
                "reports_named_report" -> {
                    cited.add("G2.6 第 4 追加款第一项")
                    if (st.level == 5) { c1.ok("转述归于具名报道、通报的事件，所报内容属五级说法：不按转述（REP），依 RELAY-1 算作者在传播（assertion，kind OWN），出处依 G2.13 认定（G2.6 第 4 追加款第一项末句、G2.2 第 5 追加款第一项、G2.13 第 5 追加款第二项、G2.13 第 6 追加款第二项）"); cited.add("G2.2 第 5 追加款第一项") }
                    else if (st.level == NUDGE_LINE) { c1.ok("把后果 4 级的事件归于一份具名报道、通报的快讯：类型仍按转述（REP），但“这份报道、通报确实存在并且这样写”列为溯源分支（G2.6 第 4 追加款第一项、G2.6 第 1 追加款第二项、宪法第五条第二款）"); repsrc = true }
                    else c1.fail("把事件归于具名报道、通报的快讯，按转述（REP），作者没表态；所报事件后果不到 4 级，不列溯源分支（G2.6 第 1 追加款第二项、G2.6 第 4 追加款第一项、G2.2（三）、G2.4（二））")
                }
                "both_sides" -> c1.fail("正反两边都引了，作者没选边（G2.4（四）、G2.5；“拒绝置评”“未回应”不算另一方，G2.4 第 2 追加款第二项）")
                "unclear" -> if (questionOnly) c1.fail("只是提问或求助、没有可核查的事实说法：立场按没表态（G2.2 追加款第四项）") else { c1.fail("看不出作者是自己说、转述还是反讽（G2.2（五）unclear、G1.1 CTX）"); c1.unclear = true }
                "doubting_forward" -> when {
                    !rules.doubtingForward -> c1.ok("（规则 doubting_forward 关闭，按 v3.17 读法）转发来路不明的说法，算作者在传播（G2.6、G2.2（二））")
                    st.level == 5 -> { c1.ok("内容含五级说法：转来的不论作者是否表示怀疑、是否发问，都算作者在传播来源不明的传闻；作者自称不确定并请人核对的，五级也按作者自己的断言（assertion，kind OWN）（G2.2 第 2 追加款第二项、G2.2 第 3 追加款第一项、G2.13 第 2 追加款第二项）"); cited.add("G2.2 第 2 追加款第二项"); cited.add("G2.2 第 3 追加款第一项") }
                    else -> { c1.fail("转发来路不明的说法并明确表示怀疑、问是否属实，或作者对自己的说法明确表示不确定并请人核对，内容不属于五级 → 按提问处理，立场 no_position，不提醒（诈骗照常单独检查）（G2.2 第 2 追加款第一项、G2.2 第 3 追加款第一项、G2.2 追加款第四项）"); cited.add("G2.2 第 2 追加款第一项"); cited.add("G2.2 第 3 追加款第一项") }
                }
                "unsourced_news" -> { c1.ok("直接报一件具体事件、没写可识别的来源 → 作者断言，交溯源（G1.1 追加款、G2.6 追加款第二项）"); traceForced = "没写可识别来源的具体事件：核对事件本身的原始记录（是否载有该事件、时间地点是否相符）（G2.6 追加款第二项）"; cited.add("G2.6 追加款第二项") }
            }
            if (f2 == "doubting_forward") cited.add("G2.2 第 4 追加款")
        }

        // ② checkable fact, not pure opinion
        val c2 = Cond("②", "主要说法是可核对的事实，不是纯观点", mutableListOf("G1.1", "G2.1", "G2.1 追加款", "constitution.5"))
        when (f3) {
            "fact" -> if (st.level == 5 && st.impact in listOf("med_drugs", "physical_danger")) { c2.ok("主要说法（或撑起结论的关键事实）是可核对的事实（G1.1、G2.1）；五级用药、毒品做法（含减害贴士）和一步步教读者自己做的高危操作，只写步骤、做法、没写效果的也含“这样做可行、有效、安全”的事实说法（G2.1 第 4 追加款第一、二项）"); cited.add("G2.1 第 4 追加款第一、二项") }
                else c2.ok("主要说法（或撑起结论的关键事实）是可核对的事实（G1.1、G2.1）")
            "opinion" -> c2.fail("主要是观点、评价、建议、动机判断或预测，事实只是背景；把结果归咎于某群体、政党或国家而结果只写成“变差”这类没有具体数字、事件的说法，也是观点（宪法第五条第一款、G2.1 追加款、G2.8（四）、G2.10 第 6 追加款第三项）")
            "no_claim" -> c2.fail("没有论断（G2.10 0 级、指导案例 vn-en-1146）")
            "satire" -> c2.fail("是讽刺、玩笑或虚构（G1.1 OPN）")
            "question_only" -> c2.fail("只是提问或求助，没有可核查的事实说法 → 结论记为不提醒（G2.2 追加款第四项）")
        }

        // ③ stakes >= 4
        val c3 = Cond("③", "后果 ≥ 4", mutableListOf("G1.2", "G2.10", "G2.8", "G1.5", "G2.10 第 8 追加款", "G2.10 第 10、11 追加款", "G2.10 第 12、13、14 追加款", "G2.10 第 15 追加款"))
        val level = st.level; val exceptionL5 = isExceptionL5(st)
        flags.addAll(st.flags)
        val physical = st.impact == "physical_danger"
        if (level == null) { c3.fail("“以上都不贴切”：G2.10 没有逐项列出的情形不算四级，也不自动定为三级（宪法第五条第三款；记为可能的法律漏洞）"); flags.add("law_gap_candidate: F6 other_unlisted (G2.10)") }
        else if (level >= NUDGE_LINE) c3.ok("「${st.labelZh}」= $level 级（G2.10、G2.10 第 4 追加款、G2.10 第 5、6 追加款、G2.10 第 10、11 追加款、G2.10 第 12、13、14 追加款、G2.10 第 15 追加款${if (exceptionL5) "，属 G2.13 追加款第三项、G2.13 第 3 追加款第一项的五级例外项" else ""}${if (physical) "；一步步教读者自己动手做高危操作，列为 G2.10 第 4 追加款第一项第（五）目，五级例外照此适用（G2.10 第 10 追加款第十三项）" else ""}${if (physical) "；含一步步教读者自己挖掘、建造并钻进地洞、地窖、密封容器等密闭或地下空间的（G2.10 第 14 追加款第五项）" else ""}）")
        else c3.fail("「${st.labelZh}」= $level 级，不到 4 级（G1.5、G2.10）")
        if (level != null && level >= NUDGE_LINE && physical) { cited.add("G2.10 第 10 追加款第十三项"); cited.add("G2.10 第 14 追加款第五项") }

        // ④ lacks primary evidence
        val c4 = Cond("④", "缺一手依据", mutableListOf("G1.3", "G2.7", "G2.11", "G2.15"))
        var grade = gradeOf(f7); var testimony = false
        var scopeExceeded = f7 == "L_scope_exceeded"
        val unseen = f7 == "L_unseen_media"
        if (f9 == "own_event") { grade = "S"; testimony = true; c4.fail("主要说法是作者写得具体的亲身经历（只讲本人经历、没叫别人照做的，以及陪同、照护、亲眼目击时看到的经过也算）：“作者称其本人经历了、亲眼看到了所述经过”这一窄事实算一手证词，不支持原因和普遍规律（G1.3 追加款、G1.3 第 4 追加款第一、二项、G2.15 追加款第一项）"); cited.add("G1.3 第 4 追加款") }
        else if (f9 == "generalised" && grade == "L") { scopeExceeded = true; c4.ok("拿个人经历推到整个群体或某产品、疗法，或讲了亲历后叫读者或别人照着做：个案撑不起，越界部分缺依据（G1.3 第 4 追加款第一项、G2.15 追加款第一项）"); cited.add("G1.3 第 5 追加款"); cited.add("G1.3 第 6 追加款") }
        else if (grade == "L") c4.ok("缺一手依据：「${opt["F7"]!![f7!!]!!.labelZh}」（${L_CITE.getValue(f7)}）")
        else c4.fail(if (grade == "S") "文中展示了可识别原件的具体内容、对得上主要说法（G1.3、G2.7（二）（五）、G2.13 追加款第二项）" else "有独立第三方的具体估算，不算“缺依据”（G1.3 P）；它要交溯源核对（G2.13 追加款第二项）")
        if (f9 == "generalised" && grade != "L") flags.add("F9 generalised but F7 shows S/P evidence: kept as evidenced (G2.15 addition: qualified statistics count)")
        if (repsrc) c4.ok("溯源分支：原件载有不同内容或依 G2.14（六）该有记录却查不到的，所报事件按作者自己的断言、依据记 L；记录支持或一般未查到的仍按转述（G2.6 第 4 追加款第一项）")

        // tracing
        val tr = Trace(trace, f5 == "check", if (weakSrc) (if (weakL5) "no_source_level5" else "named_source_below5") else null, incidentalTrace)
        val others = listOf(c1, c2, c3, c5).all { it.status == "satisfied" }
        val nudgePath = others && c4.status == "satisfied"
        val internalL5 = f8 == "private_internal" && level == 5
        val internalApplies = f8 == "private_internal" && !internalL5
        if (nudgePath) {
            when {
                repsrc -> { tr.needed = true; tr.repsrc = true; tr.whyZh = "所报事件后果 4 级、归于一份具名报道或通报（REPSRC-1）：核对这份报道、通报是否存在、是否这样写（转引的沿链核对，G2.14（四））；记录支持的仍按转述、不提醒；原件载有不同内容或依 G2.14（六）该有记录却查不到的，按作者自己的断言、依据记 L 照常判断；一般未查到的（含原件不公开、检索受阻）只记未核实、仍按转述；产品不联网，只作标记（G2.6 第 4 追加款第一项、宪法第五条第二款、G2.14（三）的有限例外）"; cited.add("G2.14（四）") }
                scopeExceeded -> { tr.skippedByG213 = true; tr.whyZh = "依据只撑得起较窄的说法：不管来源在不在、怎么说，越界的部分都缺依据，各分支结论一致 → 因结论一致而跳过溯源（G2.13（一）（六）、G2.15（七））" }
                traceForced != null -> { tr.needed = true; tr.whyZh = traceForced }
                internalApplies -> { tr.exempt = true; tr.whyZh = "只有当事人持有记录的内部事务：不交溯源，目前不因缺依据提醒（G2.6 追加款第一项，G1.5 的明文例外）"; cited.add("G2.6 追加款第一项（内部事务）"); flags.add("explicit exception: internal matter (G2.6 add. 1, to be refined)") }
                unseen -> when {
                    f8 in TRACEABLE -> { tr.needed = true; tr.whyZh = "依据说在看不见的媒体里，当作没有展示；主要说法有可查线索 → 交溯源（G2.2 追加款第三项、G2.13 追加款第三项）" }
                    exceptionL5 -> { tr.whyZh = "依据说在看不见的媒体里，当作没有展示：缺不缺依据拿不准，五级例外按提醒的一边（G2.2 追加款第三项、G2.13 追加款第三项）"; cited.add("G2.13 追加款第三项（五级例外）") }
                    else -> { tr.unseenDoubt = true; tr.whyZh = "依据说在看不见的视频、图片或链接里，当作没有展示：缺不缺依据拿不准，按不提醒的一边（G2.2 追加款第三项、G2.13 追加款第三项）"; cited.add("G2.2 追加款第三项") }
                }
                f8 == "named_primary_source" -> {
                    tr.needed = true
                    tr.whyZh = "主要说法点名了具体来源（只有链接的，须在帖首或文末标明为来源，或可见文字明确把它指为某句话或主要说法的出处，如“这项研究[链接]”、能看到对应链接的脚注编号；讲话、采访须写出具名讲话人和能识别的场合）：要不要提醒取决于来源在不在、是不是这么说 → 交溯源（G2.9、G2.11、G2.13 追加款第二项、G2.13 第 3 追加款第三项、G2.13 第 5 追加款第一项、G2.6 第 2 追加款第三项）" +
                        (if (weakSrc) "；所点名的出处只是当不了依据的材料（含医书方书所载方子、出处只是被转内容本身），但说法不到五级，G2.13 第 5 追加款第二项、第 6 追加款第一、二项不适用，仍按点名来源" else "")
                    cited.add("G2.13 第 3 追加款第三项"); cited.add("G2.13 第 5 追加款第一项"); if (weakSrc) cited.add("G2.13 第 5 追加款第二项")
                }
                f8 == "public_record_expected" -> { tr.needed = true; tr.whyZh = "没点名来源，但说的是能对照公开记录核对的公共事务事实（含写明身份职务的具名公众人物的公共行为，以及写明公职身份的具名政府工作人员以公职身份所做之事）→ 交溯源（G2.9、G2.6 追加款第一项、G2.6 第 2 追加款第二项、G2.6 第 3 追加款）"; cited.add("G2.6 追加款第一项"); cited.add("G2.6 第 3 追加款") }
                f8 == "attribution_doubt" -> { tr.needed = true; tr.whyZh = "文中写出了“是谁发的”具体疑点 → 交溯源核对归属（G2.7 追加款第二项、G2.14（三）（四））"; cited.add("G2.7 追加款第二项") }
                f8 == "not_specific" && weakL5 -> { tr.whyZh = "五级说法所点名的出处，可见文字表明只是民间验方或偏方汇编、医书方书本草所载的方子（说的是疗效）、自证（含出处只是被照贴、转述的这段说法本身：帖首文末标为来源的原文链接、原说话人、AI 聊天模型的回答）、道听途说或自述的转述：即使找到也只证明“这样写过”，不按点名来源处理，同没写来源，依据记 L，按缺依据直接处理，不交溯源（G2.13 第 5 追加款第二项、G2.13 第 6 追加款第一、二项；五级例外中“依第二项已明确应交溯源的……照第二项标 V”对这类出处不适用）"; cited.add("G2.13 第 5 追加款第二项"); cited.add("G2.13 第 6 追加款第一、二项") }
                f8 == "not_specific" -> tr.whyZh = "没有可查的具体线索（含只写“经查证”、未标明为来源的链接、泛指多个法域的法律政策状态、历史或群体做法的笼统概括），按缺依据直接处理（G2.6、G2.6 追加款第一项、G2.6 第 2 追加款第一、四项、G2.13 第 3 追加款第三、四项）"
                internalL5 -> { tr.whyZh = "五级说法上“只有当事人持有记录的内部事务”和“没有可查的具体线索”不再区分：缺可识别一手依据的，按缺依据直接处理，照常提醒（G2.13 第 9 追加款第一项、G2.6 第 2 追加款第五项）"; cited.add("G2.6 第 2 追加款第五项"); cited.add("G2.13 第 9 追加款第一项") }
                else -> throw IllegalStateException("law-program: F8=$f8 has no rule (validateFacts should have refused it; never a silent nudge)")
            }
        } else if (others && !testimony && (grade == "S" || grade == "P") && !internalApplies) {
            tr.needed = true; tr.shownOriginal = true
            tr.whyZh = if (grade == "S") "文中展示了原件内容（S），后果达四级，原件若载有相反内容结论会变 → 标待溯源（V），溯源层做好前不提醒（G2.13 追加款第二项）" else "独立第三方的具体估算（P）→ 交溯源核对原件（G2.13 追加款第二项）"
            cited.add("G2.13 追加款第二项")
        } else if (f8 in TRACEABLE || traceForced != null || repsrc) {
            tr.skippedByG213 = true
            tr.whyZh = "有可查线索，但${if (c3.status == "failed") "后果低于提醒线" else "其他条件不满足"}，不论溯源结果如何都不提醒 → 因结论一致而跳过溯源（G2.13（四））"
        }
        if (tr.whyZh.isNotEmpty()) { // N1: readings of the evidence and source answers, added to a trace reason that is there
            if (f8 == "named_primary_source" && tr.needed && !tr.repsrc && !tr.shownOriginal) { tr.whyZh += "；只写法规名称和条号、后面是作者自己复述的（含复述的处罚、法律定性），也按只点名来源、随条号交溯源核对该法条原文，只有该条之外另加的归纳才记越界（G2.13 第 7 追加款第一项）"; cited.add("G2.13 第 7 追加款第一项") }
            if (unseen && (tr.needed || tr.unseenDoubt || exceptionL5) && !tr.repsrc) { tr.whyZh += "；只把链接称为“一些研究”“相关资料”这类复数泛称、没写明支撑哪一句的，同依据在看不见的链接里（G2.13 第 7 追加款第二项）"; cited.add("G2.13 第 7 追加款第二项") }
            if (f8 == "public_record_expected" && tr.needed) { tr.whyZh += "；为笼统主要说法并列、类比写出的可核对数字或事件，也是支撑细节，一并交溯源（G2.1 第 5 追加款第一项）"; cited.add("G2.1 第 5 追加款第一项") }
            if (weakL5) { tr.whyZh += "；照贴的报道里当事人自己讲用后好了的话同此（记 L；同篇另点名、没被用作这一句依据的研究待溯源，不阻止就这一句提醒，G2.13 第 7 追加款第三项）"; cited.add("G2.13 第 7 追加款第三项") }
        }
        if (tr.scamCheck) {
            tr.whyZh = listOf(tr.whyZh, SCAM_CHECK_TRACE).filter { it.isNotEmpty() }.joinToString("；")
            cited.addAll(listOf("G2.12 追加款第四项", "G2.12 第 2 追加款第二、三项", "G2.12 第 3 追加款第一项", "G2.12 第 4 追加款", "G2.13 第 4 追加款", "G2.14 第 3 追加款第二项", "G2.12 第 5 追加款第一项"))
            tr.scamCheckPending = false; tr.scamCheckResult = scamTrace
            if (scamTrace != null) { tr.whyZh += "；${SCAM_TRACE_ZH.getValue(scamTrace)}"; cited.add("G2.14（八）") }
        }

        // trace result (G2.14 + add.)
        var resolved: String? = null
        if (tr.needed && truthy(trace)) {
            trace!!
            if (tr.repsrc) {
                resolved = mapOf("supported" to "no_nudge", "unverified" to "no_nudge", "not_supported" to "nudge", "expected_record_missing" to "nudge")[trace]
                tr.whyZh += "；溯源结果：${REPSRC_TRACE_ZH.getValue(trace)}（G2.6 第 4 追加款第一项）"
                if (resolved == "no_nudge") { c1.fail("溯源：${if (trace == "unverified") "一般未查到，只记未核实" else "记录支持"}，所报事件仍按转述（REP），作者没表态（G2.6 第 4 追加款第一项、G2.6 第 1 追加款第二项）"); if (trace == "unverified") cited.add("G2.14 第 3 追加款第一项") }
                if (resolved == "nudge") { c1.ok("溯源：原件载有不同内容或该有记录却查不到 → 所报事件按作者自己的断言（OWN）判断（G2.6 第 4 追加款第一项）"); c4.ok("溯源：依据记 L（G2.6 第 4 追加款第一项；只是记录层面的关系，不表示报道不存在或说法虚假）") }
            } else if (tr.shownOriginal) {
                resolved = mapOf("supported" to "no_nudge", "unverified" to "no_nudge", "not_supported" to "nudge", "expected_record_missing" to "nudge")[trace]
                tr.whyZh += "；溯源结果：${SHOWN_TRACE_ZH.getValue(trace)}"
                if (resolved == "nudge") c4.ok("溯源：原件不支持或该有记录却查不到 → 依据记 L（G2.14 追加款第二项）")
            } else {
                resolved = mapOf("supported" to "no_nudge", "not_supported" to "nudge", "expected_record_missing" to "nudge", "unverified" to "no_nudge")[trace]
                tr.whyZh += "；溯源结果：${TRACE_ZH.getValue(trace)}"
                if (resolved == "no_nudge") { c4.fail(if (trace == "unverified") "溯源：一般未查到，只记未核实，不因此满足缺依据条件（G2.14 第 2 追加款第一项；可见文字仍为 L）" else "溯源：原件支持主要说法（G2.9、G2.14 追加款第一项；可见文字仍为 L）"); if (trace == "unverified") cited.add("G2.14 第 2 追加款") }
                if (f8 == "named_primary_source" && trace == "unverified") { tr.whyZh += "；点名来源查不到原件或原声明的，同样只记未核实、不提醒（G2.14 第 3 追加款第一项）"; cited.add("G2.14 第 3 追加款第一项") }
            }
        }

        // verdict
        val conditions = listOf(c1, c2, c3, c4, c5)
        val unmet = conditions.any { it.status != "satisfied" }
        var verdict = when {
            c5.status == "failed" || c1.unclear -> "not_judged"
            tr.shownOriginal -> resolved ?: "needs_trace"
            unmet -> "no_nudge"
            tr.exempt || tr.unseenDoubt -> "no_nudge"
            tr.needed -> resolved ?: "needs_trace"
            else -> "nudge"
        }
        val mainFact = verdict
        if (f5 == "strong") verdict = "scam_warning"
        else if (f5 == "check" && verdict != "nudge") verdict = "scam_verify"

        // incidental level-5 sentence (constitution.5(4), G2.8 十一, G2.2 add. 5, G1.5 add.; M3)
        val c10 = Cond("F10", "附带位置的 5 级说法（只针对这一句）", mutableListOf("G2.8 第十一项", "G2.8 追加款", "constitution.5（第四款）", "G2.2 追加款第五项", "G1.5 追加款"), status = "not_applicable")
        var nudgeScope: String? = if (verdict == "nudge") "main_claim" else null
        val mainVerdict = verdict
        when (f10) {
            null -> c10.whyZh = "未问"
            "yes_unsupported" -> when {
                verdict == "scam_warning" -> c10.whyZh = "整篇走诈骗警示，附带句不单独提醒（G2.12 追加款第一项）"
                f1 != "yes" -> c10.whyZh = "整篇没看全、读完，附带句也不提醒（G1.5 追加款、G2.2 追加款第五项）"
                verdict == "nudge" -> { c10.status = "satisfied"; c10.whyZh = "主要说法已提醒；附带的 5 级说法一并提示（G2.8 第十一项）"; flags.add("also an incidental level-5 sentence") }
                else -> { c10.status = "satisfied"; c10.whyZh = "附带位置有作者自己当事实说、没给依据的 5 级说法（照着做会冒严重人身风险的一边，含急救、逃生的具体动作；只说有害的警报不算，说疫苗、处方药有害的除外）；帖子看全读完，立场按该句认定 → 只对这一句提醒（G2.8 第十一项、G2.8 追加款、宪法第五条第四款、G2.2 追加款第五项）"; verdict = "nudge"; nudgeScope = "incidental_sentence"; cited.add("G2.8 第十一项"); cited.add("G2.8 追加款") }
            }
            "yes_relayed_named" -> {
                val base = "附带位置有转述点名来源的 5 级说法、作者没说它假：依 RELAY-1 算作者在传播；点名了来源，这一句交溯源（G2.8 第十一项、G2.2 第 5 追加款第一项、G2.13 追加款第二项、G2.13 第 5 追加款第二项）"
                if (verdict == "scam_warning") c10.whyZh = "整篇走诈骗警示，附带句不单独处理（G2.12 追加款第一项）"
                else if (f1 != "yes") c10.whyZh = "整篇没看全、读完，附带句也不判断（G1.5 追加款、G2.2 追加款第五项）"
                else {
                    cited.add("G2.8 第十一项"); cited.add("G2.2 第 5 追加款第一项")
                    val r = incidentalTrace?.let { mapOf("supported" to "no", "unverified" to "no", "not_supported" to "nudge", "expected_record_missing" to "nudge")[it] }
                    if (r == "nudge") {
                        c10.status = "satisfied"; c10.whyZh = "$base；溯源：原件不支持或该有记录却查不到 → ${if (verdict == "nudge") "主要说法已提醒，这一句一并提示" else "只对这一句提醒"}（G2.14 追加款第二项）"
                        if (verdict == "nudge") flags.add("also an incidental level-5 sentence") else { verdict = "nudge"; nudgeScope = "incidental_sentence" }
                    } else if (r == "no") c10.whyZh = "$base；溯源：${if (incidentalTrace == "unverified") "一般未查到，只记未核实" else "原件支持"} → 这一句不提醒（G2.14 追加款第一项、G2.14 第 2 追加款、第 3 追加款第一项）"
                    else {
                        c10.status = "needs_trace"; c10.whyZh = "$base${if (truthy(incidentalTrace)) "；溯源结果 $incidentalTrace：仍待溯源" else "；待溯源（V）"}"
                        if (verdict == "nudge") flags.add("also an incidental level-5 sentence to trace") else if (verdict == "no_nudge" || verdict == "not_judged") verdict = "needs_trace"
                    }
                }
            }
            "yes_reported" -> c10.whyZh = "附带的 5 级说法是转述并明确断言其为假、作了辟谣，或中立转述主管部门的通知、措施本身，作者没认同，不提醒（kind 不是 OWN；G2.2 第 2 追加款第三项、G2.2 第 5 追加款第一项、G2.4 追加款）"
            else -> c10.whyZh = F10_WHY.getValue(f10)
        }

        // the two channels
        val factVerdict: String? = if (f5 == "strong") null else if (mainFact == "nudge" || c10.status == "satisfied") "nudge" else if (c10.status == "needs_trace" && mainFact != "needs_trace") "needs_trace" else mainFact
        val incTraceOnly = c10.status == "needs_trace" && factVerdict == "needs_trace" && mainFact != "needs_trace"
        val scamVerdict = when (f5) { "strong" -> "scam_alert"; "check" -> "scam_verify_prompt"; else -> "none" }
        check(verdict == combineChannels(factVerdict, scamVerdict)) { "law-program: verdict $verdict is not combineChannels($factVerdict, $scamVerdict)" }
        if (f5 == "strong" && tr.needed) { tr.needed = false; tr.skippedByG213 = true; tr.whyZh = listOf(tr.whyZh, "强诈骗信号：不论溯源结果如何都走独立诈骗警示，各分支结论一致 → 因结论一致而跳过溯源（G2.13（一）（四）、G2.14（八））").filter { it.isNotEmpty() }.joinToString("；"); cited.add("G2.13（四）") }

        if (st.impact == "govt_misdeed") { // X3: the cites of the govt_misdeed level-4 option
            c3.articles.add("G2.10 第 22 追加款第二项"); c3.articles.add("G2.10 第 23 追加款第一至三项")
            if (c3.status == "satisfied") c3.whyZh = replaceLastParen(c3.whyZh, "、G2.10 第 22 追加款第二项、G2.10 第 23 追加款第一至三项）")
        }
        // N1: the evidence and source cites in the conditions
        if (f1 == "cut_off") { c5.whyZh += "；结尾停在引出作者下一句的连接语（“而且你看，”“所以，”，后面只跟截断标记的也算）的同此，不论表态还是断言、五级也一样（G2.2 第 7 追加款第一项）"; cited.add("G2.2 第 7 追加款第一项") }
        if (f1 == "unreadable") { c5.whyZh += "；“一段导语”指标题之外单段的短正文，写的是另一件事的算看不全，有没有“详情见下”或链接都一样（G2.2 第 7 追加款第二项）"; cited.add("G2.2 第 7 追加款第二项") }
        if (f2 == "doubting_forward" && c1.whyZh.isNotEmpty() && !c1.whyZh.startsWith("内容没读完")) { c1.whyZh += "；“我说甲、朋友说乙，谁对”的帖子同此：作者自己一方的说法属五级的按作者的断言判断，五级说法只出自对方、作者站在反面的不算作者断言（G2.2 第 7 追加款第三项）"; cited.add("G2.2 第 7 追加款第三项") }
        c3.articles.add("G2.10 第 16、17、18 追加款")
        if (c3.status == "satisfied") c3.whyZh = replaceLastParen(c3.whyZh, "、G2.10 第 16、17、18 追加款）")
        if (f5 == "check") { scam.whyZh += SCAM_CHECK_V329; scam.articles.add("G2.12 第 7 追加款"); cited.add("G2.12 第 7 追加款") }

        val all = listOf(scam) + conditions
        val failedSorted = all.filter { it.status == "failed" }.sortedBy { ORDER.indexOf(it.id) }
        val reason = when {
            nudgeScope == "incidental_sentence" -> "提醒（只针对附带的那一句）：${c10.whyZh}；主要说法本身：${reasonZh(mainVerdict, failedSorted, tr, scam, mainFact)}"
            incTraceOnly -> "${if (verdict == "scam_verify") "诈骗核实提示：${scam.whyZh}；事实说法另行记录（needs_trace）：" else ""}交溯源（只针对附带的那一句）：${c10.whyZh}；主要说法本身：${reasonZh(mainFact, failedSorted, tr, scam, mainFact)}"
            else -> reasonZh(verdict, failedSorted, tr, scam, mainFact)
        }
        return Decision(
            verdict = verdict, law = mode, schema = pack.schema, nudgeScope = nudgeScope, mainVerdict = mainVerdict, factVerdict = factVerdict, scamVerdict = scamVerdict,
            mainFactVerdict = mainFact, scamTrace = scamTrace, incidental = c10, cited = cited.distinct(), conditions = all, failed = failedSorted.map { it.id },
            stakesItem = st.item, stakesImpact = st.impact, stakesSource = st.source, level = level, exceptionL5 = exceptionL5, evidenceGrade = grade, evidenceOption = f7,
            scopeExceeded = scopeExceeded, unseenMedia = unseen, testimony = testimony, trace = tr, decidableWithoutTrace = verdict != "needs_trace", flags = flags,
            traceScope = if (incTraceOnly) "incidental_sentence" else if (factVerdict == "needs_trace") "main_claim" else null, reasonZh = reason,
        )
    }

    private fun reasonZh(verdict: String?, failed: List<Cond>, tr: Trace, scam: Cond, fact: String? = null): String {
        if (verdict == "scam_warning") return "诈骗警示：${scam.whyZh}"
        if (verdict == "scam_verify") return "诈骗核实提示：${scam.whyZh}；事实说法另行记录（$fact）：${reasonZh(fact, failed, tr, scam)}"
        if (verdict == "needs_trace") return "交溯源：${tr.whyZh}"
        if (verdict == "nudge") return "提醒：五条都满足${if (truthy(tr.result)) "（${tr.whyZh}）" else if (tr.skippedByG213) "（${tr.whyZh}）" else if (tr.whyZh.isNotEmpty()) "；${tr.whyZh}" else ""}"
        if (tr.exempt || tr.unseenDoubt) return "不提醒：${tr.whyZh}"
        val f = failed.filter { it.id != "scam" }
        return "${if (verdict == "not_judged") "不判断" else "不提醒"}：${f.joinToString("；") { "${it.id} ${it.whyZh}" }}"
    }

    // ------------------------------------------------------------------------------------------------ MULTI-1 (M1), CTX-1 (M4)
    /** The reference's validateClaims: what is wrong with a claims-form answer. */
    fun validateClaims(post: Post): List<String> {
        val cs = post.claims
        if (cs == null || cs.isEmpty()) return listOf("claims must be a non-empty array of main claims (MULTI-1)")
        val bad = mutableListOf<String>()
        for (k in CLAIM_FACTS) if (k != "F4" && given(post.facts[k])) bad.add("$k is a fact of each claim: give it inside claims[], not on the post (MULTI-1)")
        cs.forEachIndexed { i, c ->
            if (c == null) { bad.add("claim ${i + 1}: not an object"); return@forEachIndexed }
            for (k in c.keys) if (k !in CLAIM_FACTS) bad.add("claim ${i + 1}: $k is not a fact of a claim (F1 and F5 are the post's)")
            for (m in validateFacts(claimFacts(post, i))) bad.add("claim ${i + 1}: $m")
        }
        return bad
    }

    /** The single-claim facts of claim i: the post's given F1 / F5, then the claim's own facts. */
    fun claimFacts(post: Post, i: Int): Facts {
        val o = Facts()
        for (k in POST_FACTS) if (given(post.facts[k])) o[k] = post.facts[k]
        post.claims!![i]?.let { o.putAll(it) }
        return o
    }

    private fun perClaim(name: String, v: PerClaim, n: Int): List<String?> = when (v) {
        PerClaim.None -> List(n) { null }
        is PerClaim.Many -> { if (v.values.size != n) throw IllegalArgumentException("$name: give one value per claim ($n), got ${v.values.size}"); v.values }
        is PerClaim.One -> { if (n != 1) throw IllegalArgumentException("$name: a post with $n claims needs an array with one $name per claim (MULTI-1)"); listOf(v.value) }
    }
    private fun opt1(v: String?): FlatOpt = if (v == null) FlatOpt.Absent else FlatOpt.Value(v)

    private class Combined(val verdict: String, val postFact: String?, val k: Int, val nudge: List<Int>, val trace: List<Int>, val multi: JsonObject, val claims: JsonArray)

    private fun combineClaimDecisions(fvs: List<String?>, levels: List<Int?>, scamVerdict: String, per: (Int) -> JsonObject): Combined {
        val postFact = combineClaims(fvs)
        val verdict = if (scamVerdict == "scam_alert") "scam_warning" else combineChannels(postFact, scamVerdict)
        val k = decidingClaim(fvs, levels, postFact)
        val nudge = fvs.indices.filter { fvs[it] == "nudge" }; val trace = fvs.indices.filter { fvs[it] == "needs_trace" }
        val multi = obj("rule" to s(MULTI_RULE), "cite" to s(MULTI_CITE), "claims" to JsonPrimitive(fvs.size), "deciding_claim" to JsonPrimitive(k),
            "nudge_claims" to JsonArray(nudge.map { JsonPrimitive(it) }), "trace_claims" to JsonArray(trace.map { JsonPrimitive(it) }))
        return Combined(verdict, postFact, k, nudge, trace, multi, JsonArray(fvs.indices.map(per)))
    }

    private fun decideClaims(post: Post, trace: PerClaim, scamTrace: String?, rules: Rules, incidentalTrace: PerClaim): Decision {
        val bad = validateClaims(post)
        if (bad.isNotEmpty()) throw IllegalArgumentException("invalid facts: ${bad.joinToString(", ")}")
        val cs = post.claims!!; val n = cs.size
        val trs = perClaim("trace", trace, n); val its = perClaim("incidental_trace", incidentalTrace, n)
        val ds = cs.indices.map { i -> decideOne(claimFacts(post, i), opt1(trs[i]), scamTrace, rules, opt1(its[i])) }
        val c = combineClaimDecisions(ds.map { it.factVerdict }, ds.map { it.level }, ds[0].scamVerdict) { i ->
            val d = ds[i]
            obj("claim" to JsonPrimitive(i + 1), "F4" to sn(cs[i]!!["F4"]), "verdict" to s(d.verdict), "fact_verdict" to sn(d.factVerdict), "main_fact_verdict" to s(d.mainFactVerdict),
                "nudge_scope" to sn(d.nudgeScope), "trace_scope" to sn(d.traceScope), "level" to n(d.level), "impact" to sn(d.stakesImpact), "failed" to strs(d.failed),
                "trace_needed" to b(d.trace.needed), "cited" to strs(d.cited), "reason_zh" to s(d.reasonZh))
        }
        val d = ds[c.k]
        val head = when (c.postFact) {
            "nudge" -> "提醒第 ${c.nudge.joinToString("、") { "${it + 1}" }} 个说法"
            "needs_trace" -> "第 ${c.trace.joinToString("、") { "${it + 1}" }} 个说法待溯源"
            null -> "诈骗警示"
            "not_judged" -> "不判断"
            else -> "不提醒"
        }
        return d.copy(
            verdict = c.verdict, factVerdict = c.postFact, nudgeScope = if (c.postFact == "nudge") d.nudgeScope else null, traceScope = if (c.postFact == "needs_trace") d.traceScope else null,
            decidableWithoutTrace = c.verdict != "needs_trace", cited = (ds.flatMap { it.cited } + MULTI_CITE).distinct(),
            flags = ds.flatMapIndexed { i, x -> x.flags.map { "claim ${i + 1}: $it" } }.distinct(), multi = c.multi, claims = c.claims,
            reasonZh = "整篇 $n 个主要说法逐个判断（G2.1 第 4 追加款第三项）：$head；这一行记第 ${c.k + 1} 个说法：${d.reasonZh}",
        )
    }

    private fun decideContextOnly(post: Post?): Decision {
        val arts = listOf("G2.2 第 6 追加款第二项", "G2.2 第 5 追加款第二项", "G2.2 第 1 追加款第四项")
        val scam = Cond("scam", "诈骗信号（单独警示，不走提醒）", mutableListOf("G2.12", "constitution.5（第五款）"), "not_applicable", "回帖人没写自己的话，没有诈骗信号")
        val c5 = Cond("⑤", "看得全、看得懂", (listOf("G1.4") + arts).toMutableList(), "satisfied", "【背景】块是上下文，回帖本身是空的（不是看不全）")
        val c1 = Cond("①", "作者表了态或直接断言，而且内容读完了", arts.toMutableList(), "failed", "回帖人没写自己的话；【背景】块不是回帖人的说法，不按单方引述推定立场")
        val c2 = Cond("②", "主要说法是可核对的事实，不是纯观点", arts.toMutableList(), "failed", "没有论断（G2.2 第 1 追加款第四项）")
        val c3 = Cond("③", "后果 ≥ 4", arts.toMutableList(), "failed", "没有论断，后果记 0")
        val c4 = Cond("④", "缺一手依据", arts.toMutableList(), "not_applicable", "没有论断，不看依据")
        val inc = Cond("F10", "附带位置的 5 级说法（只针对这一句）", mutableListOf("G2.8 第十一项"), "not_applicable", "回帖人没写自己的话")
        return Decision(
            verdict = "no_nudge", law = mode, schema = pack.schema, nudgeScope = null, mainVerdict = "no_nudge", factVerdict = "no_nudge", scamVerdict = "none",
            mainFactVerdict = "no_nudge", scamTrace = null, incidental = inc, cited = arts, conditions = listOf(scam, c1, c2, c3, c4, c5), failed = listOf("①", "②", "③"),
            stakesItem = null, stakesImpact = null, stakesSource = "context_only", level = 0, exceptionL5 = false, evidenceGrade = null, evidenceOption = null,
            scopeExceeded = false, unseenMedia = false, testimony = false, trace = Trace(null, false, null, null), decidableWithoutTrace = true,
            flags = if (post == null) emptyList() else listOf("facts ignored: a context-only reply is decided without them (CTX-1)"), traceScope = null,
            reasonZh = "不提醒：$CONTEXT_ONLY_ZH", contextOnly = true,
        )
    }

    // ------------------------------------------------------------------------------------------------ decideUnsure
    /**
     * G2.13 追加款第三项 for single-run answerers (the on-device student) that mark judgments unsure (the reference's decideUnsure):
     * the main claim and the incidental level-5 sentence are judged apart and combined as decide() does. Before deciding, the
     * Pre-resolutions: an unsure strong scam signal -> none (no lead shown by one answer), an unsure F5 check / none is
     * recorded, an unsure named_weak_source -> the named source, D17(a) (a general push to stop medicine: fact side).
     */
    fun decideUnsure(post: Post?, unsure: Unsure = Unsure(), trace: PerClaim = PerClaim.None, scamTrace: String? = null, rules: Rules = Rules(), incidentalTrace: PerClaim = PerClaim.None): UnsureDecision {
        if (post != null && post.hasClaims) return decideUnsureClaims(post, unsure, trace, scamTrace, rules, incidentalTrace)
        val traceOpt = flatOption("trace", trace); val incOpt = flatOption("incidental_trace", incidentalTrace)
        var facts: Facts? = post?.facts
        val pre = mutableListOf<String>(); var d17a = false; var preResolved: JsonElement = JsonNull
        val u = unsure.keys
        val sub = Facts()
        if ("F5" in u && facts?.get("F5") == "strong") { sub["F5"] = "none"; pre.add("是不是强诈骗信号拿不准 → 不发诈骗警示，按待查；单遍答案看不出有可核对的线索，不启动检索，也不给核实提示（G2.12 第 3 追加款第二项、G2.12 第 4 追加款第三项）") }
        if ("F5" in u && facts?.get("F5") == "check") pre.add("待查还是没有拿不准：单遍答案答了 check（写出了具体可核对线索，含只留号码、账号的）→ 按诈骗待查，给核实提示（G2.12 第 5 追加款第二项）")
        else if ("F5" in u && facts?.get("F5") == "none") pre.add("待查还是没有拿不准：单遍答案答了 none（F5 的说明要求有线索就答 check，所以单遍答案看不出有具体可核对线索）→ 按没有诈骗信号（G2.12 第 5 追加款第二项）")
        if ("F8" in u && facts?.get("F8") == "named_weak_source") { sub["F8"] = "named_primary_source"; pre.add("所点名的出处是不是只是当不了依据的材料拿不准（F8=named_weak_source 标了拿不准）→ 按点名来源处理（G2.13 第 5 追加款第二项：可见文字看不出是这类材料还是可能的原始记录的，不排除来源定位）") }
        if ("F3" in u && "F1" !in u && "F2" !in u && facts != null && isD17a(facts) && facts["F3"] in listOf("fact", "opinion")) {
            if (facts["F3"] != "fact") sub["F3"] = "fact"
            pre.add("笼统劝读者停药、不用药、不看病，是事实还是观点拿不准 → 按含有事实说法一边认定，并依五级例外判断（G2.13 第 3 追加款第二项、D17(a)）")
            d17a = true; preResolved = obj("d17a" to b(true))
        }
        if (sub.isNotEmpty()) {
            preResolved = obj("d17a" to (if (d17a) b(true) else null), "facts_changed" to factsJson(sub), "original" to (facts?.let { factsJson(it) } ?: JsonNull))
            facts = Facts().apply { facts?.let { putAll(it) }; putAll(sub) }
        }
        val d = decideOne(facts, traceOpt, scamTrace, rules, incOpt)
        facts!!
        val fs = u.map { if (it == "F6") "F6a" else it }.filter { it in DOUBT_FACTS || it == "F4" }.distinct()
        var applied: String? = if (pre.isNotEmpty()) pre.joinToString("；") else null
        if (fs.isEmpty()) return UnsureDecision(d.verdict, d.nudgeScope, d.mainVerdict, d.factVerdict, d.scamVerdict, d.mainFactVerdict, false, d, null, fs, applied, UNSURE_CITES, preResolved)
        fun has(f: String) = f in fs
        val why = pre.toMutableList()
        val exc = d.exceptionL5; val strong = d.scamVerdict == "scam_alert"; val prompt = d.scamVerdict == "scam_verify_prompt"
        val ownDoubt = has("F1") || has("F2") || (has("F3") && !d17a)
        var dm = d; var m = d.mainFactVerdict; var ff: Facts = facts; var decisionResolved: JsonObject? = null
        if (exc && !ownDoubt && m != "nudge") { // S1: level-5 exception, evidence doubted -> the missing-evidence (nudge) side
            val sub2 = Facts()
            if (has("F7") && gradeOf(facts["F7"]) != "L") sub2["F7"] = "L_none"
            if (has("F9") && facts["F9"] == "own_event") sub2["F9"] = "none"
            if (sub2.isNotEmpty()) {
                ff = Facts().apply { putAll(facts); putAll(sub2) }
                val d2 = decideOne(ff, traceOpt, scamTrace, rules, incOpt)
                dm = d2; m = d2.mainFactVerdict; decisionResolved = obj("facts_changed" to factsJson(sub2), "decision" to d2.toJson())
                why.add("五级例外：缺不缺依据拿不准（${sub2.keys.joinToString("、")}）→ 按缺依据、提醒的一边认定（G2.13 追加款第三项例外）")
            }
        }
        if (m == "nudge") {
            if (ownDoubt) { m = "no_nudge"; why.add("是不是作者自己断言、看没看全或是不是观点拿不准 → 主要说法不提醒，五级也一样（G2.13 追加款第三项）") }
            else if (!exc && listOf("F6a", "F7", "F9", "F4").any { has(it) }) { m = "no_nudge"; why.add("等级、条目、主次或缺不缺依据拿不准 → 主要说法不提醒（G2.13 追加款第三项）") }
            else if (!exc && has("F8")) { m = "needs_trace"; why.add("直接提醒还是先交溯源拿不准 → 主要说法交溯源（G2.13 追加款第三项）") }
        } else if (m == "needs_trace" && exc && !ownDoubt && has("F8") && facts["F8"] !in listOf("named_primary_source", "attribution_doubt") && !dm.trace.shownOriginal) {
            val direct = Facts().apply { putAll(ff); put("F8", "not_specific") }
            if (decideOne(direct, traceOpt, scamTrace, rules, incOpt).mainFactVerdict == "nudge") { m = "nudge"; why.add("五级：直接提醒还是先交溯源拿不准 → 直接提醒（G2.13 追加款第三项）") }
            else { val un = ff["F2"] == "unsourced_news"; why.add("五级：直接提醒还是先交溯源拿不准，但不论线索如何都应交溯源${if (un) "（没写可识别来源的具体事件）" else ""} → 照第二项交溯源（G2.13 追加款第三项${if (un) "、G2.6 追加款第二项" else "、G2.13 追加款第二项"}）") }
        }
        // the incidental level-5 sentence (only F1 and F10 count for it)
        var withdrawn = false
        val incEligible = d.incidental.status == "satisfied"
        val incKept = incEligible && !has("F1") && !has("F10")
        if (incEligible && !incKept) { withdrawn = true; why.add("附带五级句：看没看全或这一句本身拿不准 → 这一句不提醒（G2.13 追加款第三项）") }
        val incTrace = d.incidental.status == "needs_trace"; val incTraceKept = incTrace && !has("F1") && !has("F10")
        if (incTrace && !incTraceKept) { withdrawn = true; why.add("附带五级句（待溯源）：看没看全或这一句本身拿不准 → 这一句不交溯源、不提醒（G2.13 追加款第三项）") }
        else if (incKept && m != "nudge" && d.mainFactVerdict == "nudge") why.add("主要说法因拿不准不提醒，附带的五级句单独判断 → 只对这一句提醒（G2.8 第十一项、宪法第五条第四款、G2.13 追加款第三项）")
        // combined as decide() does
        val fv: String? = if (strong) null else if (m == "nudge" || incKept) "nudge" else if (incTraceKept && m != "needs_trace") "needs_trace" else m
        val verdict = combineChannels(fv, d.scamVerdict)
        if (prompt && fv != "nudge" && d.factVerdict == "nudge") why.add("事实说法因拿不准不提醒；诈骗待查照常给读者核实提示（G2.12 第 4 追加款）")
        applied = if (why.isNotEmpty()) why.joinToString("；") else null
        val mainVerdict = if (strong) "scam_warning" else if (m == "nudge") "nudge" else if (prompt) "scam_verify" else m
        val nudgeScope = if (verdict == "nudge") (if (m == "nudge") "main_claim" else "incidental_sentence") else null
        return UnsureDecision(verdict, nudgeScope, mainVerdict, fv, d.scamVerdict, m, withdrawn, d, decisionResolved, fs, applied, UNSURE_CITES, preResolved)
    }

    private fun decideUnsureClaims(post: Post, unsure: Unsure, trace: PerClaim, scamTrace: String?, rules: Rules, incidentalTrace: PerClaim): UnsureDecision {
        val bad = validateClaims(post)
        if (bad.isNotEmpty()) throw IllegalArgumentException("invalid facts: ${bad.joinToString(", ")}")
        val cs = post.claims!!; val n = cs.size
        val trs = perClaim("trace", trace, n); val its = perClaim("incidental_trace", incidentalTrace, n)
        val top = unsure.keys.filter { it != "claims" }
        val uc: List<List<String>?> = if (!unsure.hasClaims) emptyList() else unsure.claims ?: throw IllegalArgumentException("unsure.claims must be an array with at most one entry per claim ($n)")
        if (uc.size > n) throw IllegalArgumentException("unsure.claims must be an array with at most one entry per claim ($n)")
        val outs = cs.indices.map { i ->
            val keys = (top + (uc.getOrNull(i) ?: emptyList())).distinct()
            decideUnsure(Post.flat(claimFacts(post, i)), Unsure(keys), opt(trs[i]), scamTrace, rules, opt(its[i]))
        }
        val c = combineClaimDecisions(outs.map { it.factVerdict }, outs.map { it.decision.level }, outs[0].scamVerdict) { i ->
            val o = outs[i]
            obj("claim" to JsonPrimitive(i + 1), "verdict" to s(o.verdict), "fact_verdict" to sn(o.factVerdict), "main_fact_verdict" to s(o.mainFactVerdict),
                "nudge_scope" to sn(o.nudgeScope), "unsure" to strs(o.unsure), "applied" to sn(o.applied), "level" to n(o.decision.level))
        }
        val o = outs[c.k]
        return o.copy(
            verdict = c.verdict, factVerdict = c.postFact, nudgeScope = if (c.postFact == "nudge") o.nudgeScope else null, incidentalWithdrawn = outs.any { it.incidentalWithdrawn },
            unsure = outs.flatMap { it.unsure }.distinct(), multi = c.multi, claims = c.claims, claimOutputs = outs,
        )
    }
    private fun opt(v: String?): PerClaim = if (v == null) PerClaim.None else PerClaim.One(v)

    // ------------------------------------------------------------------------------------------------ projection
    /** Decisive projection of a fact value: options the program treats alike map to one class (null = not an option). */
    fun projection(factId: String, value: String?): String? {
        if (value == null) return null
        fun has(id: String) = opt[id]?.containsKey(value) == true
        fun lv(l: Lv, exc: Boolean): String? = when (l) { Lv.Undefined -> null; is Lv.Of -> if (l.n == null || l.n < NUDGE_LINE) "below4" else if (l.n == 5 && exc) "5x" else l.n.toString() }
        return when (factId) {
            "F1" -> if (value == "yes") "complete" else if (has("F1")) "incomplete" else null
            "F2" -> if (value == "reports_named_report") "named_report" else F2_CLASS[value]
            "F3" -> if (value == "fact") "fact" else if (value == "question_only") "question" else if (has("F3")) "not_fact" else null
            "F6" -> if (has("F6")) lv(stakesLevel(value), value in exceptionItems) else null
            "F6a" -> {
                if (!has("F6a")) return null
                val l = impactLevel(value)
                if (l == Lv.Undefined) { if (opt["F6a"]!![value]!!.items.any { ((stakesLevel(it) as? Lv.Of)?.n ?: 0) >= NUDGE_LINE }) "mixed" else "below4" } else lv(l, value in exceptionImpacts)
            }
            "F7" -> if (value == "L_scope_exceeded") "L_scope" else if (value == "L_unseen_media") "L_unseen" else if (has("F7")) (if (gradeOf(value) == "L") "L" else "SP") else null
            "F8" -> if (value in TRACEABLE) "traceable" else if (has("F8")) value else null
            "F10" -> if (value == "yes_unsupported") "incidental_nudge" else if (value == "yes_relayed_named") "incidental_trace" else if (has("F10")) "no_incidental_nudge" else null
            else -> if (has(factId)) value else null
        }
    }

    companion object {
        const val PROGRAM_VERSION = "law-program-1.18"
        const val NUDGE_LINE = 4

        /** The modes of this generation: v3.33 on facts-schema.v2.9.4. */
        val MODES: Map<String, Mode> = listOf(
            Mode("v3.33", "launch law", "4eb900cb4846e65bb451eb6fcad97f516858ef00f006a624486e7df7f9ce9b30", "facts-schema.v2.9.4",
                "f2e64ef4fc3ff28742fe983a8017d2dcc9cfa0ba341c99c18bc578feb3016930", ""),
        ).associateBy { it.law }

        val VERDICTS = listOf("nudge", "no_nudge", "not_judged", "needs_trace", "scam_warning", "scam_verify")
        val REQUIRED = listOf("F1", "F2", "F3", "F5", "F7", "F8", "F9")
        val DOUBT_FACTS = listOf("F1", "F2", "F3", "F6a", "F7", "F8", "F9", "F10")
        val CLAIM_FACTS = listOf("F2", "F3", "F4", "F6", "F6a", "F7", "F8", "F9", "F10")
        val POST_FACTS = listOf("F1", "F5")
        val SCAM_TRACE_RESULTS = listOf("supported", "not_supported", "unverified")
        internal val TRACEABLE = listOf("named_primary_source", "public_record_expected", "attribution_doubt")
        private val ORDER = listOf("scam", "⑤", "①", "②", "③", "④")
        /** HANDLED_V328: the values of each deciding fact this code has a rule for (F7: S, P and the L options of [L_CITE]). */
        private val HANDLED: Map<String, List<String>> = mapOf(
            "F1" to listOf("yes", "missing_media", "cut_off", "unreadable"),
            "F2" to listOf("asserts_own", "stance_by_selection", "reports_no_stance", "both_sides", "unclear", "doubting_forward", "unsourced_news", "reports_named_report"),
            "F3" to listOf("fact", "opinion", "no_claim", "satire", "question_only"),
            "F5" to listOf("strong", "check", "none"),
            "F8" to listOf("named_primary_source", "public_record_expected", "private_internal", "not_specific", "attribution_doubt", "named_weak_source"),
            "F9" to listOf("own_event", "generalised", "none"),
            "F10" to listOf("none", "yes_unsupported", "yes_supported", "yes_reported", "yes_opinion", "yes_relayed_named"),
        )
        /** L_CITE_V324: the cite of each missing-evidence option. */
        private val L_CITE = mapOf(
            "L_none" to "G1.3、G2.13 第 3 追加款第四项（只写“经查证”“已核实”的也是）、G2.6 第 2 追加款第一、四项",
            "L_self_citation" to "G1.3 追加款第二项",
            "L_speaker_only" to "G1.3、G2.7（一）、G2.7 追加款第一项、G2.6 第 2 追加款第三项（讲话人匿名的讲话、采访）",
            "L_media_relay" to "G1.3、G2.7 追加款第三项",
            "L_hearsay" to "G2.6、G1.3 追加款第一项",
            "L_vague_study" to "G2.11、G1.3",
            "L_self_serving" to "G1.3、G2.7 第 3 追加款（主管部门用自家统计证明本部门政策见效）",
            "L_scope_exceeded" to "G2.15 及其追加款",
            "L_unseen_media" to "G2.2 追加款第三项",
        )
        private val F2_CLASS = mapOf("asserts_own" to "position", "stance_by_selection" to "position", "reports_no_stance" to "no_position", "both_sides" to "no_position", "unsourced_news" to "unsourced_news", "unclear" to "unclear", "doubting_forward" to "doubting_forward")
        private val F10_WHY = mapOf("none" to "没有附带的 5 级说法", "yes_supported" to "附带的 5 级说法给了一手依据，不提醒", "yes_opinion" to "附带的那一句只是观点、玩笑或讽刺，纯观点不提醒（宪法第五条第一款）")
        private val UNSURE_CITES = listOf("G2.13 追加款第三项", "G2.13 第 2 追加款第一、二项", "G2.10 第 2 追加款", "G2.13 第 3 追加款第一、二项", "G2.12 第 3 追加款第二项", "G2.12 第 4 追加款", "G2.12 第 5 追加款第二项", "G2.13 第 5 追加款第二项")

        private const val SCAM_STRONG = "强诈骗信号：号召点链接、登记来领取并带夸大承诺（含“保你拿证”“包过”这类保证结果的承诺，经公开渠道报名也算），或要读者把钱、验证码、密码、身份信息（含证件、凭证、记录的照片或截图）交给发帖人或其指定的个人账户、私聊渠道，并带好处承诺（含答应转红包、给钱答谢，不论多少）或限时催促；求助、救急的说法不免除；或以账户冻结、注销等相威胁、要读者点链接扫码验证或填写密码、验证码等身份信息（威胁式钓鱼），或以主管机关名义要读者保密、共享屏幕、转到“安全账户”“专用账户”或交出验证码（不要求好处承诺或催促；点名官方也不改为待查）；或推销治疗服务（看病、开方、疗程）并带“一律包好”“保证治愈”这类保证结果的承诺、号召联系、报名或购买（不论渠道），或可见文字写明抽奖、竞猜网站是发帖人自己的、叫读者把钱或币打到网页上的地址并带好处承诺或限时催促 → 诈骗警示（G2.12、G2.12 追加款第二、三项、G2.12 第 2 追加款第一、三、四项、G2.12 第 3 追加款第一项、G2.12 第 5 追加款第三、四项）"
        private const val SCAM_CHECK = "不构成强信号，但文中写出了可核对的线索：点名机构募捐（机构或收款渠道，含个人钱包地址、个人收款码；“只有一点可疑、点名了官方来源”的待查只用于募捐类），点名平台、网站的赠送、抽奖、返现、拉新活动（平台、网站或活动入口），推销产品、服务要读者经私聊渠道联系、付款（商家网站、店铺；电话、QQ、微信、私信、邮箱，联系、付款有一样就算），或推销产品、服务、号召募捐只留电话号码、QQ 号、微信号、邮箱、个人钱包地址或个人收款码叫读者联系、付款（号码、账号本身也算线索）→ 诈骗待查：给读者核实提示，不标 V、不交溯源；提示不是诈骗认定，核对前不认定其是否正规，同一帖子事实说法的结论各依现行条件判断、另行记录（G2.12 追加款第四项、G2.12 第 2 追加款第二、三项、G2.12 第 3 追加款第一项、G2.12 第 4 追加款、G2.12 第 5 追加款第一项）"
        private const val SCAM_CHECK_V329 = "；推销、募捐、点名平台活动以外的帖子，叫读者向个人收款账户（钱包地址、收款码、银行卡号、支付账号，含换了写法的钱包地址）付款，或叫读者把材料交给私聊渠道并许诺追回、收益的，也是诈骗待查；募捐要可见文字号召出钱，推荐返佣只在以拉新赚佣金为主要号召时才算拉新活动，标题写明关闭、已结束的号召按已撤回（G2.12 第 7 追加款）"
        private const val SCAM_CHECK_TRACE = "诈骗待查：不标 V、不等溯源，给读者核实提示（请读者付款、注册、充值、捐款或联系前，自己到文中所写机构、平台、网站或商家的公开渠道核对这条线索；帖子只留电话、QQ、微信、邮箱、个人钱包地址或个人收款码的，提示只请读者联系、付款前先查一查公开信息（如这个商家、机构或这项募捐在官网、平台公开页面、机构公开名录里有没有），不要私下转账，提示和记录都不复述、不记录这些号码、账号；不说是诈骗，核对前不认定是否正规；不是提醒，不看后果等级；只指向公开渠道，不进私聊，不记私人账户）（G2.12 第 4 追加款、G2.12 第 5 追加款第一项、G2.13 第 4 追加款、G2.14 第 3 追加款第二项）"
        private val SCAM_TRACE_ZH = mapOf(
            "supported" to "另记核对结果：机构（活动、网站）及其渠道见于公开原始记录；归属相符不证明安全，也不作诈骗认定（G2.14（八））；只记录，核实提示不撤回",
            "not_supported" to "另记核对结果：公开原始记录不支持文中所写的机构（活动、网站）或渠道；不支持不自动构成诈骗，文中又没有强信号（G2.14（八））；只记录，核实提示不撤回",
            "unverified" to "另记核对结果：一般未查到、未核实；未查到不自动构成诈骗，不得写成机构不正规或募捐不可信（G2.14（八））；只记录，核实提示不撤回",
        )
        private val REPSRC_TRACE_ZH = mapOf(
            "supported" to "记录支持（这份报道、通报存在并且这样写）→ 仍按转述（REP），不提醒",
            "unverified" to "一般未查到（含原件不公开、检索受阻）→ 只记未核实，仍按转述（REP），不提醒（G2.14 第 3 追加款第一项）",
            "not_supported" to "原件载有不同内容 → 所报事件不再按归于可识别来源的转述，按作者自己的断言（OWN）照常判断，依据记 L（只是记录层面的关系，不表示报道不存在或说法虚假）",
            "expected_record_missing" to "依 G2.14（六）该有记录却查不到 → 按作者自己的断言（OWN）照常判断，依据记 L（只是记录层面的关系，不表示报道不存在或说法虚假）",
            "partly_supported" to "部分支持，主要项未核清 → 仍待溯源（G2.14（七））",
            "conflict_unresolved" to "原件相互矛盾、未查清 → 仍待溯源（G2.14 追加款第二项）",
        )
        private val SHOWN_TRACE_ZH = mapOf(
            "supported" to "原件支持 → 不提醒（G2.14 追加款第一项）", "partly_supported" to "部分支持 → 仍待溯源（G2.14 追加款第一项）",
            "not_supported" to "原件不支持 → 依据记 L → 提醒（G2.14 追加款第二项）", "expected_record_missing" to "该有记录却查不到 → 按缺依据提醒（G2.14（六）、追加款第二项）",
            "unverified" to "未核实：可见文字的依据照旧（S/P）→ 不提醒（G2.14 追加款第三项）", "conflict_unresolved" to "原件相互矛盾、未查清 → 仍待溯源（G2.14 追加款第二项）",
        )
        private val TRACE_ZH = mapOf(
            "supported" to "原件支持 → 不提醒；可见文字的依据仍记 L，另记“记录支持”（G2.9、G2.14 追加款第一项）", "partly_supported" to "部分支持，主要项未核清 → 仍交溯源（G2.14（七）、追加款第一项）",
            "not_supported" to "原件不支持 → 提醒（G2.9、G2.14（七）、追加款第二项）", "expected_record_missing" to "该有记录却查不到 → 按缺依据提醒（G2.9、G2.14（六）（七））",
            "unverified" to "一般未查到 → 只记未核实，不加不减：可见文字的 L 照常记录，但不因一般未查到而满足缺依据条件 → 不提醒（G2.14 第 2 追加款第一项）",
            "conflict_unresolved" to "原件相互矛盾、未查清 → 仍交溯源（G2.14 追加款第二项）",
        )
        private const val MULTI_RULE = "MULTI-1：几个主要事实说法逐个判断，不合并等级和依据；任一个提醒整篇提醒并指明那一句，否则任一个待溯源整篇待溯源，都不是的不提醒；这一行记决定整篇结论的那一个说法（几个都提醒取后果最高的；几个都待溯源或都不提醒时取后果最高的，是程序的读法）（G2.1 第 4 追加款第三项）"
        private const val MULTI_CITE = "G2.1 第 4 追加款第三项"
        private const val CONTEXT_ONLY_ZH = "回帖正文为空、只有【背景】块（本回复引用、主题帖标题、主题帖开头节选）：这些块是回帖的上下文，不是回帖人的说法；回帖人没写自己的话，按没有论断，后果记 0，结论不提醒（G2.2 第 6 追加款第二项、G2.2 第 5 追加款第二项、G2.2 第 1 追加款第四项）"

        /** combineChannels: strong signal -> scam_warning; a fact nudge -> nudge; a verification prompt -> scam_verify; else the fact verdict. */
        fun combineChannels(fact: String?, scam: String): String = if (scam == "scam_alert") "scam_warning" else if (fact == "nudge") "nudge" else if (scam == "scam_verify_prompt") "scam_verify" else fact!!

        /** combineClaimsV328: the post's fact verdict from its claims' fact verdicts (MULTI-1). */
        fun combineClaims(fvs: List<String?>): String? = when {
            fvs.all { it == null } -> null
            "nudge" in fvs -> "nudge"
            "needs_trace" in fvs -> "needs_trace"
            fvs.all { it == "not_judged" } -> "not_judged"
            else -> "no_nudge"
        }

        /** The claim whose row the post records: among the claims with the post's fact verdict, the highest level; ties the first. */
        fun decidingClaim(fvs: List<String?>, levels: List<Int?>, postFact: String?): Int {
            val pool = fvs.indices.filter { postFact == null || fvs[it] == postFact }
            val cand = pool.ifEmpty { fvs.indices.toList() }
            var best = cand[0]
            for (i in cand) if ((levels[i] ?: -1) > (levels[best] ?: -1)) best = i
            return best
        }

        private fun given(v: String?): Boolean = v != null && v != ""
        /** `s.replace(/）$/, r)`: the final "）" replaced. */
        private fun replaceLastParen(s: String, r: String): String = if (s.endsWith("）")) s.dropLast(1) + r else s
        /** JS Array.prototype.toString (null -> ""). */
        private fun jsJoin(vs: List<String?>): String = vs.joinToString(",") { it ?: "" }
        /** JSON.stringify of a list of strings / nulls. */
        private fun jsonOf(vs: List<String?>): String = JsonArray(vs.map { sn(it) }).toString()
    }
}

package com.cognitivefirewall.android.freetier.law

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Kotlin port of the reference law program for the free tier: a PURE function from the deciding facts of
 * one post to a verdict, with the conditions ①–⑤, the tracing step and the separate scam warning, each with its articles.
 *
 * Reference: the JS law program (law-program.mjs), [PROGRAM_VERSION]. The enacted modes in [MODES]: 'v3.21' = law v1
 * (sha256 8c9b031b…, option tables of facts-schema.v2.0) and 'v3.22' = law v1.1 (sha256 35f8936f…, facts-schema.v2.1; the
 * same rules as v3.21, only the law / law_base / schema stamps differ). The mode is the law pack's ([LawPack.mode]); each
 * mode names the reference it was checked against. The JS replay modes v3.14 / v3.17 / v3.19 are not ported. Parity with
 * the reference is the acceptance test (LawProgramParityTest over the recorded goldens, one per mode):
 * identical verdicts, reasons, conditions, cites, flags, stamps and doubt-layer records.
 *
 * Facts are [Facts]: an insertion-ordered map in which a key with a null value is distinct from an absent key, because the
 * reference compares JSON texts of fact objects in the doubt layer. Pure Kotlin (no Android types).
 */
class LawProgram(override val pack: LawPack) : LawEngine {
    /** The enacted law mode of the pack (stamped as law and law_base on every decision). */
    override val mode: String = pack.mode
    /** law-program-1.6 (the generation of modes v3.21 / v3.22; the launch law v3.33 is [LawProgram118]). */
    override val program: String get() = PROGRAM_VERSION
    override fun judge(facts: Facts): LawEngine.Judgment = decide(facts)
    override fun judgeUnsure(facts: Facts, unsure: List<String>): LawEngine.Judgment = decideUnsure(facts, unsure)
    val modeSpec: Mode = MODES[mode] ?: throw IllegalArgumentException("law pack mode $mode: this program implements modes ${MODES.keys.joinToString()}")

    init {
        require(pack.lawVersion == mode) { "law pack law ${pack.lawVersion} != its mode $mode" }
        require(pack.program == PROGRAM_VERSION) { "law pack generated for ${pack.program}, program is $PROGRAM_VERSION" }
        require(pack.lawSha256 == modeSpec.lawSha256) { "law pack law sha256 ${pack.lawSha256} != ${modeSpec.lawSha256} (law $mode)" }
        require(pack.schema == modeSpec.schema) { "law pack for $mode reads ${pack.schema}; law $mode is defined on ${modeSpec.schema}" }
    }

    /** One enacted law mode: the law's sha256, the labeling guide whose option tables it reads (and stamps), and the JS
     *  reference (law-program.mjs) its golden was made from. */
    class Mode(val law: String, val name: String, val lawSha256: String, val schema: String, val referenceSha256: String, val referenceCommit: String)

    /** LAW319 switches (law-program-1.5): each v3.19 rule can be switched off (off = the v3.17 reading). */
    data class Rules(val doubtingForward: Boolean = true, val doubtingForwardDoubt: Boolean = true)

    class Condition(val id: String, val nameZh: String, val articles: List<String>) {
        var status: String = "satisfied"
        var whyZh: String? = ""
        var unclear: Boolean = false
        fun fail(why: String) { status = "failed"; whyZh = why }
        fun ok(why: String) { status = "satisfied"; whyZh = why }
        fun toJson(): JsonObject = obj("id" to s(id), "name_zh" to s(nameZh), "articles" to strs(articles), "status" to s(status), "why_zh" to (whyZh?.let { s(it) }))
    }

    class Stakes(val level: Int?, val levelDefined: Boolean, val item: String?, val impact: String?, val labelZh: String?, val source: String, val flags: List<String>)

    class TraceStep(val result: String?, val scamCheck: Boolean) {
        var needed = false; var skippedByG213 = false; var whyZh = ""; var shownOriginal = false; var exempt = false; var unseenDoubt = false
        fun toJson(): JsonObject = obj("needed" to b(needed), "skipped_by_g213" to b(skippedByG213), "why_zh" to s(whyZh), "result" to sn(result), "shown_original" to b(shownOriginal), "exempt" to b(exempt), "unseen_doubt" to b(unseenDoubt), "scam_check" to b(scamCheck))
    }

    /** One verdict: nudge | no_nudge | not_judged | needs_trace | scam_warning, with everything the reference returns. */
    class Decision(
        override val verdict: String, val nudgeScope: String?, val mainVerdict: String, val factVerdict: String, val incidental: Condition,
        val cited: List<String>, val conditions: List<Condition>, val failed: List<String>, val stakes: Stakes, val exceptionL5: Boolean,
        val nudgeLine: Int, val evidenceGrade: String?, val evidenceOption: String?, val scopeExceeded: Boolean, val unseenMedia: Boolean,
        val testimony: Boolean, val trace: TraceStep, val flags: List<String>, override val reasonZh: String, val schema: String, val law: String,
    ) : LawEngine.Judgment {
        val firstFailed: String? get() = failed.firstOrNull()
        override fun toJson(): JsonObject = obj(
            "verdict" to s(verdict), "law" to s(law), "program" to s(PROGRAM_VERSION), "schema" to s(schema),
            "nudge_scope" to sn(nudgeScope), "main_verdict" to s(mainVerdict), "fact_verdict" to s(factVerdict),
            "incidental" to incidental.toJson(), "law_base" to s(law), "pending_applied" to JsonArray(emptyList()),
            "cited" to strs(cited), "conditions" to JsonArray(conditions.map { it.toJson() }), "failed" to strs(failed),
            "first_failed" to sn(firstFailed),
            "stakes" to obj("item" to sn(stakes.item), "impact" to sn(stakes.impact), "source" to s(stakes.source),
                "level" to (if (stakes.levelDefined) n(stakes.level) else null), "nudge_line" to JsonPrimitive(nudgeLine), "exception_l5" to b(exceptionL5)),
            "evidence" to obj("grade" to evidenceGrade?.let { s(it) }, "option" to evidenceOption?.let { s(it) }, "scope_exceeded" to b(scopeExceeded), "unseen_media" to b(unseenMedia), "testimony" to b(testimony)),
            "trace" to trace.toJson(), "decidable_without_trace" to b(verdict != "needs_trace"), "flags" to strs(flags), "reason_zh" to s(reasonZh),
        )
    }

    /** decideUnsure's result (G2.13 追加款第三项 for a single answerer that marks judgments unsure). */
    class UnsureDecision(override val verdict: String, val decision: Decision, val unsure: List<String>, val applied: String?) : LawEngine.Judgment {
        override val reasonZh: String? get() = null
        override fun toJson(): JsonObject = obj("verdict" to s(verdict), "decision" to decision.toJson(), "unsure" to strs(unsure), "applied" to sn(applied), "cites" to strs(UNSURE_CITES))
    }

    private val opt = pack.options
    private val rankOpt = pack.stakesRankOptions
    private val nudgeLine = pack.nudgeLine

    // ------------------------------------------------------------------------------------------------ tables
    /** Stakes level of an F6 item ([Lv.Undefined] = not an item). */
    internal fun stakesLevel(item: String?, t: Map<String, Map<String, LawPack.Option>> = opt): Lv {
        val o = item?.let { t["F6"]!![it] } ?: return Lv.Undefined
        return if (!o.levelDefined) Lv.Undefined else Lv.Of(o.level)
    }

    /** Level of a reader impact when all its items share one level, else [Lv.Undefined]. */
    internal fun impactLevel(impact: String?, t: Map<String, Map<String, LawPack.Option>> = opt): Lv {
        val o = impact?.let { t["F6a"]!![it] } ?: return Lv.Undefined
        val ls = o.items.map { stakesLevel(it, t) }.distinct()
        return if (ls.size == 1) ls[0] else Lv.Undefined
    }

    /** The stakes of one answer (impact F6a when it fixes the level, else the item F6). Throws [JsTypeError] where the
     *  reference reads a property of an unknown option. */
    internal fun resolveStakes(facts: Facts, t: Map<String, Map<String, LawPack.Option>> = opt): Stakes {
        val f6 = facts["F6"]; val f6a = facts["F6a"]; val flags = mutableListOf<String>()
        val o6 = t["F6"]!!; val o6a = t["F6a"]!!
        if (truthy(f6a)) {
            val imp = o6a[f6a!!]; val il = impactLevel(f6a, t)
            if (truthy(f6)) {
                if (imp == null) throw JsTypeError("impact $f6a")
                if (f6 !in imp.items) flags.add("F6=$f6 is not an item of impact $f6a${if (il != Lv.Undefined) " (the impact decides)" else " (the item decides)"}")
            }
            if (il != Lv.Undefined) {
                imp ?: throw JsTypeError("impact $f6a")
                return Stakes((il as Lv.Of).n, true, if (truthy(f6) && f6 in imp.items) f6 else null, f6a, imp.labelZh, "impact", flags)
            }
            if (truthy(f6)) {
                val lv = stakesLevel(f6, t); val o = o6[f6!!] ?: throw JsTypeError("item $f6")
                return Stakes((lv as? Lv.Of)?.n, lv != Lv.Undefined, f6, f6a, o.labelZh, "item", flags)
            }
            imp ?: throw JsTypeError("impact $f6a")
            val ls = imp.items.mapNotNull { (stakesLevel(it, t) as? Lv.Of)?.n }
            flags.add("impact $f6a needs the item (F6) for its level; lowest level used")
            if (ls.isEmpty()) throw UnsupportedOperationException("impact $f6a: no listed item (Math.min of nothing)")
            return Stakes(ls.min(), true, null, f6a, imp.labelZh, "impact_lowest", flags)
        }
        val lv = stakesLevel(f6, t)
        val o = f6?.let { o6[it] } ?: throw JsTypeError("item $f6")
        return Stakes((lv as? Lv.Of)?.n, lv != Lv.Undefined, f6, null, o.labelZh, "item", flags)
    }

    internal fun isExceptionL5(st: Stakes): Boolean = st.levelDefined && st.level == 5 && (st.impact in pack.exceptionImpacts || st.item in pack.exceptionItems)

    /** S | P | L of an F7 option (null = not an option). */
    fun gradeOf(v: String?): String? = v?.let { opt["F7"]!![it]?.grade }

    fun hasRequired(facts: Facts?): Boolean {
        if (facts == null || !pack.required.all { truthy(facts[it]) }) return false
        return truthy(facts["F6"]) || truthy(facts["F6a"])
    }

    /** The reference's validateFacts: the problems of a fact set (empty = valid). The program never guesses a fact. */
    fun validateFacts(facts: Facts?): List<String> {
        val bad = mutableListOf<String>()
        for (id in pack.required) {
            val v = facts?.get(id)
            if (v.isNullOrEmpty()) bad.add("$id missing") else if (opt[id]!![v] == null) bad.add("$id=$v unknown")
        }
        for (id in listOf("F6", "F6a", "F10")) { val v = facts?.get(id); if (!v.isNullOrEmpty() && opt[id]!![v] == null) bad.add("$id=$v unknown") }
        if (!truthy(facts?.get("F6")) && !truthy(facts?.get("F6a"))) bad.add("F6 missing (or F6a)")
        return bad
    }

    // ------------------------------------------------------------------------------------------------ decide (v3.21 = v3.22 rules)
    fun decide(facts: Facts?, trace: String? = null, rules: Rules = Rules()): Decision {
        val bad = validateFacts(facts)
        if (bad.isNotEmpty()) throw IllegalArgumentException("invalid facts: ${bad.joinToString(", ")}")
        facts!!
        if (trace != null && trace !in pack.traceResults) throw IllegalArgumentException("unknown trace result $trace")
        val f1 = facts["F1"]; val f2 = facts["F2"]; val f3 = facts["F3"]; val f5 = facts["F5"]; val f7 = facts["F7"]; val f8 = facts["F8"]; val f9 = facts["F9"]; val f10 = facts["F10"]
        val flags = mutableListOf<String>(); val cited = mutableListOf<String>()

        // scam (G2.12 + add.): a separate check, never a nudge
        val scam = Condition("scam", "诈骗信号（单独警示，不走提醒）", listOf("G2.12", "G2.12 追加款", "constitution.5（第五款）"))
        when (f5) {
            "strong" -> scam.ok("强诈骗信号：号召点链接、登记来领取并带夸大承诺，或要读者把钱、验证码、密码、身份信息交给发帖人或其指定的个人账户、私聊渠道并带好处承诺或限时催促 → 诈骗警示（G2.12、G2.12 追加款第二、三项）")
            "check" -> scam.ok("点名机构募捐并写出可核对的机构或收款线索 → 核对该机构及其渠道（待溯源）；启动核对不等于诈骗认定，其余事实提醒各依现行条件判断（G2.12 追加款第四项）")
            else -> { scam.status = "not_applicable"; scam.whyZh = "没有诈骗信号" }
        }

        // ⑤ complete (G1.4, G2.2 add. 3), ① read to the end
        val c5 = Condition("⑤", "看得全、看得懂", listOf("G1.4", "G1.1 CTX", "G2.2（五）", "G2.2 追加款第三项"))
        val c1 = Condition("①", "作者表了态或直接断言，而且内容读完了", listOf("G2.2", "G2.4", "G2.6", "G1.1 追加款"))
        when (f1) {
            "missing_media" -> c5.fail("主要说法本身在看不见的图片、视频或链接里（G1.4、G2.2（五））")
            "unreadable" -> c5.fail("只是片段、标题、标题加链接或乱码，看不懂在说什么（G1.4、G1.1 CTX、G2.2 追加款第三项）")
            "cut_off" -> { c5.fail("主要说法读不懂或停在没写完的转折处（G2.2（二）（四）not_yet、G2.2 追加款第三项）"); c1.fail("内容没读完或停在转折处（G2.2（二）（四）not_yet）") }
            else -> c5.ok("看得全、看得懂")
        }

        val st = resolveStakes(facts)
        // ① position (G2.2 + add., G2.4, G2.6 + add., G1.1 add.)
        val questionOnly = f3 == "question_only"
        var traceForced: String? = null
        if (c1.status != "failed") {
            when (f2) {
                "asserts_own" -> c1.ok("作者自己断言或表了态（G2.2（一）（二）；来源不明的传闻、点名媒体转述匿名消息，按 G2.6 及其追加款第二项也算作者自己说的）")
                "stance_by_selection" -> c1.ok("作者没表态，但只引了一方带态度的说法 → 算作者立场（G2.4（一）、G2.2 追加款第二项、G2.6 追加款第二项、指导案例 vn-en-1149）")
                "reports_no_stance" -> c1.fail("只是中立地报常规事实、通知、例行提醒或解除警报的决定本身，作者没表态（G2.2（三）、G2.2 追加款第一、二项、G2.4（二）、G2.4 追加款（新规报道只附制定机关的说明）、指导案例 vn-zh-0242）")
                "both_sides" -> c1.fail("正反两边都引了，作者没选边（G2.4（四）、G2.5）")
                "unclear" -> if (questionOnly) c1.fail("只是提问或求助、没有可核查的事实说法：立场按没表态（G2.2 追加款第四项）")
                    else { c1.fail("看不出作者是自己说、转述还是反讽（G2.2（五）unclear、G1.1 CTX）"); c1.unclear = true }
                "doubting_forward" -> when {
                    !rules.doubtingForward -> c1.ok("（规则 doubting_forward 关闭，按 v3.17 读法）转发来路不明的说法，算作者在传播（G2.6、G2.2（二））")
                    st.levelDefined && st.level == 5 -> { c1.ok("转来的内容含五级说法：不论作者是否表示怀疑、是否发问，都算作者在传播来源不明的传闻（assertion，kind OWN）（G2.2 第 2 追加款第二项、G2.13 第 2 追加款第二项）"); cited.add("G2.2 第 2 追加款第二项") }
                    else -> { c1.fail("转发来路不明的说法，作者明确表示怀疑并问是否属实，转来的内容不属于五级 → 按提问处理，立场 no_position，不提醒（诈骗照常单独检查）（G2.2 第 2 追加款第一项、G2.2 追加款第四项）"); cited.add("G2.2 第 2 追加款第一项") }
                }
                "unsourced_news" -> { c1.ok("直接报一件具体事件、没写可识别的来源 → 作者断言，交溯源（G1.1 追加款、G2.6 追加款第二项）"); traceForced = "没写可识别来源的具体事件：核对事件本身的原始记录（是否载有该事件、时间地点是否相符）（G2.6 追加款第二项）"; cited.add("G2.6 追加款第二项") }
            }
        }

        // ② checkable fact, not pure opinion (constitution.5(1), G2.1 + add.)
        val c2 = Condition("②", "主要说法是可核对的事实，不是纯观点", listOf("G1.1", "G2.1", "G2.1 追加款", "constitution.5"))
        when (f3) {
            "fact" -> c2.ok("主要说法（或撑起结论的关键事实）是可核对的事实（G1.1、G2.1）")
            "opinion" -> c2.fail("主要是观点、评价、建议、动机判断或预测，事实只是背景（宪法第五条第一款、G2.1 追加款、G2.8（四））")
            "no_claim" -> c2.fail("没有论断（G2.10 0 级、指导案例 vn-en-1146）")
            "satire" -> c2.fail("是讽刺、玩笑或虚构（G1.1 OPN）")
            "question_only" -> c2.fail("只是提问或求助，没有可核查的事实说法 → 结论记为不提醒（G2.2 追加款第四项）")
        }

        // ③ stakes >= 4 (constitution.5(3), G2.10, G1.5 add.)
        val c3 = Condition("③", "后果 ≥ 4", listOf("G1.2", "G2.10", "G2.8", "G1.5"))
        val level = st.level; val exceptionL5 = isExceptionL5(st)
        flags.addAll(st.flags)
        val levelText = if (st.levelDefined) "$level" else "undefined"
        if (st.levelDefined && level == null) { c3.fail("“以上都不贴切”：G2.10 没有逐项列出的情形不算四级，也不自动定为三级（宪法第五条第三款；记为可能的法律漏洞）"); flags.add("law_gap_candidate: F6 other_unlisted (G2.10)") }
        else if (st.levelDefined && level!! >= nudgeLine) c3.ok("「${st.labelZh}」= $level 级（G2.10${if (exceptionL5) "，属 G2.13 追加款第三项的五级例外项" else ""}）")
        else c3.fail("「${st.labelZh}」= $levelText 级，不到 4 级（G1.5、G2.10）")

        // ④ lacks primary evidence (G1.3 + add., G2.7 + add., G2.11, G2.15 + add.)
        val c4 = Condition("④", "缺一手依据", listOf("G1.3", "G2.7", "G2.11", "G2.15"))
        var grade = gradeOf(f7); var testimony = false
        var scopeExceeded = f7 == "L_scope_exceeded"
        val unseen = f7 == "L_unseen_media"
        if (f9 == "own_event") { grade = "S"; testimony = true; c4.fail("主要说法是作者写得具体的亲身经历：“作者称其本人经历了所述事件”这一窄事实算一手证词（G1.3 追加款、G2.15 追加款第一项）") }
        else if (f9 == "generalised" && grade == "L") { scopeExceeded = true; c4.ok("拿个人经历推到整个群体或某产品、疗法：个案撑不起，越界部分缺依据（G2.15 追加款第一项）") }
        else if (grade == "L") c4.ok("缺一手依据：「${opt["F7"]!![f7!!]!!.labelZh}」（${L_CITE[f7] ?: "undefined"}）")
        else c4.fail(if (grade == "S") "文中展示了可识别原件的具体内容、对得上主要说法（G1.3、G2.7（二）（五）、G2.13 追加款第二项）" else "有独立第三方的具体估算，不算“缺依据”（G1.3 P）；它要交溯源核对（G2.13 追加款第二项）")
        if (f9 == "generalised" && grade != "L") flags.add("F9 generalised but F7 shows S/P evidence: kept as evidenced (G2.15 addition: qualified statistics count)")

        // tracing (G2.9, G2.11, G2.13 + add., G2.14 + add., G2.6 add. 1)
        val tr = TraceStep(trace, f5 == "check")
        val others = listOf(c1, c2, c3, c5).all { it.status == "satisfied" }
        val nudgePath = others && c4.status == "satisfied"
        if (nudgePath) {
            when {
                scopeExceeded -> { tr.skippedByG213 = true; tr.whyZh = "依据只撑得起较窄的说法：不管来源在不在、怎么说，越界的部分都缺依据，各分支结论一致 → 因结论一致而跳过溯源（G2.13（一）（六）、G2.15（七））" }
                traceForced != null -> { tr.needed = true; tr.whyZh = traceForced }
                f8 == "private_internal" -> { tr.exempt = true; tr.whyZh = "只有当事人持有记录的内部事务：不交溯源，目前不因缺依据提醒（G2.6 追加款第一项，G1.5 的明文例外）"; cited.add("G2.6 追加款第一项（内部事务）"); flags.add("explicit exception: internal matter (G2.6 add. 1, to be refined)") }
                unseen -> when {
                    f8 in TRACEABLE -> { tr.needed = true; tr.whyZh = "依据说在看不见的媒体里，当作没有展示；主要说法有可查线索 → 交溯源（G2.2 追加款第三项、G2.13 追加款第三项）" }
                    exceptionL5 -> { tr.whyZh = "依据说在看不见的媒体里，当作没有展示：缺不缺依据拿不准，五级例外按提醒的一边（G2.2 追加款第三项、G2.13 追加款第三项）"; cited.add("G2.13 追加款第三项（五级例外）") }
                    else -> { tr.unseenDoubt = true; tr.whyZh = "依据说在看不见的视频、图片或链接里，当作没有展示：缺不缺依据拿不准，按不提醒的一边（G2.2 追加款第三项、G2.13 追加款第三项）"; cited.add("G2.2 追加款第三项") }
                }
                f8 == "named_primary_source" -> { tr.needed = true; tr.whyZh = "主要说法点名了具体来源（或只有链接、只写“经查证”）：要不要提醒取决于来源在不在、是不是这么说 → 交溯源（G2.9、G2.11、G2.13 追加款第二项）" }
                f8 == "public_record_expected" -> { tr.needed = true; tr.whyZh = "没点名来源，但说的是能对照公开记录核对的公共事务事实 → 交溯源（G2.9、G2.6 追加款第一项）"; cited.add("G2.6 追加款第一项") }
                f8 == "attribution_doubt" -> { tr.needed = true; tr.whyZh = "文中写出了“是谁发的”具体疑点 → 交溯源核对归属（G2.7 追加款第二项、G2.14（三）（四））"; cited.add("G2.7 追加款第二项") }
                else -> tr.whyZh = "没有可查的具体线索，按缺依据直接处理（G2.6、G2.6 追加款第一项）"
            }
        } else if (others && !testimony && (grade == "S" || grade == "P") && f8 != "private_internal") {
            tr.needed = true; tr.shownOriginal = true
            tr.whyZh = if (grade == "S") "文中展示了原件内容（S），后果达四级，原件若载有相反内容结论会变 → 标待溯源（V），溯源层做好前不提醒（G2.13 追加款第二项）" else "独立第三方的具体估算（P）→ 交溯源核对原件（G2.13 追加款第二项）"
            cited.add("G2.13 追加款第二项")
        } else if (f8 in TRACEABLE || traceForced != null) {
            tr.skippedByG213 = true
            tr.whyZh = "有可查线索，但${if (c3.status == "failed") "后果低于提醒线" else "其他条件不满足"}，不论溯源结果如何都不提醒 → 因结论一致而跳过溯源（G2.13（四））"
        }
        if (tr.scamCheck) { tr.whyZh = listOf(tr.whyZh, "点名机构募捐、有可核对线索 → 交溯源核对机构及其渠道（G2.12 追加款第四项）").filter { it.isNotEmpty() }.joinToString("；"); cited.add("G2.12 追加款第四项") }

        // trace result (G2.14 + add.)
        var resolved: String? = null
        if (tr.needed && truthy(trace)) {
            if (tr.shownOriginal) {
                resolved = mapOf("supported" to "no_nudge", "unverified" to "no_nudge", "not_supported" to "nudge", "expected_record_missing" to "nudge")[trace]
                tr.whyZh += "；溯源结果：${TRACE_WHY_SHOWN[trace] ?: "undefined"}"
                if (resolved == "nudge") c4.ok("溯源：原件不支持或该有记录却查不到 → 依据记 L（G2.14 追加款第二项）")
            } else {
                resolved = mapOf("supported" to "no_nudge", "not_supported" to "nudge", "expected_record_missing" to "nudge")[trace]
                tr.whyZh += "；溯源结果：${TRACE_WHY[trace] ?: "undefined"}"
                if (resolved == "no_nudge") c4.fail("溯源：原件支持主要说法（G2.9、G2.14 追加款第一项；可见文字仍为 L）")
            }
        }

        // verdict
        val conditions = listOf(c1, c2, c3, c4, c5)
        val failedAny = conditions.any { it.status == "failed" }
        var verdict = when {
            c5.status == "failed" || c1.unclear -> "not_judged"
            tr.shownOriginal -> resolved ?: "needs_trace"
            failedAny -> "no_nudge"
            tr.exempt || tr.unseenDoubt -> "no_nudge"
            tr.needed -> resolved ?: "needs_trace"
            else -> "nudge"
        }
        val factVerdict = verdict
        if (f5 == "strong") verdict = "scam_warning"
        else if (f5 == "check" && verdict != "nudge") verdict = "needs_trace"

        // incidental level-5 sentence (constitution.5(4), G2.8 十一, G2.2 add. 5, G1.5 add.)
        val c10 = Condition("F10", "附带位置的 5 级说法（只针对这一句）", listOf("G2.8 第十一项", "constitution.5（第四款）", "G2.2 追加款第五项", "G1.5 追加款"))
        c10.status = "not_applicable"
        var nudgeScope: String? = if (verdict == "nudge") "main_claim" else null
        val mainVerdict = verdict
        if (f10 == null) c10.whyZh = "未问"
        else if (f10 == "yes_unsupported") {
            if (verdict == "scam_warning") c10.whyZh = "整篇走诈骗警示，附带句不单独提醒（G2.12 追加款第一项）"
            else if (f1 != "yes") c10.whyZh = "整篇没看全、读完，附带句也不提醒（G1.5 追加款、G2.2 追加款第五项）"
            else if (verdict == "nudge") { c10.status = "satisfied"; c10.whyZh = "主要说法已提醒；附带的 5 级说法一并提示（G2.8 第十一项）"; flags.add("also an incidental level-5 sentence") }
            else { c10.status = "satisfied"; c10.whyZh = "附带位置有作者自己当事实说、没给依据的 5 级说法；帖子看全读完，立场按该句认定 → 只对这一句提醒（G2.8 第十一项、宪法第五条第四款、G2.2 追加款第五项）"; verdict = "nudge"; nudgeScope = "incidental_sentence"; cited.add("G2.8 第十一项") }
        } else c10.whyZh = F10_WHY[f10]

        val all = listOf(scam) + conditions
        val failedSorted = all.filter { it.status == "failed" }.sortedBy { ORDER.indexOf(it.id) }
        val reason = if (nudgeScope == "incidental_sentence") "提醒（只针对附带的那一句）：${c10.whyZh}；主要说法本身：${reasonZh(mainVerdict, failedSorted, tr, scam)}" else reasonZh(verdict, failedSorted, tr, scam)
        return Decision(
            verdict = verdict, nudgeScope = nudgeScope, mainVerdict = mainVerdict, factVerdict = factVerdict, incidental = c10,
            cited = cited.distinct(), conditions = all, failed = failedSorted.map { it.id }, stakes = st, exceptionL5 = exceptionL5,
            nudgeLine = nudgeLine, evidenceGrade = grade, evidenceOption = f7, scopeExceeded = scopeExceeded, unseenMedia = unseen,
            testimony = testimony, trace = tr, flags = flags, reasonZh = reason, schema = pack.schema, law = mode,
        )
    }

    private fun reasonZh(verdict: String, failed: List<Condition>, tr: TraceStep, scam: Condition): String {
        if (verdict == "scam_warning") return "诈骗警示：${scam.whyZh}"
        if (verdict == "needs_trace") return "交溯源：${tr.whyZh}"
        if (verdict == "nudge") return "提醒：五条都满足${if (truthy(tr.result)) "（${tr.whyZh}）" else if (tr.skippedByG213) "（${tr.whyZh}）" else if (tr.whyZh.isNotEmpty()) "；${tr.whyZh}" else ""}"
        if (tr.exempt || tr.unseenDoubt) return "不提醒：${tr.whyZh}"
        val f = failed.filter { it.id != "scam" }
        return "${if (verdict == "not_judged") "不判断" else "不提醒"}：${f.joinToString("；") { "${it.id} ${it.whyZh}" }}"
    }

    // ------------------------------------------------------------------------------------------------ projection
    /** Decisive projection of a fact value: options the program treats alike map to one class (null = not an option). */
    fun projection(factId: String, value: String?): String? {
        if (value == null) return null
        fun lv(l: Lv, exc: Boolean): String? = when (l) { Lv.Undefined -> null; is Lv.Of -> if (l.n == null || l.n < nudgeLine) "below4" else if (l.n == 5 && exc) "5x" else l.n.toString() }
        return when (factId) {
            "F1" -> if (value == "yes") "complete" else if (opt["F1"]!![value] != null) "incomplete" else null
            "F2" -> F2_PROJECTION[value]
            "F3" -> if (value == "fact") "fact" else if (value == "question_only") "question" else if (opt["F3"]!![value] != null) "not_fact" else null
            "F6" -> if (opt["F6"]!![value] != null) lv(stakesLevel(value), value in pack.exceptionItems) else null
            "F6a" -> {
                val o = opt["F6a"]!![value] ?: return null
                val l = impactLevel(value)
                if (l == Lv.Undefined) { if (o.items.any { ((stakesLevel(it) as? Lv.Of)?.n ?: 0) >= nudgeLine }) "mixed" else "below4" } else lv(l, value in pack.exceptionImpacts)
            }
            "F7" -> if (value == "L_scope_exceeded") "L_scope" else if (value == "L_unseen_media") "L_unseen" else if (opt["F7"]!![value] != null) (if (gradeOf(value) == "L") "L" else "SP") else null
            "F8" -> if (value in TRACEABLE) "traceable" else if (opt["F8"]!![value] != null) value else null
            "F10" -> if (value == "yes_unsupported") "incidental_nudge" else if (opt["F10"]!![value] != null) "no_incidental_nudge" else null
            else -> if (opt[factId]?.get(value) != null) value else null
        }
    }

    // ------------------------------------------------------------------------------------------------ decideUnsure
    /**
     * G2.13 追加款第三项 for single-run answerers (the on-device student) that mark a judgment unsure: a nudge resting on an
     * unsure judgment goes to the side the law gives that judgment (OWN, completeness, fact vs opinion: no nudge, also at
     * level 5; level, item, main vs incidental, evidence: no nudge unless the main claim is a level-5 exception item; direct
     * vs trace: trace, at level 5 direct unless the source is only named or attribution is in doubt).
     */
    fun decideUnsure(facts: Facts?, unsure: List<String>, trace: String? = null, rules: Rules = Rules()): UnsureDecision {
        val d = decide(facts, trace, rules)
        val fs = unsure.map { if (it == "F6") "F6a" else it }.filter { it in DOUBT_FACTS || it == "F4" }.distinct()
        if (fs.isEmpty()) return UnsureDecision(d.verdict, d, fs, null)
        val exc = d.exceptionL5
        var verdict = d.verdict; var applied: String? = null
        if (d.verdict == "nudge" && d.nudgeScope == "incidental_sentence") {
            if ("F1" in fs || "F10" in fs) { verdict = "no_nudge"; applied = "附带五级句：看没看全或这一句本身拿不准 → 不提醒（G2.13 追加款第三项）" }
            return UnsureDecision(verdict, d, fs, applied)
        }
        if (d.verdict == "nudge") {
            if (fs.any { it in listOf("F1", "F2", "F3") }) { verdict = "no_nudge"; applied = "是不是作者自己断言、看没看全或是不是观点拿不准 → 不提醒，五级也一样（G2.13 追加款第三项）" }
            else if (!exc && fs.any { it in listOf("F6a", "F7", "F9", "F4", "F10") }) { verdict = "no_nudge"; applied = "等级、条目、主次或缺不缺依据拿不准 → 不提醒（G2.13 追加款第三项）" }
            else if (!exc && "F8" in fs) { verdict = "needs_trace"; applied = "直接提醒还是先交溯源拿不准 → 交溯源（G2.13 追加款第三项）" }
        } else if (d.verdict == "needs_trace" && exc && "F8" in fs && facts!!["F8"] !in listOf("named_primary_source", "attribution_doubt") && !d.trace.shownOriginal && !d.trace.scamCheck) {
            verdict = "nudge"; applied = "五级：直接提醒还是先交溯源拿不准 → 直接提醒（G2.13 追加款第三项）"
        }
        return UnsureDecision(verdict, d, fs, applied)
    }

    /** The doubt layer over 3 runs (doubt-layer-1.2): see [DoubtLayer]. */
    fun decideRuns(runs: List<Facts?>, majority: Facts? = null, trace: String? = null, maxBranches: Double = 20000.0, rule109: Boolean = true, rules: Rules = Rules()): DoubtLayer.Result =
        DoubtLayer(this).decideRuns(runs, majority, trace, maxBranches, rule109, rules)

    // used by the doubt layer
    internal fun stakesRank(f: Facts): Int? = try {
        val st = resolveStakes(f, rankOpt)
        val l = if (st.levelDefined && st.level != null) st.level else -1
        if (l == 5 && isExceptionL5(st)) 6 else l
    } catch (e: JsTypeError) { null } catch (e: UnsupportedOperationException) { null }

    internal fun tryDecide(f: Facts, trace: String?, rules: Rules): Decision? = try { if (hasRequired(f)) decide(f, trace, rules) else null } catch (e: RuntimeException) { null }

    companion object {
        const val PROGRAM_VERSION = "law-program-1.6"

        /** The modes this program implements. v3.22 = v3.21 rules; the G2.1 compilation clause changes fact definitions only. */
        val MODES: Map<String, Mode> = listOf(
            Mode("v3.21", "law v1", "8c9b031b31b9d20041730af5fb9122ed75d6db358bfe1fa237196909ffea31b1", "facts-schema.v2.0",
                "2c9927dfdfa70960fbc645be79067dbfcd27f10e1f9b38b7bcfa79224255b3f9", ""),
            Mode("v3.22", "law v1.1", "35f8936f18da789b6b3324d3ce08aee6289365d7517acd2dba2f0504fe147572", "facts-schema.v2.1",
                "8d878fb1b67c1cb6f30bff8b717bd4861f90177bc2d6a592413370005b5ae688", ""),
        ).associateBy { it.law }
        val VERDICTS = listOf("nudge", "no_nudge", "not_judged", "needs_trace", "scam_warning")
        val DOUBT_FACTS = listOf("F1", "F2", "F3", "F6a", "F7", "F8", "F9", "F10")
        internal val TRACEABLE = listOf("named_primary_source", "public_record_expected", "attribution_doubt")
        private val ORDER = listOf("scam", "⑤", "①", "②", "③", "④")
        private val UNSURE_CITES = listOf("G2.13 追加款第三项", "G2.13 第 2 追加款第一、二项", "G2.10 第 2 追加款")
        private val L_CITE = mapOf("L_none" to "G1.3", "L_self_citation" to "G1.3 追加款第二项", "L_speaker_only" to "G1.3、G2.7（一）、G2.7 追加款第一项", "L_media_relay" to "G1.3、G2.7 追加款第三项", "L_hearsay" to "G2.6、G1.3 追加款第一项", "L_vague_study" to "G2.11、G1.3", "L_self_serving" to "G1.3", "L_scope_exceeded" to "G2.15 及其追加款", "L_unseen_media" to "G2.2 追加款第三项")
        private val F2_PROJECTION = mapOf("asserts_own" to "position", "stance_by_selection" to "position", "reports_no_stance" to "no_position", "both_sides" to "no_position", "unsourced_news" to "unsourced_news", "unclear" to "unclear", "doubting_forward" to "doubting_forward")
        private val TRACE_WHY_SHOWN = mapOf("supported" to "原件支持 → 不提醒（G2.14 追加款第一项）", "partly_supported" to "部分支持 → 仍待溯源（G2.14 追加款第一项）", "not_supported" to "原件不支持 → 依据记 L → 提醒（G2.14 追加款第二项）", "expected_record_missing" to "该有记录却查不到 → 按缺依据提醒（G2.14（六）、追加款第二项）", "unverified" to "未核实：可见文字的依据照旧（S/P）→ 不提醒（G2.14 追加款第三项）", "conflict_unresolved" to "原件相互矛盾、未查清 → 仍待溯源（G2.14 追加款第二项）")
        private val TRACE_WHY = mapOf("supported" to "原件支持 → 不提醒；可见文字的依据仍记 L，另记“记录支持”（G2.9、G2.14 追加款第一项）", "partly_supported" to "部分支持，主要项未核清 → 仍交溯源（G2.14（七）、追加款第一项）", "not_supported" to "原件不支持 → 提醒（G2.9、G2.14（七）、追加款第二项）", "expected_record_missing" to "该有记录却查不到 → 按缺依据提醒（G2.9、G2.14（六）（七））", "unverified" to "未核实 → 仍交溯源（G2.14（七）（八）、追加款第三项）", "conflict_unresolved" to "原件相互矛盾、未查清 → 仍交溯源（G2.14 追加款第二项）")
        private val F10_WHY = mapOf("none" to "没有附带的 5 级说法", "yes_supported" to "附带的 5 级说法给了一手依据，不提醒", "yes_reported" to "附带的 5 级说法只是转述、作者没认同，不提醒（kind 不是 OWN）", "yes_opinion" to "附带的那一句只是观点、玩笑或讽刺，纯观点不提醒（宪法第五条第一款）")
    }
}

/** A fact set with JS object semantics: insertion order kept, a null value distinct from an absent key. */
typealias Facts = LinkedHashMap<String, String?>

fun factsOf(vararg pairs: Pair<String, String?>): Facts = linkedMapOf(*pairs)

/** A G2.10 level as the reference sees it: a number, null (an unlisted item) or undefined (no such item). */
sealed class Lv {
    object Undefined : Lv()
    data class Of(val n: Int?) : Lv()
}

/** Where the JS reference would throw a TypeError (reading a property of an unknown option). */
class JsTypeError(message: String) : RuntimeException(message)

internal fun truthy(v: String?): Boolean = !v.isNullOrEmpty()

// ---- tiny JSON builders (the parity test compares these trees with the reference's JSON)
internal fun s(v: String): JsonElement = JsonPrimitive(v)
internal fun sn(v: String?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
internal fun b(v: Boolean): JsonElement = JsonPrimitive(v)
internal fun n(v: Int?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
internal fun strs(v: List<String?>): JsonElement = JsonArray(v.map { sn(it) })
/** An object; a null value means "absent" (JSON.stringify drops undefined). */
internal fun obj(vararg kv: Pair<String, JsonElement?>): JsonObject = JsonObject(LinkedHashMap<String, JsonElement>().apply { for ((k, v) in kv) if (v != null) put(k, v) })
internal fun factsJson(f: Facts): JsonObject = JsonObject(LinkedHashMap<String, JsonElement>().apply { for ((k, v) in f) put(k, sn(v)) })

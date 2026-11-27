package com.cognitivefirewall.android.core.scoring

import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.ReasonCode
import com.cognitivefirewall.android.core.contracts.TOPIC_DISPLAY_ORDER
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.effectiveTopic

/*
 * Port of the TypeScript reference strings.ts: the ONLY place user-facing risk / nudge copy is written
 * (finite, reviewed templates; never model free text, never captured content, never a truth verdict, never a
 * stance). Every table is byte-identical to the TS reference (RiskStringsDriftTest parses strings.ts). The
 * notification, nudge, overlay label and the manual result card all assemble these entries.
 */

/** One localized template. */
class Localized(val en: String, val zh: String) {
    operator fun get(locale: UiLocale): String = if (locale == UiLocale.ZH_CN) zh else en
}

private fun l(en: String, zh: String) = Localized(en, zh)

/** RISK_REASON_TEMPLATES: one per [ReasonCode]. */
val RISK_REASON_TEMPLATES: Map<ReasonCode, Localized> = linkedMapOf(
    ReasonCode.ASKS_FOR_MONEY_OR_TRANSFER to l("Asks for money or a transfer", "要求付款或转账"),
    ReasonCode.ASKS_FOR_PASSWORD_OR_CODE to l("Asks for a password or verification code", "索要密码或验证码"),
    ReasonCode.CLAIMS_OFFICIAL_AUTHORITY to l("Claims to be an official authority or company", "自称官方机构或公司"),
    ReasonCode.CREATES_URGENCY_OR_SECRECY to l("Pressures you to act fast or keep it secret", "催促立即行动或要求保密"),
    ReasonCode.PROMISES_GUARANTEED_RETURNS to l("Promises guaranteed or unusually high returns", "承诺保本或异常高的收益"),
    ReasonCode.PROMISES_MIRACLE_CURE to l("Promises a miracle cure or sweeping health benefit", "宣称包治百病或夸大健康功效"),
    ReasonCode.EXTRAORDINARY_CLAIM_WITHOUT_EVIDENCE to l("Makes an extraordinary claim without evidence", "提出惊人说法但未给出证据"),
    ReasonCode.CITES_UNVERIFIABLE_SOURCE to l("Cites a vague or uncheckable source", "引用模糊或无法查证的来源"),
    ReasonCode.CONTEXT_APPEARS_MISSING to l("Important context may be missing", "可能缺少重要背景信息"),
    ReasonCode.POSSIBLE_SATIRE_OR_QUOTE to l("May be satire, parody or a quotation", "可能是讽刺、戏仿或引述"),
    ReasonCode.OPINION_NOT_RATED to l("Opinion or viewpoint, not rated", "观点或看法，不予评分"),
    ReasonCode.INSUFFICIENT_TEXT to l("Not enough text to assess", "文字过少，无法评估"),
    ReasonCode.INCOMPLETE_UNIT to l("To be continued; not assessed", "待续，不判断"),
    ReasonCode.LOW_EXTRACTION_QUALITY to l("Text could not be read reliably", "文字识别质量不足"),
    ReasonCode.MODEL_UNAVAILABLE to l("Analysis is unavailable right now", "暂时无法分析"),
    ReasonCode.LOW_MODEL_CONFIDENCE to l("The model was unsure, so no score is shown", "模型把握不足，不显示分数"),
    ReasonCode.SENSITIVE_SCREEN_SKIPPED to l("Skipped because this screen may contain sensitive information", "此界面可能包含敏感信息，已跳过"),
    ReasonCode.BUDGET_EXHAUSTED to l("Daily analysis limit reached; try again later", "今日分析额度已用完，请稍后再试"),
    ReasonCode.NO_CLAIM to l("No claim to assess here", "这里没有需要评估的说法"),
)

/** RISK_UI_STRINGS keys (TS camelCase names in [tsKey]). */
enum class RiskUiString(val tsKey: String, val copy: Localized) {
    POTENTIALLY_MISLEADING_HEADLINE("potentiallyMisleadingHeadline", l("Potentially misleading claim", "可能存在误导的说法")),
    POSSIBLE_SCAM_HEADLINE("possibleScamHeadline", l("Possible scam warning", "疑似诈骗提醒")),
    NOT_FACT_CHECKED("notFactChecked", l("Not fact-checked", "未经事实核查")),
    NO_INDEPENDENT_FACT_CHECK("noIndependentFactCheck", l("No independent fact-check performed", "未进行独立事实核查")),
    ANALYZE_THIS_CONTENT("analyzeThisContent", l("Analyze This Content", "分析此内容")),
    ANALYZE_WITH_JEV("analyzeWithJev", l("Analyze with Jev", "使用 Jev 分析")),
    NOT_ANALYZED_NO_TEXT("notAnalyzedNoText", l("Not analyzed — no accessible text", "未分析——没有可读取的文字")),
    SUSPICION_LABEL("suspicionLabel", l("Suspicion", "可疑度")),
    NOT_RATED("notRated", l("Not rated", "未评分")),
    PRELIMINARY_RISK_CHECK("preliminaryRiskCheck", l("Preliminary risk check", "初步风险检查")),
    NOT_ANALYZED("notAnalyzed", l("Not analyzed", "未分析")),
    NOT_ENOUGH_INFORMATION("notEnoughInformation", l("There was not enough information to assess this content", "信息不足，无法评估此内容")),
}

/** RISK_TEXT_SEPARATORS: title fields and body reasons (zh-CN uses a full-width semicolon). */
data class TextSeparators(val field: String, val reason: String)

fun separatorsFor(locale: UiLocale): TextSeparators = if (locale == UiLocale.ZH_CN) ZH_SEPARATORS else EN_SEPARATORS

private val EN_SEPARATORS = TextSeparators(field = " · ", reason = "; ")
private val ZH_SEPARATORS = TextSeparators(field = " · ", reason = "；")

fun localizeReasonCode(code: ReasonCode, locale: UiLocale): String = RISK_REASON_TEMPLATES.getValue(code)[locale]

fun localizeRiskUiString(key: RiskUiString, locale: UiLocale): String = key.copy[locale]

fun alertHeadline(kind: AlertKind, locale: UiLocale): String =
    localizeRiskUiString(if (kind == AlertKind.POSSIBLE_SCAM) RiskUiString.POSSIBLE_SCAM_HEADLINE else RiskUiString.POTENTIALLY_MISLEADING_HEADLINE, locale)

/**
 * One-line summary ("Potentially misleading claim · Suspicion 86/100 · Not fact-checked").
 * Abstained results never show a number: "Not rated · <reason> · Not fact-checked".
 */
fun formatRiskSummaryLine(risk: PreliminaryRisk, locale: UiLocale): String {
    val parts = ArrayList<String>()
    if (risk.abstained || risk.suspicionScore == null) {
        parts += localizeRiskUiString(RiskUiString.NOT_RATED, locale)
        risk.reasonCodes.firstOrNull()?.let { parts += localizeReasonCode(it, locale) }
    } else {
        risk.alertKind?.let { parts += alertHeadline(it, locale) }
        parts += "${localizeRiskUiString(RiskUiString.SUSPICION_LABEL, locale)} ${risk.suspicionScore}/100"
    }
    parts += localizeRiskUiString(RiskUiString.NOT_FACT_CHECKED, locale)
    return parts.joinToString(separatorsFor(locale).field)
}

// ---------------------------------------------------------------------------------------------
// Rubric v2: epistemic nudges, opinion labels and self-questions.
// ---------------------------------------------------------------------------------------------

/** SIGNAL_LABELS: short label naming a signal ("Unverified · No source given"). */
val SIGNAL_LABELS: Map<EpistemicSignal, Localized> = linkedMapOf(
    EpistemicSignal.UNSOURCED_CLAIM to l("No source given", "没给出来源"),
    EpistemicSignal.NUMBERS_WITHOUT_CONTEXT to l("Numbers without context", "数字缺少背景"),
    EpistemicSignal.CAUSAL_LEAP to l("Cause and effect not shown", "因果关系缺少依据"),
    EpistemicSignal.OVERGENERALIZATION to l("Generalizes from a few cases", "由个例推及全部"),
    EpistemicSignal.ONE_SIDED_FRAMING to l("Only one side presented", "只呈现了一面"),
    EpistemicSignal.EMOTIONAL_OVER_EVIDENCE to l("More emotion than evidence", "情绪多于依据"),
    EpistemicSignal.ABSOLUTE_CERTAINTY to l("Stated as absolutely certain", "说得过于绝对"),
    EpistemicSignal.RUMOR_OR_HEARSAY to l("Based on hearsay", "来自传闻"),
    EpistemicSignal.EXTRAORDINARY_CLAIM to l("Extraordinary claim, little support", "说法惊人，依据不足"),
    EpistemicSignal.MISSING_CONTEXT to l("Context may be missing", "可能缺少背景"),
    EpistemicSignal.UNVERIFIABLE_SOURCE to l("Source cannot be checked", "来源无法查证"),
)

/** SELF_QUESTION_TEMPLATES: one self-question per signal. They invite the reader to check; they never answer. */
val SELF_QUESTION_TEMPLATES: Map<EpistemicSignal, Localized> = linkedMapOf(
    EpistemicSignal.UNSOURCED_CLAIM to l("Where does this claim come from?", "这个说法出自哪里？"),
    EpistemicSignal.NUMBERS_WITHOUT_CONTEXT to l("What is this number compared with?", "这个数字是和什么比较的？"),
    EpistemicSignal.CAUSAL_LEAP to l("Could something else explain this?", "有没有别的解释？"),
    EpistemicSignal.OVERGENERALIZATION to l("Can one example represent the whole?", "一个例子能代表全部吗？"),
    EpistemicSignal.ONE_SIDED_FRAMING to l("What would someone who disagrees say?", "持不同意见的人会怎么说？"),
    EpistemicSignal.EMOTIONAL_OVER_EVIDENCE to l("Does the evidence match the tone?", "让你激动的部分有依据吗？"),
    EpistemicSignal.ABSOLUTE_CERTAINTY to l("What makes this so certain?", "有什么依据能这么肯定？"),
    EpistemicSignal.RUMOR_OR_HEARSAY to l("Who said this first, and how do they know?", "最早是谁说的？他是怎么知道的？"),
    EpistemicSignal.EXTRAORDINARY_CLAIM to l("Is the evidence as strong as the claim?", "证据和这个说法一样有分量吗？"),
    EpistemicSignal.MISSING_CONTEXT to l("What might have been left out?", "这里可能省略了什么？"),
    EpistemicSignal.UNVERIFIABLE_SOURCE to l("Could you look up this source yourself?", "这个来源你自己能查到吗？"),
)

/** NUDGE_UI_STRINGS keys. */
enum class NudgeUiString(val tsKey: String, val copy: Localized) {
    NUDGE_PREFIX("nudgePrefix", l("Unverified", "未经证实")),
    OPINION_LABEL("opinionLabel", l("This is an opinion", "这是观点")),
    SATIRE_LABEL("satireLabel", l("This looks like satire or parody", "这看起来是讽刺或戏仿")),
    QUOTATION_LABEL("quotationLabel", l("This reports what someone else said", "这是在转述别人的说法")),
}

/** NUDGE_QUESTION_SEPARATORS: headline — self-question. */
fun nudgeQuestionSeparator(locale: UiLocale): String = if (locale == UiLocale.ZH_CN) " —— " else " — "

private val LABEL_KEY_BY_KIND: Map<ContentKind, NudgeUiString> = mapOf(
    ContentKind.OPINION_OR_COMMENTARY to NudgeUiString.OPINION_LABEL,
    ContentKind.SATIRE_OR_PARODY to NudgeUiString.SATIRE_LABEL,
    ContentKind.QUOTATION_OR_REPORTING to NudgeUiString.QUOTATION_LABEL,
)

fun localizeSignalLabel(signal: EpistemicSignal, locale: UiLocale): String = SIGNAL_LABELS.getValue(signal)[locale]

fun localizeSelfQuestion(signal: EpistemicSignal, locale: UiLocale): String = SELF_QUESTION_TEMPLATES.getValue(signal)[locale]

fun localizeNudgeUiString(key: NudgeUiString, locale: UiLocale): String = key.copy[locale]

/**
 * Headline for the suggested tier, without the disclaimer: scam → "Possible scam warning"; epistemic nudge →
 * "Unverified · <label of the strongest signal>"; opinion label → the opinion / satire / quotation label;
 * none or any abstention → null.
 */
fun nudgeHeadline(risk: PreliminaryRisk, locale: UiLocale): String? {
    if (risk.abstained) return null
    return when (risk.nudgeTier) {
        NudgeTier.SCAM_ALERT -> localizeRiskUiString(RiskUiString.POSSIBLE_SCAM_HEADLINE, locale)
        NudgeTier.EPISTEMIC_NUDGE -> {
            val prefix = localizeNudgeUiString(NudgeUiString.NUDGE_PREFIX, locale)
            val top = risk.signals.firstOrNull()
            if (top != null) listOf(prefix, localizeSignalLabel(top, locale)).joinToString(separatorsFor(locale).field) else prefix
        }
        NudgeTier.OPINION_LABEL -> localizeNudgeUiString(risk.contentKind?.let { LABEL_KEY_BY_KIND[it] } ?: NudgeUiString.OPINION_LABEL, locale)
        NudgeTier.NONE -> null
    }
}

/** scoring FormattedNudge. Templates and codes only. */
data class FormattedNudge(
    val tier: NudgeTier,
    /** Headline without the disclaimer; null when there is nothing to headline. */
    val headline: String?,
    /** Headline · "Not fact-checked" (abstentions: "Not analyzed · Not fact-checked"). Always ends with the disclaimer. */
    val title: String,
    /** The strongest signal's self-question (epistemic nudges only), re-rendered from the signal code. */
    val selfQuestion: String?,
)

/**
 * Copy for a nudge surface (instant light nudge, in-app chip, overlay label, manual card). Built only from
 * templates and finite codes: the self-question is re-rendered from `signals`, so no server string reaches the UI.
 */
fun formatNudge(risk: PreliminaryRisk, locale: UiLocale): FormattedNudge {
    val sep = separatorsFor(locale).field
    val disclaimer = localizeRiskUiString(RiskUiString.NOT_FACT_CHECKED, locale)
    if (risk.abstained) {
        return FormattedNudge(NudgeTier.NONE, null, listOf(localizeRiskUiString(RiskUiString.NOT_ANALYZED, locale), disclaimer).joinToString(sep), null)
    }
    val headline = nudgeHeadline(risk, locale)
    val top = if (risk.nudgeTier == NudgeTier.EPISTEMIC_NUDGE) risk.signals.firstOrNull() else null
    return FormattedNudge(
        tier = risk.nudgeTier,
        headline = headline,
        title = if (headline != null) listOf(headline, disclaimer).joinToString(sep) else disclaimer,
        selfQuestion = top?.let { localizeSelfQuestion(it, locale) },
    )
}

/** "Unverified · No source given — Where does this claim come from? · Not fact-checked". */
fun formatNudgeLine(risk: PreliminaryRisk, locale: UiLocale): String {
    val n = formatNudge(risk, locale)
    val headline = n.headline ?: return n.title
    val head = if (n.selfQuestion != null) headline + nudgeQuestionSeparator(locale) + n.selfQuestion else headline
    return listOf(head, localizeRiskUiString(RiskUiString.NOT_FACT_CHECKED, locale)).joinToString(separatorsFor(locale).field)
}

// ---------------------------------------------------------------------------------------------
// User-selectable topics. Display names for the topic list (onboarding, Settings, digest, the
// manual card's topic marker). A topic is a coarse subject, never a stance; the names describe subjects only.
// Byte-identical to strings.ts TOPIC_LABELS / TOPIC_UI_STRINGS (RiskStringsTest); the Android string resources
// `topic_*` / `topics_*` carry the same text (StringResourcesTest). Order: contracts TOPIC_DISPLAY_ORDER.
// ---------------------------------------------------------------------------------------------

/** TOPIC_LABELS: one display name per topic code, in TOPIC_DISPLAY_ORDER. */
val TOPIC_LABELS: Map<Topic, Localized> = linkedMapOf(
    Topic.POLITICS_GOVERNMENT to l("Politics & government", "政治与政府"),
    Topic.INTERNATIONAL to l("International", "国际"),
    Topic.ECONOMY_FINANCE to l("Economy & finance", "经济与金融"),
    Topic.HEALTH_MEDICINE to l("Health & medicine", "健康与医疗"),
    Topic.SCIENCE_TECHNOLOGY to l("Science & technology", "科学与技术"),
    Topic.SOCIETY_PUBLIC_SAFETY to l("Society & public safety", "社会与公共安全"),
    Topic.ENVIRONMENT to l("Environment", "环境"),
    Topic.CULTURE_ENTERTAINMENT to l("Culture & entertainment", "文化娱乐"),
    Topic.SPORTS to l("Sports", "体育"),
    Topic.PERSONAL_LIFE to l("Everyday life", "日常生活"),
    Topic.OTHER to l("Other", "其他"),
)

/** TOPIC_UI_STRINGS: copy around the topic list (disclosure: topics are estimated and can be wrong; scam warnings ignore topics). */
enum class TopicUiString(val tsKey: String, val copy: Localized) {
    TOPICS_TITLE("topicsTitle", l("Topics", "话题")),
    TOPICS_INTRO(
        "topicsIntro",
        l(
            "Choose the topics you want reminders for. Topics you turn off get no reminders and no digest entries.",
            "选择要提醒的话题。关闭的话题不弹出提醒，也不记进每日摘要。",
        ),
    ),
    TOPICS_ESTIMATED("topicsEstimated", l("Topics are estimated automatically and can be wrong.", "话题由系统自动估计，可能有误。")),
    SCAM_ALL_TOPICS("scamAllTopics", l("Scam warnings are shown for every topic.", "诈骗提醒不受话题设置影响，所有话题都会提醒。")),
    SERIOUS_NEWS_PRESET("seriousNewsPreset", l("Serious news only", "只看严肃新闻")),
    ALL_TOPICS_PRESET("allTopicsPreset", l("All topics", "全部话题")),
    /** Manual card marker when the item's topic is switched off for automatic prompts (manual still shows everything). */
    TOPIC_OFF_FOR_AUTOMATIC("topicOffForAutomatic", l("Topic off for automatic prompts", "此话题的自动提示已关闭")),
}

/** Display name of a topic; null is shown as "Other" (it follows the Other switch). */
fun localizeTopic(topic: Topic?, locale: UiLocale): String = TOPIC_LABELS.getValue(effectiveTopic(topic))[locale]

fun localizeTopicUiString(key: TopicUiString, locale: UiLocale): String = key.copy[locale]

/** One row of the topic list as Settings / onboarding render it. */
data class TopicChoice(val topic: Topic, val label: String)

/** The topic list: TOPIC_DISPLAY_ORDER with localized names. */
fun topicChoices(locale: UiLocale): List<TopicChoice> = TOPIC_DISPLAY_ORDER.map { TopicChoice(it, localizeTopic(it, locale)) }

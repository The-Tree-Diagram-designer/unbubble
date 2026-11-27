package com.cognitivefirewall.android.core.scoring

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.RUBRIC_VERSION
import com.cognitivefirewall.android.core.contracts.ReasonCode
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.gating.UnitCompleteness
import com.cognitivefirewall.android.core.gating.shouldAbstainIncompleteUnit

/*
 * Device-side subset of the TypeScript reference scoring (interpret, codes, textStats, config):
 * the input-quality preflight, local abstentions and the reason-code tables (the rubric v3 legacy path; no relay and
 * no remote model any more, the on-device law program decides). Pure; never copies text into a result.
 */

/** codes.ts CATEGORY_REASON_CODES. */
val CATEGORY_REASON_CODES: Map<RiskCategory, ReasonCode> = linkedMapOf(
    RiskCategory.PAYMENT_OR_TRANSFER_REQUEST to ReasonCode.ASKS_FOR_MONEY_OR_TRANSFER,
    RiskCategory.CREDENTIAL_OR_OTP_REQUEST to ReasonCode.ASKS_FOR_PASSWORD_OR_CODE,
    RiskCategory.IMPERSONATION to ReasonCode.CLAIMS_OFFICIAL_AUTHORITY,
    RiskCategory.URGENCY_OR_SECRECY_PRESSURE to ReasonCode.CREATES_URGENCY_OR_SECRECY,
    RiskCategory.GUARANTEED_INVESTMENT to ReasonCode.PROMISES_GUARANTEED_RETURNS,
    RiskCategory.MIRACLE_CURE_OR_HEALTH_MISINFORMATION to ReasonCode.PROMISES_MIRACLE_CURE,
    RiskCategory.UNSUPPORTED_EXTRAORDINARY_CLAIM to ReasonCode.EXTRAORDINARY_CLAIM_WITHOUT_EVIDENCE,
    RiskCategory.MISLEADING_CITATION to ReasonCode.CITES_UNVERIFIABLE_SOURCE,
    RiskCategory.MISSING_CONTEXT to ReasonCode.CONTEXT_APPEARS_MISSING,
)

/** codes.ts ABSTAIN_REASON_CODES: the reason shown with an abstention. */
val ABSTAIN_REASON_CODES: Map<AbstainReason, ReasonCode?> = linkedMapOf(
    AbstainReason.INSUFFICIENT_TEXT to ReasonCode.INSUFFICIENT_TEXT,
    AbstainReason.INCOMPLETE_UNIT to ReasonCode.INCOMPLETE_UNIT,
    AbstainReason.LOW_EXTRACTION_QUALITY to ReasonCode.LOW_EXTRACTION_QUALITY,
    AbstainReason.MODEL_UNAVAILABLE to ReasonCode.MODEL_UNAVAILABLE,
    AbstainReason.LOW_MODEL_CONFIDENCE to ReasonCode.LOW_MODEL_CONFIDENCE,
    AbstainReason.OPINION_OR_VIEWPOINT_ONLY to ReasonCode.OPINION_NOT_RATED,
    AbstainReason.SATIRE_OR_QUOTATION to ReasonCode.POSSIBLE_SATIRE_OR_QUOTE,
    AbstainReason.SENSITIVE_SCREEN_SKIPPED to ReasonCode.SENSITIVE_SCREEN_SKIPPED,
    AbstainReason.BUDGET_EXHAUSTED to ReasonCode.BUDGET_EXHAUSTED,
    AbstainReason.NO_CLAIM to ReasonCode.NO_CLAIM,
)

/** The SCORING_THRESHOLDS the device uses (config.ts; starting parameters, overridable like resolveScoringThresholds). */
data class ScoringThresholds(
    /** Letters/digits needed for non-CJK text. */
    val minMeaningfulChars: Int = 12,
    /** CJK characters needed (mixed text uses the weighted sum of both limits). */
    val minMeaningfulCjkChars: Int = 6,
    /** Extraction quality (OCR/caption signal, not truth) below this abstains. */
    val minExtractionQuality: Double = 0.5,
)

val SCORING_THRESHOLDS: ScoringThresholds = ScoringThresholds()

data class MeaningfulCharCounts(val cjk: Int, val other: Int)

private val CJK_SCRIPTS = setOf(
    Character.UnicodeScript.HAN,
    Character.UnicodeScript.HIRAGANA,
    Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.HANGUL,
)

/** textStats.ts `isCjkChar` on one code point (`\p{Script=Han|Hiragana|Katakana|Hangul}`). */
fun isCjkCodePoint(cp: Int): Boolean = try {
    Character.UnicodeScript.of(cp) in CJK_SCRIPTS
} catch (_: IllegalArgumentException) {
    false
}

private fun isLetterOrNumberCp(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
    Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
    Character.OTHER_LETTER, Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
    -> true
    else -> false
}

/** Counts letters/digits only (per code point, like JS `for…of`); whitespace, punctuation and emoji never count. */
fun countMeaningfulChars(text: String): MeaningfulCharCounts {
    var cjk = 0
    var other = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        if (isCjkCodePoint(cp)) cjk++ else if (isLetterOrNumberCp(cp)) other++
        i += Character.charCount(cp)
    }
    return MeaningfulCharCounts(cjk, other)
}

/** cjk/minCjk + other/minLatin >= 1, cross-multiplied (no float rounding at the boundary). */
fun hasEnoughTextToJudge(text: String, t: ScoringThresholds = SCORING_THRESHOLDS): Boolean {
    val (cjk, other) = countMeaningfulChars(text)
    return cjk.toLong() * t.minMeaningfulChars + other.toLong() * t.minMeaningfulCjkChars >= t.minMeaningfulChars.toLong() * t.minMeaningfulCjkChars
}

/**
 * interpret.ts `scoringPreflightAbstain`: input-quality abstentions that need no model call (short or garbled
 * text is never sent: no cost, no upload).
 */
fun scoringPreflightAbstain(text: String, extractionQuality: Double, thresholds: ScoringThresholds = SCORING_THRESHOLDS, completeness: UnitCompleteness? = null): AbstainReason? {
    if (shouldAbstainIncompleteUnit(text, completeness)) return AbstainReason.INCOMPLETE_UNIT
    if (!hasEnoughTextToJudge(text, thresholds)) return AbstainReason.INSUFFICIENT_TEXT
    if (!(extractionQuality.isFinite() && extractionQuality >= thresholds.minExtractionQuality)) return AbstainReason.LOW_EXTRACTION_QUALITY
    return null
}

const val UNKNOWN_MODEL_ID: String = "unknown-model"
private val MODEL_ID_PATTERN = Regex("[A-Za-z0-9._:-]{1,64}")

/**
 * interpret.ts `abstainedPreliminaryRisk`: "not enough to say" — null score, never 0, never "safe"; no epistemic
 * fields (tier none).
 */
fun abstainedPreliminaryRisk(
    reason: AbstainReason,
    locale: UiLocale,
    modelId: String,
    elapsedMs: Long,
    rubricVersion: String = RUBRIC_VERSION,
    modelConfidence: Double? = null,
): PreliminaryRisk {
    val codes = listOfNotNull(ABSTAIN_REASON_CODES[reason])
    return PreliminaryRisk(
        suspicionScore = null,
        possibleHarmScore = null,
        categories = emptyList(),
        reasonCodes = codes,
        reasons = codes.map { localizeReasonCode(it, locale) },
        abstained = true,
        abstainReason = reason,
        alertKind = null,
        notFactChecked = true,
        modelId = if (MODEL_ID_PATTERN.matches(modelId)) modelId else UNKNOWN_MODEL_ID,
        rubricVersion = if (rubricVersion.length in 1..64) rubricVersion else RUBRIC_VERSION,
        modelConfidence = modelConfidence?.takeIf { it.isFinite() && it in 0.0..1.0 },
        levelProbabilities = null,
        elapsedMs = if (elapsedMs > 0) elapsedMs else 0,
        contentKind = null,
        evidenceGapScore = null,
        signals = emptyList(),
        selfQuestions = emptyList(),
        topic = null,
        nudgeTier = NudgeTier.NONE,
    )
}

/**
 * pipeline/risk.ts `withTemplateReasons`: defense in depth on the device — `reasons` are re-rendered from the
 * reason CODES and `selfQuestions` from the signal CODES, so no server free text (which could echo content)
 * reaches outcomes, the UI or notifications. Lengths stay aligned.
 */
fun withTemplateReasons(risk: PreliminaryRisk, locale: UiLocale): PreliminaryRisk = risk.copy(
    reasons = risk.reasonCodes.map { localizeReasonCode(it, locale) },
    selfQuestions = risk.signals.map { localizeSelfQuestion(it, locale) },
)

/** interpret.ts: incomplete scam candidates cannot fall back to epistemic nudges or labels. */
private val INCOMPLETE_SCAM_CATEGORIES = setOf(
    RiskCategory.PAYMENT_OR_TRANSFER_REQUEST, RiskCategory.CREDENTIAL_OR_OTP_REQUEST,
    RiskCategory.IMPERSONATION, RiskCategory.URGENCY_OR_SECRECY_PRESSURE,
    RiskCategory.GUARANTEED_INVESTMENT, RiskCategory.MIRACLE_CURE_OR_HEALTH_MISINFORMATION,
)

fun applyIncompleteUnitPolicy(risk: PreliminaryRisk, incomplete: Boolean, locale: UiLocale): PreliminaryRisk {
    if (!incomplete) return risk
    if (risk.abstained || risk.alertKind != AlertKind.POSSIBLE_SCAM) {
        return abstainedPreliminaryRisk(AbstainReason.INCOMPLETE_UNIT, locale, risk.modelId, risk.elapsedMs, risk.rubricVersion)
    }
    val categories = risk.categories.filter { it in INCOMPLETE_SCAM_CATEGORIES }
    val codes = categories.map { CATEGORY_REASON_CODES.getValue(it) }
    return risk.copy(
        categories = categories, reasonCodes = codes, reasons = codes.map { localizeReasonCode(it, locale) },
        contentKind = null, evidenceGapScore = null, signals = emptyList(), selfQuestions = emptyList(),
        topic = null, nudgeTier = NudgeTier.SCAM_ALERT,
    )
}

@file:OptIn(ExperimentalSerializationApi::class)

package com.cognitivefirewall.android.core.contracts

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/*
 * Mirror of the TypeScript contract risk.ts.
 */

/**
 * Preliminary, rubric-normalized assessment. Never a truth verdict.
 * `suspicionScore` is the scam / manipulation score; `evidenceGapScore` is how far the claims go
 * beyond the support shown. Both are app-defined normalizations of ordered rubrics, NOT probabilities
 * that the content is false. `null` means "not enough to say" (abstain), never "safe". Always
 * `notFactChecked = true`. Opinion/satire/quotation are labeled via [contentKind] / OPINION_LABEL.
 */
@Serializable
data class PreliminaryRisk(
    val suspicionScore: Int?,
    /** `.nullable().optional()` in TS: omitted when null here (TS treats absent and null alike). */
    val possibleHarmScore: Int? = null,
    val categories: List<RiskCategory>,
    val reasonCodes: List<ReasonCode>,
    /** Localized renderings of `reasonCodes` from finite templates. */
    val reasons: List<String>,
    val abstained: Boolean,
    val abstainReason: AbstainReason?,
    /** Suggested alert headline if policy allows; the device still decides whether to notify. */
    val alertKind: AlertKind?,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val notFactChecked: Boolean = true,
    /** Versioned model ID that answered (e.g. jev-1.13.0), or "mock-*" in mock mode. */
    val modelId: String,
    val rubricVersion: String,
    /** Model's confidence for the primary suspicion question (0..1), if returned. */
    @Serializable(with = JsNumberSerializer::class) val modelConfidence: Double?,
    /** Level probability distribution for the primary Score question, if returned. */
    val levelProbabilities: Map<String, @Serializable(with = JsNumberSerializer::class) Double>?,
    val elapsedMs: Long,
    // --- Epistemic assessment. All required on the wire; null/empty = not assessed. ---
    val contentKind: ContentKind?,
    val evidenceGapScore: Int?,
    /** Epistemic signals present, each at most once. */
    val signals: List<EpistemicSignal>,
    /** Localized self-questions from finite templates, aligned 1:1 with [signals]. */
    val selfQuestions: List<String>,
    /** Coarse topic for the on-device digest only; never a stance. */
    val topic: Topic?,
    /** Suggested presentation tier; the device applies user settings, thresholds and rate limits. */
    val nudgeTier: NudgeTier,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        intRange(suspicionScore?.toLong(), "suspicionScore", min = 0, max = 100)
        intRange(possibleHarmScore?.toLong(), "possibleHarmScore", min = 0, max = 100)
        check(categories.size <= 9, "categories", "too many (max 9)")
        check(reasonCodes.size <= 15, "reasonCodes", "too many (max 15)")
        check(reasons.size <= 15, "reasons", "too many (max 15)")
        reasons.forEachIndexed { i, r -> stringLength(r, "reasons[$i]", max = 200) }
        check(notFactChecked, "notFactChecked", "must be true")
        stringLength(modelId, "modelId", min = 1, max = 64)
        stringLength(rubricVersion, "rubricVersion", min = 1, max = 64)
        numberRange(modelConfidence, "modelConfidence", min = 0.0, max = 1.0)
        levelProbabilities?.forEach { (k, v) -> numberRange(v, "levelProbabilities.$k", min = 0.0, max = 1.0) }
        intRange(elapsedMs, "elapsedMs", min = 0)

        if (abstained && suspicionScore != null) add("suspicionScore", "abstained results must have null score")
        if (abstained && abstainReason == null) add("abstainReason", "abstained results need an abstainReason")
        if (!abstained && suspicionScore == null) add("abstained", "null score must be marked abstained")
        if (reasons.size != reasonCodes.size) add("reasons", "reasons must align 1:1 with reasonCodes")

        intRange(evidenceGapScore?.toLong(), "evidenceGapScore", min = 0, max = 100)
        val maxSignals = EpistemicSignal.entries.size
        check(signals.size <= maxSignals, "signals", "too many (max $maxSignals)")
        check(selfQuestions.size <= maxSignals, "selfQuestions", "too many (max $maxSignals)")
        selfQuestions.forEachIndexed { i, q -> stringLength(q, "selfQuestions[$i]", min = 1, max = 200) }
        if (abstained) {
            if (evidenceGapScore != null) add("evidenceGapScore", "abstained results must have null evidenceGapScore")
            if (signals.isNotEmpty() || selfQuestions.isNotEmpty()) add("signals", "abstained results carry no signals or self-questions")
            if (nudgeTier != NudgeTier.NONE) add("nudgeTier", "abstained results must have nudgeTier none")
        }
        if (signals.toSet().size != signals.size) add("signals", "signals must be unique")
        if (signals.size != selfQuestions.size) add("selfQuestions", "selfQuestions must align 1:1 with signals")
        if (nudgeTier == NudgeTier.SCAM_ALERT && alertKind != AlertKind.POSSIBLE_SCAM) add("nudgeTier", "scam_alert requires alertKind possible_scam")
        if (nudgeTier == NudgeTier.EPISTEMIC_NUDGE && (evidenceGapScore == null || signals.isEmpty())) {
            add("nudgeTier", "epistemic_nudge requires an evidenceGapScore and at least one signal")
        }
        if (nudgeTier == NudgeTier.OPINION_LABEL && contentKind !in OPINION_LABEL_CONTENT_KINDS) {
            add("nudgeTier", "opinion_label requires an opinion, satire or quotation contentKind")
        }
        // Only claims are scored; opinion/satire/quotation/no-claim (and unassessed) carry no gap score or signals.
        if ((evidenceGapScore != null || signals.isNotEmpty()) && contentKind !in EVIDENCE_GAP_CONTENT_KINDS) {
            add("contentKind", "evidenceGapScore and signals require a factual_claim or mixed contentKind")
        }
    }.result()
}

/** Real token usage reported by the provider plus a cost estimate from configured prices. */
@Serializable
data class UsageMeter(
    val inputTokens: Long,
    val outputTokens: Long,
    /** null when no price is configured — never a fabricated unit cost. */
    @Serializable(with = JsNumberSerializer::class) val estimatedCostUsd: Double?,
    val priceSource: String?,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        intRange(inputTokens, "inputTokens", min = 0)
        intRange(outputTokens, "outputTokens", min = 0)
        numberRange(estimatedCostUsd, "estimatedCostUsd", min = 0.0)
        stringLength(priceSource, "priceSource", max = 200)
    }.result()
}

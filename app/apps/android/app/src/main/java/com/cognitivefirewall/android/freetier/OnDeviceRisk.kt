package com.cognitivefirewall.android.freetier

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.pipeline.ReadingPosition
import com.cognitivefirewall.android.core.scoring.abstainedPreliminaryRisk
import com.cognitivefirewall.android.core.scoring.localizeSelfQuestion
import com.cognitivefirewall.android.freetier.law.Facts

/**
 * PROVISIONAL mapping of an on-device law verdict onto the existing risk contract, so the device's nudge / alert policy,
 * history and digest work unchanged for the free tier. The law program already decided: a `nudge` carries a full evidence-gap
 * score (any user threshold passes), a `scam_warning` a full suspicion score; every other verdict presents nothing.
 *   nudge         -> EPISTEMIC_NUDGE, contentKind factual_claim, one signal derived from the evidence fact (F7 / F9)
 *   scam_warning  -> SCAM_ALERT (alertKind possible_scam)
 *   no_nudge, needs_trace (no tracing layer on the phone: G2.13 追加款第二项 "溯源层做好前不提醒") -> NONE
 *   scam_verify (law v3.33: F5 check = the reader's verification prompt of G2.12 第 4 追加款, not a scam finding, not a nudge)
 *                 -> NONE for now: the app has no verification-prompt UI or copy yet (a product decision); never an abstention
 *   not_judged    -> abstained (incomplete_unit for a cut-off text, low_extraction_quality otherwise)
 *   no verdict    -> abstained (model_unavailable)
 * Opinion labels are NOT produced (the law program has no such output); that is a product decision left open.
 * Pure (no Android types).
 */
object OnDeviceRisk {
    fun risk(verdict: String?, facts: Facts, modelId: String, rubricVersion: String, elapsedMs: Long, locale: UiLocale): PreliminaryRisk {
        val kind = when (facts["F3"]) { "fact" -> ContentKind.FACTUAL_CLAIM; "opinion" -> ContentKind.OPINION_OR_COMMENTARY; "satire" -> ContentKind.SATIRE_OR_PARODY; else -> ContentKind.NO_CLAIM }
        fun scored(suspicion: Int, gap: Int, tier: NudgeTier, alert: AlertKind?, ck: ContentKind, signals: List<EpistemicSignal>) = PreliminaryRisk(
            suspicionScore = suspicion, possibleHarmScore = null, categories = emptyList(), reasonCodes = emptyList(), reasons = emptyList(),
            abstained = false, abstainReason = null, alertKind = alert, notFactChecked = true, modelId = modelId, rubricVersion = rubricVersion,
            modelConfidence = null, levelProbabilities = null, elapsedMs = elapsedMs.coerceAtLeast(0), contentKind = ck,
            evidenceGapScore = gap, signals = signals, selfQuestions = signals.map { localizeSelfQuestion(it, locale) }, topic = null, nudgeTier = tier,
        )
        return when (verdict) {
            "nudge" -> scored(0, 100, NudgeTier.EPISTEMIC_NUDGE, null, ContentKind.FACTUAL_CLAIM, listOf(signalOf(facts)))
            "scam_warning" -> scored(100, 0, NudgeTier.SCAM_ALERT, AlertKind.POSSIBLE_SCAM, kind, emptyList())
            "no_nudge", "needs_trace", "scam_verify" -> scored(0, 0, NudgeTier.NONE, null, kind, emptyList())
            "not_judged" -> abstainedPreliminaryRisk(if (facts["F1"] == "cut_off") AbstainReason.INCOMPLETE_UNIT else AbstainReason.LOW_EXTRACTION_QUALITY, locale, modelId, elapsedMs, rubricVersion)
            else -> abstainedPreliminaryRisk(AbstainReason.MODEL_UNAVAILABLE, locale, modelId, elapsedMs, rubricVersion)
        }
    }

    /** The one self-question signal for a nudge, from what the evidence fact says is missing. */
    fun signalOf(facts: Facts): EpistemicSignal = when {
        facts["F9"] == "generalised" || facts["F7"] == "L_scope_exceeded" -> EpistemicSignal.OVERGENERALIZATION
        facts["F7"] == "L_hearsay" || facts["F2"] == "unsourced_news" || facts["F2"] == "doubting_forward" -> EpistemicSignal.RUMOR_OR_HEARSAY
        facts["F7"] in listOf("L_speaker_only", "L_media_relay", "L_vague_study", "L_self_serving", "L_self_citation", "L_unseen_media") -> EpistemicSignal.UNVERIFIABLE_SOURCE
        else -> EpistemicSignal.UNSOURCED_CLAIM
    }

    /** The reading companion's position step (ArticleReadingFlow), from the completeness and position facts. */
    fun readingPosition(facts: Facts): ReadingPosition = when {
        facts["F1"] == "cut_off" -> ReadingPosition.NOT_YET
        facts["F2"] == "unclear" || facts["F1"] == "unreadable" || facts["F1"] == "missing_media" -> ReadingPosition.UNCLEAR
        facts["F2"] in listOf("asserts_own", "stance_by_selection", "unsourced_news", "doubting_forward") -> ReadingPosition.ASSERTION
        else -> ReadingPosition.NO_POSITION
    }
}

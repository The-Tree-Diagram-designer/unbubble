package com.cognitivefirewall.android.core.policy

import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.FACTUAL_ONLY_NUDGE_CONTENT_KINDS
import com.cognitivefirewall.android.core.contracts.NUDGE_CONTENT_KINDS
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.OPINION_LABEL_CONTENT_KINDS
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.isTopicEnabled
import com.cognitivefirewall.android.core.scoring.RiskUiString
import com.cognitivefirewall.android.core.scoring.formatNudge
import com.cognitivefirewall.android.core.scoring.localizeRiskUiString
import com.cognitivefirewall.android.core.scoring.localizeSignalLabel
import com.cognitivefirewall.android.core.scoring.separatorsFor
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Port of the TypeScript reference nudge policy and nudge text: epistemic-nudge
 * and overlay-label decisions, parallel to decideAlert. Evaluate immediately before presenting, with
 * the CURRENT gates / epoch / visibility / Selective Apps state and the CURRENT NudgePreferences. Nothing here
 * reads, infers or scores a stance; `risk.selfQuestions` are never read. The coarse
 * `topic` (a subject, never a stance) is read only to honour the user's topic choice (`enabledTopics`; a null topic
 * follows OTHER). Scam alerts (decideAlert) never read it. The default nudge threshold
 * DEFAULT_NUDGE_THRESHOLD (75) applies to factual and mixed claims (NUDGE_CONTENT_KINDS); the factual-claims-only rule is
 * a policy flag (`factualClaimsOnly`, default DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY = off). All are global form rules,
 * identical for every side, topic and source.
 */

/** NUDGE_DECISION_REASONS, precedence order. */
@Serializable
enum class NudgeDecisionReason {
    @SerialName("manual_in_app") MANUAL_IN_APP,
    @SerialName("stale_epoch") STALE_EPOCH,
    @SerialName("auto_alert_not_permitted") AUTO_ALERT_NOT_PERMITTED,
    @SerialName("content_not_visible") CONTENT_NOT_VISIBLE,
    @SerialName("source_app_not_allowed") SOURCE_APP_NOT_ALLOWED,
    @SerialName("source_app_changed") SOURCE_APP_CHANGED,
    @SerialName("invalid_preferences") INVALID_PREFERENCES,
    @SerialName("instant_nudges_off") INSTANT_NUDGES_OFF,
    @SerialName("abstained") ABSTAINED,
    @SerialName("topic_disabled") TOPIC_DISABLED,
    @SerialName("not_nudge_tier") NOT_NUDGE_TIER,
    @SerialName("invalid_score") INVALID_SCORE,
    @SerialName("below_threshold") BELOW_THRESHOLD,
    @SerialName("no_signals") NO_SIGNALS,
    @SerialName("already_nudged") ALREADY_NUDGED,
    @SerialName("rate_limited") RATE_LIMITED,
    @SerialName("nudge") NUDGE,
}

/** OVERLAY_DECISION_REASONS, precedence order. Overlay labels are Android-only (experimental). */
@Serializable
enum class OverlayDecisionReason {
    @SerialName("manual_in_app") MANUAL_IN_APP,
    @SerialName("stale_epoch") STALE_EPOCH,
    @SerialName("auto_alert_not_permitted") AUTO_ALERT_NOT_PERMITTED,
    @SerialName("content_not_visible") CONTENT_NOT_VISIBLE,
    @SerialName("source_app_not_allowed") SOURCE_APP_NOT_ALLOWED,
    @SerialName("source_app_changed") SOURCE_APP_CHANGED,
    @SerialName("invalid_preferences") INVALID_PREFERENCES,
    @SerialName("overlay_android_only") OVERLAY_ANDROID_ONLY,
    @SerialName("overlay_labels_off") OVERLAY_LABELS_OFF,
    @SerialName("invalid_anchor") INVALID_ANCHOR,
    @SerialName("abstained") ABSTAINED,
    @SerialName("topic_disabled") TOPIC_DISABLED,
    @SerialName("no_label_tier") NO_LABEL_TIER,
    @SerialName("opinion_labels_off") OPINION_LABELS_OFF,
    @SerialName("invalid_score") INVALID_SCORE,
    @SerialName("below_threshold") BELOW_THRESHOLD,
    @SerialName("no_signals") NO_SIGNALS,
    @SerialName("already_labeled") ALREADY_LABELED,
    @SerialName("label") LABEL,
}

/** NUDGE_THRESHOLD_REASONS: score-only subset, for relabeling after a threshold change. */
@Serializable
enum class NudgeThresholdReason {
    @SerialName("invalid_threshold") INVALID_THRESHOLD,
    @SerialName("abstained") ABSTAINED,
    @SerialName("not_nudge_tier") NOT_NUDGE_TIER,
    @SerialName("invalid_score") INVALID_SCORE,
    @SerialName("below_threshold") BELOW_THRESHOLD,
    @SerialName("no_signals") NO_SIGNALS,
    @SerialName("meets_threshold") MEETS_THRESHOLD,
}

data class NudgeDecisionInput(
    val risk: PreliminaryRisk,
    /** CURRENT preferences; null = unreadable → nothing is presented. */
    val preferences: NudgePreferences?,
    val platform: Platform,
    /** Locale of the overlay label text. */
    val locale: UiLocale,
    val gates: ProtectionGates?,
    val resultEpoch: Long,
    val currentEpoch: Long,
    val contentStillVisible: Boolean,
    val selectiveApps: SelectiveAppsAlertContext?,
    /** NudgeRateLimiter.hasNudged(key): once per stable item. */
    val alreadyNudgedForKey: Boolean,
    /** Non-consuming NudgeRateLimiter.check().allowed; record(key) only after delivery. */
    val rateLimitAllows: Boolean,
    /** Overlay "once per stable item" memory for the same key. */
    val alreadyLabeledForKey: Boolean,
    /** Opaque content id the overlay chip is anchored to. */
    val anchorContentId: String,
    val origin: AlertOrigin,
    /**
     * Optional factual-claims-only rule: true = nudge / chip FACTUAL_CLAIM results only (a MIXED result →
     * NOT_NUDGE_TIER / NO_LABEL_TIER). Default [DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY] (false): factual and mixed claims.
     */
    val factualClaimsOnly: Boolean = DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY,
)

/** An overlay chip: templates only, ends with "Not fact-checked". */
data class OverlayLabel(val tier: NudgeTier, val text: String, val anchorContentId: String)

data class OverlayDecision(val show: Boolean, val reason: OverlayDecisionReason, val label: OverlayLabel?)

data class NudgeDecision(
    /** Deliver the instant light nudge. Only ever true for automatic results. */
    val instant: Boolean,
    /** Render the nudge / label in the app: always for manual results, else iff [instant]. */
    val showInApp: Boolean,
    val reason: NudgeDecisionReason,
    val overlay: OverlayDecision,
)

data class NudgeThresholdEligibility(val eligible: Boolean, val reason: NudgeThresholdReason)

/**
 * Scam-alert threshold on suspicionScore and nudge threshold on evidenceGapScore, plus the optional factual-claims-only
 * rule ([NudgeDecisionInput.factualClaimsOnly]; default off).
 */
data class TierThresholds(val alertThreshold: Int, val nudgeThreshold: Int, val factualClaimsOnly: Boolean = DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY)

/**
 * The content kinds a nudge may be shown for (= TS nudgeContentKinds): NUDGE_CONTENT_KINDS (FACTUAL_CLAIM, MIXED) by
 * default, FACTUAL_ONLY_NUDGE_CONTENT_KINDS when the optional factual-claims-only rule is on.
 */
fun nudgeContentKinds(factualClaimsOnly: Boolean = DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY): Set<ContentKind> =
    if (factualClaimsOnly) FACTUAL_ONLY_NUDGE_CONTENT_KINDS else NUDGE_CONTENT_KINDS

private val ANCHOR_RE = Regex("[A-Za-z0-9_-]{16,128}")

private fun isPercent(n: Int?): Boolean = n != null && n in 0..100

/** Opinion / satire / quotation: labeled, never scored (OPINION_LABEL_CONTENT_KINDS). */
fun isLabelContentKind(kind: ContentKind?): Boolean = kind != null && kind in OPINION_LABEL_CONTENT_KINDS

/** Evidence-gap rows of an `epistemic_nudge` result (threshold assumed valid). */
private fun gapBlocker(risk: PreliminaryRisk, threshold: Int): NudgeThresholdReason? = when {
    !isPercent(risk.evidenceGapScore) -> NudgeThresholdReason.INVALID_SCORE
    risk.evidenceGapScore!! < threshold -> NudgeThresholdReason.BELOW_THRESHOLD
    risk.signals.isEmpty() -> NudgeThresholdReason.NO_SIGNALS
    else -> null
}

/**
 * `epistemic_nudge` on a claim ([nudgeContentKinds]: factual or mixed by default): opinion is labeled, not scored. With
 * the optional factual-claims-only rule on, a MIXED result is assessed but never nudged (NOT_NUDGE_TIER).
 */
private fun isNudgeTierClaim(risk: PreliminaryRisk, factualClaimsOnly: Boolean): Boolean =
    risk.nudgeTier == NudgeTier.EPISTEMIC_NUDGE && risk.contentKind in nudgeContentKinds(factualClaimsOnly)

private fun epistemicBlocker(risk: PreliminaryRisk, threshold: Int, factualClaimsOnly: Boolean): NudgeThresholdReason? =
    if (isNudgeTierClaim(risk, factualClaimsOnly)) gapBlocker(risk, threshold) else NudgeThresholdReason.NOT_NUDGE_TIER

/** Re-evaluates nudge eligibility from a STORED result; never re-runs an analysis, never presents anything. */
fun rescoreNudgeForThreshold(risk: PreliminaryRisk, threshold: Int, factualClaimsOnly: Boolean = DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY): NudgeThresholdEligibility {
    if (!isPercent(threshold)) return NudgeThresholdEligibility(false, NudgeThresholdReason.INVALID_THRESHOLD)
    if (risk.abstained) return NudgeThresholdEligibility(false, NudgeThresholdReason.ABSTAINED)
    val blocked = epistemicBlocker(risk, threshold, factualClaimsOnly)
    return if (blocked != null) NudgeThresholdEligibility(false, blocked) else NudgeThresholdEligibility(true, NudgeThresholdReason.MEETS_THRESHOLD)
}

/**
 * The tier a stored result counts as under the given thresholds, ignoring delivery state (the reading digest is
 * itself a delivery form). Precedence: scam_alert > epistemic_nudge > opinion_label > none; abstentions none.
 */
fun classifyNudgeTier(risk: PreliminaryRisk, thresholds: TierThresholds): NudgeTier {
    if (risk.abstained) return NudgeTier.NONE
    return when (risk.nudgeTier) {
        NudgeTier.SCAM_ALERT ->
            if (risk.alertKind == AlertKind.POSSIBLE_SCAM && rescoreForThreshold(risk, thresholds.alertThreshold).eligible) NudgeTier.SCAM_ALERT else NudgeTier.NONE
        NudgeTier.EPISTEMIC_NUDGE -> if (rescoreNudgeForThreshold(risk, thresholds.nudgeThreshold, thresholds.factualClaimsOnly).eligible) NudgeTier.EPISTEMIC_NUDGE else NudgeTier.NONE
        NudgeTier.OPINION_LABEL -> if (isLabelContentKind(risk.contentKind)) NudgeTier.OPINION_LABEL else NudgeTier.NONE
        NudgeTier.NONE -> NudgeTier.NONE
    }
}

/**
 * Topic filtering for stored state (reading digest, history): true when the user turned off the result's topic
 * ([isTopicEnabled]: a null topic follows OTHER; null preferences enable nothing) and the result does not count as a
 * SCAM_ALERT — scam alerts are topic-independent. A filtered result is neither shown nor recorded. [tier]: the stored
 * tier ([classifyNudgeTier]) or the tier presented.
 */
fun filteredByTopic(tier: NudgeTier, topic: Topic?, preferences: NudgePreferences?): Boolean =
    tier != NudgeTier.SCAM_ALERT && !isTopicEnabled(preferences, topic)

fun filteredByTopic(tier: NudgeTier, risk: PreliminaryRisk, preferences: NudgePreferences?): Boolean = filteredByTopic(tier, risk.topic, preferences)

private fun stalenessFor(input: NudgeDecisionInput): AlertDecisionReason? =
    stalenessReason(input.resultEpoch, input.currentEpoch, input.gates, input.contentStillVisible, input.selectiveApps)

private fun AlertDecisionReason.asNudge(): NudgeDecisionReason = NudgeDecisionReason.valueOf(name)

private fun AlertDecisionReason.asOverlay(): OverlayDecisionReason = OverlayDecisionReason.valueOf(name)

private fun NudgeThresholdReason.asNudge(): NudgeDecisionReason = NudgeDecisionReason.valueOf(name)

private fun NudgeThresholdReason.asOverlay(): OverlayDecisionReason = OverlayDecisionReason.valueOf(name)

/** Fully resolved, valid preferences only (validate(): threshold 0..100, unique enabledTopics). */
private fun readPreferences(input: NudgeDecisionInput): NudgePreferences? = input.preferences?.takeIf { it.validate().isEmpty() }

private fun instantBlocker(input: NudgeDecisionInput, prefs: NudgePreferences?): NudgeDecisionReason? {
    stalenessFor(input)?.let { return it.asNudge() }
    if (prefs == null) return NudgeDecisionReason.INVALID_PREFERENCES
    if (!prefs.instantNudges) return NudgeDecisionReason.INSTANT_NUDGES_OFF
    if (input.risk.abstained) return NudgeDecisionReason.ABSTAINED
    if (!isTopicEnabled(prefs, input.risk.topic)) return NudgeDecisionReason.TOPIC_DISABLED
    epistemicBlocker(input.risk, prefs.nudgeThreshold, input.factualClaimsOnly)?.let { return it.asNudge() }
    if (input.alreadyNudgedForKey) return NudgeDecisionReason.ALREADY_NUDGED
    if (!input.rateLimitAllows) return NudgeDecisionReason.RATE_LIMITED
    return null
}

private fun decideOverlay(input: NudgeDecisionInput, prefs: NudgePreferences?): OverlayDecision {
    fun no(reason: OverlayDecisionReason) = OverlayDecision(false, reason, null)
    stalenessFor(input)?.let { return no(it.asOverlay()) }
    if (prefs == null) return no(OverlayDecisionReason.INVALID_PREFERENCES)
    if (input.platform != Platform.ANDROID) return no(OverlayDecisionReason.OVERLAY_ANDROID_ONLY)
    if (!prefs.overlayLabels) return no(OverlayDecisionReason.OVERLAY_LABELS_OFF)
    if (!ANCHOR_RE.matches(input.anchorContentId)) return no(OverlayDecisionReason.INVALID_ANCHOR)
    val risk = input.risk
    if (risk.abstained) return no(OverlayDecisionReason.ABSTAINED)
    if (!isTopicEnabled(prefs, risk.topic)) return no(OverlayDecisionReason.TOPIC_DISABLED)
    val tier = when {
        risk.nudgeTier == NudgeTier.OPINION_LABEL -> {
            if (!isLabelContentKind(risk.contentKind)) return no(OverlayDecisionReason.NO_LABEL_TIER)
            if (!prefs.opinionLabels) return no(OverlayDecisionReason.OPINION_LABELS_OFF)
            NudgeTier.OPINION_LABEL
        }
        isNudgeTierClaim(risk, input.factualClaimsOnly) -> {
            gapBlocker(risk, prefs.nudgeThreshold)?.let { return no(it.asOverlay()) }
            NudgeTier.EPISTEMIC_NUDGE
        }
        else -> return no(OverlayDecisionReason.NO_LABEL_TIER)
    }
    if (input.alreadyLabeledForKey) return no(OverlayDecisionReason.ALREADY_LABELED)
    return OverlayDecision(true, OverlayDecisionReason.LABEL, OverlayLabel(tier, formatNudge(risk, input.locale).title, input.anchorContentId))
}

/**
 * Manual results render every tier in the app and never become a notification or an overlay. Any other origin
 * takes the strict automatic path.
 */
fun decideNudge(input: NudgeDecisionInput): NudgeDecision {
    if (input.origin == AlertOrigin.MANUAL) {
        return NudgeDecision(false, true, NudgeDecisionReason.MANUAL_IN_APP, OverlayDecision(false, OverlayDecisionReason.MANUAL_IN_APP, null))
    }
    val prefs = readPreferences(input)
    val blocked = instantBlocker(input, prefs)
    val overlay = decideOverlay(input, prefs)
    return if (blocked != null) NudgeDecision(false, false, blocked, overlay) else NudgeDecision(true, true, NudgeDecisionReason.NUDGE, overlay)
}

// ---------------------------------------------------------------------------------------------
// nudgeText.ts
// ---------------------------------------------------------------------------------------------

/** Signal labels shown in the body after the first one. */
const val MAX_NUDGE_BODY_SIGNALS: Int = 2

/** Instant-nudge copy: [title] and [selfQuestion] are exactly scoring formatNudge; never server strings. */
data class InstantNudgeCopy(val title: String, val selfQuestion: String?, val body: String)

fun formatInstantNudge(risk: PreliminaryRisk, locale: UiLocale): InstantNudgeCopy {
    val n = formatNudge(risk, locale)
    val extra = ArrayList<EpistemicSignal>()
    if (!risk.abstained && risk.nudgeTier == NudgeTier.EPISTEMIC_NUDGE) {
        val first = risk.signals.firstOrNull()
        for (s in risk.signals.drop(1)) if (s != first && s !in extra) extra += s
    }
    val labels = extra.take(MAX_NUDGE_BODY_SIGNALS).map { localizeSignalLabel(it, locale) }
    return InstantNudgeCopy(
        title = n.title,
        selfQuestion = n.selfQuestion,
        body = if (labels.isNotEmpty()) labels.joinToString(separatorsFor(locale).reason) else localizeRiskUiString(RiskUiString.NO_INDEPENDENT_FACT_CHECK, locale),
    )
}

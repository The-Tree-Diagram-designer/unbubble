package com.cognitivefirewall.android.core.policy

import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.scoring.ABSTAIN_REASON_CODES
import com.cognitivefirewall.android.core.scoring.RiskUiString
import com.cognitivefirewall.android.core.scoring.alertHeadline
import com.cognitivefirewall.android.core.scoring.localizeReasonCode
import com.cognitivefirewall.android.core.scoring.localizeRiskUiString
import com.cognitivefirewall.android.core.scoring.separatorsFor
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Port of the TypeScript reference alert policy and alert text.
 *
 * Automatic-alert decision: every condition must hold at display time, so callers evaluate this immediately
 * before notifying — never when the request was sent. A failed check discards the alert; nothing is queued
 * (no delayed alert after Stop/Pause, a mode switch, an app switch or a content change).
 */

/** ALERT_DECISION_REASONS, in precedence order (the first failing check is reported). */
@Serializable
enum class AlertDecisionReason {
    @SerialName("manual_in_app") MANUAL_IN_APP,
    @SerialName("stale_epoch") STALE_EPOCH,
    @SerialName("auto_alert_not_permitted") AUTO_ALERT_NOT_PERMITTED,
    @SerialName("content_not_visible") CONTENT_NOT_VISIBLE,
    @SerialName("source_app_not_allowed") SOURCE_APP_NOT_ALLOWED,
    @SerialName("source_app_changed") SOURCE_APP_CHANGED,
    @SerialName("invalid_threshold") INVALID_THRESHOLD,
    @SerialName("abstained") ABSTAINED,
    @SerialName("invalid_score") INVALID_SCORE,
    @SerialName("below_threshold") BELOW_THRESHOLD,
    @SerialName("no_alert_kind") NO_ALERT_KIND,
    @SerialName("no_categories") NO_CATEGORIES,
    @SerialName("not_alert_tier") NOT_ALERT_TIER,
    @SerialName("already_warned") ALREADY_WARNED,
    @SerialName("rate_limited") RATE_LIMITED,
    @SerialName("notify") NOTIFY,
}

/** THRESHOLD_REASONS: the subset that depends only on the stored result and the threshold. */
@Serializable
enum class ThresholdReason {
    @SerialName("invalid_threshold") INVALID_THRESHOLD,
    @SerialName("abstained") ABSTAINED,
    @SerialName("invalid_score") INVALID_SCORE,
    @SerialName("below_threshold") BELOW_THRESHOLD,
    @SerialName("no_alert_kind") NO_ALERT_KIND,
    @SerialName("no_categories") NO_CATEGORIES,
    @SerialName("not_alert_tier") NOT_ALERT_TIER,
    @SerialName("meets_threshold") MEETS_THRESHOLD,
}

enum class AlertOrigin { AUTOMATIC, MANUAL }

/** SelectiveAppsAlertContext: re-checked at display time, never remembered from send time. */
data class SelectiveAppsAlertContext(
    /** True when a foreground-gated scope is active (Selective Apps or all-except-sensitive accessibility). */
    val required: Boolean,
    /** The OS-verified source package is ALLOWED right now. */
    val sourceAppAllowed: Boolean,
    /** The same verified package (and, for window screenshots, the same window) is still in the foreground. */
    val sourceAppStillForeground: Boolean,
)

/** AlertDecisionInput. Every field must describe the CURRENT state at display time. */
data class AlertDecisionInput(
    val risk: PreliminaryRisk,
    /** User threshold (default DEFAULT_ALERT_THRESHOLD); anything outside 0..100 is `invalid_threshold`. */
    val threshold: Int,
    /** Gates of the CURRENT snapshot; null (unreadable) suppresses. */
    val gates: ProtectionGates?,
    val resultEpoch: Long,
    val currentEpoch: Long,
    val contentStillVisible: Boolean,
    val alreadyWarnedForKey: Boolean,
    /** Non-consuming AlertRateLimiter.check(); record() only after notifying. */
    val rateLimitAllows: Boolean,
    /** Pass whenever a foreground-gated scope applies; omit (null) only outside it. */
    val selectiveApps: SelectiveAppsAlertContext?,
    val origin: AlertOrigin,
)

data class AlertDecision(
    /** Post a system notification. Only ever true for automatic results. */
    val notify: Boolean,
    /** Render the result card in the app. Manual results always render, abstentions included. */
    val showInApp: Boolean,
    val reason: AlertDecisionReason,
)

data class ThresholdEligibility(val eligible: Boolean, val reason: ThresholdReason)

private fun isPercent(n: Int?): Boolean = n != null && n in 0..100

/**
 * An epistemically assessed result (rubric v2, `contentKind` set) reaches the system-notification
 * channel only as the scam subclass; unassessed results (rubric v1) keep the older path.
 */
fun usesAlertChannel(risk: PreliminaryRisk): Boolean = risk.contentKind == null || risk.nudgeTier == NudgeTier.SCAM_ALERT

private fun thresholdBlocker(risk: PreliminaryRisk, threshold: Int): ThresholdReason? = when {
    !isPercent(threshold) -> ThresholdReason.INVALID_THRESHOLD
    risk.abstained || risk.suspicionScore == null -> ThresholdReason.ABSTAINED
    !isPercent(risk.suspicionScore) -> ThresholdReason.INVALID_SCORE
    risk.suspicionScore < threshold -> ThresholdReason.BELOW_THRESHOLD
    risk.alertKind == null -> ThresholdReason.NO_ALERT_KIND
    risk.categories.isEmpty() -> ThresholdReason.NO_CATEGORIES
    !usesAlertChannel(risk) -> ThresholdReason.NOT_ALERT_TIER
    else -> null
}

/**
 * Re-evaluates threshold eligibility from a STORED score (rows 7–13). Never re-runs an analysis and never notifies:
 * stored results belong to an older epoch / no longer visible content.
 */
fun rescoreForThreshold(risk: PreliminaryRisk, threshold: Int): ThresholdEligibility {
    val blocked = thresholdBlocker(risk, threshold)
    return if (blocked != null) ThresholdEligibility(false, blocked) else ThresholdEligibility(true, ThresholdReason.MEETS_THRESHOLD)
}

private fun ThresholdReason.asAlertReason(): AlertDecisionReason = when (this) {
    ThresholdReason.INVALID_THRESHOLD -> AlertDecisionReason.INVALID_THRESHOLD
    ThresholdReason.ABSTAINED -> AlertDecisionReason.ABSTAINED
    ThresholdReason.INVALID_SCORE -> AlertDecisionReason.INVALID_SCORE
    ThresholdReason.BELOW_THRESHOLD -> AlertDecisionReason.BELOW_THRESHOLD
    ThresholdReason.NO_ALERT_KIND -> AlertDecisionReason.NO_ALERT_KIND
    ThresholdReason.NO_CATEGORIES -> AlertDecisionReason.NO_CATEGORIES
    ThresholdReason.NOT_ALERT_TIER -> AlertDecisionReason.NOT_ALERT_TIER
    ThresholdReason.MEETS_THRESHOLD -> AlertDecisionReason.NOTIFY
}

/** Rows 2–6 shared with decideNudge. */
internal fun stalenessReason(
    resultEpoch: Long,
    currentEpoch: Long,
    gates: ProtectionGates?,
    contentStillVisible: Boolean,
    selectiveApps: SelectiveAppsAlertContext?,
): AlertDecisionReason? {
    if (resultEpoch != currentEpoch) return AlertDecisionReason.STALE_EPOCH
    if (gates == null || !(gates.canAutoAnalyze && gates.canAutoAlert)) return AlertDecisionReason.AUTO_ALERT_NOT_PERMITTED
    if (!contentStillVisible) return AlertDecisionReason.CONTENT_NOT_VISIBLE
    if (selectiveApps != null && selectiveApps.required) {
        if (!selectiveApps.sourceAppAllowed) return AlertDecisionReason.SOURCE_APP_NOT_ALLOWED
        if (!selectiveApps.sourceAppStillForeground) return AlertDecisionReason.SOURCE_APP_CHANGED
    }
    return null
}

private fun automaticBlocker(input: AlertDecisionInput): AlertDecisionReason? {
    stalenessReason(input.resultEpoch, input.currentEpoch, input.gates, input.contentStillVisible, input.selectiveApps)?.let { return it }
    thresholdBlocker(input.risk, input.threshold)?.let { return it.asAlertReason() }
    if (input.alreadyWarnedForKey) return AlertDecisionReason.ALREADY_WARNED
    if (!input.rateLimitAllows) return AlertDecisionReason.RATE_LIMITED
    return null
}

/**
 * Manual results are shown in the app and never become a system notification. Any other origin takes the
 * strict automatic path; automatic results that fail have `showInApp = false`.
 */
fun decideAlert(input: AlertDecisionInput): AlertDecision {
    if (input.origin == AlertOrigin.MANUAL) return AlertDecision(notify = false, showInApp = true, reason = AlertDecisionReason.MANUAL_IN_APP)
    val blocked = automaticBlocker(input)
    return if (blocked != null) AlertDecision(false, false, blocked) else AlertDecision(true, true, AlertDecisionReason.NOTIFY)
}

// ---------------------------------------------------------------------------------------------
// alertText.ts
// ---------------------------------------------------------------------------------------------

/** Template-only alert / card text (TS FormattedAlert). Never contains captured text. */
data class FormattedAlert(val title: String, val body: String)

/** Reasons shown in a notification body; more belong on the in-app detail screen. */
const val MAX_ALERT_BODY_REASONS: Int = 2

/**
 * Title: headline · "Suspicion N/100" · "Not fact-checked"; abstentions never show a number. Built only from
 * templates, the integer score and reason CODES (`risk.reasons` free text is ignored).
 */
fun formatAlert(risk: PreliminaryRisk, locale: UiLocale, maxReasons: Int = MAX_ALERT_BODY_REASONS): FormattedAlert {
    val sep = separatorsFor(locale)
    val limit = maxOf(0, maxReasons)
    val reasons = risk.reasonCodes.take(limit).map { localizeReasonCode(it, locale) }
    val notFactChecked = localizeRiskUiString(RiskUiString.NOT_FACT_CHECKED, locale)

    if (risk.abstained || !isPercent(risk.suspicionScore)) {
        val code = risk.abstainReason?.let { ABSTAIN_REASON_CODES[it] }
        val fallback = code?.let { localizeReasonCode(it, locale) } ?: localizeRiskUiString(RiskUiString.NOT_ENOUGH_INFORMATION, locale)
        return FormattedAlert(
            title = listOf(localizeRiskUiString(RiskUiString.NOT_ANALYZED, locale), notFactChecked).joinToString(sep.field),
            body = if (reasons.isNotEmpty()) reasons.joinToString(sep.reason) else fallback,
        )
    }
    val headline = risk.alertKind?.let { alertHeadline(it, locale) } ?: localizeRiskUiString(RiskUiString.PRELIMINARY_RISK_CHECK, locale)
    return FormattedAlert(
        title = listOf(headline, "${localizeRiskUiString(RiskUiString.SUSPICION_LABEL, locale)} ${risk.suspicionScore}/100", notFactChecked)
            .joinToString(sep.field),
        body = if (reasons.isNotEmpty()) reasons.joinToString(sep.reason) else localizeRiskUiString(RiskUiString.NO_INDEPENDENT_FACT_CHECK, locale),
    )
}

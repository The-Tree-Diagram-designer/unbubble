package com.cognitivefirewall.android.core.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * The request / response shapes the on-device pipeline uses internally (manual analysis, the automatic reading path).
 * Nothing here is sent anywhere: the app has no network access.
 */

@Serializable
enum class UiLocale {
    @SerialName("en-US") EN_US,
    @SerialName("zh-CN") ZH_CN,
}

fun isValidInstallId(value: String): Boolean = ContractPatterns.INSTALL_ID.matches(value)

fun isValidClientRequestId(value: String): Boolean = ContractPatterns.CLIENT_REQUEST_ID.matches(value)

/** Keep the old wire shape for short requests, including when talking to an older relay. */
fun requestBudgetVersion(envelope: ContentEnvelope): String? =
    CONTRACT_VERSION.takeIf { envelope.text.length > LEGACY_MAX_ENVELOPE_TEXT_CHARS }

private fun analyzeRequestIssues(clientRequestId: String, envelope: ContentEnvelope, contractVersion: String?): IssueCollector = IssueCollector().apply {
    matches(clientRequestId, ContractPatterns.CLIENT_REQUEST_ID, "clientRequestId", "must match ^[A-Za-z0-9_-]{8,64}$")
    nested("envelope", envelope.validate())
    if (contractVersion != null && contractVersion !in setOf("2.5.0", CONTRACT_VERSION)) {
        add("contractVersion", "unsupported request contract version")
    }
    if (contractVersion != CONTRACT_VERSION && envelope.text.length > LEGACY_MAX_ENVELOPE_TEXT_CHARS) {
        add("envelope.text", "text exceeds the legacy contract maximum")
    }
}

/** An automatic request: session- or allowlist-authorized content. */
@Serializable
data class QuickScanRequest(val clientRequestId: String, val locale: UiLocale, val envelope: ContentEnvelope, val contractVersion: String? = null) {
    fun validate(): List<ContractIssue> = analyzeRequestIssues(clientRequestId, envelope, contractVersion).apply {
        if (envelope.consentProof.kind == ConsentProofKind.MANUAL_SHARE) {
            add("envelope.consentProof.kind", "use a manual request for manual shares")
        }
    }.result()
}

/** A manual request: an explicit, per-item user submission. */
@Serializable
data class ManualAnalyzeRequest(val clientRequestId: String, val locale: UiLocale, val envelope: ContentEnvelope, val contractVersion: String? = null) {
    fun validate(): List<ContractIssue> = analyzeRequestIssues(clientRequestId, envelope, contractVersion).apply {
        if (envelope.consentProof.kind != ConsentProofKind.MANUAL_SHARE) {
            add("envelope.consentProof.kind", "manual-analyze requires manual_share consent")
        }
    }.result()
}

@Serializable
data class AnalyzeResponse(
    val requestId: String,
    val clientRequestId: String,
    val contentId: String,
    val captureSessionId: String?,
    val risk: PreliminaryRisk,
    val usage: UsageMeter,
    val contractVersion: String,
    /** What happened on the model side; anything but OK/MOCK is a quiet, non-alerting result. Optional on the wire. */
    val modelStatus: ModelStatus? = null,
    val readingPosition: String? = null,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        stringLength(requestId, "requestId", min = 1)
        matches(clientRequestId, ContractPatterns.CLIENT_REQUEST_ID, "clientRequestId", "must match ^[A-Za-z0-9_-]{8,64}$")
        stringLength(contentId, "contentId", min = 1)
        if (readingPosition != null && readingPosition !in setOf("shown", "assertion", "no_position", "not_yet", "unclear")) add("readingPosition", "invalid position")
        nested("risk", risk.validate())
        nested("usage", usage.validate())
    }.result()
}

/**
 * Model-side outcome of an analyze call. Every non-ok status comes with an abstained risk (null
 * score) — never a 0 score and never an alert.
 */
@Serializable
enum class ModelStatus {
    /** The model answered. */
    @SerialName("ok") OK,

    /** A mock answered (tests only). */
    @SerialName("mock") MOCK,

    /** Not analyzed: too short / low extraction quality. */
    @SerialName("skipped_preflight") SKIPPED_PREFLIGHT,

    /** Not analyzed: a likely banking / password / OTP screen. */
    @SerialName("skipped_sensitive") SKIPPED_SENSITIVE,
    @SerialName("timeout") TIMEOUT,
    @SerialName("unavailable") UNAVAILABLE,

    /** A usage limit was reached. */
    @SerialName("budget_exhausted") BUDGET_EXHAUSTED,

    /** Analysis is switched off. */
    @SerialName("kill_switch") KILL_SWITCH,
}

@Serializable
data class LatencySummary(
    @Serializable(with = JsNumberSerializer::class) val p50: Double?,
    @Serializable(with = JsNumberSerializer::class) val p95: Double?,
    val samples: Long,
)

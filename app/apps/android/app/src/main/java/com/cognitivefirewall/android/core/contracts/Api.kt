package com.cognitivefirewall.android.core.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Mirror of the TypeScript API contract — the Jev relay wire. The device only ever
 * talks to that relay, authenticated by a per-install token obtained once with an operator-issued
 * enrollment code (no shared project client token); no provider key exists in the app.
 * Consent signals sent here are untrusted server-side: they are enforced on device.
 */

/** Request header names for the Jev relay (API_HEADERS). */
object ApiHeaders {
    const val AUTHORIZATION: String = "authorization"
    const val INSTALL_ID: String = "x-cf-install-id"
    const val NONCE: String = "x-cf-nonce"
    const val TIMESTAMP: String = "x-cf-timestamp"
}

/** Allowed clock skew for replay protection. */
const val REPLAY_WINDOW_MS: Long = 5 * 60 * 1000L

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

/** POST /v1/quick-scan — automatic, session- or allowlist-authorized content. Jev only. */
@Serializable
data class QuickScanRequest(val clientRequestId: String, val locale: UiLocale, val envelope: ContentEnvelope, val contractVersion: String? = null) {
    fun validate(): List<ContractIssue> = analyzeRequestIssues(clientRequestId, envelope, contractVersion).apply {
        if (envelope.consentProof.kind == ConsentProofKind.MANUAL_SHARE) {
            add("envelope.consentProof.kind", "use /v1/manual-analyze for manual shares")
        }
    }.result()
}

/** POST /v1/manual-analyze — explicit, per-item user submission. Jev only. */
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
    /** Real Jev answered. */
    @SerialName("ok") OK,

    /** Mock provider answered (development / no key configured). Not Jev quality. */
    @SerialName("mock") MOCK,

    /** Not sent to Jev: too short / low extraction quality. */
    @SerialName("skipped_preflight") SKIPPED_PREFLIGHT,

    /** Not sent to Jev: server-side check found a likely banking/password/OTP screen. */
    @SerialName("skipped_sensitive") SKIPPED_SENSITIVE,
    @SerialName("timeout") TIMEOUT,
    @SerialName("unavailable") UNAVAILABLE,

    /** Global daily/monthly budget reached; Jev calls stopped. */
    @SerialName("budget_exhausted") BUDGET_EXHAUSTED,

    /** Operator emergency stop is on; Jev calls stopped. */
    @SerialName("kill_switch") KILL_SWITCH,
}

/** Prefix of per-install bearer credentials issued by the relay: `cfi_<installId>.<secret>`. */
const val INSTALL_TOKEN_PREFIX: String = "cfi_"

/**
 * The relay's credential grammar: enrollment codes are exactly `cfe_` + 43
 * base64url chars; install tokens are `cfi_<installId>.<secret>` with installId `[A-Za-z0-9_-]{16,64}`,
 * secret `[A-Za-z0-9_-]{32,128}`, at most 256 chars; nonces are 16-64 `[A-Za-z0-9_-]`.
 */
object RelayCredentialFormat {
    private val ENROLLMENT_CODE = Regex("cfe_[A-Za-z0-9_-]{43}")
    private val INSTALL_SECRET = Regex("[A-Za-z0-9_-]{32,128}")
    private val NONCE = Regex("[A-Za-z0-9_-]{16,64}")

    fun isEnrollmentCode(value: String): Boolean = ENROLLMENT_CODE.matches(value)

    fun isNonce(value: String): Boolean = NONCE.matches(value)

    /** The installId inside a well-formed install token, or null. Never logs or returns the secret. */
    fun installIdOf(token: String): String? {
        if (!token.startsWith(INSTALL_TOKEN_PREFIX) || token.length > 256) return null
        val body = token.substring(INSTALL_TOKEN_PREFIX.length)
        val dot = body.indexOf('.')
        if (dot <= 0) return null
        val installId = body.substring(0, dot)
        val secret = body.substring(dot + 1)
        return if (ContractPatterns.INSTALL_ID.matches(installId) && INSTALL_SECRET.matches(secret)) installId else null
    }
}

/**
 * GET /v1/usage on the relay (InstallUsageView + contractVersion): the calling install's own
 * counters and limits only. Relay-local wire shape (no shared zod schema); decoded
 * strictly like every other body.
 */
@Serializable
data class InstallUsageResponse(
    val installId: String,
    val day: String,
    val requestsToday: Long,
    val quickScanToday: Long,
    val manualAnalyzeToday: Long,
    val requestsThisMinute: Long,
    val limits: InstallLimits,
    val remainingToday: Long,
    val minuteResetsAt: String,
    val dayResetsAt: String,
    val contractVersion: String,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        matches(installId, ContractPatterns.INSTALL_ID, "installId", "must match ^[A-Za-z0-9_-]{16,64}$")
        intRange(requestsToday, "requestsToday", min = 0)
        intRange(quickScanToday, "quickScanToday", min = 0)
        intRange(manualAnalyzeToday, "manualAnalyzeToday", min = 0)
        intRange(requestsThisMinute, "requestsThisMinute", min = 0)
        intRange(remainingToday, "remainingToday", min = 0)
        intRange(limits.perMinute, "limits.perMinute", min = 0)
        intRange(limits.perDay, "limits.perDay", min = 0)
    }.result()
}

/**
 * POST /v1/installs — exchange an operator-issued enrollment code for a per-install credential.
 * The enrollment code is typed by the tester; nothing secret is compiled into the app.
 */
@Serializable
data class InstallRegistrationRequest(
    val enrollmentCode: String,
    /** Parsed as any known platform so a refusal can say why; only SUPPORTED_CLIENT_PLATFORMS are registered. */
    val platform: Platform,
    val appVersion: String,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        stringLength(enrollmentCode, "enrollmentCode", min = 16, max = 128)
        stringLength(appVersion, "appVersion", min = 1, max = 32)
    }.result()

    /** Never print the enrollment code. */
    override fun toString(): String = "InstallRegistrationRequest(platform=$platform, appVersion=$appVersion)"
}

@Serializable
data class InstallLimits(val perMinute: Long, val perDay: Long)

@Serializable
data class InstallRegistrationResponse(
    val installId: String,
    /** Shown once; store only in Android Keystore-backed storage. Never logged. */
    val installToken: String,
    val issuedAt: String,
    val limits: InstallLimits,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        matches(installId, ContractPatterns.INSTALL_ID, "installId", "must match ^[A-Za-z0-9_-]{16,64}$")
        stringLength(installToken, "installToken", min = 32, max = 256)
        intRange(limits.perMinute, "limits.perMinute", min = 0)
        intRange(limits.perDay, "limits.perDay", min = 0)
    }.result()

    /** Never print the credential. */
    override fun toString(): String = "InstallRegistrationResponse(installId=$installId, issuedAt=$issuedAt, limits=$limits)"
}

@Serializable
enum class HealthStatus {
    @SerialName("ok") OK,
    @SerialName("degraded") DEGRADED,
}

@Serializable
enum class HealthProvider {
    @SerialName("jev") JEV,
    @SerialName("mock") MOCK,
}

@Serializable
data class HealthResponse(
    val status: HealthStatus,
    val provider: HealthProvider,
    val modelId: String,
    val rubricVersion: String,
    val contractVersion: String,
    /** True when a real provider key is configured server-side. The key itself is never exposed. */
    val providerConfigured: Boolean,
)

@Serializable
data class LatencySummary(
    @Serializable(with = JsNumberSerializer::class) val p50: Double?,
    @Serializable(with = JsNumberSerializer::class) val p95: Double?,
    val samples: Long,
)

@Serializable
data class UsageRequestCounts(val quickScan: Long, val manualAnalyze: Long, val rejected: Map<String, Long>)

@Serializable
data class UsageTokens(val input: Long, val output: Long)

/** Server-observed latency per stage (never sum percentiles). Device stages are reported on device. */
@Serializable
data class UsageLatency(val network: LatencySummary, val proxy: LatencySummary)

@Serializable
data class UsageBudget(
    @Serializable(with = JsNumberSerializer::class) val dailyBudgetUsd: Double?,
    @Serializable(with = JsNumberSerializer::class) val remainingUsd: Double?,
)

@Serializable
data class UsageResponse(
    val windowStart: String,
    val requests: UsageRequestCounts,
    val tokens: UsageTokens,
    @Serializable(with = JsNumberSerializer::class) val estimatedCostUsd: Double?,
    val latencyMs: UsageLatency,
    val budget: UsageBudget,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        intRange(requests.quickScan, "requests.quickScan", min = 0)
        intRange(requests.manualAnalyze, "requests.manualAnalyze", min = 0)
        requests.rejected.forEach { (k, v) -> intRange(v, "requests.rejected.$k", min = 0) }
        intRange(tokens.input, "tokens.input", min = 0)
        intRange(tokens.output, "tokens.output", min = 0)
        numberRange(estimatedCostUsd, "estimatedCostUsd", min = 0.0)
        intRange(latencyMs.network.samples, "latencyMs.network.samples", min = 0)
        intRange(latencyMs.proxy.samples, "latencyMs.proxy.samples", min = 0)
        numberRange(budget.dailyBudgetUsd, "budget.dailyBudgetUsd", min = 0.0)
    }.result()
}

@Serializable
enum class ApiErrorCode {
    @SerialName("unauthorized") UNAUTHORIZED,
    @SerialName("bad_request") BAD_REQUEST,
    @SerialName("payload_too_large") PAYLOAD_TOO_LARGE,
    @SerialName("unsupported_media_type") UNSUPPORTED_MEDIA_TYPE,
    @SerialName("not_found") NOT_FOUND,
    @SerialName("method_not_allowed") METHOD_NOT_ALLOWED,
    @SerialName("rate_limited") RATE_LIMITED,
    @SerialName("quota_exceeded") QUOTA_EXCEEDED,
    @SerialName("budget_exhausted") BUDGET_EXHAUSTED,
    @SerialName("replay_detected") REPLAY_DETECTED,
    @SerialName("provider_unavailable") PROVIDER_UNAVAILABLE,
    @SerialName("enrollment_invalid") ENROLLMENT_INVALID,
    @SerialName("service_disabled") SERVICE_DISABLED,
    @SerialName("internal") INTERNAL,

    /**
     * The client platform is not served (iOS is dropped; Android only). Sent for an install
     * registration with `platform: 'ios'` and for an analyze envelope with an `ios_*` source. Never retry.
     */
    @SerialName("platform_unsupported") PLATFORM_UNSUPPORTED,
}

@Serializable
data class ApiErrorBody(val code: ApiErrorCode, val message: String)

@Serializable
data class ApiError(val error: ApiErrorBody) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        stringLength(error.message, "error.message", max = 300)
    }.result()
}

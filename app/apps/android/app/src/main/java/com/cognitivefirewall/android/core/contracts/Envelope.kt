package com.cognitivefirewall.android.core.contracts

import kotlinx.serialization.Serializable

/*
 * Mirror of the TypeScript envelope contract.
 *
 * At the device edge the selected privacy mode, session state and OS permissions are enforced
 * BEFORE a ContentEnvelope is created, and re-checked immediately before network send and alert
 * display. `consentProof` is audit metadata, not a substitute for that enforcement, and is
 * untrusted on the server. Call [ContentEnvelope.validate] before every send; never "fix up" an
 * invalid envelope into a more permissive one.
 */

/** Audit metadata describing which consent path produced the content. */
@Serializable
data class ConsentProof(
    val kind: ConsentProofKind,
    val policyVersion: String,
    /** Required for GLOBAL_CAPTURE. Optional on the wire: omitted (never `null`) when absent. */
    val captureSessionId: String? = null,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        stringLength(policyVersion, "policyVersion", min = 1, max = 64)
        stringLength(captureSessionId, "captureSessionId", min = 1, max = 128)
        // superRefine: global_capture consent requires captureSessionId (`!proof.captureSessionId`).
        if (kind == ConsentProofKind.GLOBAL_CAPTURE && captureSessionId.isNullOrEmpty()) {
            add("captureSessionId", "global_capture consent requires captureSessionId")
        }
    }.result()
}

/** Extraction provenance. `qualitySignal` is extraction quality, never truth confidence. */
@Serializable
data class ExtractionMeta(
    val extractedAt: String,
    val method: ExtractionMethod,
    @Serializable(with = JsNumberSerializer::class) val qualitySignal: Double,
    /** Fraction of the source estimated to be represented in `text` (captions without audio are partial). */
    @Serializable(with = JsNumberSerializer::class) val coverageFraction: Double? = null,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        isoDateTime(extractedAt, "extractedAt")
        numberRange(qualitySignal, "qualitySignal", min = 0.0, max = 1.0)
        numberRange(coverageFraction, "coverageFraction", min = 0.0, max = 1.0)
    }.result()
}

@Serializable
data class ContentEnvelope(
    val source: ContentSource,
    /** Only when genuinely OS-verified (Android package from AccessibilityEvent). Never fabricated. */
    val appId: String? = null,
    val captureSessionId: String? = null,
    /** Non-reversible identifier (salted hash) of the normalized content. */
    val contentId: String,
    /** De-identified / minimized text. Must already be redacted on device. Never logged. */
    val text: String,
    val language: String? = null,
    val contentCoverage: ContentCoverage,
    val observedAt: String,
    val extraction: ExtractionMeta,
    val consentProof: ConsentProof,
    /** Count of redactions applied on device (no values). */
    val redactionCount: Int,
    /** Redacted context only; never judged as segment text. */
    val background: String? = null,
) {
    /**
     * ContentEnvelopeSchema field rules plus every privacy refinement:
     * global_capture needs a matching captureSessionId; manual_share must be user_supplied;
     * android_app_allowlist needs a verified appId and an Android source; iOS can never claim it.
     */
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        stringLength(appId, "appId", min = 1, max = 256)
        stringLength(captureSessionId, "captureSessionId", min = 1, max = 128)
        matches(contentId, ContractPatterns.CONTENT_ID, "contentId", "must match ^[A-Za-z0-9_-]{16,128}$")
        stringLength(text, "text", min = 1, max = MAX_ENVELOPE_TEXT_CHARS)
        stringLength(background, "background", min = 1, max = 1000)
        matches(language, ContractPatterns.LANGUAGE_TAG, "language", "not a language tag")
        isoDateTime(observedAt, "observedAt")
        nested("extraction", extraction.validate())
        nested("consentProof", consentProof.validate())
        intRange(redactionCount.toLong(), "redactionCount", min = 0, max = 10_000)

        if (consentProof.kind == ConsentProofKind.GLOBAL_CAPTURE) {
            if (captureSessionId.isNullOrEmpty()) {
                add("captureSessionId", "global_capture requires captureSessionId")
            } else if (consentProof.captureSessionId != captureSessionId) {
                add("consentProof.captureSessionId", "consentProof.captureSessionId must match envelope captureSessionId")
            }
        }
        if (consentProof.kind == ConsentProofKind.MANUAL_SHARE && contentCoverage != ContentCoverage.USER_SUPPLIED) {
            add("contentCoverage", "manual_share content must be user_supplied")
        }
        if (consentProof.kind == ConsentProofKind.ANDROID_APP_ALLOWLIST) {
            if (appId.isNullOrEmpty()) add("appId", "android_app_allowlist requires a verified appId")
            if (!source.isAndroidSource) add("source", "android_app_allowlist is Android-only")
        }
        if (source.isIosSource && consentProof.kind == ConsentProofKind.ANDROID_APP_ALLOWLIST) {
            add("consentProof.kind", "iOS has no per-app allowlist enforcement")
        }
    }.result()

    fun isValid(): Boolean = validate().isEmpty()

    /** Never print screen text: data-class toString would include it. */
    override fun toString(): String =
        "ContentEnvelope(source=$source, contentCoverage=$contentCoverage, textLength=${text.length}, " +
            "redactionCount=$redactionCount, consentKind=${consentProof.kind})"
}

package com.cognitivefirewall.android.core.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Mirror of the TypeScript contract domain.ts. Every @SerialName is a cross-platform protocol
 * literal and MUST match the TypeScript string exactly.
 */

// ---------------------------------------------------------------------------
// Privacy mode / capture session vocabulary
// ---------------------------------------------------------------------------

@Serializable
enum class PrivacyMode {
    @SerialName("unselected") UNSELECTED,
    @SerialName("global_protection") GLOBAL_PROTECTION,
    @SerialName("private_manual") PRIVATE_MANUAL,
}

@Serializable
enum class CaptureSessionState {
    @SerialName("inactive") INACTIVE,
    @SerialName("awaiting_os_consent") AWAITING_OS_CONSENT,
    @SerialName("active") ACTIVE,
    @SerialName("paused") PAUSED,
    @SerialName("interrupted") INTERRUPTED,
    @SerialName("ended") ENDED,
    @SerialName("unsupported") UNSUPPORTED,
}

@Serializable
enum class WakeResult {
    @SerialName("already_active") ALREADY_ACTIVE,
    @SerialName("resumed_live_session") RESUMED_LIVE_SESSION,
    @SerialName("requires_user_consent") REQUIRES_USER_CONSENT,
    @SerialName("not_authorized") NOT_AUTHORIZED,
    @SerialName("unsupported") UNSUPPORTED,
    @SerialName("ignored") IGNORED,
}

/**
 * Every platform the protocol can describe. IOS stays only so the frozen iOS reference (kept,
 * uncompiled, unmaintained) and its state-machine vectors keep parsing; no server accepts it.
 */
@Serializable
enum class Platform {
    @SerialName("android") ANDROID,
    @SerialName("ios") IOS,
}

/**
 * Client platforms the relay and proxy serve (Android only; iOS is dropped). An install
 * registration or an analyze envelope from any other platform is refused with `platform_unsupported`.
 */
val SUPPORTED_CLIENT_PLATFORMS: List<Platform> = listOf(Platform.ANDROID)

/** `isSupportedClientPlatform` on the wire string (unknown strings are not supported). */
fun isSupportedClientPlatform(platform: String): Boolean = SUPPORTED_CLIENT_PLATFORMS.any { it.wireName() == platform }

/**
 * Honest capability level for Global Protection on this OS/device.
 * - SUPPORTED: verified on this device class with real-device evidence.
 * - EXPERIMENTAL: API present, not yet validated; UI must label it "Experimental".
 * - UNSUPPORTED: API absent or blocked; Global A must be shown as unavailable.
 */
@Serializable
enum class GlobalCaptureCapability {
    @SerialName("supported") SUPPORTED,
    @SerialName("experimental") EXPERIMENTAL,
    @SerialName("unsupported") UNSUPPORTED,
}

// ---------------------------------------------------------------------------
// Android Selective Apps. iOS must never present these as enforcement.
// ---------------------------------------------------------------------------

@Serializable
enum class AppGrantStatus {
    @SerialName("unknown") UNKNOWN,
    @SerialName("allowed") ALLOWED,
    @SerialName("not_now") NOT_NOW,
    @SerialName("denied") DENIED,
    @SerialName("never_ask") NEVER_ASK,
    @SerialName("sensitive") SENSITIVE,
    @SerialName("unidentified") UNIDENTIFIED,
}

@Serializable
enum class AppGrantSource {
    @SerialName("onboarding") ONBOARDING,
    @SerialName("explicit_user_action") EXPLICIT_USER_ACTION,
    @SerialName("policy") POLICY,
}

/**
 * AppGrantSchema. `appId` is only ever an OS-verified package identity; never guessed from window
 * titles or OCR. Not validated on construction (like a TS object literal); call [validate] at trust
 * boundaries. The Selective Apps lookup ignores rows that fail validation (fail closed).
 *
 * [sensitiveConfirmed] (contract 2.5.0; previously the gating-local StoredAppGrant extension) is written
 * only when the user allowed a package that was sensitive (`warn` tier) at that moment through the "Allow
 * Anyway" confirmation (explicit_user_action). It is evaluated against the classification at decision
 * time, so an allow given while a package was ordinary does not survive its reclassification as sensitive.
 * `true` or absent on the wire (zod `z.literal(true).optional()`).
 */
@Serializable
data class AppGrant(
    val platform: Platform,
    val appId: String,
    val status: AppGrantStatus,
    val source: AppGrantSource,
    val updatedAt: String,
    val sensitiveConfirmed: Boolean? = null,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        stringLength(appId, "appId", min = 1, max = 256)
        isoDateTime(updatedAt, "updatedAt")
        check(sensitiveConfirmed == null || sensitiveConfirmed, "sensitiveConfirmed", "must be true or absent")
    }.result()

    fun isValid(): Boolean = validate().isEmpty()
}

// ---------------------------------------------------------------------------
// Content provenance
// ---------------------------------------------------------------------------

@Serializable
enum class ContentSource {
    @SerialName("android_accessibility") ANDROID_ACCESSIBILITY,
    @SerialName("android_ocr") ANDROID_OCR,
    @SerialName("android_share") ANDROID_SHARE,
    @SerialName("ios_global_ocr") IOS_GLOBAL_OCR,
    @SerialName("ios_share") IOS_SHARE,
    @SerialName("ios_manual_ocr") IOS_MANUAL_OCR,
    @SerialName("manual_paste") MANUAL_PASTE,
    ;

    /** `source.startsWith('android_')` in the TS refinements. */
    val isAndroidSource: Boolean get() = wireName().startsWith("android_")

    /** `source.startsWith('ios_')` in the TS refinements. */
    val isIosSource: Boolean get() = wireName().startsWith("ios_")
}

/**
 * The platform an envelope source belongs to: `android_*` -> ANDROID, `ios_*` -> IOS. MANUAL_PASTE is
 * platform-neutral (null). Servers refuse sources whose platform is not supported.
 */
fun contentSourcePlatform(source: ContentSource): Platform? = when {
    source.isAndroidSource -> Platform.ANDROID
    source.isIosSource -> Platform.IOS
    else -> null
}

@Serializable
enum class ContentCoverage {
    @SerialName("visible_text") VISIBLE_TEXT,
    @SerialName("subtitle_fragment") SUBTITLE_FRAGMENT,
    @SerialName("partial_ocr") PARTIAL_OCR,
    @SerialName("user_supplied") USER_SUPPLIED,
}

@Serializable
enum class ExtractionMethod {
    @SerialName("accessibility_text") ACCESSIBILITY_TEXT,
    @SerialName("caption_text") CAPTION_TEXT,
    @SerialName("ocr") OCR,
    @SerialName("share_payload") SHARE_PAYLOAD,
    @SerialName("paste") PASTE,
    @SerialName("manual_image_ocr") MANUAL_IMAGE_OCR,
}

@Serializable
enum class ConsentProofKind {
    @SerialName("global_capture") GLOBAL_CAPTURE,
    @SerialName("android_app_allowlist") ANDROID_APP_ALLOWLIST,
    @SerialName("manual_share") MANUAL_SHARE,
}

// ---------------------------------------------------------------------------
// Risk vocabulary — finite, so reasons are templates and never free model text.
// ---------------------------------------------------------------------------

@Serializable
enum class RiskCategory {
    @SerialName("payment_or_transfer_request") PAYMENT_OR_TRANSFER_REQUEST,
    @SerialName("credential_or_otp_request") CREDENTIAL_OR_OTP_REQUEST,
    @SerialName("impersonation") IMPERSONATION,
    @SerialName("urgency_or_secrecy_pressure") URGENCY_OR_SECRECY_PRESSURE,
    @SerialName("guaranteed_investment") GUARANTEED_INVESTMENT,
    @SerialName("miracle_cure_or_health_misinformation") MIRACLE_CURE_OR_HEALTH_MISINFORMATION,
    @SerialName("unsupported_extraordinary_claim") UNSUPPORTED_EXTRAORDINARY_CLAIM,
    @SerialName("misleading_citation") MISLEADING_CITATION,
    @SerialName("missing_context") MISSING_CONTEXT,
}

@Serializable
enum class ReasonCode {
    @SerialName("asks_for_money_or_transfer") ASKS_FOR_MONEY_OR_TRANSFER,
    @SerialName("asks_for_password_or_code") ASKS_FOR_PASSWORD_OR_CODE,
    @SerialName("claims_official_authority") CLAIMS_OFFICIAL_AUTHORITY,
    @SerialName("creates_urgency_or_secrecy") CREATES_URGENCY_OR_SECRECY,
    @SerialName("promises_guaranteed_returns") PROMISES_GUARANTEED_RETURNS,
    @SerialName("promises_miracle_cure") PROMISES_MIRACLE_CURE,
    @SerialName("extraordinary_claim_without_evidence") EXTRAORDINARY_CLAIM_WITHOUT_EVIDENCE,
    @SerialName("cites_unverifiable_source") CITES_UNVERIFIABLE_SOURCE,
    @SerialName("context_appears_missing") CONTEXT_APPEARS_MISSING,
    @SerialName("possible_satire_or_quote") POSSIBLE_SATIRE_OR_QUOTE,
    @SerialName("opinion_not_rated") OPINION_NOT_RATED,
    @SerialName("insufficient_text") INSUFFICIENT_TEXT,
    /** A text ending on a dangling turn (comma, "but", …) is not judged yet (to be continued). */
    @SerialName("incomplete_unit") INCOMPLETE_UNIT,
    @SerialName("low_extraction_quality") LOW_EXTRACTION_QUALITY,
    @SerialName("model_unavailable") MODEL_UNAVAILABLE,
    @SerialName("low_model_confidence") LOW_MODEL_CONFIDENCE,
    @SerialName("sensitive_screen_skipped") SENSITIVE_SCREEN_SKIPPED,
    @SerialName("budget_exhausted") BUDGET_EXHAUSTED,

    /** The claim prefilter found no assertion-like sentence (chit-chat, UI chrome); nothing was sent. */
    @SerialName("no_claim") NO_CLAIM,
}

/**
 * Why a result abstained ("not enough to say"; never "safe"). OPINION_OR_VIEWPOINT_ONLY and
 * SATIRE_OR_QUOTATION are deprecated (rubric v2 labels opinion through contentKind /
 * OPINION_LABEL); they stay only so v2.4 history rows and rubric-v1 producers keep parsing.
 */
@Serializable
enum class AbstainReason {
    @SerialName("insufficient_text") INSUFFICIENT_TEXT,
    @SerialName("incomplete_unit") INCOMPLETE_UNIT,
    @SerialName("low_extraction_quality") LOW_EXTRACTION_QUALITY,
    @SerialName("model_unavailable") MODEL_UNAVAILABLE,
    @SerialName("low_model_confidence") LOW_MODEL_CONFIDENCE,
    @SerialName("opinion_or_viewpoint_only") OPINION_OR_VIEWPOINT_ONLY,
    @SerialName("satire_or_quotation") SATIRE_OR_QUOTATION,
    @SerialName("sensitive_screen_skipped") SENSITIVE_SCREEN_SKIPPED,
    @SerialName("budget_exhausted") BUDGET_EXHAUSTED,

    /**
     * Claim-likeness prefilter: no assertion-like sentence (chit-chat, UI chrome), so nothing was
     * sent to Jev. Not a judgment of the content and never "safe"; manual analysis is never prefiltered.
     * Older versions answered this case with `insufficient_text`.
     */
    @SerialName("no_claim") NO_CLAIM,
}

@Serializable
enum class AlertKind {
    @SerialName("potentially_misleading") POTENTIALLY_MISLEADING,
    @SerialName("possible_scam") POSSIBLE_SCAM,
}

// ---------------------------------------------------------------------------
// Epistemic vocabulary (rubric v2). Finite, so labels, signals and self-questions
// are always templates and never free model text. None of these describe a stance.
// ---------------------------------------------------------------------------

/** What kind of text this is. Opinion, satire and quotation are labeled, never scored as claims. */
@Serializable
enum class ContentKind {
    @SerialName("factual_claim") FACTUAL_CLAIM,
    @SerialName("opinion_or_commentary") OPINION_OR_COMMENTARY,
    @SerialName("mixed") MIXED,
    @SerialName("no_claim") NO_CLAIM,
    @SerialName("satire_or_parody") SATIRE_OR_PARODY,
    @SerialName("quotation_or_reporting") QUOTATION_OR_REPORTING,
}

/** Content kinds that may carry `nudgeTier = OPINION_LABEL` ("This is an opinion"; never a notification). */
val OPINION_LABEL_CONTENT_KINDS: Set<ContentKind> =
    setOf(ContentKind.OPINION_OR_COMMENTARY, ContentKind.SATIRE_OR_PARODY, ContentKind.QUOTATION_OR_REPORTING)

/**
 * Content kinds whose claims are assessed: the only kinds that may carry an `evidenceGapScore`, `signals`
 * or `nudgeTier = EPISTEMIC_NUDGE` (opinion is labeled, not scored; a non-claim is never nudged).
 */
val EVIDENCE_GAP_CONTENT_KINDS: Set<ContentKind> = setOf(ContentKind.FACTUAL_CLAIM, ContentKind.MIXED)

/**
 * (= TS NUDGE_CONTENT_KINDS): the content kinds an epistemic nudge may be
 * shown for by default — FACTUAL_CLAIM and MIXED (claims wrapped in opinion), at [DEFAULT_NUDGE_THRESHOLD] 75. Equal to
 * [EVIDENCE_GAP_CONTENT_KINDS].
 */
val NUDGE_CONTENT_KINDS: Set<ContentKind> = setOf(ContentKind.FACTUAL_CLAIM, ContentKind.MIXED)

/**
 * The optional factual-claims-only rule (= TS FACTUAL_ONLY_NUDGE_CONTENT_KINDS; off by default,
 * [DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY]): when on, only FACTUAL_CLAIM results are nudged; a MIXED result stays assessed
 * (evidence-gap score and signals on the manual card) with no nudge or chip. A subset of [NUDGE_CONTENT_KINDS].
 */
val FACTUAL_ONLY_NUDGE_CONTENT_KINDS: Set<ContentKind> = setOf(ContentKind.FACTUAL_CLAIM)

/** Ways a message's claims can outrun the support it shows. Signals describe form, never truth or stance. */
@Serializable
enum class EpistemicSignal {
    @SerialName("unsourced_claim") UNSOURCED_CLAIM,
    @SerialName("numbers_without_context") NUMBERS_WITHOUT_CONTEXT,
    @SerialName("causal_leap") CAUSAL_LEAP,
    @SerialName("overgeneralization") OVERGENERALIZATION,
    @SerialName("one_sided_framing") ONE_SIDED_FRAMING,
    @SerialName("emotional_over_evidence") EMOTIONAL_OVER_EVIDENCE,
    @SerialName("absolute_certainty") ABSOLUTE_CERTAINTY,
    @SerialName("rumor_or_hearsay") RUMOR_OR_HEARSAY,
    @SerialName("extraordinary_claim") EXTRAORDINARY_CLAIM,
    @SerialName("missing_context") MISSING_CONTEXT,
    @SerialName("unverifiable_source") UNVERIFIABLE_SOURCE,
}

/** Coarse subject, for the on-device reading digest only. A topic is never a stance. */
@Serializable
enum class Topic {
    @SerialName("politics_government") POLITICS_GOVERNMENT,
    @SerialName("health_medicine") HEALTH_MEDICINE,
    @SerialName("science_technology") SCIENCE_TECHNOLOGY,
    @SerialName("economy_finance") ECONOMY_FINANCE,
    @SerialName("society_public_safety") SOCIETY_PUBLIC_SAFETY,
    @SerialName("international") INTERNATIONAL,
    @SerialName("environment") ENVIRONMENT,
    @SerialName("culture_entertainment") CULTURE_ENTERTAINMENT,
    @SerialName("sports") SPORTS,
    @SerialName("personal_life") PERSONAL_LIFE,
    @SerialName("other") OTHER,
}

/**
 * Server-suggested presentation tier; the device applies the user's settings and rate limits
 * before showing anything. OPINION_LABEL is never a notification. The relay suggests
 * EPISTEMIC_NUDGE for factual and mixed claims ([NUDGE_CONTENT_KINDS]), and the device re-checks the claim kind.
 */
@Serializable
enum class NudgeTier {
    @SerialName("none") NONE,
    @SerialName("opinion_label") OPINION_LABEL,
    @SerialName("epistemic_nudge") EPISTEMIC_NUDGE,
    @SerialName("scam_alert") SCAM_ALERT,
}

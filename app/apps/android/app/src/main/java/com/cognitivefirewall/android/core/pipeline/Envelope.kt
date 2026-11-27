package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.ConsentProof
import com.cognitivefirewall.android.core.contracts.ConsentProofKind
import com.cognitivefirewall.android.core.contracts.ContentCoverage
import com.cognitivefirewall.android.core.contracts.ContentEnvelope
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.ExtractionMeta
import com.cognitivefirewall.android.core.contracts.ExtractionMethod
import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName
import com.cognitivefirewall.android.core.text.TextLanguage
import com.cognitivefirewall.android.core.text.detectLanguage
import com.cognitivefirewall.android.core.text.redactSensitive
import com.cognitivefirewall.android.core.text.splitClaims
import com.cognitivefirewall.android.data.HistoryLabels

/*
 * Port of the TypeScript reference envelope step: source permissions, text minimization,
 * consent proofs and envelopes. Pure; the tables are reproduced exactly.
 */

private val OCR_SOURCES = setOf(ContentSource.ANDROID_OCR, ContentSource.IOS_GLOBAL_OCR)

/** AUTOMATIC_SOURCES_BY_AUTHORIZATION. */
val AUTOMATIC_SOURCES_BY_AUTHORIZATION: Map<SessionAuthorization, List<ContentSource>> = mapOf(
    SessionAuthorization.ANDROID_MEDIA_PROJECTION to listOf(ContentSource.ANDROID_OCR, ContentSource.ANDROID_ACCESSIBILITY),
    SessionAuthorization.ANDROID_ACCESSIBILITY to listOf(ContentSource.ANDROID_ACCESSIBILITY, ContentSource.ANDROID_OCR),
    SessionAuthorization.IOS_SCREEN_CAPTURE_KIT to listOf(ContentSource.IOS_GLOBAL_OCR),
)

fun isOcrSource(source: ContentSource): Boolean = source in OCR_SOURCES

/** Frames of [source] under [authorization] are accessibility WINDOW screenshots. */
fun requiresWindowScreenshot(authorization: SessionAuthorization?, source: ContentSource): Boolean =
    authorization == SessionAuthorization.ANDROID_ACCESSIBILITY && source == ContentSource.ANDROID_OCR

/** kind ↔ source consistency. */
fun kindMatchesSource(kind: ObservationKind, source: ContentSource): Boolean = when (kind) {
    ObservationKind.ACCESSIBILITY_TEXT -> source == ContentSource.ANDROID_ACCESSIBILITY
    ObservationKind.OCR_FRAME -> isOcrSource(source)
    ObservationKind.CAPTION_FRAGMENT -> source == ContentSource.ANDROID_ACCESSIBILITY || isOcrSource(source)
}

fun sourcePermitted(authorization: SessionAuthorization?, kind: ObservationKind, source: ContentSource): Boolean {
    if (authorization == null) return false
    // A window screenshot is one dwell-triggered still: no OCR'd caption streams in accessibility mode.
    if (requiresWindowScreenshot(authorization, source) && kind != ObservationKind.OCR_FRAME) return false
    return source in AUTOMATIC_SOURCES_BY_AUTHORIZATION.getValue(authorization) && kindMatchesSource(kind, source)
}

fun coverageForKind(kind: ObservationKind): ContentCoverage = when (kind) {
    ObservationKind.CAPTION_FRAGMENT -> ContentCoverage.SUBTITLE_FRAGMENT
    ObservationKind.OCR_FRAME -> ContentCoverage.PARTIAL_OCR
    ObservationKind.ACCESSIBILITY_TEXT -> ContentCoverage.VISIBLE_TEXT
}

fun methodForKind(kind: ObservationKind): ExtractionMethod = when (kind) {
    ObservationKind.CAPTION_FRAGMENT -> ExtractionMethod.CAPTION_TEXT
    ObservationKind.OCR_FRAME -> ExtractionMethod.OCR
    ObservationKind.ACCESSIBILITY_TEXT -> ExtractionMethod.ACCESSIBILITY_TEXT
}

/** Manual sources valid on each platform (paste works everywhere). */
fun manualSourceAllowed(platform: Platform, source: ContentSource): Boolean = when {
    source == ContentSource.MANUAL_PASTE -> true
    platform == Platform.IOS -> source == ContentSource.IOS_SHARE || source == ContentSource.IOS_MANUAL_OCR
    else -> source == ContentSource.ANDROID_SHARE
}

fun manualMethod(source: ContentSource, fromImage: Boolean): ExtractionMethod = when {
    fromImage || source == ContentSource.IOS_MANUAL_OCR -> ExtractionMethod.MANUAL_IMAGE_OCR
    source == ContentSource.MANUAL_PASTE -> ExtractionMethod.PASTE
    else -> ExtractionMethod.SHARE_PAYLOAD
}

/** History / digest source label for an automatic result: only an OS-verified package is ever named. */
fun automaticSourceLabel(platform: Platform, appId: String?): String = when {
    platform == Platform.IOS -> "ios_global_screen"
    appId != null && isWellFormedPackageName(appId) -> HistoryLabels.android(appId)
    else -> "android_global_screen"
}

fun manualSourceLabel(source: ContentSource): String =
    if (source == ContentSource.IOS_SHARE || source == ContentSource.ANDROID_SHARE) "share" else "manual"

/** Redacted, chrome-free claims joined by '\n' (capped); '' = nothing to send. [toString] never prints text. */
class MinimizedText(val text: String, val redactionCount: Int, val sensitiveScreenLikely: Boolean, val language: TextLanguage?) {
    override fun toString(): String = "MinimizedText(length=${text.length}, redactionCount=$redactionCount, sensitive=$sensitiveScreenLikely, language=$language)"
}

/**
 * normalize → redact → segment → cap (in this order). A likely banking/OTP/password screen yields no text:
 * callers skip upload and abstain `sensitive_screen_skipped`.
 */
fun minimizeText(raw: String, maxChars: Int = MAX_ENVELOPE_TEXT_CHARS): MinimizedText {
    val redacted = redactSensitive(raw)
    if (redacted.sensitiveScreenLikely) return MinimizedText("", redacted.count, true, null)
    val lang = detectLanguage(redacted.text)
    val cap = minOf(maxChars, MAX_ENVELOPE_TEXT_CHARS)
    val claims = splitClaims(redacted.text, lang, cap)
    var text = ""
    for (claim in claims) {
        val next = if (text.isNotEmpty()) "$text\n$claim" else claim
        if (next.length > cap) break
        text = next
    }
    return MinimizedText(text, redacted.count, false, lang.takeIf { it != TextLanguage.UND })
}

/** Consent proof from the CURRENT snapshot (audit metadata only); null when the snapshot cannot back one. */
fun automaticConsentProof(snapshot: ProtectionSnapshot, allowlisted: Boolean): ConsentProof? {
    val sessionId = snapshot.session.captureSessionId
    val policyVersion = snapshot.disclosureAcceptedVersion
    if (sessionId.isNullOrEmpty() || policyVersion.isNullOrEmpty()) return null
    if (allowlisted) {
        if (snapshot.platform != Platform.ANDROID || !snapshot.selectiveApps) return null
        return ConsentProof(ConsentProofKind.ANDROID_APP_ALLOWLIST, policyVersion, sessionId)
    }
    return ConsentProof(ConsentProofKind.GLOBAL_CAPTURE, policyVersion, sessionId)
}

fun clamp01(n: Double): Double = if (n.isFinite()) n.coerceIn(0.0, 1.0) else 0.0

/** Unvalidated envelope; callers validate the QuickScanRequest before sending. */
fun buildAutomaticEnvelope(
    snapshot: ProtectionSnapshot,
    kind: ObservationKind,
    source: ContentSource,
    appId: String?,
    contentId: String,
    text: MinimizedText,
    qualitySignal: Double,
    observedAtIso: String,
    extractedAtIso: String,
): ContentEnvelope? {
    val allowlisted = snapshot.platform == Platform.ANDROID && snapshot.selectiveApps
    val proof = automaticConsentProof(snapshot, allowlisted) ?: return null
    val sessionId = proof.captureSessionId ?: return null
    if (snapshot.platform == Platform.IOS && appId != null) return null
    return ContentEnvelope(
        source = source,
        appId = appId,
        captureSessionId = sessionId,
        contentId = contentId,
        text = text.text,
        language = text.language?.wire,
        contentCoverage = coverageForKind(kind),
        observedAt = observedAtIso,
        extraction = ExtractionMeta(extractedAt = extractedAtIso, method = methodForKind(kind), qualitySignal = clamp01(qualitySignal)),
        consentProof = proof,
        redactionCount = text.redactionCount,
    )
}

/** Manual share: per-item consent, no capture session, no app id, always `user_supplied`. */
fun buildManualEnvelope(source: ContentSource, fromImage: Boolean, contentId: String, text: MinimizedText, qualitySignal: Double, nowIso: String): ContentEnvelope =
    ContentEnvelope(
        source = source,
        contentId = contentId,
        text = text.text,
        language = text.language?.wire,
        contentCoverage = ContentCoverage.USER_SUPPLIED,
        observedAt = nowIso,
        extraction = ExtractionMeta(extractedAt = nowIso, method = manualMethod(source, fromImage), qualitySignal = clamp01(qualitySignal)),
        consentProof = ConsentProof(ConsentProofKind.MANUAL_SHARE, CONSENT_POLICY_VERSION),
        redactionCount = text.redactionCount,
    )

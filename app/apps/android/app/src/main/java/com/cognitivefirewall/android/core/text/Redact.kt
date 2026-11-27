package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference redaction and its detectors. On-device redaction
 * before anything leaves the phone.
 *
 * BEST-EFFORT ONLY. It replaces recognizable formats with stable tokens and keeps the surrounding
 * words, so scam patterns stay visible ("send the [OTP] to [PHONE]") while values do not. It does
 * NOT catch: personal names, street addresses, free-form secrets without a keyword, usernames,
 * numbers written in words, OCR-garbled text, images of text, non-ASCII passwords, uncommon
 * national formats, and secrets split across envelopes. Never describe this as complete protection.
 */

/**
 * Applied in this order to the detection view of the normalized text; each detector sees the
 * output of the previous ones. The order is part of the cross-platform contract: it decides which
 * kind wins (a Luhn-valid number after `卡号` is CARD, not ACCOUNT).
 */
internal val DETECTORS: List<Detector> = listOf(
    urlUserinfo,
    urlSecretParam,
    email,
    eth,
    bech32,
    base58Btc,
    tron,
    urlToken,
    base58Any,
    iban,
    ibanKeyword,
    cnResidentId,
    keywordId,
    ssn,
    ssnKeyword,
    card,
    cardDotted,
    cvv,
    cnLegacyId,
    phone,
    cnMobile,
    usPhone,
    cnLandline,
    twMobile,
    localPhone,
    ipv4,
    otp,
    seedPhrase,
    seedPhraseList,
    password,
    balance,
    maskedAccount,
    account,
)

/**
 * Result of [redactSensitive]. [toString] never prints text.
 */
class RedactionResult(
    /** Normalized, redacted text (line breaks kept). */
    val text: String,
    /** Number of replacements; safe for telemetry and `ContentEnvelope.redactionCount`. */
    val count: Int,
    /** Kinds that were replaced, canonical order, no values and no offsets. */
    val kinds: List<RedactionKind>,
    /** True when this looks like a banking/wallet/credential screen: skip upload, abstain 'sensitive_screen_skipped'. */
    val sensitiveScreenLikely: Boolean,
    /** Names of the signals behind [sensitiveScreenLikely], canonical order. */
    val sensitiveSignals: List<SensitiveSignal>,
) {
    override fun equals(other: Any?): Boolean =
        other is RedactionResult && other.text == text && other.count == count && other.kinds == kinds &&
            other.sensitiveScreenLikely == sensitiveScreenLikely && other.sensitiveSignals == sensitiveSignals

    override fun hashCode(): Int = listOf(text, count, kinds, sensitiveScreenLikely, sensitiveSignals).hashCode()

    override fun toString(): String =
        "RedactionResult(length=${text.length}, count=$count, kinds=${kinds.map { it.wire }}, " +
            "sensitiveScreenLikely=$sensitiveScreenLikely, sensitiveSignals=${sensitiveSignals.map { it.wire }})"
}

/**
 * Normalizes (unless [normalize] is false, for already-normalized text), redacts on the detection
 * view and flags sensitive screens. Pure; never logs its input.
 */
fun redactSensitive(input: String, normalize: Boolean = true): RedactionResult {
    val normalized = if (normalize) normalizeText(input, keepLineBreaks = true) else input
    val counts = IntArray(RedactionKind.entries.size)
    var text = normalized
    var count = 0
    // Detectors match on the detection view and replacements land on the normalized text; the view
    // is rebuilt only after a change.
    val initialView = detectionView(normalized)
    var view = initialView
    var subject = Subject(view.text)
    for (detector in DETECTORS) {
        val ranges = detector.find(subject)
        if (ranges.isEmpty()) continue
        val source = text
        text = applyRanges(source, ranges.map { toSourceRange(view, source, it) }, detector.kind.token)
        counts[detector.kind.ordinal] += ranges.size
        count += ranges.size
        view = detectionView(text)
        subject = Subject(view.text)
    }
    val sensitiveSignals = sensitiveSignalsFor(initialView.text, counts)
    return RedactionResult(
        text = text,
        count = count,
        kinds = RedactionKind.entries.filter { counts[it.ordinal] > 0 },
        sensitiveScreenLikely = sensitiveScreenFor(sensitiveSignals),
        sensitiveSignals = sensitiveSignals,
    )
}

/**
 * Guard for logs/telemetry/history writers: true if the text still contains anything this module
 * would redact, or looks like a sensitive screen. Already-redacted text (tokens only) returns false.
 */
fun containsLikelySecret(text: String): Boolean {
    val r = redactSensitive(text)
    return r.count > 0 || r.sensitiveScreenLikely
}

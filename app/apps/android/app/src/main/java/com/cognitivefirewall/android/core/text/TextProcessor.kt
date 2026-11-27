package com.cognitivefirewall.android.core.text

/*
 * Kotlin seam for the TypeScript reference text module (normalize, captions, redaction, claim segmentation,
 * content identity). Conformance vectors:
 * packages/contracts/vectors/redaction.v1.json (replayed by RedactionVectorsTest).
 *
 * The ScanCoordinator (core/pipeline) calls the text functions directly (minimizeText, prefilter,
 * content ids); this seam remains for callers that need the fail-closed wrapper.
 */

/** Result of on-device redaction. `Redacted` is the only variant that carries (already redacted) text. */
sealed interface RedactionOutcome {
    /**
     * Redacted, normalized text. Redaction is BEST-EFFORT (it has known misses); a likely
     * banking/OTP/password screen sets [sensitiveScreenLikely] and must never be uploaded.
     */
    class Redacted(
        val text: String,
        val count: Int,
        /** Redaction kind wire names from a closed vocabulary (e.g. "card"), canonical order; never values. */
        val kinds: List<String>,
        val sensitiveScreenLikely: Boolean,
        /** Sensitive-screen signal wire names (e.g. "balance"), canonical order; never values. */
        val sensitiveSignals: List<String> = emptyList(),
    ) : RedactionOutcome {
        /** Never print text. */
        override fun toString(): String = "Redacted(length=${text.length}, count=$count, sensitiveScreenLikely=$sensitiveScreenLikely)"
    }

    /** The redaction module is not available: the caller MUST NOT send or store anything. */
    data object NotPorted : RedactionOutcome

    /** Redaction failed on this input (e.g. a regex engine limit was hit): the caller MUST NOT send or store anything. */
    data object Failed : RedactionOutcome
}

/**
 * On-device text processing used by the scan pipeline before any network send. Implementations must
 * be pure (inject clocks/salts), must never log their input, and must keep lengths in UTF-16 code
 * units exactly like the TypeScript reference.
 */
interface TextProcessor {
    /** False for a placeholder; callers treat false as "nothing may be sent". */
    val ported: Boolean

    /** normalize -> redact -> sensitive-screen check (TS `redactSensitive`). */
    fun redact(text: String): RedactionOutcome

    /** Guard for log/telemetry/history writers (TS `containsLikelySecret`). Fail closed: true when unsure. */
    fun containsLikelySecret(text: String): Boolean

    /** Claim segmentation of already-redacted text (TS `splitClaims`); empty when unavailable. */
    fun splitClaims(redactedText: String, language: String?): List<String>

    /** 32-char base64url HMAC-SHA256 content id (TS `contentIdFor`); null when unavailable or the salt is too short. */
    fun contentIdFor(redactedText: String, installSalt: String): String?
}

/**
 * The real port of the TypeScript reference text module behind [TextProcessor]. Every failure fails closed:
 * [RedactionOutcome.Failed], "contains a secret", no claims, no content id. Errors are swallowed
 * without logging (an exception message could quote input).
 */
object RiskCoreTextProcessor : TextProcessor {
    override val ported: Boolean = true

    override fun redact(text: String): RedactionOutcome = guarded(RedactionOutcome.Failed) {
        val r = redactSensitive(text)
        RedactionOutcome.Redacted(
            text = r.text,
            count = r.count,
            kinds = r.kinds.map { it.wire },
            sensitiveScreenLikely = r.sensitiveScreenLikely,
            sensitiveSignals = r.sensitiveSignals.map { it.wire },
        )
    }

    override fun containsLikelySecret(text: String): Boolean = guarded(true) { com.cognitivefirewall.android.core.text.containsLikelySecret(text) }

    override fun splitClaims(redactedText: String, language: String?): List<String> =
        guarded(emptyList()) { com.cognitivefirewall.android.core.text.splitClaims(redactedText, TextLanguage.fromWire(language)) }

    override fun contentIdFor(redactedText: String, installSalt: String): String? {
        if (installSalt.length < MIN_INSTALL_SALT_CHARS) return null
        return guarded(null) { com.cognitivefirewall.android.core.text.contentIdFor(redactedText, installSalt) }
    }

    private inline fun <T> guarded(onFailure: T, block: () -> T): T =
        try {
            block()
        } catch (_: StackOverflowError) {
            onFailure
        } catch (_: RuntimeException) {
            onFailure
        }
}

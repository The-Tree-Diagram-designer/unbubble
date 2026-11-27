package com.cognitivefirewall.android.core.text

/*
 * Mirror of the TypeScript contract redaction.ts: the redaction vocabulary is cross-platform
 * protocol (kinds, tokens, signal names, weights, threshold). Declaration order is canonical:
 * `kinds` and `sensitiveSignals` in results are always sorted by it. Pinned by
 * packages/contracts/vectors/redaction.v1.json and RedactionVocabularyDriftTest.
 */

enum class RedactionKind(val wire: String) {
    EMAIL("email"),
    PHONE("phone"),
    CARD("card"),
    IBAN("iban"),
    ID_NUMBER("id_number"),
    SSN("ssn"),
    OTP("otp"),
    PASSWORD("password"),
    ACCOUNT("account"),
    BALANCE("balance"),
    CRYPTO_ADDRESS("crypto_address"),
    URL_SECRET("url_secret"),
    IP("ip"),
    ;

    /** Stable replacement token, e.g. `[CRYPTO_ADDRESS]`. Tokens contain no digits, so detectors never re-match them. */
    val token: String = "[" + wire.uppercase() + "]"
}

/** Signals that the text is a banking / wallet / credential screen. Names only, never values. */
enum class SensitiveSignal(val wire: String, val weight: Int) {
    CARD_NUMBER("card_number", 1),
    ACCOUNT_NUMBER("account_number", 1),
    IBAN("iban", 1),
    BALANCE("balance", 1),
    TRANSACTION_LIST("transaction_list", 1),
    BANKING_UI("banking_ui", 1),
    PASSWORD_FIELD("password_field", 1),
    OTP("otp", 1),
    MULTIPLE_OTPS("multiple_otps", 2),
    GOVERNMENT_ID("government_id", 1),
    SEED_PHRASE_LIST("seed_phrase_list", 2),
}

/**
 * Total signal weight at which a screen is skipped entirely: callers abstain with
 * `AbstainReason.SENSITIVE_SCREEN_SKIPPED` and upload nothing.
 */
const val SENSITIVE_SCREEN_THRESHOLD: Int = 2

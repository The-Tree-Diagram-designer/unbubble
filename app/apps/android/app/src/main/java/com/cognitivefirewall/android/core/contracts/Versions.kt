package com.cognitivefirewall.android.core.contracts

/*
 * Mirror of packages/contracts/src/version.ts. These strings are stamped into envelopes, risk
 * results and history rows so a consent, rubric or wire change is always auditable. They MUST stay
 * byte-identical to the TypeScript reference (ContractVersionsDriftTest checks this against the TS
 * source when the repository checkout is available).
 */

/**
 * Wire contract version (= TS 2.5.0): PreliminaryRisk epistemic fields, nudge preferences and digest
 * schemas, `no_claim`, `platform_unsupported`, PersistedProtectionState, the always-on events/effect and the
 * `always_on_android_only` rejection are all mirrored here and replayed against the shared vectors.
 */
const val CONTRACT_VERSION: String = "2.5.1"

/**
 * Bump whenever the first-run disclosure text materially changes; forces re-consent for Global A.
 * v2 (= TS): purpose and data uses changed (accessibility text and window screenshots, live captions,
 * on-device reading digest, overlay labels).
 * v3 (= TS): the disclosure now says the reading companion keeps running in the
 * background, including after a restart, until the user pauses or stops it; that it has no ongoing notification
 * or status-bar indicator; and that it takes window screenshots of permitted apps. A store that accepted v2 gets
 * the one fixed-id re-consent prompt and captures nothing until the user agrees again.
 * v4 (= TS): the disclosure names the product Unbubble / 戳泡泡 and its modes
 * "Automatic Mode" / "Chosen apps only" (no "protection" or "reading companion" wording) and discloses the
 * 24-hour encrypted history excerpt of shown items, with its deletion limits (up to about an hour late while the app is
 * not running; after a restart or a force stop at the next app start); a
 * store that accepted v3 (or older) gets the same one re-consent prompt and captures nothing until the user agrees again.
 */
// v5: continuous, explicitly consented on-device video subtitle OCR; old installs re-consent.
// v6: the disclosure is rewritten for the offline product (everything on the phone, no internet permission, no relay / Jev),
// keeps the flagged sentence with its app, time and reason for 90 days in app-private storage, unencrypted, says the
// sentence appears in notifications and that reading / literature apps are never read. Old installs
// re-consent once and nothing is read until the user agrees again.
// v7: the live-caption experiment is gone, so the disclosure no longer describes it; old installs re-consent once.
const val CONSENT_POLICY_VERSION: String = "consent-2026-11-26.v7"

/**
 * Bump whenever the Jev question set, levels or normalization changes.
 * v2: evidence-gap score, content kind, epistemic signals, topic, scam subclass.
 * v3: same question ids, types and options as v2; reworded after the first real Jev run.
 */
const val RUBRIC_VERSION: String = "evidence-gap-rubric-2026-10-16.v3"

/**
 * Version of the v2.4 suspicion rubric (question set v1). Results produced with that question set keep
 * this stamp so they are never mistaken for rubric-v2 output in history or evaluation.
 */
const val LEGACY_SUSPICION_RUBRIC_VERSION: String = "suspicion-rubric-2026-10-15.v1"

/**
 * Default automatic scam-alert threshold on `suspicionScore` (`scam_alert`).
 * Kept at 80 by a precision-first selection (= TS, 1,000-item real-Jev evaluation): 0 false scam
 * alerts at 80. Labels are AI-drafted and unreviewed, so still not a proven value; user-adjustable 0-100.
 */
const val DEFAULT_ALERT_THRESHOLD: Int = 80

/**
 * Default epistemic-nudge threshold on `evidenceGapScore` (`epistemic_nudge`). (= TS, chosen after the
 * miss-rate table): 75, on factual AND mixed claims ([NUDGE_CONTENT_KINDS]; the
 * factual-claims-only rule is an option, off: [DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY]). Run-4 replay: nudge miss rate
 * 28.4 %, 23 user-visible false positives per 1,000 (knowingly above the <= 10 reference target, for recall). Labels
 * are AI-drafted and unreviewed, so not a proven value. User-adjustable 0-100 (raise it for fewer prompts).
 */
const val DEFAULT_NUDGE_THRESHOLD: Int = 75

/**
 * (= TS): the optional factual-claims-only nudge rule ([FACTUAL_ONLY_NUDGE_CONTENT_KINDS]) is OFF by
 * default — on the relay (`nudgeSuggestFactualOnly` 0) and on the device ([NudgeDecisionInput.factualClaimsOnly]).
 * Kept as a policy flag so it can be turned back on; a form rule identical for every side, topic and source.
 */
const val DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY: Boolean = false

/** Initial eligibility heuristics. Configurable; measured separately from latency. */
const val DEFAULT_MIN_VISIBLE_FRACTION: Double = 0.6
const val DEFAULT_MIN_DWELL_MS: Long = 1500L

/** Hard cap on characters (UTF-16 code units, like JS `string.length`) of minimized text per envelope. */
const val MAX_ENVELOPE_TEXT_CHARS: Int = 4000

/** Unversioned / v2.5.0 requests retain their original text boundary. */
const val LEGACY_MAX_ENVELOPE_TEXT_CHARS: Int = 2000

/**
 * Versions that are stamped into envelopes, risk results and history rows so that a
 * consent text change, rubric change or wire change is always auditable.
 */
export const CONTRACT_VERSION = '2.5.1';

/**
 * Bump whenever the first-run disclosure text materially changes; forces re-consent.
 * v2: the purpose (anti-information-cocoon nudges) and data uses (Android accessibility text and
 * window screenshots, on-device reading digest, overlay labels) changed.
 * v3: the disclosure says the reading companion keeps running in the background, including after the phone
 * restarts, until the user pauses or stops it; that there is no ongoing notification or status-bar indicator for
 * it; and that it takes window screenshots of permitted apps. A store that accepted v2 gets one re-consent prompt
 * and captures nothing until the user agrees again.
 * v4: the disclosure names the product Unbubble / 戳泡泡 and its modes "Automatic Mode" / "Chosen apps only"
 * instead of "Global Protection" / "Selective Apps" (no "protection" or "reading companion" wording), and it
 * discloses that History keeps the first words of a shown nudge, label or scam warning (about 30 characters,
 * best-effort redacted) encrypted on the device for 24 hours, and that notifications name the item. v4 also states
 * the excerpt's deletion limits: while the app is not running it can be deleted up to about an hour late; after a
 * phone restart or a force stop it is deleted the next time the app starts. A store that accepted v3 (or older)
 * gets one re-consent prompt and captures nothing until the user agrees again. The relay never compares this
 * string (it only stamps envelopes).
 */
// v5: continuous, explicitly consented on-device video subtitle OCR; old installs re-consent.
// v6: the disclosure is rewritten for the offline product (everything on the phone, no internet permission, no relay /
// Jev), keeps the flagged sentence with its app, time and reason for 90 days in app-private storage, unencrypted, says
// the sentence appears in notifications and that reading / literature apps are never read. Old installs re-consent once
// and nothing is read until the user agrees again. The value is an identifier compared by code: never edit it in place.
// v7: the live-caption experiment is gone, so the disclosure no longer describes it; old installs re-consent once.
export const CONSENT_POLICY_VERSION = 'consent-2026-11-26.v7';

/**
 * Bump whenever the Jev question set, levels or normalization changes.
 * v2: evidence-gap score, content kind, epistemic signals, topic, scam subclass.
 * v3 (after the first real Jev run): same question ids, types and options; reworded
 * content kind, evidence gap, claimed-authority and claims-only wording; an unsure scam score abstains
 * only when the scam rule could fire; a factual/mixed split still assesses. See scoring/RUBRIC.md.
 */
export const RUBRIC_VERSION = 'evidence-gap-rubric-2026-10-16.v3';

/**
 * Version of the v2.4 suspicion rubric (question set RUBRIC_V1). Results produced with that question
 * set keep this stamp so they are never mistaken for rubric-v2 output in history or evaluation.
 */
export const LEGACY_SUSPICION_RUBRIC_VERSION = 'suspicion-rubric-2026-10-15.v1';

/**
 * Default automatic scam-alert threshold on `suspicionScore` (`scam_alert`).
 * Kept at 80 by a precision-first selection (1,000-item real-Jev evaluation, offline replay): 0 false scam
 * alerts at 80, and every higher value only loses recall.
 * Labels are AI-drafted and unreviewed, so this is still not a proven value; user-adjustable 0-100.
 */
export const DEFAULT_ALERT_THRESHOLD = 80;

/**
 * Default epistemic-nudge threshold on `evidenceGapScore` (`epistemic_nudge`). Chosen after the miss-rate table:
 * **75**, applied to `factual_claim` AND `mixed` results
 * (NUDGE_CONTENT_KINDS; the factual-claims-only rule is an option, off by default:
 * DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY). Offline replay of the 1,000-item real-Jev run 4: nudge miss rate 28.4 %
 * (dev 20.1 %, holdout 35.8 %) and 23 user-visible false positives per 1,000 (holdout 9 of 556). This knowingly
 * exceeds the <= 10 per 1,000 reference target in favour of recall; labels are AI-drafted and unreviewed, so it
 * is not a proven value. Users may raise it (0-100) for fewer prompts or lower it for more.
 * Earlier values: 60 (starting parameter) -> 95 with factual claims only (precision first) -> 75.
 */
export const DEFAULT_NUDGE_THRESHOLD = 75;

/**
 * The optional factual-claims-only nudge rule (nudge `factual_claim` results only, never `mixed`;
 * FACTUAL_ONLY_NUDGE_CONTENT_KINDS) is OFF by default on the server (risk-core SCORING_THRESHOLDS
 * `nudgeSuggestFactualOnly` 0) and on the device (nudge policy `factualClaimsOnly`). Kept as a policy flag so it
 * can be turned back on; it is a form rule identical for every side, topic and source.
 */
export const DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY = false;

/** Initial eligibility heuristics. Configurable; must be measured separately from latency. */
export const DEFAULT_MIN_VISIBLE_FRACTION = 0.6;
export const DEFAULT_MIN_DWELL_MS = 1500;

/** Hard cap on characters of minimized text sent to the proxy per envelope. */
export const MAX_ENVELOPE_TEXT_CHARS = 4000;

/** Requests without an explicit v2.5.1 opt-in retain the v2.5.0 text boundary. */
export const LEGACY_MAX_ENVELOPE_TEXT_CHARS = 2000;

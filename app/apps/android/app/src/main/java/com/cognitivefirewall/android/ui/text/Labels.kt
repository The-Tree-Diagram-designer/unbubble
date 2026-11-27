package com.cognitivefirewall.android.ui.text

import androidx.annotation.StringRes
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ReasonCode
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.ui.manual.Limitation
import com.cognitivefirewall.android.ui.manual.NotAnalyzedReason
import com.cognitivefirewall.android.ui.model.AnalysisStatus
import com.cognitivefirewall.android.ui.model.RecordingStatus
import com.cognitivefirewall.android.ui.model.StartBlocker
import com.cognitivefirewall.android.ui.settings.SettingsMessage
import com.cognitivefirewall.android.core.policy.ProblemCategory

/*
 * Closed vocabulary → localized string resource. Every user-visible phrase comes from res/values*;
 * reason/category copy is the finite template set (never model free text, never captured text).
 */

@StringRes
fun modeLabel(mode: PrivacyMode): Int = when (mode) {
    PrivacyMode.GLOBAL_PROTECTION -> R.string.mode_global_title
    PrivacyMode.PRIVATE_MANUAL -> R.string.mode_private_title
    PrivacyMode.UNSELECTED -> R.string.mode_not_chosen
}

@StringRes
fun recordingLabel(s: RecordingStatus): Int = when (s) {
    RecordingStatus.SCREEN_CAPTURE_LIVE -> R.string.recording_screen_live
    RecordingStatus.READING_COMPANION_LIVE -> R.string.recording_text_live
    RecordingStatus.WAITING_FOR_PERMISSION -> R.string.recording_waiting
    RecordingStatus.INTERRUPTED -> R.string.recording_interrupted
    RecordingStatus.OFF -> R.string.recording_off
    RecordingStatus.UNAVAILABLE -> R.string.recording_unavailable
}

@StringRes
fun analysisLabel(s: AnalysisStatus): Int = when (s) {
    AnalysisStatus.ANALYZING -> R.string.analysis_analyzing
    AnalysisStatus.ENGINE_NOT_AVAILABLE -> R.string.analysis_engine_unavailable
    AnalysisStatus.PAUSED_BY_USER -> R.string.analysis_paused_user
    AnalysisStatus.PAUSED_AUTOMATICALLY -> R.string.analysis_paused_auto
    AnalysisStatus.AUTO_SCAN_OFF -> R.string.analysis_auto_scan_off
    AnalysisStatus.SCREEN_LOCKED -> R.string.analysis_screen_locked
    AnalysisStatus.WAITING_FOR_PERMISSION -> R.string.analysis_waiting
    AnalysisStatus.INTERRUPTED -> R.string.analysis_interrupted
    AnalysisStatus.NO_SESSION -> R.string.analysis_no_session
    AnalysisStatus.PRIVATE_MODE -> R.string.analysis_private
    AnalysisStatus.NOT_AUTHORIZED -> R.string.analysis_not_authorized
}

@StringRes
fun startBlockerLabel(b: StartBlocker): Int? = when (b) {
    StartBlocker.NOTIFICATIONS_REQUIRED -> R.string.start_blocked_notifications
    StartBlocker.DISCLOSURE_REQUIRED -> R.string.start_blocked_disclosure
    StartBlocker.UNSUPPORTED -> R.string.global_unavailable
    StartBlocker.RECORDING_NEEDS_ALL_APPS -> R.string.start_blocked_recording_selective
    StartBlocker.RECORDING_NEEDS_SERVICE_OFF -> R.string.start_blocked_recording_a11y_on
    StartBlocker.NOT_READY, StartBlocker.NOT_GLOBAL_MODE, StartBlocker.ALREADY_LIVE -> null
}

@StringRes
fun reasonLabel(code: ReasonCode): Int = when (code) {
    ReasonCode.ASKS_FOR_MONEY_OR_TRANSFER -> R.string.reason_asks_for_money_or_transfer
    ReasonCode.ASKS_FOR_PASSWORD_OR_CODE -> R.string.reason_asks_for_password_or_code
    ReasonCode.CLAIMS_OFFICIAL_AUTHORITY -> R.string.reason_claims_official_authority
    ReasonCode.CREATES_URGENCY_OR_SECRECY -> R.string.reason_creates_urgency_or_secrecy
    ReasonCode.PROMISES_GUARANTEED_RETURNS -> R.string.reason_promises_guaranteed_returns
    ReasonCode.PROMISES_MIRACLE_CURE -> R.string.reason_promises_miracle_cure
    ReasonCode.EXTRAORDINARY_CLAIM_WITHOUT_EVIDENCE -> R.string.reason_extraordinary_claim_without_evidence
    ReasonCode.CITES_UNVERIFIABLE_SOURCE -> R.string.reason_cites_unverifiable_source
    ReasonCode.CONTEXT_APPEARS_MISSING -> R.string.reason_context_appears_missing
    ReasonCode.POSSIBLE_SATIRE_OR_QUOTE -> R.string.reason_possible_satire_or_quote
    ReasonCode.OPINION_NOT_RATED -> R.string.reason_opinion_not_rated
    ReasonCode.INSUFFICIENT_TEXT -> R.string.reason_insufficient_text
    ReasonCode.INCOMPLETE_UNIT -> R.string.reason_incomplete_unit
    ReasonCode.LOW_EXTRACTION_QUALITY -> R.string.reason_low_extraction_quality
    ReasonCode.MODEL_UNAVAILABLE -> R.string.reason_model_unavailable
    ReasonCode.LOW_MODEL_CONFIDENCE -> R.string.reason_low_model_confidence
    ReasonCode.SENSITIVE_SCREEN_SKIPPED -> R.string.reason_sensitive_screen_skipped
    ReasonCode.BUDGET_EXHAUSTED -> R.string.reason_budget_exhausted
    ReasonCode.NO_CLAIM -> R.string.reason_no_claim
}

@StringRes
fun categoryLabel(c: RiskCategory): Int = when (c) {
    RiskCategory.PAYMENT_OR_TRANSFER_REQUEST -> R.string.category_payment_or_transfer_request
    RiskCategory.CREDENTIAL_OR_OTP_REQUEST -> R.string.category_credential_or_otp_request
    RiskCategory.IMPERSONATION -> R.string.category_impersonation
    RiskCategory.URGENCY_OR_SECRECY_PRESSURE -> R.string.category_urgency_or_secrecy_pressure
    RiskCategory.GUARANTEED_INVESTMENT -> R.string.category_guaranteed_investment
    RiskCategory.MIRACLE_CURE_OR_HEALTH_MISINFORMATION -> R.string.category_miracle_cure_or_health_misinformation
    RiskCategory.UNSUPPORTED_EXTRAORDINARY_CLAIM -> R.string.category_unsupported_extraordinary_claim
    RiskCategory.MISLEADING_CITATION -> R.string.category_misleading_citation
    RiskCategory.MISSING_CONTEXT -> R.string.category_missing_context
}

/** Problem category names (the same resources as the notification, platform/notifications problemCopyKey). */
@StringRes
fun problemLabel(c: ProblemCategory): Int = when (c) {
    ProblemCategory.SOURCE -> R.string.problem_source
    ProblemCategory.NUMBERS -> R.string.problem_numbers
    ProblemCategory.REASONING -> R.string.problem_reasoning
    ProblemCategory.EMOTION -> R.string.problem_emotion
    ProblemCategory.CERTAINTY -> R.string.problem_certainty
    ProblemCategory.EXTRAORDINARY -> R.string.problem_extraordinary
    ProblemCategory.CONTEXT -> R.string.problem_context
}

@StringRes
fun headlineLabel(kind: AlertKind): Int = when (kind) {
    AlertKind.POTENTIALLY_MISLEADING -> R.string.headline_potentially_misleading
    AlertKind.POSSIBLE_SCAM -> R.string.headline_possible_scam
}

@StringRes
fun notAnalyzedTitle(reason: NotAnalyzedReason): Int = when (reason) {
    NotAnalyzedReason.NO_ACCESSIBLE_TEXT -> R.string.result_not_analyzed_no_text
    NotAnalyzedReason.IMAGE_UNREADABLE -> R.string.result_image_unreadable
    NotAnalyzedReason.INVALID_INPUT -> R.string.result_invalid_input
    NotAnalyzedReason.CANCELLED -> R.string.result_cancelled
    NotAnalyzedReason.ABSTAINED, NotAnalyzedReason.SENSITIVE_SKIPPED, NotAnalyzedReason.UNAVAILABLE -> R.string.result_not_analyzed
}

@StringRes
fun contentKindLabel(kind: ContentKind): Int = when (kind) {
    ContentKind.FACTUAL_CLAIM -> R.string.result_kind_factual_claim
    ContentKind.OPINION_OR_COMMENTARY -> R.string.result_kind_opinion_or_commentary
    ContentKind.MIXED -> R.string.result_kind_mixed
    ContentKind.NO_CLAIM -> R.string.result_kind_no_claim
    ContentKind.SATIRE_OR_PARODY -> R.string.result_kind_satire_or_parody
    ContentKind.QUOTATION_OR_REPORTING -> R.string.result_kind_quotation_or_reporting
}

@StringRes
fun limitationLabel(l: Limitation): Int = when (l) {
    Limitation.SUBMITTED_TEXT_ONLY -> R.string.limitation_submitted_text
    Limitation.IMAGE_OCR_ON_DEVICE -> R.string.limitation_image_ocr
    Limitation.LOW_OCR_QUALITY -> R.string.limitation_low_ocr
    Limitation.INPUT_TRUNCATED -> R.string.limitation_truncated
    Limitation.NOTHING_SENT -> R.string.limitation_nothing_sent
}

/** Effective Selective Apps status (resolveGrantStatus) as shown in the list. */
@StringRes
fun grantStatusLabel(effective: AppGrantStatus): Int = when (effective) {
    AppGrantStatus.ALLOWED -> R.string.grant_status_allowed
    AppGrantStatus.SENSITIVE -> R.string.grant_status_sensitive
    AppGrantStatus.DENIED -> R.string.grant_status_denied
    AppGrantStatus.NOT_NOW -> R.string.grant_status_not_now
    AppGrantStatus.NEVER_ASK -> R.string.grant_status_never_ask
    AppGrantStatus.UNKNOWN -> R.string.grant_status_unknown
    AppGrantStatus.UNIDENTIFIED -> R.string.grant_status_unidentified
}

@StringRes
fun settingsMessageLabel(m: SettingsMessage): Int = when (m) {
    SettingsMessage.RECORDING_NEEDS_ALL_APPS -> R.string.start_blocked_recording_selective
    SettingsMessage.RECORDING_NEEDS_SERVICE_OFF -> R.string.start_blocked_recording_a11y_on
    SettingsMessage.DIGEST_DELETED -> R.string.msg_digest_deleted
    SettingsMessage.ALL_DATA_DELETED -> R.string.msg_all_data_deleted
    SettingsMessage.METHOD_RESET_TO_READING -> R.string.msg_method_reset_reading
    SettingsMessage.HISTORY_DELETED -> R.string.msg_history_deleted
    SettingsMessage.INVALID_PACKAGE -> R.string.msg_invalid_package
    SettingsMessage.NEVER_SCAN_PACKAGE -> R.string.msg_never_scan_package
    SettingsMessage.APP_NOT_SELECTABLE -> R.string.msg_app_not_selectable
    SettingsMessage.GRANTS_NOT_LOADED -> R.string.msg_grants_not_loaded
    SettingsMessage.GRANT_REFUSED -> R.string.msg_grant_refused
    SettingsMessage.GLOBAL_UNAVAILABLE -> R.string.global_unavailable
    SettingsMessage.GLOBAL_NOT_ACCEPTED -> R.string.msg_global_not_accepted
}

package com.cognitivefirewall.android.ui.model

import com.cognitivefirewall.android.app.CaptureMethod
import com.cognitivefirewall.android.app.ProtectionUiState
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.PausedBy
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.session.hasCurrentDisclosure
import com.cognitivefirewall.android.core.session.isLiveState

/*
 * Pure mapping from the protection snapshot + gates to what the status indicators say (recording status and
 * analysis status are both displayed accurately). Recording reflects
 * the OS session (gates.isRecording); analysis reflects gates.canAutoAnalyze AND whether this build
 * actually has an automatic analysis engine. Nothing here may claim more than the gates allow.
 */

/** Recording indicator: is an OS capture/session live right now? */
enum class RecordingStatus {
    /** MediaProjection session active or paused: the OS is capturing the screen. */
    SCREEN_CAPTURE_LIVE,

    /**
     * Reading-companion (accessibility) session active or paused: visible text in permitted apps and,
     * for image/video regions, screenshots of only that app's window.
     */
    READING_COMPANION_LIVE,

    /** The system permission dialog / Accessibility settings are open. Nothing is captured yet. */
    WAITING_FOR_PERMISSION,

    /** The OS interrupted the session; nothing is delivered until it is restored or stopped. */
    INTERRUPTED,
    OFF,

    /** Global Protection unavailable on this OS/device. */
    UNAVAILABLE,
}

/** Analysis indicator: may (and does) automatic OCR / on-device analysis run right now? */
enum class AnalysisStatus {
    /** gates.canAutoAnalyze AND the automatic engine exists. */
    ANALYZING,

    /** gates.canAutoAnalyze, but automatic analysis cannot run (no analysis engine in this build). */
    ENGINE_NOT_AVAILABLE,
    PAUSED_BY_USER,

    /** Paused by automation (system/visibility); a wake app or Resume can lift it. */
    PAUSED_AUTOMATICALLY,
    AUTO_SCAN_OFF,
    SCREEN_LOCKED,
    WAITING_FOR_PERMISSION,
    INTERRUPTED,

    /** Global Protection authorized, but no session is live. */
    NO_SESSION,

    /** Private Mode: manual analysis only, never automatic. */
    PRIVATE_MODE,

    /** No mode, disclosure missing/outdated, or Global unavailable. */
    NOT_AUTHORIZED,
}

fun recordingStatusOf(s: ProtectionSnapshot, g: ProtectionGates): RecordingStatus = when {
    g.isRecording && s.session.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY -> RecordingStatus.READING_COMPANION_LIVE
    g.isRecording -> RecordingStatus.SCREEN_CAPTURE_LIVE
    s.session.state == CaptureSessionState.AWAITING_OS_CONSENT -> RecordingStatus.WAITING_FOR_PERMISSION
    s.session.state == CaptureSessionState.INTERRUPTED -> RecordingStatus.INTERRUPTED
    s.session.state == CaptureSessionState.UNSUPPORTED || s.globalCapability == GlobalCaptureCapability.UNSUPPORTED -> RecordingStatus.UNAVAILABLE
    else -> RecordingStatus.OFF
}

/**
 * Invariant (unit-tested): ANALYZING implies gates.canAutoAnalyze; ENGINE_NOT_AVAILABLE is shown
 * exactly when the gates would allow analysis but no engine can run (this build has none, and there is no relay).
 */
fun analysisStatusOf(s: ProtectionSnapshot, g: ProtectionGates, engineAvailable: Boolean): AnalysisStatus = when {
    s.mode == PrivacyMode.PRIVATE_MANUAL -> AnalysisStatus.PRIVATE_MODE
    s.mode != PrivacyMode.GLOBAL_PROTECTION || !hasCurrentDisclosure(s) || s.globalCapability == GlobalCaptureCapability.UNSUPPORTED ->
        AnalysisStatus.NOT_AUTHORIZED
    g.canAutoAnalyze -> if (engineAvailable) AnalysisStatus.ANALYZING else AnalysisStatus.ENGINE_NOT_AVAILABLE
    s.session.state == CaptureSessionState.AWAITING_OS_CONSENT -> AnalysisStatus.WAITING_FOR_PERMISSION
    s.session.state == CaptureSessionState.INTERRUPTED -> AnalysisStatus.INTERRUPTED
    s.session.state == CaptureSessionState.PAUSED ->
        if (s.session.pausedBy == PausedBy.USER) AnalysisStatus.PAUSED_BY_USER else AnalysisStatus.PAUSED_AUTOMATICALLY
    s.session.state != CaptureSessionState.ACTIVE -> AnalysisStatus.NO_SESSION
    !s.settings.autoScan -> AnalysisStatus.AUTO_SCAN_OFF
    !s.screen.interactive || s.screen.locked -> AnalysisStatus.SCREEN_LOCKED
    else -> AnalysisStatus.NOT_AUTHORIZED
}

/** Why the Start button is disabled (null = Start is available). */
enum class StartBlocker {
    NOT_READY,
    NOT_GLOBAL_MODE,
    DISCLOSURE_REQUIRED,
    UNSUPPORTED,
    ALREADY_LIVE,

    /** Pause/Stop controls live in the ongoing notification. */
    NOTIFICATIONS_REQUIRED,

    /**
     * Screen recording mode captures the full display, so it cannot honour a Selective Apps allowlist
     * (the reducer rejects it): switch the scope to All apps except sensitive, or use the reading companion.
     */
    RECORDING_NEEDS_ALL_APPS,

    /**
     * Screen recording mode is offered only while our (Unbubble) accessibility service is OFF: with it on,
     * a restart would resume the always-on reading companion instead of the recording the user chose.
     */
    RECORDING_NEEDS_SERVICE_OFF,
}

fun startBlockerOf(
    ui: ProtectionUiState,
    notificationsGranted: Boolean,
    method: CaptureMethod = CaptureMethod.READING_COMPANION,
    accessibilityOn: Boolean = false,
): StartBlocker? {
    val s = ui.snapshot
    return when {
        !ui.booted -> StartBlocker.NOT_READY
        s.mode != PrivacyMode.GLOBAL_PROTECTION -> StartBlocker.NOT_GLOBAL_MODE
        s.globalCapability == GlobalCaptureCapability.UNSUPPORTED || s.session.state == CaptureSessionState.UNSUPPORTED -> StartBlocker.UNSUPPORTED
        !hasCurrentDisclosure(s) -> StartBlocker.DISCLOSURE_REQUIRED
        isLiveState(s.session.state) -> StartBlocker.ALREADY_LIVE
        method == CaptureMethod.SCREEN_RECORDING && s.selectiveApps -> StartBlocker.RECORDING_NEEDS_ALL_APPS
        method == CaptureMethod.SCREEN_RECORDING && accessibilityOn -> StartBlocker.RECORDING_NEEDS_SERVICE_OFF
        !notificationsGranted -> StartBlocker.NOTIFICATIONS_REQUIRED
        else -> null
    }
}

/**
 * Which prominent disclosure must be shown immediately before a session starts (Play prominent-disclosure rules): before
 * the OS permission UI opens, and also before an accessibility-text session starts with a service the user may have
 * enabled directly in system Settings, without ever seeing our disclosure (data collection must not begin before an
 * affirmative in-app consent). Every Start therefore shows exactly one disclosure.
 */
enum class PreConsentDisclosure {
    /** Screen recording mode (MediaProjection): the system screen-sharing dialog opens next. */
    SCREEN_CAPTURE,

    /** Reading companion, service not connected: Android Accessibility settings open next. */
    ACCESSIBILITY_TEXT,

    /** Reading companion, service already connected: no system screen opens; Continue starts reading. */
    ACCESSIBILITY_TEXT_CONNECTED,
}

fun preConsentDisclosureOf(method: CaptureMethod, accessibilityConnected: Boolean): PreConsentDisclosure = when {
    method == CaptureMethod.SCREEN_RECORDING -> PreConsentDisclosure.SCREEN_CAPTURE
    accessibilityConnected -> PreConsentDisclosure.ACCESSIBILITY_TEXT_CONNECTED
    else -> PreConsentDisclosure.ACCESSIBILITY_TEXT
}

/** The capture method a pre-session disclosure starts. */
fun PreConsentDisclosure.method(): CaptureMethod =
    if (this == PreConsentDisclosure.SCREEN_CAPTURE) CaptureMethod.SCREEN_RECORDING else CaptureMethod.READING_COMPANION

/** Android 15 (API 35) QPR1+ ends every MediaProjection session on lock. */
const val ANDROID_15_API: Int = 35

/** The lock note applies to screen recording mode (MediaProjection) on Android 15+. UNVERIFIED on device. */
fun showLockNote(s: ProtectionSnapshot, sdkInt: Int, method: CaptureMethod): Boolean =
    sdkInt >= ANDROID_15_API && s.mode == PrivacyMode.GLOBAL_PROTECTION && method == CaptureMethod.SCREEN_RECORDING

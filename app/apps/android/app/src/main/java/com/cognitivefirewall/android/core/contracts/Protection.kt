package com.cognitivefirewall.android.core.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Mirror of the TypeScript cross-platform protection state machine
 * protocol. The reducer lives in core.session (ProtectionMachine.kt) and is
 * checked against packages/contracts/vectors/protection-machine.v1.json.
 *
 * Core rule: an event can only ever *narrow* what is permitted unless it is a direct, user-visible
 * action (or an OS consent callback that follows one). Wake triggers may resume analysis inside an
 * already-live OS session, never create one.
 *
 * Single exception (Android accessibility mode only): the always-on reading companion. When the
 * OS reports that the user has our AccessibilityService enabled and bound (ACCESSIBILITY_SERVICE_AVAILABLE,
 * or APP_LAUNCHED carrying `accessibilityService`), the machine starts an `android_accessibility` session
 * directly — the OS-level enablement plus the accepted always-on disclosure are the grant — but only while
 * Global A, always-on, a current disclosure and a usable capability hold and the user's last explicit
 * action was not Pause or Stop. MediaProjection sessions never auto-start.
 */

/** The user's last explicit protection action, persisted across restarts. */
@Serializable
enum class UserProtectionAction {
    @SerialName("start") START,
    @SerialName("pause") PAUSE,
    @SerialName("stop") STOP,
}

/**
 * Platform report that the OS has our AccessibilityService enabled and bound (`onServiceConnected`), with a
 * fresh, platform-minted capture-session id for the session it may back.
 */
@Serializable
data class AccessibilityServiceReport(val captureSessionId: String)

/**
 * Which OS authorization backs the protection session.
 * `android_accessibility` replaced the older `android_accessibility_text` (breaking rename).
 */
@Serializable
enum class SessionAuthorization {
    /**
     * Android MediaProjection "screen recording mode": the fallback for API < 30 or users who decline
     * accessibility. Full-display frames; per-session user consent on Android 14+. Never combined with
     * Selective Apps (no OS-verified package identity gates its frames).
     */
    @SerialName("android_media_projection") ANDROID_MEDIA_PROJECTION,

    /**
     * Android AccessibilityService "Reading companion" (primary channel): visible text nodes
     * of permitted apps plus, for OCR, screenshots of only the permitted app's window
     * (takeScreenshotOfWindow, API 34+; cropped takeScreenshot on API 30-33). FLAG_SECURE windows stay unscanned.
     */
    @SerialName("android_accessibility") ANDROID_ACCESSIBILITY,

    /** iOS 27+ ScreenCaptureKit via SCContentSharingPicker (experimental). Never produced on Android. */
    @SerialName("ios_screen_capture_kit") IOS_SCREEN_CAPTURE_KIT,
}

/** AndroidSessionAuthorizationSchema: the authorizations a START_SESSION_REQUESTED may name. */
val ANDROID_SESSION_AUTHORIZATIONS: Set<SessionAuthorization> =
    setOf(SessionAuthorization.ANDROID_ACCESSIBILITY, SessionAuthorization.ANDROID_MEDIA_PROJECTION)

/** DEFAULT_SESSION_AUTHORIZATION: what a user start requests when it names no authorization. */
fun defaultSessionAuthorization(platform: Platform): SessionAuthorization = when (platform) {
    Platform.ANDROID -> SessionAuthorization.ANDROID_ACCESSIBILITY
    Platform.IOS -> SessionAuthorization.IOS_SCREEN_CAPTURE_KIT
}

/** SESSION_AUTHORIZATIONS_BY_PLATFORM: the authorizations that may ever back a session on each platform. */
fun sessionAuthorizationsFor(platform: Platform): List<SessionAuthorization> = when (platform) {
    Platform.ANDROID -> listOf(SessionAuthorization.ANDROID_ACCESSIBILITY, SessionAuthorization.ANDROID_MEDIA_PROJECTION)
    Platform.IOS -> listOf(SessionAuthorization.IOS_SCREEN_CAPTURE_KIT)
}

/**
 * Who paused the session. Automation (wake/App Intent/system) pauses may be resumed by a later
 * wake; a user's explicit in-app/notification pause may only be resumed by the user.
 */
@Serializable
enum class PausedBy {
    @SerialName("user") USER,
    @SerialName("automation") AUTOMATION,
}

@Serializable
data class ProtectionSession(
    val state: CaptureSessionState,
    val captureSessionId: String?,
    val authorization: SessionAuthorization?,
    val pausedBy: PausedBy?,
    /** Monotonic; increments on every transition that must invalidate pending scans/alerts. Process-local. */
    val epoch: Long,
)

@Serializable
data class ScreenState(val interactive: Boolean, val locked: Boolean)

@Serializable
data class ProtectionSettings(
    val autoScan: Boolean,
    val automaticAlerts: Boolean,
    val alertThreshold: Int,
    /**
     * Always-on reading companion: may an accessibility session start by itself when the OS
     * reports our service enabled and bound (also after a reboot)? Defaults to true when Global A is selected
     * on Android (its disclosure covers background running); always false on iOS and outside Global A.
     * User-toggleable with ALWAYS_ON_SET. Never affects MediaProjection. Required on the wire.
     */
    val alwaysOn: Boolean,
)

@Serializable
data class ProtectionSnapshot(
    val platform: Platform,
    val mode: PrivacyMode,
    /** Consent policy version the user affirmatively accepted for Global A; null if none/revoked. */
    val disclosureAcceptedVersion: String?,
    val globalCapability: GlobalCaptureCapability,
    /**
     * Android-only scope of Global A. true = Selective Apps: explicit allowlist only — the default whenever
     * Global A is selected on Android. false = the user's explicit choice: for an accessibility
     * session, all apps except sensitive (not-selectable apps are never read; messengers/SMS/email only after
     * an individual confirmation); for a MediaProjection session (recording mode), the full display as
     * disclosed. Always false on iOS and outside Global A.
     */
    val selectiveApps: Boolean,
    /**
     * The user's last explicit protection action: START (a user start or resume), PAUSE (a user
     * pause), STOP (a user stop in Global A); null if none yet. Persisted. Auto-start never overrides PAUSE
     * or STOP; only a new user start or resume clears them.
     */
    val lastUserAction: UserProtectionAction?,
    val session: ProtectionSession,
    val screen: ScreenState,
    val settings: ProtectionSettings,
) {
    /** ProtectionSnapshotSchema field constraints. */
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        stringLength(disclosureAcceptedVersion, "disclosureAcceptedVersion", min = 1)
        stringLength(session.captureSessionId, "session.captureSessionId", min = 1)
        intRange(session.epoch, "session.epoch", min = 0)
        intRange(settings.alertThreshold.toLong(), "settings.alertThreshold", min = 0, max = 100)
    }.result()
}

/**
 * PersistedProtectionStateSchema: exactly the fields PERSIST_SETTINGS stores and a new process restores
 * before reducing APP_LAUNCHED. Session state, epoch, screen and capability are
 * process-local and never persisted.
 */
@Serializable
data class PersistedProtectionState(
    val mode: PrivacyMode,
    val disclosureAcceptedVersion: String?,
    val selectiveApps: Boolean,
    val lastUserAction: UserProtectionAction?,
    val settings: ProtectionSettings,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        stringLength(disclosureAcceptedVersion, "disclosureAcceptedVersion", min = 1)
        intRange(settings.alertThreshold.toLong(), "settings.alertThreshold", min = 0, max = 100)
    }.result()
}

@Serializable
enum class ActionSource {
    @SerialName("user_in_app") USER_IN_APP,
    @SerialName("notification_action") NOTIFICATION_ACTION,
    @SerialName("ios_app_intent") IOS_APP_INTENT,
    @SerialName("system") SYSTEM,
}

@Serializable
enum class LaunchReason {
    @SerialName("cold_start") COLD_START,
    @SerialName("app_update") APP_UPDATE,
    @SerialName("os_reboot") OS_REBOOT,
    @SerialName("migration") MIGRATION,
}

/** MODE_SELECTED can only choose a real mode; `unselected` is unrepresentable here (zod enum subset). */
@Serializable
enum class SelectableMode(val privacyMode: PrivacyMode) {
    @SerialName("global_protection") GLOBAL_PROTECTION(PrivacyMode.GLOBAL_PROTECTION),
    @SerialName("private_manual") PRIVATE_MANUAL(PrivacyMode.PRIVATE_MANUAL),
}

@Serializable
enum class StartTrigger {
    @SerialName("user_action") USER_ACTION,
    @SerialName("wake") WAKE,
}

@Serializable
enum class OsSessionEndCause {
    @SerialName("user_stopped_in_system_ui") USER_STOPPED_IN_SYSTEM_UI,
    @SerialName("permission_revoked") PERMISSION_REVOKED,
    @SerialName("process_killed") PROCESS_KILLED,
    @SerialName("display_changed") DISPLAY_CHANGED,

    /** OS ended the session on lock (Android 15 QPR1+ ends MediaProjection on every lock). */
    @SerialName("screen_locked") SCREEN_LOCKED,

    /** OS stopped the stream for its own reasons (e.g. iOS SCStream error, another capture started). */
    @SerialName("system_stopped") SYSTEM_STOPPED,
    @SerialName("other") OTHER,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
enum class WakeSource {
    @SerialName("android_foreground_app") ANDROID_FOREGROUND_APP,
    @SerialName("ios_app_intent") IOS_APP_INTENT,
    @SerialName("notification_tap") NOTIFICATION_TAP,
}

@Serializable
enum class WakeIntent {
    @SerialName("prepare") PREPARE,
    @SerialName("pause") PAUSE,
    @SerialName("open_setup") OPEN_SETUP,
}

/** Discriminator values of [ProtectionEvent] (the `type` field). */
@Serializable
enum class ProtectionEventType {
    APP_LAUNCHED,
    ACCESSIBILITY_SERVICE_AVAILABLE,
    ACCESSIBILITY_SERVICE_LOST,
    ALWAYS_ON_SET,
    CAPABILITY_REPORTED,
    DISCLOSURE_ACCEPTED,
    DISCLOSURE_REVOKED,
    MODE_SELECTED,
    SELECTIVE_APPS_SET,
    START_SESSION_REQUESTED,
    OS_CONSENT_GRANTED,
    OS_CONSENT_DENIED,
    OS_SESSION_INTERRUPTED,
    OS_SESSION_RESTORED,
    OS_SESSION_ENDED,
    PAUSE_REQUESTED,
    RESUME_REQUESTED,
    STOP_REQUESTED,
    SCREEN_CHANGED,
    WAKE_TRIGGER,
    AUTO_SCAN_SET,
    AUTOMATIC_ALERTS_SET,
    ALERT_THRESHOLD_SET,
}

/**
 * ProtectionEventSchema (discriminated on `type`). Encode/decode through
 * `ProtectionEvent.serializer()` (the sealed serializer) so the discriminator is written.
 * No event carries content: wake triggers in particular grant nothing.
 */
@Serializable
sealed interface ProtectionEvent {
    val eventType: ProtectionEventType

    /**
     * Process start; any previously live session is gone with the process. Never requests OS consent.
     * [accessibilityService] (Android only): present iff, at the moment APP_LAUNCHED is reduced, the OS
     * already has our AccessibilityService enabled and bound; it then applies the always-on auto-start rule
     * exactly like ACCESSIBILITY_SERVICE_AVAILABLE. Optional on the wire (omitted when null).
     */
    @Serializable
    @SerialName("APP_LAUNCHED")
    data class AppLaunched(val reason: LaunchReason, val accessibilityService: AccessibilityServiceReport? = null) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.APP_LAUNCHED
    }

    /**
     * Android: the OS has our AccessibilityService enabled and bound — emitted from
     * `onServiceConnected`, including after a reboot or process start. May start an always-on accessibility
     * session directly (no REQUEST_OS_CONSENT) when every auto-start condition holds, or ask for re-consent
     * when only the disclosure is outdated. Never synthesized from a wake, UI event or timer.
     */
    @Serializable
    @SerialName("ACCESSIBILITY_SERVICE_AVAILABLE")
    data class AccessibilityServiceAvailable(val captureSessionId: String) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.ACCESSIBILITY_SERVICE_AVAILABLE
    }

    /**
     * Android: the OS disabled our AccessibilityService (user turned it off in Settings, OEM or
     * Advanced Protection revoked it). Ends a live accessibility session; never rejected.
     */
    @Serializable
    @SerialName("ACCESSIBILITY_SERVICE_LOST")
    data object AccessibilityServiceLost : ProtectionEvent {
        override val eventType get() = ProtectionEventType.ACCESSIBILITY_SERVICE_LOST
    }

    /** User toggle for the always-on reading companion (Android Global A only). */
    @Serializable
    @SerialName("ALWAYS_ON_SET")
    data class AlwaysOnSet(val enabled: Boolean) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.ALWAYS_ON_SET
    }

    @Serializable
    @SerialName("CAPABILITY_REPORTED")
    data class CapabilityReported(val globalCapability: GlobalCaptureCapability) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.CAPABILITY_REPORTED
    }

    /** Affirmative acceptance of the Global A disclosure for a specific policy version. */
    @Serializable
    @SerialName("DISCLOSURE_ACCEPTED")
    data class DisclosureAccepted(val policyVersion: String) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.DISCLOSURE_ACCEPTED
    }

    @Serializable
    @SerialName("DISCLOSURE_REVOKED")
    data object DisclosureRevoked : ProtectionEvent {
        override val eventType get() = ProtectionEventType.DISCLOSURE_REVOKED
    }

    @Serializable
    @SerialName("MODE_SELECTED")
    data class ModeSelected(val mode: SelectableMode) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.MODE_SELECTED
    }

    @Serializable
    @SerialName("SELECTIVE_APPS_SET")
    data class SelectiveAppsSet(val enabled: Boolean) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.SELECTIVE_APPS_SET
    }

    /**
     * User-visible request to start a session. `trigger = WAKE` can only surface a visible CTA.
     * [authorization] (Android only): ANDROID_ACCESSIBILITY (the default when omitted) or
     * ANDROID_MEDIA_PROJECTION (recording mode). Omitted on iOS; an iOS request naming an Android
     * authorization is rejected `invalid_transition`. Optional on the wire (omitted when null).
     */
    @Serializable
    @SerialName("START_SESSION_REQUESTED")
    data class StartSessionRequested(val trigger: StartTrigger, val authorization: SessionAuthorization? = null) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.START_SESSION_REQUESTED
    }

    @Serializable
    @SerialName("OS_CONSENT_GRANTED")
    data class OsConsentGranted(val captureSessionId: String, val authorization: SessionAuthorization) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.OS_CONSENT_GRANTED
    }

    @Serializable
    @SerialName("OS_CONSENT_DENIED")
    data object OsConsentDenied : ProtectionEvent {
        override val eventType get() = ProtectionEventType.OS_CONSENT_DENIED
    }

    @Serializable
    @SerialName("OS_SESSION_INTERRUPTED")
    data object OsSessionInterrupted : ProtectionEvent {
        override val eventType get() = ProtectionEventType.OS_SESSION_INTERRUPTED
    }

    /** The OS reports the SAME session is live again (e.g. iOS interruption ended). */
    @Serializable
    @SerialName("OS_SESSION_RESTORED")
    data class OsSessionRestored(val captureSessionId: String) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.OS_SESSION_RESTORED
    }

    @Serializable
    @SerialName("OS_SESSION_ENDED")
    data class OsSessionEnded(val cause: OsSessionEndCause) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.OS_SESSION_ENDED
    }

    @Serializable
    @SerialName("PAUSE_REQUESTED")
    data class PauseRequested(val source: ActionSource) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.PAUSE_REQUESTED
    }

    @Serializable
    @SerialName("RESUME_REQUESTED")
    data class ResumeRequested(val source: ActionSource) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.RESUME_REQUESTED
    }

    @Serializable
    @SerialName("STOP_REQUESTED")
    data class StopRequested(val source: ActionSource) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.STOP_REQUESTED
    }

    @Serializable
    @SerialName("SCREEN_CHANGED")
    data class ScreenChanged(val interactive: Boolean, val locked: Boolean) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.SCREEN_CHANGED
    }

    /**
     * Event-driven wake (Android foreground-app signal, iOS App Intent from a user-created Shortcuts
     * automation, notification tap). Carries no content and grants nothing.
     */
    @Serializable
    @SerialName("WAKE_TRIGGER")
    data class WakeTrigger(val source: WakeSource, val intent: WakeIntent) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.WAKE_TRIGGER
    }

    @Serializable
    @SerialName("AUTO_SCAN_SET")
    data class AutoScanSet(val enabled: Boolean) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.AUTO_SCAN_SET
    }

    @Serializable
    @SerialName("AUTOMATIC_ALERTS_SET")
    data class AutomaticAlertsSet(val enabled: Boolean) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.AUTOMATIC_ALERTS_SET
    }

    @Serializable
    @SerialName("ALERT_THRESHOLD_SET")
    data class AlertThresholdSet(val value: Int) : ProtectionEvent {
        override val eventType get() = ProtectionEventType.ALERT_THRESHOLD_SET
    }
}

/** ProtectionEventSchema field constraints (strings min(1), threshold int 0..100). */
fun ProtectionEvent.validate(): List<ContractIssue> = IssueCollector().apply {
    when (val e = this@validate) {
        is ProtectionEvent.AppLaunched ->
            stringLength(e.accessibilityService?.captureSessionId, "accessibilityService.captureSessionId", min = 1)
        is ProtectionEvent.AccessibilityServiceAvailable -> stringLength(e.captureSessionId, "captureSessionId", min = 1)
        is ProtectionEvent.DisclosureAccepted -> stringLength(e.policyVersion, "policyVersion", min = 1)
        // AndroidSessionAuthorizationSchema is an enum subset: ios_screen_capture_kit is not a valid value here.
        is ProtectionEvent.StartSessionRequested ->
            if (e.authorization != null && e.authorization !in ANDROID_SESSION_AUTHORIZATIONS) {
                add("authorization", "must be android_accessibility or android_media_projection")
            }
        is ProtectionEvent.OsConsentGranted -> stringLength(e.captureSessionId, "captureSessionId", min = 1)
        is ProtectionEvent.OsSessionRestored -> stringLength(e.captureSessionId, "captureSessionId", min = 1)
        is ProtectionEvent.AlertThresholdSet -> intRange(e.value.toLong(), "value", min = 0, max = 100)
        else -> Unit
    }
}.result()

/** Discriminator values of [ProtectionEffect] (the `type` field). */
@Serializable
enum class ProtectionEffectType {
    REQUEST_OS_CONSENT,
    SHOW_START_PROTECTION_ACTION,
    SHOW_RECONSENT_PROMPT,
    STOP_OS_CAPTURE,
    CLEAR_FRAME_BUFFERS,
    INVALIDATE_PENDING,
    DISCARD_QUEUED_CONTENT,
    SUSPEND_ANALYSIS,
    RESUME_ANALYSIS,
    UPDATE_INDICATORS,
    PERSIST_SETTINGS,
}

/** ProtectionEffectSchema (discriminated on `type`). */
@Serializable
sealed interface ProtectionEffect {
    val effectType: ProtectionEffectType

    /**
     * Launch the OS consent UI (accessibility settings / MediaProjection dialog / SCContentSharingPicker).
     * Only after a user action (START_SESSION_REQUESTED{user_action}); an always-on auto-start never emits it.
     */
    @Serializable
    @SerialName("REQUEST_OS_CONSENT")
    data class RequestOsConsent(val authorization: SessionAuthorization) : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.REQUEST_OS_CONSENT
    }

    /** Show a visible "Start Protection" call-to-action (notification or in-app). Never starts capture itself. */
    @Serializable
    @SerialName("SHOW_START_PROTECTION_ACTION")
    data object ShowStartProtectionAction : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.SHOW_START_PROTECTION_ACTION
    }

    /**
     * The accessibility service is enabled and every always-on condition holds except that the
     * accepted disclosure is outdated. Post ONE notification (fixed id, replaced rather than stacked) asking
     * the user to review the new disclosure. Nothing is captured; tapping it opens the disclosure in the app.
     */
    @Serializable
    @SerialName("SHOW_RECONSENT_PROMPT")
    data object ShowReconsentPrompt : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.SHOW_RECONSENT_PROMPT
    }

    @Serializable
    @SerialName("STOP_OS_CAPTURE")
    data object StopOsCapture : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.STOP_OS_CAPTURE
    }

    @Serializable
    @SerialName("CLEAR_FRAME_BUFFERS")
    data object ClearFrameBuffers : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.CLEAR_FRAME_BUFFERS
    }

    /** Reject every in-flight request / pending alert whose epoch is below `epoch`. */
    @Serializable
    @SerialName("INVALIDATE_PENDING")
    data class InvalidatePending(val epoch: Long) : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.INVALIDATE_PENDING
    }

    @Serializable
    @SerialName("DISCARD_QUEUED_CONTENT")
    data object DiscardQueuedContent : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.DISCARD_QUEUED_CONTENT
    }

    @Serializable
    @SerialName("SUSPEND_ANALYSIS")
    data object SuspendAnalysis : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.SUSPEND_ANALYSIS
    }

    @Serializable
    @SerialName("RESUME_ANALYSIS")
    data object ResumeAnalysis : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.RESUME_ANALYSIS
    }

    /**
     * Indicators must reflect actual state: recording (OS capture live) vs analyzing (OCR/Jev allowed).
     * For an `android_accessibility` session they are in-app status only (plus an optional Quick
     * Settings tile the user added) — platforms MUST NOT post an ongoing notification or status-bar element
     * for it. MediaProjection keeps its OS-mandated foreground-service notification and status-bar chip.
     */
    @Serializable
    @SerialName("UPDATE_INDICATORS")
    data class UpdateIndicators(val recording: Boolean, val analyzing: Boolean) : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.UPDATE_INDICATORS
    }

    @Serializable
    @SerialName("PERSIST_SETTINGS")
    data object PersistSettings : ProtectionEffect {
        override val effectType get() = ProtectionEffectType.PERSIST_SETTINGS
    }
}

/** Why an event was refused (state unchanged except possibly a defensive STOP_OS_CAPTURE). */
@Serializable
enum class RejectionReason {
    @SerialName("mode_unselected") MODE_UNSELECTED,
    @SerialName("private_mode_no_capture") PRIVATE_MODE_NO_CAPTURE,
    @SerialName("disclosure_not_accepted") DISCLOSURE_NOT_ACCEPTED,
    @SerialName("disclosure_outdated") DISCLOSURE_OUTDATED,
    @SerialName("capability_unsupported") CAPABILITY_UNSUPPORTED,
    @SerialName("selective_apps_android_only") SELECTIVE_APPS_ANDROID_ONLY,

    /** ALWAYS_ON_SET on iOS: the always-on reading companion is Android accessibility mode only. */
    @SerialName("always_on_android_only") ALWAYS_ON_ANDROID_ONLY,
    @SerialName("no_live_session") NO_LIVE_SESSION,
    @SerialName("session_id_mismatch") SESSION_ID_MISMATCH,
    @SerialName("invalid_transition") INVALID_TRANSITION,
}

@Serializable
data class ProtectionGates(
    /** OS capture authorization is live (active or paused). Drives the recording indicator. */
    val isRecording: Boolean,
    /** Frames/accessibility text may be read and analyzed automatically right now. */
    val canAutoAnalyze: Boolean,
    /** Automatic alerts may be shown for results produced in the current epoch. */
    val canAutoAlert: Boolean,
    /** Explicit per-item manual analysis (Share Sheet / paste / chosen screenshot). Always allowed. */
    val canManualAnalyze: Boolean,
)

@Serializable
data class ProtectionTransition(
    val snapshot: ProtectionSnapshot,
    val effects: List<ProtectionEffect>,
    val wakeResult: WakeResult?,
    val rejected: RejectionReason?,
)

// ---------------------------------------------------------------------------
// Shared conformance vector format (ProtectionVectorSchema / ProtectionVectorFileSchema)
// ---------------------------------------------------------------------------

@Serializable
data class ProtectionStepExpectation(
    /** Exact expected snapshot after the step. */
    val snapshot: ProtectionSnapshot,
    /** Exact expected effects, in order. */
    val effects: List<ProtectionEffect>,
    val wakeResult: WakeResult?,
    val rejected: RejectionReason?,
    val gates: ProtectionGates,
)

@Serializable
data class ProtectionVectorStep(val event: ProtectionEvent, val expect: ProtectionStepExpectation)

@Serializable
data class ProtectionVector(
    val name: String,
    val description: String,
    /** Spec sections / consent-matrix rows this vector proves. */
    val covers: List<String>,
    /**
     * Replay starts from exactly this snapshot: `initialProtectionSnapshot(platform, capability)`, optionally
     * overlaid with restored persisted fields (the boot sequence of a new process). Ports MUST start from it.
     */
    val initial: ProtectionSnapshot,
    val steps: List<ProtectionVectorStep>,
)

@Serializable
data class ProtectionVectorFile(
    val format: String,
    val version: Int,
    val generatedBy: String,
    val vectors: List<ProtectionVector>,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        check(format == "cf-protection-vectors", "format", "must be cf-protection-vectors")
        check(version == 1, "version", "must be 1")
        check(vectors.isNotEmpty(), "vectors", "must not be empty")
        vectors.forEachIndexed { i, v ->
            check(v.name.isNotEmpty(), "vectors[$i].name", "too short (min 1)")
            nested("vectors[$i].initial", v.initial.validate())
            v.steps.forEachIndexed { j, s ->
                nested("vectors[$i].steps[$j].event", s.event.validate())
                nested("vectors[$i].steps[$j].expect.snapshot", s.expect.snapshot.validate())
            }
        }
    }.result()
}

package com.cognitivefirewall.android.core.session

import com.cognitivefirewall.android.core.contracts.ANDROID_SESSION_AUTHORIZATIONS
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.DEFAULT_ALERT_THRESHOLD
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.PersistedProtectionState
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSession
import com.cognitivefirewall.android.core.contracts.ProtectionSettings
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.RejectionReason
import com.cognitivefirewall.android.core.contracts.ScreenState
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.UserProtectionAction
import com.cognitivefirewall.android.core.contracts.defaultSessionAuthorization

/*
 * Port of the TypeScript reference session gates and initial snapshot.
 */

/** Only the exact current policy version counts; an older acceptance forces re-consent. */
fun hasCurrentDisclosure(snapshot: ProtectionSnapshot): Boolean = snapshot.disclosureAcceptedVersion == CONSENT_POLICY_VERSION

/** Why Global A cannot be used right now (disclosure first, then capability), or null if it can. */
fun globalPrerequisiteRejection(snapshot: ProtectionSnapshot): RejectionReason? = when {
    snapshot.disclosureAcceptedVersion == null -> RejectionReason.DISCLOSURE_NOT_ACCEPTED
    !hasCurrentDisclosure(snapshot) -> RejectionReason.DISCLOSURE_OUTDATED
    snapshot.globalCapability == GlobalCaptureCapability.UNSUPPORTED -> RejectionReason.CAPABILITY_UNSUPPORTED
    else -> null
}

/**
 * Authorization a user start requests when it names none: the accessibility reading
 * companion on Android (both scopes), ScreenCaptureKit on iOS.
 */
@Deprecated("since contract 2.5.0 Selective Apps no longer selects the authorization; use requestedAuthorization")
@Suppress("UNUSED_PARAMETER")
fun sessionAuthorization(platform: Platform, selectiveApps: Boolean = false): SessionAuthorization = defaultSessionAuthorization(platform)

/**
 * The authorization a START_SESSION_REQUESTED{authorization?} asks for in this snapshot, or null when the
 * request is malformed for it: iOS naming any (Android) authorization, or recording mode
 * (ANDROID_MEDIA_PROJECTION) under Selective Apps. Full-display frames cannot honour an allowlist, so
 * MediaProjection is never a shortcut around the user's Selective Apps choice.
 */
fun requestedAuthorization(snapshot: ProtectionSnapshot, requested: SessionAuthorization?): SessionAuthorization? {
    if (snapshot.platform == Platform.IOS) return if (requested == null) defaultSessionAuthorization(Platform.IOS) else null
    if (requested != null && requested !in ANDROID_SESSION_AUTHORIZATIONS) return null
    val authorization = requested ?: defaultSessionAuthorization(Platform.ANDROID)
    return if (authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION && snapshot.selectiveApps) null else authorization
}

/**
 * Which OS authorization an OS grant must carry right now. Null outside Global A: no other mode may
 * ever ask the OS for capture. While a session is live it is the one requested (awaiting_os_consent)
 * or granted; otherwise the default that a plain user start would request.
 */
fun expectedAuthorization(snapshot: ProtectionSnapshot): SessionAuthorization? =
    if (snapshot.mode == PrivacyMode.GLOBAL_PROTECTION) snapshot.session.authorization ?: defaultSessionAuthorization(snapshot.platform) else null

/**
 * Why the always-on reading companion may NOT start an accessibility session by itself right now, or null
 * when it may. First match wins; the disclosure is checked LAST, so
 * DISCLOSURE_OUTDATED means "every other condition holds" — the one case that asks for re-consent
 * (SHOW_RECONSENT_PROMPT). Also what a UI shows as "why is protection off". Screen state is not a
 * condition: the gates keep analysis off while locked.
 */
enum class AutoStartBlocker(val wire: String) {
    NOT_ANDROID("not_android"),
    MODE_NOT_GLOBAL("mode_not_global"),
    ALWAYS_ON_DISABLED("always_on_disabled"),
    CAPABILITY_UNSUPPORTED("capability_unsupported"),
    SESSION_LIVE("session_live"),
    USER_PAUSED("user_paused"),
    USER_STOPPED("user_stopped"),
    DISCLOSURE_MISSING("disclosure_missing"),
    DISCLOSURE_OUTDATED("disclosure_outdated"),
}

fun autoStartBlocker(snapshot: ProtectionSnapshot): AutoStartBlocker? = when {
    snapshot.platform != Platform.ANDROID -> AutoStartBlocker.NOT_ANDROID
    snapshot.mode != PrivacyMode.GLOBAL_PROTECTION -> AutoStartBlocker.MODE_NOT_GLOBAL
    !snapshot.settings.alwaysOn -> AutoStartBlocker.ALWAYS_ON_DISABLED
    snapshot.globalCapability == GlobalCaptureCapability.UNSUPPORTED -> AutoStartBlocker.CAPABILITY_UNSUPPORTED
    isLiveState(snapshot.session.state) -> AutoStartBlocker.SESSION_LIVE
    // A user Pause or Stop is never overridden by a restart or a service reconnect.
    snapshot.lastUserAction == UserProtectionAction.PAUSE -> AutoStartBlocker.USER_PAUSED
    snapshot.lastUserAction == UserProtectionAction.STOP -> AutoStartBlocker.USER_STOPPED
    snapshot.disclosureAcceptedVersion == null -> AutoStartBlocker.DISCLOSURE_MISSING
    !hasCurrentDisclosure(snapshot) -> AutoStartBlocker.DISCLOSURE_OUTDATED
    else -> null
}

/**
 * Derived permissions. Every automatic read/OCR/analysis and every automatic alert must be
 * re-checked against these immediately before it happens; manual per-item analysis is
 * always allowed. Gates never read the epoch.
 */
fun protectionGates(snapshot: ProtectionSnapshot): ProtectionGates {
    val isGlobal = snapshot.mode == PrivacyMode.GLOBAL_PROTECTION
    val isRecording = isGlobal && isRecordingState(snapshot.session.state)
    val canAutoAnalyze = isGlobal &&
        hasCurrentDisclosure(snapshot) &&
        snapshot.globalCapability != GlobalCaptureCapability.UNSUPPORTED &&
        snapshot.session.state == CaptureSessionState.ACTIVE &&
        snapshot.settings.autoScan &&
        snapshot.screen.interactive &&
        !snapshot.screen.locked
    return ProtectionGates(
        isRecording = isRecording,
        canAutoAnalyze = canAutoAnalyze,
        canAutoAlert = canAutoAnalyze && snapshot.settings.automaticAlerts,
        canManualAnalyze = true,
    )
}

/**
 * First-run snapshot: no mode preselected, no disclosure, no session — nothing may be captured.
 *
 * Boot sequence: [restoreProtectionSnapshot] (this snapshot with the persisted fields laid
 * over it), then reduce APP_LAUNCHED{reason, accessibilityService?} before any other event. Session
 * state, epoch, screen and capability are process-local and never persisted.
 */
fun initialProtectionSnapshot(platform: Platform, globalCapability: GlobalCaptureCapability): ProtectionSnapshot =
    ProtectionSnapshot(
        platform = platform,
        mode = PrivacyMode.UNSELECTED,
        disclosureAcceptedVersion = null,
        globalCapability = globalCapability,
        selectiveApps = false,
        lastUserAction = null,
        session = ProtectionSession(
            state = if (globalCapability == GlobalCaptureCapability.UNSUPPORTED) CaptureSessionState.UNSUPPORTED else CaptureSessionState.INACTIVE,
            captureSessionId = null,
            authorization = null,
            pausedBy = null,
            epoch = 0,
        ),
        screen = ScreenState(interactive = true, locked = false),
        settings = ProtectionSettings(autoScan = true, automaticAlerts = true, alertThreshold = DEFAULT_ALERT_THRESHOLD, alwaysOn = false),
    )

/** The fields PERSIST_SETTINGS stores (contracts PersistedProtectionState); nothing session-related. */
fun persistedProtectionState(snapshot: ProtectionSnapshot): PersistedProtectionState = PersistedProtectionState(
    mode = snapshot.mode,
    disclosureAcceptedVersion = snapshot.disclosureAcceptedVersion,
    selectiveApps = snapshot.selectiveApps,
    lastUserAction = snapshot.lastUserAction,
    settings = snapshot.settings,
)

/**
 * Boot overlay: the first-run snapshot with the persisted fields of a previous process laid
 * over it. Session, epoch, screen and capability always start fresh. The result is not sanitized: the
 * platform MUST reduce APP_LAUNCHED on it before anything else, which drops impossible restored values
 * (e.g. Selective Apps or always-on outside Android Global A).
 */
fun restoreProtectionSnapshot(
    platform: Platform,
    globalCapability: GlobalCaptureCapability,
    persisted: PersistedProtectionState,
): ProtectionSnapshot = initialProtectionSnapshot(platform, globalCapability).copy(
    mode = persisted.mode,
    disclosureAcceptedVersion = persisted.disclosureAcceptedVersion,
    selectiveApps = persisted.selectiveApps,
    lastUserAction = persisted.lastUserAction,
    settings = persisted.settings,
)

package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.PausedBy
import com.cognitivefirewall.android.core.contracts.PersistedProtectionState
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionSettings
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.ScreenState
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.UserProtectionAction
import com.cognitivefirewall.android.core.session.restoreProtectionSnapshot

/*
 * Ports between the pure ProtectionController and the Android platform. Every implementation in
 * platform/ is thin; every decision lives in the controller (JVM-tested with fakes) or in core/.
 */

/**
 * The opaque result of a MediaProjection consent dialog (resultCode + Intent on Android). It is used
 * exactly once, by the capture service, for the session it was granted for, and never cached.
 */
interface ProjectionGrant

/** MediaProjection capture (ProtectionCaptureService). */
interface CapturePort {
    /**
     * Start the mediaProjection foreground service for a consent the user JUST granted. Called only by
     * the controller, only from the consent result of the pending request.
     */
    fun startProjection(sessionId: String, grant: ProjectionGrant)

    /** Idempotent. Release VirtualDisplay, ImageReader, MediaProjection and the FGS; abandon any setup. */
    fun stopAll()

    /** Drop every frame buffer the capture layer holds (it holds none between frames by design). */
    fun clearFrameBuffers()
}

/** Ongoing status + "Start Protection" CTA notifications. */
interface StatusNotifier {
    /** null => no live session: cancel the ongoing status notification. */
    fun renderStatus(model: StatusModel?)

    /** A visible CTA whose tap only OPENS the app; it never launches OS consent by itself. */
    fun showStartProtectionAction()

    /**
     * The same CTA after reboot / process death (the accessibility service reconnected with no live
     * session): "Tap to resume protection". Opens the app only; the user taps Start there.
     */
    fun showResumeProtectionAction()

    /**
     * SHOW_RECONSENT_PROMPT: ONE notification (fixed id, replaced rather than stacked) saying the
     * disclosure changed; its tap opens the app, which shows the new disclosure before anything can start.
     * Emitted only when the accessibility service reports itself and the accepted disclosure is outdated.
     */
    fun showReconsentPrompt()

    /** The new disclosure was accepted: remove the re-consent notification. */
    fun cancelReconsentPrompt() = Unit

    fun cancelStartProtectionAction()
}

/**
 * Implemented by the visible, resumed Activity only (attached in onResume, detached in onPause). The
 * implementation refuses (returns false) unless it is executing inside a user tap.
 */
interface ConsentUi {
    /** Launch MediaProjectionManager.createScreenCaptureIntent() via the ActivityResult API. */
    fun launchMediaProjectionConsent(): Boolean

    /** Open the system Accessibility settings so the user can enable our service. */
    fun openAccessibilitySettings(): Boolean
}

/** Whether our AccessibilityService is currently bound and connected. */
fun interface AccessibilityConnection {
    fun isServiceConnected(): Boolean
}

/** Current display state (PowerManager.isInteractive, KeyguardManager.isKeyguardLocked). */
fun interface ScreenProbe {
    fun current(): ScreenState
}

/** Global A capability for this device. Android never reports SUPPORTED without real-device evidence. */
fun interface CapabilityProbe {
    fun detect(): GlobalCaptureCapability
}

/** Opaque ids (SecureRandom base64url) for capture sessions. */
fun interface SessionIdSource {
    fun newSessionId(): String
}

/**
 * Fields stored across launches (PERSIST_SETTINGS): exactly the contract
 * PersistedProtectionState (mode, disclosure, selectiveApps, lastUserAction, settings incl. alwaysOn). Never
 * the session, epoch, screen or capability.
 */
data class PersistedProtection(
    val mode: PrivacyMode,
    val disclosureAcceptedVersion: String?,
    val selectiveApps: Boolean,
    val settings: ProtectionSettings,
    /** The user's last explicit Start / Pause / Stop; null = none yet. */
    val lastUserAction: UserProtectionAction? = null,
) {
    fun toState(): PersistedProtectionState = PersistedProtectionState(mode, disclosureAcceptedVersion, selectiveApps, lastUserAction, settings)

    /**
     * Boot overlay (`restoreProtectionSnapshot`): only these fields; session, epoch,
     * screen and capability stay those of [initial] (the first-run snapshot). APP_LAUNCHED must follow.
     */
    fun applyTo(initial: ProtectionSnapshot): ProtectionSnapshot =
        restoreProtectionSnapshot(initial.platform, initial.globalCapability, toState())

    companion object {
        fun of(s: ProtectionSnapshot): PersistedProtection =
            PersistedProtection(s.mode, s.disclosureAcceptedVersion, s.selectiveApps, s.settings, s.lastUserAction)
    }
}

interface ProtectionStore {
    /** null on first run (or unreadable store: fail closed to the first-run snapshot). */
    suspend fun load(): PersistedProtection?

    suspend fun save(value: PersistedProtection)
}

/**
 * What the ongoing notification shows: recording and analysis status, separately and exactly.
 *
 * [analysisAllowed] is `gates.canAutoAnalyze`; [engineAvailable] is whether automatic analysis can run at all
 * (the ScanCoordinator has a usable engine; none in this build). The UI may say "Analysis: on" only when
 * BOTH hold ([analyzing]). Only screen recording mode posts it as a notification (none for the reading companion).
 */
data class StatusModel(
    val state: CaptureSessionState,
    val authorization: SessionAuthorization?,
    val recording: Boolean,
    val analysisAllowed: Boolean,
    val engineAvailable: Boolean,
    val pausedBy: PausedBy?,
) {
    /** Automatic analysis really runs right now. */
    val analyzing: Boolean get() = analysisAllowed && engineAvailable
    val canPause: Boolean get() = state == CaptureSessionState.ACTIVE
    val canResume: Boolean get() = state == CaptureSessionState.PAUSED

    /** Which analysis line the ongoing notification shows. */
    val analysisLine: AnalysisLine
        get() = when {
            analyzing -> AnalysisLine.ON
            analysisAllowed -> AnalysisLine.NOT_IN_THIS_BUILD
            else -> AnalysisLine.PAUSED
        }

    enum class AnalysisLine { ON, NOT_IN_THIS_BUILD, PAUSED }
}

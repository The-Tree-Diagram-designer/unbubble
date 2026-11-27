package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.core.contracts.AccessibilityServiceReport
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.DEFAULT_ALERT_THRESHOLD
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.LaunchReason
import com.cognitivefirewall.android.core.contracts.OsSessionEndCause
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.ProtectionTransition
import com.cognitivefirewall.android.core.contracts.RejectionReason
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.StartTrigger
import com.cognitivefirewall.android.core.contracts.WakeIntent
import com.cognitivefirewall.android.core.contracts.WakeResult
import com.cognitivefirewall.android.core.contracts.WakeSource
import com.cognitivefirewall.android.core.pipeline.ScanPipeline
import com.cognitivefirewall.android.core.session.AutoStartBlocker
import com.cognitivefirewall.android.core.session.autoStartBlocker
import com.cognitivefirewall.android.core.session.hasCurrentDisclosure
import com.cognitivefirewall.android.core.session.holdsOsCapture
import com.cognitivefirewall.android.core.session.initialProtectionSnapshot
import com.cognitivefirewall.android.core.session.isLiveState
import com.cognitivefirewall.android.core.session.protectionGates
import com.cognitivefirewall.android.core.session.reduceProtection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the UI observes. Recording and analysis are separate indicators. */
data class ProtectionUiState(
    val booted: Boolean,
    val snapshot: ProtectionSnapshot,
    val gates: ProtectionGates,
    /** The OS consent flow currently awaited (dialog open / accessibility settings), if any. */
    val pendingConsent: SessionAuthorization?,
    /** A "Start Protection" CTA notification is posted (wake found no live session). */
    val startActionPosted: Boolean,
    /** Reason the last processed event was rejected, for diagnostics; null when it was accepted. */
    val lastRejection: RejectionReason?,
    val lastWakeResult: WakeResult?,
)

sealed interface DispatchOutcome {
    data class Applied(val transition: ProtectionTransition) : DispatchOutcome

    /** Queued behind the current step (re-entrant call) or until boot completes. */
    data object Deferred : DispatchOutcome

    /** The event may only come from a dedicated platform path (consent results, OS callbacks, boot). */
    data class Refused(val why: String) : DispatchOutcome
}

enum class ConsentResultOutcome { IGNORED_STALE, DENIED, STARTING, FAILED }

/**
 * Application-scoped holder of the protection state machine. Every event goes
 * through [reduceProtection]; the resulting effects are applied to the platform in canonical order:
 *
 * - STOP_OS_CAPTURE → stop VirtualDisplay/projection/FGS (and the pipeline's stop latch).
 * - SUSPEND/CLEAR/INVALIDATE/DISCARD/RESUME → ScanPipeline (CLEAR also drains capture buffers).
 * - REQUEST_OS_CONSENT → only ever reaches the OS consent UI through the visible Activity's [ConsentUi],
 *   which refuses outside a user tap. Without one the request fails closed (OS_CONSENT_DENIED).
 * - SHOW_START_PROTECTION_ACTION → a CTA notification that only opens the app (never consent).
 * - SHOW_RECONSENT_PROMPT → [StatusNotifier.showReconsentPrompt] (one fixed-id notification that opens the app;
 *   cancelled once the new disclosure is accepted).
 * - UPDATE_INDICATORS → ongoing notification + UI state.
 * - PERSIST_SETTINGS → [ProtectionStore] (exactly PersistedProtectionState: mode, disclosure, selectiveApps,
 *   lastUserAction, settings incl. alwaysOn; never the session).
 *
 * Always-on: the AccessibilityService callbacks report ACCESSIBILITY_SERVICE_AVAILABLE (fresh id per
 * connect; folded into APP_LAUNCHED{accessibilityService} when it arrives before boot) and ACCESSIBILITY_SERVICE_LOST.
 * The reducer alone decides whether that auto-starts the reading companion (never over a user Pause/Stop, never
 * for MediaProjection). Accessibility sessions have no ongoing notification (the platform notifier enforces it).
 *
 * Threading: one lock serializes all steps; a re-entrant dispatch from inside an effect (e.g. a
 * synchronous OS callback) is queued and processed after the current step. The snapshot is published
 * BEFORE effects run, so anything that re-checks the gates during teardown already sees the narrowed state.
 */
class ProtectionController(
    private val store: ProtectionStore,
    private val pipeline: ScanPipeline,
    private val capture: CapturePort,
    private val notifier: StatusNotifier,
    private val accessibility: AccessibilityConnection,
    private val screen: ScreenProbe,
    private val capability: CapabilityProbe,
    private val ids: SessionIdSource,
    private val scope: CoroutineScope,
    /** Monotonic milliseconds (SystemClock.elapsedRealtime semantics); only ages a pending consent request. */
    private val monoNowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class PendingConsent(val id: String, val authorization: SessionAuthorization, val requestedAtMs: Long) {
        var setupStarted: Boolean = false

        /** The consent Activity was left (paused) after the request was made. */
        var uiLeft: Boolean = false
    }

    private val lock = Any()
    private val queue = ArrayDeque<ProtectionEvent>()
    private val preBoot = ArrayList<ProtectionEvent>()
    private var draining = false
    private var booted = false
    private var pendingConsent: PendingConsent? = null
    private var consentUi: ConsentUi? = null
    private var renderedStatus: StatusModel? = null

    /** The next SHOW_START_PROTECTION_ACTION is the post-reboot / process-death "Tap to resume" variant. */
    private var resumeCtaPending = false
    private var statusRendered = false

    /**
     * A service connect seen BEFORE boot reduced APP_LAUNCHED: folded into APP_LAUNCHED as
     * `accessibilityService` instead of being sent first (APP_LAUNCHED ends every session).
     */
    private var preBootServiceReport: AccessibilityServiceReport? = null

    /** The one re-consent notification is posted (cancelled once the new disclosure is accepted). */
    private var reconsentPosted = false

    private val persistRequests = MutableStateFlow<PersistedProtection?>(null)

    private val initial = initialProtectionSnapshot(Platform.ANDROID, GlobalCaptureCapability.EXPERIMENTAL)
    private val _state = MutableStateFlow(
        ProtectionUiState(
            booted = false,
            snapshot = initial,
            gates = protectionGates(initial),
            pendingConsent = null,
            startActionPosted = false,
            lastRejection = null,
            lastWakeResult = null,
        ),
    )
    val state: StateFlow<ProtectionUiState> = _state.asStateFlow()

    /** Platform effect failures (counted, never rethrown: teardown must always continue). */
    @Volatile
    var platformErrors: Int = 0
        private set

    init {
        scope.launch {
            persistRequests.filterNotNull().collect { value ->
                try {
                    store.save(value)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    platformErrors++
                }
            }
        }
    }

    val snapshot: ProtectionSnapshot get() = _state.value.snapshot

    /** Gates of the CURRENT snapshot. Re-check immediately before every automatic read/OCR/send/alert. */
    fun gates(): ProtectionGates = _state.value.gates

    // ---------------------------------------------------------------------------------------------
    // Boot
    // ---------------------------------------------------------------------------------------------

    /**
     * Boot sequence: initial snapshot with the detected capability, overlay the
     * persisted fields, reduce APP_LAUNCHED (no session survives a process start, nothing restarts),
     * then CAPABILITY_REPORTED and the real screen state. Events received earlier are replayed after.
     */
    suspend fun boot(reason: LaunchReason = LaunchReason.COLD_START) {
        val persisted = try {
            store.load()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            platformErrors++
            null // unreadable store: fail closed to the first-run snapshot (no mode selected)
        }
        val detected = honestCapability(safely(GlobalCaptureCapability.UNSUPPORTED) { capability.detect() })
        val first = initialProtectionSnapshot(Platform.ANDROID, detected)
        val restored = persisted?.let { sanitize(it).applyTo(first) } ?: first
        synchronized(lock) {
            if (booted) return
            _state.update { it.copy(snapshot = restored, gates = protectionGates(restored)) }
            booted = true
            // APP_LAUNCHED before any other event, folding a service connect seen before boot. An always-on
            // auto-start then follows the real screen state reported next (it records without analyzing while locked).
            val report = preBootServiceReport?.takeIf { safely(false) { accessibility.isServiceConnected() } }
            preBootServiceReport = null
            process(ProtectionEvent.AppLaunched(reason, report))
            process(ProtectionEvent.CapabilityReported(detected))
            process(safely(null) { screen.current() }?.let { ProtectionEvent.ScreenChanged(it.interactive, it.locked) } ?: SCREEN_UNKNOWN)
            if (report != null) offerResumeIfBlocked()
            val replay = preBoot.toList()
            preBoot.clear()
            replay.forEach { process(it) }
            resumeCtaPending = false // a replayed resume request that was refused must not leak into a later CTA
            _state.update { it.copy(booted = true) }
        }
    }

    /**
     * After a service report that did not auto-start: post "Tap to resume" when the reason is always-on off or a
     * user Pause (never over a user Stop, never outside Global A; the reducer refuses it without a current
     * disclosure or with a live session). Nothing starts from it.
     */
    private fun offerResumeIfBlocked() {
        if (isLiveState(snapshot.session.state)) return
        when (autoStartBlocker(snapshot)) {
            AutoStartBlocker.ALWAYS_ON_DISABLED, AutoStartBlocker.USER_PAUSED -> {
                resumeCtaPending = true
                process(ProtectionEvent.StartSessionRequested(StartTrigger.WAKE))
                if (!draining) resumeCtaPending = false
            }
            else -> Unit
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Event entry points
    // ---------------------------------------------------------------------------------------------

    /**
     * Events from UI, notification actions, receivers and wake sources. Consent-related and OS-session
     * events are refused here: they only arrive through the dedicated platform callbacks below, so no
     * receiver or wake path can ever forge an OS grant or open consent.
     */
    fun dispatch(event: ProtectionEvent): DispatchOutcome {
        val refusal = when (event) {
            is ProtectionEvent.StartSessionRequested ->
                if (event.trigger == StartTrigger.USER_ACTION) "use startFromUserTap()" else null
            is ProtectionEvent.AppLaunched, is ProtectionEvent.CapabilityReported -> "boot only"
            // Only the AccessibilityService callbacks may report the service (never a wake, UI event or timer).
            is ProtectionEvent.AccessibilityServiceAvailable, ProtectionEvent.AccessibilityServiceLost -> "accessibility service callbacks only"
            is ProtectionEvent.OsConsentGranted, ProtectionEvent.OsConsentDenied,
            ProtectionEvent.OsSessionInterrupted, is ProtectionEvent.OsSessionRestored, is ProtectionEvent.OsSessionEnded,
            -> "platform callbacks only"
            else -> null
        }
        if (refusal != null) return DispatchOutcome.Refused(refusal)
        return outcomeOf(process(event))
    }

    /**
     * The in-app Start (after the pre-session disclosure's "Agree and Continue"). Call ONLY from the click
     * handler of the visible Activity: the consent UI is launched synchronously from inside this call (via
     * the attached [ConsentUi]). [authorization] null = the default (the accessibility reading companion);
     * ANDROID_MEDIA_PROJECTION = screen recording mode (rejected by the reducer under Selective Apps).
     */
    fun startFromUserTap(authorization: SessionAuthorization? = null): DispatchOutcome {
        // Screen recording mode only while the reading companion (accessibility service) is OFF: with the service on,
        // a reboot would auto-start the reading companion instead of the recording the user chose.
        if (authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION && safely(true) { accessibility.isServiceConnected() }) {
            return DispatchOutcome.Refused(RECORDING_NEEDS_SERVICE_OFF)
        }
        return outcomeOf(process(ProtectionEvent.StartSessionRequested(StartTrigger.USER_ACTION, authorization)))
    }

    /** The Activity's ActivityResult callback for createScreenCaptureIntent(). The grant is used once. */
    fun onMediaProjectionConsentResult(granted: Boolean, grant: ProjectionGrant?): ConsentResultOutcome = synchronized(lock) {
        val p = pendingConsent
        if (!booted || p == null || p.authorization != SessionAuthorization.ANDROID_MEDIA_PROJECTION || p.setupStarted ||
            snapshot.session.state != CaptureSessionState.AWAITING_OS_CONSENT
        ) {
            return ConsentResultOutcome.IGNORED_STALE // stale/unrequested: the grant is dropped, never used
        }
        if (!granted || grant == null) {
            pendingConsent = null
            process(ProtectionEvent.OsConsentDenied)
            return ConsentResultOutcome.DENIED
        }
        p.setupStarted = true
        val started = safely(false) {
            capture.startProjection(p.id, grant)
            true
        }
        if (!started) {
            pendingConsent = null
            process(ProtectionEvent.OsSessionEnded(OsSessionEndCause.OTHER))
            return ConsentResultOutcome.FAILED
        }
        ConsentResultOutcome.STARTING
    }

    /** The capture service asks before getMediaProjection(): is this setup still wanted? */
    fun isProjectionSetupWanted(sessionId: String): Boolean = synchronized(lock) { projectionWanted(sessionId) }

    /**
     * The service finished getMediaProjection + registerCallback + createVirtualDisplay. Only now is
     * OS_CONSENT_GRANTED emitted. Returns false if the service must tear down.
     */
    fun onProjectionStarted(sessionId: String): Boolean = synchronized(lock) {
        if (!projectionWanted(sessionId)) return false
        process(ProtectionEvent.OsConsentGranted(sessionId, SessionAuthorization.ANDROID_MEDIA_PROJECTION))
        val s = snapshot.session
        s.state == CaptureSessionState.ACTIVE && s.captureSessionId == sessionId
    }

    /** Setup failed after consent (startForeground/getMediaProjection/createVirtualDisplay threw). */
    fun onProjectionSetupFailed(sessionId: String) {
        synchronized(lock) {
            if (pendingConsent?.id == sessionId) {
                pendingConsent = null
                process(ProtectionEvent.OsSessionEnded(OsSessionEndCause.OTHER))
            }
        }
    }

    /** MediaProjection.Callback.onStop (user chip, lock on Android 15 QPR1+, another projection, ...). */
    fun onProjectionStopped(sessionId: String, cause: OsSessionEndCause) {
        synchronized(lock) {
            val s = snapshot.session
            if (s.captureSessionId == sessionId && s.authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION) {
                process(ProtectionEvent.OsSessionEnded(cause))
            } else if (pendingConsent?.id == sessionId) {
                pendingConsent = null
                process(ProtectionEvent.OsSessionEnded(cause))
            }
        }
    }

    /**
     * API 34+ onCapturedContentVisibilityChanged, mapped conservatively: hidden →
     * automation pause; visible → only a WAKE prepare, which can lift an automation pause, never a user pause.
     */
    fun onCapturedContentVisibilityChanged(sessionId: String, visible: Boolean) {
        synchronized(lock) {
            if (snapshot.session.captureSessionId != sessionId) return
            process(
                if (visible) {
                    ProtectionEvent.WakeTrigger(WakeSource.ANDROID_FOREGROUND_APP, WakeIntent.PREPARE)
                } else {
                    ProtectionEvent.PauseRequested(ActionSource.SYSTEM)
                },
            )
        }
    }

    /**
     * AccessibilityService.onServiceConnected (also after a reboot or process start), with a fresh, random,
     * platform-minted session id each time (event-reporting obligation).
     *
     * - A pending reading-companion Start (the user just enabled the service from our flow) is completed with
     *   OS_CONSENT_GRANTED for that request.
     * - Otherwise ACCESSIBILITY_SERVICE_AVAILABLE{id}: the always-on reading companion starts directly in
     *   `active` ONLY when autoStartBlocker is null (Global A, always-on, current disclosure, last user action not
     *   Pause/Stop); an outdated disclosure posts the one re-consent notification; anything else is a no-op. When
     *   always-on is off or the user had paused, "Tap to resume protection" is posted (opens the app only).
     * - Before boot the connect is remembered and folded into APP_LAUNCHED{accessibilityService}.
     */
    fun onAccessibilityServiceConnected() {
        synchronized(lock) {
            if (!booted) {
                preBootServiceReport = AccessibilityServiceReport(ids.newSessionId())
                return
            }
            val stale = pendingConsent
            if (stale != null && stale.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY &&
                !PendingConsentAge.fresh(stale.requestedAtMs, monoNowMs())
            ) {
                // Review fix: a Start the user tapped long ago (left Settings without enabling, never came
                // back) must not turn a much later enablement into a running session: deny it and fall
                // through to the "Tap to resume" CTA, so the user starts again from the app.
                pendingConsent = null
                process(ProtectionEvent.OsConsentDenied)
            }
            val p = pendingConsent
            if (p != null) {
                if (p.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY && snapshot.session.state == CaptureSessionState.AWAITING_OS_CONSENT) {
                    process(ProtectionEvent.OsConsentGranted(p.id, SessionAuthorization.ANDROID_ACCESSIBILITY))
                }
                return
            }
            process(ProtectionEvent.AccessibilityServiceAvailable(ids.newSessionId()))
            offerResumeIfBlocked()
        }
    }

    /**
     * AccessibilityService unbound/destroyed (the OS disabled our service, or it died): ACCESSIBILITY_SERVICE_LOST.
     * Fail closed: we cannot tell "disabled" from "unbound", so it is always reported lost. A pending pre-boot
     * connect is forgotten.
     */
    fun onAccessibilityServiceDisconnected() {
        synchronized(lock) {
            preBootServiceReport = null
            if (!booted) return
            val s = snapshot.session
            if (s.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY && isLiveState(s.state)) {
                process(ProtectionEvent.AccessibilityServiceLost)
            }
        }
    }

    /** The visible Activity resumed. Returning from Accessibility settings without enabling = denied. */
    fun attachConsentUi(ui: ConsentUi) {
        synchronized(lock) {
            consentUi = ui
            val p = pendingConsent ?: return
            if (p.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY && p.uiLeft &&
                snapshot.session.state == CaptureSessionState.AWAITING_OS_CONSENT &&
                !safely(false) { accessibility.isServiceConnected() }
            ) {
                pendingConsent = null
                process(ProtectionEvent.OsConsentDenied)
            }
        }
    }

    fun detachConsentUi(ui: ConsentUi) {
        synchronized(lock) {
            if (consentUi === ui) consentUi = null
            pendingConsent?.uiLeft = true
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------------------------------

    private fun projectionWanted(sessionId: String): Boolean {
        val p = pendingConsent ?: return false
        return p.id == sessionId && p.authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION && p.setupStarted &&
            snapshot.session.state == CaptureSessionState.AWAITING_OS_CONSENT
    }

    private fun outcomeOf(t: ProtectionTransition?): DispatchOutcome = if (t == null) DispatchOutcome.Deferred else DispatchOutcome.Applied(t)

    /** Serialized, re-entrancy-safe processing. Returns the transition of [event] if processed now. */
    private fun process(event: ProtectionEvent): ProtectionTransition? = synchronized(lock) {
        if (!booted) {
            preBoot += event
            return null
        }
        queue.addLast(event)
        if (draining) return null
        draining = true
        var first: ProtectionTransition? = null
        try {
            while (queue.isNotEmpty()) {
                val t = step(queue.removeFirst())
                if (first == null) first = t
            }
        } finally {
            draining = false
        }
        first
    }

    private fun step(event: ProtectionEvent): ProtectionTransition {
        val t = reduceProtection(snapshot, event)
        val next = t.snapshot
        // Leaving awaiting_os_consent abandons any open consent flow: a late result is then stale.
        if (next.session.state != CaptureSessionState.AWAITING_OS_CONSENT) pendingConsent = null
        _state.update {
            it.copy(
                snapshot = next,
                gates = protectionGates(next),
                pendingConsent = pendingConsent?.authorization,
                lastRejection = t.rejected,
                lastWakeResult = if (event is ProtectionEvent.WakeTrigger) t.wakeResult else it.lastWakeResult,
            )
        }
        for (effect in t.effects) applyEffect(effect, t)
        if (reconsentPosted && (hasCurrentDisclosure(next) || next.mode != PrivacyMode.GLOBAL_PROTECTION)) {
            reconsentPosted = false
            safely { notifier.cancelReconsentPrompt() }
        }
        if (_state.value.startActionPosted && (isLiveState(next.session.state) || next.mode != PrivacyMode.GLOBAL_PROTECTION)) {
            safely { notifier.cancelStartProtectionAction() }
            _state.update { it.copy(startActionPosted = false) }
        }
        syncStatus()
        _state.update { it.copy(pendingConsent = pendingConsent?.authorization) }
        return t
    }

    private fun applyEffect(effect: ProtectionEffect, t: ProtectionTransition) {
        when (effect) {
            ProtectionEffect.StopOsCapture -> {
                safely { capture.stopAll() }
                safely { pipeline.applyEffect(effect) }
                // A rejected step stops capture we cannot tell apart from ours: report the tracked
                // session ended so UI and OS state match (fail closed).
                if (t.rejected != null && holdsOsCapture(t.snapshot.session.state)) {
                    queue.addLast(ProtectionEvent.OsSessionEnded(OsSessionEndCause.OTHER))
                }
            }
            ProtectionEffect.ClearFrameBuffers -> {
                safely { capture.clearFrameBuffers() }
                safely { pipeline.applyEffect(effect) }
            }
            ProtectionEffect.SuspendAnalysis, is ProtectionEffect.InvalidatePending,
            ProtectionEffect.DiscardQueuedContent, ProtectionEffect.ResumeAnalysis,
            -> safely { pipeline.applyEffect(effect) }
            is ProtectionEffect.RequestOsConsent -> requestConsent(effect.authorization)
            ProtectionEffect.ShowStartProtectionAction -> {
                val resume = resumeCtaPending
                resumeCtaPending = false
                safely { if (resume) notifier.showResumeProtectionAction() else notifier.showStartProtectionAction() }
                _state.update { it.copy(startActionPosted = true) }
            }
            ProtectionEffect.ShowReconsentPrompt -> {
                safely { notifier.showReconsentPrompt() }
                reconsentPosted = true
            }
            is ProtectionEffect.UpdateIndicators -> syncStatus()
            ProtectionEffect.PersistSettings -> persistRequests.value = PersistedProtection.of(t.snapshot)
        }
    }

    /** REQUEST_OS_CONSENT. Only reachable from START_SESSION_REQUESTED{user_action} (reducer rule). */
    private fun requestConsent(authorization: SessionAuthorization) {
        val p = PendingConsent(ids.newSessionId(), authorization, monoNowMs())
        pendingConsent = p
        when (authorization) {
            SessionAuthorization.ANDROID_MEDIA_PROJECTION -> {
                val ui = consentUi
                if (ui == null || !safely(false) { ui.launchMediaProjectionConsent() }) failConsent()
            }
            SessionAuthorization.ANDROID_ACCESSIBILITY -> {
                if (safely(false) { accessibility.isServiceConnected() }) {
                    // The OS-level grant (service enabled by the user) exists; this user tap starts the session.
                    queue.addLast(ProtectionEvent.OsConsentGranted(p.id, authorization))
                } else {
                    val ui = consentUi
                    if (ui == null || !safely(false) { ui.openAccessibilitySettings() }) failConsent()
                }
            }
            // Never produced on Android; fail closed.
            SessionAuthorization.IOS_SCREEN_CAPTURE_KIT -> failConsent()
        }
    }

    private fun failConsent() {
        pendingConsent = null
        queue.addLast(ProtectionEvent.OsConsentDenied)
    }

    /** What the ongoing notification must show right now (null = no live session). */
    fun statusModel(): StatusModel? {
        val s = snapshot
        val g = gates()
        return if (isLiveState(s.session.state)) {
            val engine = safely(false) { pipeline.automaticAnalysisAvailable }
            StatusModel(s.session.state, s.session.authorization, g.isRecording, g.canAutoAnalyze, engine, s.session.pausedBy)
        } else {
            null
        }
    }

    private fun syncStatus() {
        val model = statusModel()
        if (statusRendered && model == renderedStatus) return
        renderedStatus = model
        statusRendered = true
        safely { notifier.renderStatus(model) }
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) {
            platformErrors++
        }
    }

    private inline fun <T> safely(fallback: T, block: () -> T): T = try {
        block()
    } catch (_: RuntimeException) {
        platformErrors++
        fallback
    }

    companion object {
        /** Refusal reason of a recording-mode Start while the accessibility service is on. */
        const val RECORDING_NEEDS_SERVICE_OFF: String = "recording mode only while the reading companion service is off"

        /** Unknown screen state: assume locked/off (fail closed) until a receiver reports otherwise. */
        private val SCREEN_UNKNOWN = ProtectionEvent.ScreenChanged(interactive = false, locked = true)

        /**
         * Global A on Android stays EXPERIMENTAL until real-device evidence exists; a probe can only
         * narrow (to UNSUPPORTED), never claim SUPPORTED.
         */
        fun honestCapability(detected: GlobalCaptureCapability): GlobalCaptureCapability =
            if (detected == GlobalCaptureCapability.SUPPORTED) GlobalCaptureCapability.EXPERIMENTAL else detected

        /** Persisted values are untrusted input: out-of-range values fall back to safe defaults. */
        fun sanitize(p: PersistedProtection): PersistedProtection = p.copy(
            disclosureAcceptedVersion = p.disclosureAcceptedVersion?.takeIf { it.isNotEmpty() },
            settings = if (p.settings.alertThreshold in 0..100) p.settings else p.settings.copy(alertThreshold = DEFAULT_ALERT_THRESHOLD),
        )
    }
}

/**
 * How long a reading-companion Start stays pending while the user enables the service in system Settings.
 * After that, a service connection is treated like any other (reboot, Settings): only the resume CTA.
 */
object PendingConsentAge {
    const val ACCESSIBILITY_WINDOW_MS: Long = 10 * 60 * 1000L

    /** A clock regression counts as stale (fail closed). */
    fun fresh(requestedAtMs: Long, nowMs: Long): Boolean = nowMs >= requestedAtMs && nowMs - requestedAtMs <= ACCESSIBILITY_WINDOW_MS
}

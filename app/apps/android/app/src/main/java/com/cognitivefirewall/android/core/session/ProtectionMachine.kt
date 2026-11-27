package com.cognitivefirewall.android.core.session

import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.PausedBy
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.ProtectionTransition
import com.cognitivefirewall.android.core.contracts.RejectionReason
import com.cognitivefirewall.android.core.contracts.ScreenState
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.StartTrigger
import com.cognitivefirewall.android.core.contracts.UserProtectionAction
import com.cognitivefirewall.android.core.contracts.WakeIntent
import com.cognitivefirewall.android.core.contracts.WakeResult
import com.cognitivefirewall.android.core.contracts.WakeSource

/*
 * Exact port of the TypeScript reference session reducer and transitions: post-step, canonical effect order,
 * epoch rule, event rules (first match wins) and the always-on reading companion. Conformance:
 * packages/contracts/vectors/protection-machine.v1.json, replayed from each vector's `initial` snapshot.
 *
 * Pure and deterministic: never mutates its input (all data is immutable), never reads clocks or
 * randomness, never touches android.*. Events are validated at trust boundaries, not here.
 */

/**
 * Result of the event-specific step, before the generic post-step (teardown, epoch, indicators,
 * persistence) is derived from the snapshot diff. `next.session.epoch` is still the input epoch.
 */
sealed interface EventOutcome {
    data class Rejected(val reason: RejectionReason, val stopCapture: Boolean) : EventOutcome

    data class Accepted(
        val next: ProtectionSnapshot,
        /** Only REQUEST_OS_CONSENT, SHOW_START_PROTECTION_ACTION or SHOW_RECONSENT_PROMPT. */
        val eventEffects: List<ProtectionEffect>,
        val wakeResult: WakeResult?,
    ) : EventOutcome
}

private fun accept(next: ProtectionSnapshot, eventEffects: List<ProtectionEffect> = emptyList()): EventOutcome =
    EventOutcome.Accepted(next, eventEffects, null)

private fun wake(next: ProtectionSnapshot, wakeResult: WakeResult, eventEffects: List<ProtectionEffect> = emptyList()): EventOutcome =
    EventOutcome.Accepted(next, eventEffects, wakeResult)

private fun reject(reason: RejectionReason, stopCapture: Boolean = false): EventOutcome = EventOutcome.Rejected(reason, stopCapture)

private val SHOW_START: List<ProtectionEffect> = listOf(ProtectionEffect.ShowStartProtectionAction)
private val SHOW_RECONSENT: List<ProtectionEffect> = listOf(ProtectionEffect.ShowReconsentPrompt)

/** Clears every per-session field; the epoch is left to the post-step. */
private fun endSession(s: ProtectionSnapshot, state: CaptureSessionState): ProtectionSnapshot =
    s.copy(session = s.session.copy(state = state, captureSessionId = null, authorization = null, pausedBy = null))

private fun setSession(s: ProtectionSnapshot, state: CaptureSessionState, pausedBy: PausedBy?): ProtectionSnapshot =
    s.copy(session = s.session.copy(state = state, pausedBy = pausedBy))

/** Ends a live session as 'ended' (stop, OS end, scope or consent change); the user must start again. */
private fun endIfLive(s: ProtectionSnapshot): ProtectionSnapshot =
    if (isLiveState(s.session.state)) endSession(s, CaptureSessionState.ENDED) else s

/** Explicit user controls; automation sources (App Intents, system) never count as the user. */
private fun pauseOwner(source: ActionSource): PausedBy =
    if (source == ActionSource.USER_IN_APP || source == ActionSource.NOTIFICATION_ACTION) PausedBy.USER else PausedBy.AUTOMATION

/** A notification tap is a direct user gesture; foreground-app signals and App Intents are automation. */
private fun wakePauseOwner(source: WakeSource): PausedBy =
    if (source == WakeSource.NOTIFICATION_TAP) PausedBy.USER else PausedBy.AUTOMATION

/** Automation may only act on what the user can currently see (same rule for WAKE prepare and intent resume). */
private fun screenUsable(s: ProtectionSnapshot): Boolean = s.screen.interactive && !s.screen.locked

/** A user pause is never downgraded, so a later wake cannot override it. */
private fun strongerPause(current: PausedBy?, incoming: PausedBy): PausedBy =
    if (current == PausedBy.USER || incoming == PausedBy.USER) PausedBy.USER else PausedBy.AUTOMATION

private fun startRejection(s: ProtectionSnapshot): RejectionReason? = when (s.mode) {
    PrivacyMode.UNSELECTED -> RejectionReason.MODE_UNSELECTED
    PrivacyMode.PRIVATE_MANUAL -> RejectionReason.PRIVATE_MODE_NO_CAPTURE
    PrivacyMode.GLOBAL_PROTECTION -> globalPrerequisiteRejection(s)
}

private fun unsupportedOrInactive(s: ProtectionSnapshot): CaptureSessionState =
    if (s.globalCapability == GlobalCaptureCapability.UNSUPPORTED) CaptureSessionState.UNSUPPORTED else CaptureSessionState.INACTIVE

/** Wake `prepare`: may resume only an automation-paused live session; never opens OS consent. */
private fun prepareWake(s: ProtectionSnapshot): EventOutcome {
    if (!screenUsable(s)) return wake(s, WakeResult.IGNORED)
    if (s.mode != PrivacyMode.GLOBAL_PROTECTION) return wake(s, WakeResult.NOT_AUTHORIZED)
    if (s.globalCapability == GlobalCaptureCapability.UNSUPPORTED) return wake(s, WakeResult.UNSUPPORTED)
    if (!hasCurrentDisclosure(s)) return wake(s, WakeResult.NOT_AUTHORIZED)
    return when (s.session.state) {
        CaptureSessionState.ACTIVE -> wake(s, WakeResult.ALREADY_ACTIVE)
        CaptureSessionState.PAUSED ->
            if (s.session.pausedBy == PausedBy.AUTOMATION) {
                wake(setSession(s, CaptureSessionState.ACTIVE, null), WakeResult.RESUMED_LIVE_SESSION)
            } else {
                wake(s, WakeResult.IGNORED)
            }
        CaptureSessionState.INTERRUPTED -> wake(s, WakeResult.IGNORED)
        CaptureSessionState.AWAITING_OS_CONSENT -> wake(s, WakeResult.REQUIRES_USER_CONSENT)
        CaptureSessionState.INACTIVE, CaptureSessionState.ENDED -> wake(s, WakeResult.REQUIRES_USER_CONSENT, SHOW_START)
        CaptureSessionState.UNSUPPORTED -> wake(s, WakeResult.UNSUPPORTED)
    }
}

/**
 * Wake `pause` only narrows and is never rejected. Like PAUSE_REQUESTED it records who paused, so a
 * notification-tap pause is a user pause that no later wake or App Intent can lift.
 */
private fun pauseWake(s: ProtectionSnapshot, owner: PausedBy): EventOutcome {
    val state = s.session.state
    if (state != CaptureSessionState.ACTIVE && state != CaptureSessionState.PAUSED && state != CaptureSessionState.INTERRUPTED) {
        return wake(s, WakeResult.IGNORED)
    }
    // Like PAUSE_REQUESTED, a user (notification-tap) pause of a live session is remembered across restarts.
    val base = if (owner == PausedBy.USER) recordUserAction(s, UserProtectionAction.PAUSE) else s
    if (state == CaptureSessionState.ACTIVE) return wake(setSession(base, CaptureSessionState.PAUSED, owner), WakeResult.IGNORED)
    return wake(setSession(base, state, strongerPause(s.session.pausedBy, owner)), WakeResult.IGNORED)
}

/**
 * Selective Apps and always-on exist only in Android Global A; a restored store may not resurrect them
 * elsewhere (fail closed). The user's last explicit action is kept as stored.
 */
private fun sanitizeRestored(s: ProtectionSnapshot): ProtectionSnapshot {
    if (s.platform == Platform.ANDROID && s.mode == PrivacyMode.GLOBAL_PROTECTION) return s
    var out = s
    if (out.selectiveApps) out = out.copy(selectiveApps = false)
    if (out.settings.alwaysOn) out = out.copy(settings = out.settings.copy(alwaysOn = false))
    return out
}

/** Records the user's last explicit protection action. */
private fun recordUserAction(s: ProtectionSnapshot, action: UserProtectionAction): ProtectionSnapshot =
    if (s.lastUserAction == action) s else s.copy(lastUserAction = action)

/**
 * The OS reports our AccessibilityService enabled and bound. Starts an always-on
 * ANDROID_ACCESSIBILITY session directly in ACTIVE — never REQUEST_OS_CONSENT, never MediaProjection — iff
 * [autoStartBlocker] finds nothing; asks for re-consent when only the disclosure is outdated; otherwise
 * changes nothing (a user Pause/Stop, always-on off, Private B... all capture nothing). `lastUserAction` is
 * untouched: this is not a user action.
 */
private fun serviceAvailable(s: ProtectionSnapshot, captureSessionId: String): EventOutcome {
    val blocker = autoStartBlocker(s)
    if (blocker == null) {
        return accept(
            s.copy(
                session = s.session.copy(
                    state = CaptureSessionState.ACTIVE,
                    captureSessionId = captureSessionId,
                    authorization = SessionAuthorization.ANDROID_ACCESSIBILITY,
                    pausedBy = null,
                ),
            ),
        )
    }
    return if (blocker == AutoStartBlocker.DISCLOSURE_OUTDATED) accept(s, SHOW_RECONSENT) else accept(s)
}

/** Event-specific rules. Pure; never mutates `s`. */
fun applyProtectionEvent(s: ProtectionSnapshot, e: ProtectionEvent): EventOutcome {
    val state = s.session.state
    return when (e) {
        is ProtectionEvent.AppLaunched -> {
            // No live session survives a process start; OS consent is never requested here.
            val relaunched = endSession(sanitizeRestored(s), unsupportedOrInactive(s))
            // Always-on only from a clean start. A live session at APP_LAUNCHED is stale (sessions are
            // process-local, so a real platform never has one): it is torn down and nothing starts in this step.
            val report = e.accessibilityService
            if (report == null || isLiveState(state)) accept(relaunched) else serviceAvailable(relaunched, report.captureSessionId)
        }

        is ProtectionEvent.AccessibilityServiceAvailable -> serviceAvailable(s, e.captureSessionId)

        // Only a session backed by the accessibility service ends; recording mode is unaffected. Not a user action.
        ProtectionEvent.AccessibilityServiceLost ->
            accept(
                if (isLiveState(state) && s.session.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY) {
                    endSession(s, CaptureSessionState.ENDED)
                } else {
                    s
                },
            )

        is ProtectionEvent.AlwaysOnSet -> when {
            s.platform != Platform.ANDROID -> reject(RejectionReason.ALWAYS_ON_ANDROID_ONLY)
            s.mode == PrivacyMode.UNSELECTED -> reject(RejectionReason.MODE_UNSELECTED)
            s.mode == PrivacyMode.PRIVATE_MANUAL -> reject(RejectionReason.PRIVATE_MODE_NO_CAPTURE)
            // Only the auto-start rule reads it: toggling never starts or ends a session by itself.
            e.enabled == s.settings.alwaysOn -> accept(s)
            else -> accept(s.copy(settings = s.settings.copy(alwaysOn = e.enabled)))
        }

        is ProtectionEvent.CapabilityReported -> {
            val next = s.copy(globalCapability = e.globalCapability)
            when {
                e.globalCapability == GlobalCaptureCapability.UNSUPPORTED -> accept(endSession(next, CaptureSessionState.UNSUPPORTED))
                state == CaptureSessionState.UNSUPPORTED -> accept(endSession(next, CaptureSessionState.INACTIVE))
                else -> accept(next)
            }
        }

        is ProtectionEvent.DisclosureAccepted ->
            if (e.policyVersion != CONSENT_POLICY_VERSION) {
                reject(RejectionReason.DISCLOSURE_OUTDATED)
            } else {
                accept(s.copy(disclosureAcceptedVersion = e.policyVersion))
            }

        ProtectionEvent.DisclosureRevoked -> {
            val revoked = s.copy(disclosureAcceptedVersion = null, settings = s.settings.copy(alwaysOn = false))
            val reMode = if (s.mode == PrivacyMode.GLOBAL_PROTECTION) revoked.copy(mode = PrivacyMode.UNSELECTED, selectiveApps = false) else revoked
            accept(endIfLive(reMode))
        }

        is ProtectionEvent.ModeSelected -> {
            val mode = e.mode.privacyMode
            if (mode == s.mode) return accept(s)
            if (e.mode == SelectableMode.GLOBAL_PROTECTION) {
                val reason = globalPrerequisiteRejection(s)
                if (reason != null) return reject(reason)
            }
            // Defaults for Android Global A: Selective Apps and always-on (its disclosure was
            // accepted to get here). Every other mode/platform resets both. "All apps except sensitive" and
            // always-on off are explicit user choices made afterwards.
            val androidGlobal = e.mode == SelectableMode.GLOBAL_PROTECTION && s.platform == Platform.ANDROID
            accept(endIfLive(s.copy(mode = mode, selectiveApps = androidGlobal, settings = s.settings.copy(alwaysOn = androidGlobal))))
        }

        is ProtectionEvent.SelectiveAppsSet -> when {
            s.platform == Platform.IOS -> reject(RejectionReason.SELECTIVE_APPS_ANDROID_ONLY)
            s.mode == PrivacyMode.UNSELECTED -> reject(RejectionReason.MODE_UNSELECTED)
            s.mode == PrivacyMode.PRIVATE_MANUAL -> reject(RejectionReason.PRIVATE_MODE_NO_CAPTURE)
            e.enabled == s.selectiveApps -> accept(s)
            else -> accept(endIfLive(s.copy(selectiveApps = e.enabled)))
        }

        is ProtectionEvent.StartSessionRequested -> {
            val reason = startRejection(s)
            // iOS naming an Android authorization, or recording mode under Selective Apps.
            val authorization = requestedAuthorization(s, e.authorization)
            when {
                reason != null -> reject(reason)
                isLiveState(state) -> reject(RejectionReason.INVALID_TRANSITION)
                authorization == null -> reject(RejectionReason.INVALID_TRANSITION)
                e.trigger == StartTrigger.WAKE -> accept(s, SHOW_START)
                else -> {
                    // The requested authorization is remembered so that only a grant for exactly it can be adopted.
                    // A user start is the only thing (besides a user resume) that clears a recorded Pause/Stop.
                    val awaiting = endSession(recordUserAction(s, UserProtectionAction.START), CaptureSessionState.AWAITING_OS_CONSENT)
                    accept(
                        awaiting.copy(session = awaiting.session.copy(authorization = authorization)),
                        listOf(ProtectionEffect.RequestOsConsent(authorization)),
                    )
                }
            }
        }

        // Any grant we did not ask for (or for another authorization than requested) is stopped, never adopted.
        is ProtectionEvent.OsConsentGranted ->
            if (state != CaptureSessionState.AWAITING_OS_CONSENT || e.authorization != s.session.authorization) {
                reject(RejectionReason.INVALID_TRANSITION, stopCapture = true)
            } else {
                accept(
                    s.copy(
                        session = s.session.copy(
                            state = CaptureSessionState.ACTIVE,
                            captureSessionId = e.captureSessionId,
                            authorization = e.authorization,
                            pausedBy = null,
                        ),
                    ),
                )
            }

        ProtectionEvent.OsConsentDenied ->
            if (state == CaptureSessionState.AWAITING_OS_CONSENT) {
                accept(endSession(s, CaptureSessionState.INACTIVE))
            } else {
                reject(RejectionReason.INVALID_TRANSITION)
            }

        ProtectionEvent.OsSessionInterrupted -> when (state) {
            CaptureSessionState.ACTIVE, CaptureSessionState.PAUSED -> accept(setSession(s, CaptureSessionState.INTERRUPTED, s.session.pausedBy))
            CaptureSessionState.INTERRUPTED -> accept(s)
            CaptureSessionState.AWAITING_OS_CONSENT -> reject(RejectionReason.INVALID_TRANSITION)
            else -> reject(RejectionReason.NO_LIVE_SESSION)
        }

        is ProtectionEvent.OsSessionRestored -> {
            val sameId = e.captureSessionId == s.session.captureSessionId
            when (state) {
                // Conservative: comes back paused; only a later wake (automation pause) or the user resumes.
                CaptureSessionState.INTERRUPTED ->
                    if (sameId) {
                        accept(setSession(s, CaptureSessionState.PAUSED, strongerPause(s.session.pausedBy, PausedBy.AUTOMATION)))
                    } else {
                        reject(RejectionReason.SESSION_ID_MISMATCH, stopCapture = true)
                    }
                CaptureSessionState.ACTIVE, CaptureSessionState.PAUSED ->
                    if (sameId) accept(s) else reject(RejectionReason.SESSION_ID_MISMATCH, stopCapture = true)
                CaptureSessionState.AWAITING_OS_CONSENT -> reject(RejectionReason.INVALID_TRANSITION, stopCapture = true)
                else -> reject(RejectionReason.NO_LIVE_SESSION, stopCapture = true)
            }
        }

        is ProtectionEvent.OsSessionEnded -> accept(if (isLiveState(state)) endSession(s, CaptureSessionState.ENDED) else s)

        is ProtectionEvent.PauseRequested -> {
            val owner = pauseOwner(e.source)
            // A user pause is remembered across restarts; automation pauses are not.
            val base = if (owner == PausedBy.USER) recordUserAction(s, UserProtectionAction.PAUSE) else s
            when (state) {
                CaptureSessionState.ACTIVE -> accept(setSession(base, CaptureSessionState.PAUSED, owner))
                CaptureSessionState.PAUSED, CaptureSessionState.INTERRUPTED -> accept(setSession(base, state, strongerPause(s.session.pausedBy, owner)))
                CaptureSessionState.AWAITING_OS_CONSENT -> reject(RejectionReason.INVALID_TRANSITION)
                else -> reject(RejectionReason.NO_LIVE_SESSION)
            }
        }

        is ProtectionEvent.ResumeRequested -> {
            if (e.source == ActionSource.SYSTEM) return reject(RejectionReason.INVALID_TRANSITION)
            // A user resume counts as a user start; an App Intent resume is automation.
            val base = if (pauseOwner(e.source) == PausedBy.USER) recordUserAction(s, UserProtectionAction.START) else s
            when (state) {
                CaptureSessionState.ACTIVE -> accept(base)
                CaptureSessionState.PAUSED ->
                    // An App Intent is automation: same limits as WAKE prepare (automation pause, usable screen).
                    if (e.source == ActionSource.IOS_APP_INTENT && (s.session.pausedBy != PausedBy.AUTOMATION || !screenUsable(s))) {
                        reject(RejectionReason.INVALID_TRANSITION)
                    } else {
                        accept(setSession(base, CaptureSessionState.ACTIVE, null))
                    }
                CaptureSessionState.AWAITING_OS_CONSENT, CaptureSessionState.INTERRUPTED -> reject(RejectionReason.INVALID_TRANSITION)
                else -> reject(RejectionReason.NO_LIVE_SESSION)
            }
        }

        // A user Stop in Global A is remembered even with nothing live, so no later restart or service
        // reconnect can auto-start. Automation stops are not recorded.
        is ProtectionEvent.StopRequested ->
            accept(
                endIfLive(
                    if (pauseOwner(e.source) == PausedBy.USER && s.mode == PrivacyMode.GLOBAL_PROTECTION) {
                        recordUserAction(s, UserProtectionAction.STOP)
                    } else {
                        s
                    },
                ),
            )

        is ProtectionEvent.ScreenChanged -> accept(s.copy(screen = ScreenState(interactive = e.interactive, locked = e.locked)))

        is ProtectionEvent.WakeTrigger -> when (e.intent) {
            WakeIntent.PREPARE -> prepareWake(s)
            // 'pause' is not a wake: it can only narrow. 'open_setup' changes nothing; the USER taps Start.
            WakeIntent.PAUSE -> pauseWake(s, wakePauseOwner(e.source))
            WakeIntent.OPEN_SETUP -> wake(s, WakeResult.IGNORED)
        }

        is ProtectionEvent.AutoScanSet -> accept(s.copy(settings = s.settings.copy(autoScan = e.enabled)))

        is ProtectionEvent.AutomaticAlertsSet -> accept(s.copy(settings = s.settings.copy(automaticAlerts = e.enabled)))

        is ProtectionEvent.AlertThresholdSet -> accept(s.copy(settings = s.settings.copy(alertThreshold = e.value)))
    }
}

/**
 * Fields the platform stores across launches (contracts PersistedProtectionState). Session state, epoch,
 * screen and capability are never persisted.
 */
private fun persistedFieldsChanged(a: ProtectionSnapshot, b: ProtectionSnapshot): Boolean =
    a.mode != b.mode ||
        a.disclosureAcceptedVersion != b.disclosureAcceptedVersion ||
        a.selectiveApps != b.selectiveApps ||
        a.lastUserAction != b.lastUserAction ||
        a.settings.autoScan != b.settings.autoScan ||
        a.settings.automaticAlerts != b.settings.automaticAlerts ||
        a.settings.alertThreshold != b.settings.alertThreshold ||
        a.settings.alwaysOn != b.settings.alwaysOn

/**
 * The protection state machine. After the event-specific rule, a
 * generic post-step derives teardown, epoch, indicator and persistence effects from the
 * before/after diff, in [CANONICAL_EFFECT_ORDER], each at most once.
 *
 * Epoch rule: the epoch increments by exactly 1 iff INVALIDATE_PENDING is emitted, and
 * INVALIDATE_PENDING.epoch equals the returned snapshot's epoch. Rejections never move it.
 */
fun reduceProtection(snapshot: ProtectionSnapshot, event: ProtectionEvent): ProtectionTransition {
    val outcome = when (val o = applyProtectionEvent(snapshot, event)) {
        is EventOutcome.Rejected -> return ProtectionTransition(
            snapshot = snapshot,
            effects = if (o.stopCapture) listOf(ProtectionEffect.StopOsCapture) else emptyList(),
            wakeResult = null,
            rejected = o.reason,
        )
        is EventOutcome.Accepted -> o
    }

    val next = outcome.next
    val before = protectionGates(snapshot)
    val after = protectionGates(next)
    val launched = event is ProtectionEvent.AppLaunched
    val liveEnded = isLiveState(snapshot.session.state) && !isLiveState(next.session.state)
    val scopeChanged = snapshot.mode != next.mode ||
        snapshot.selectiveApps != next.selectiveApps ||
        snapshot.disclosureAcceptedVersion != next.disclosureAcceptedVersion
    val analysisLost = before.canAutoAnalyze && !after.canAutoAnalyze
    val analysisGained = !before.canAutoAnalyze && after.canAutoAnalyze

    val stopCapture = liveEnded && (holdsOsCapture(snapshot.session.state) || isTeardownEvent(event.eventType))
    // Recording continues while analysis is off (pause, lock, Auto Scan off), so frames captured then
    // carry the current epoch. Resuming therefore starts a fresh epoch: nothing captured while analysis
    // was not allowed can ever be analyzed afterwards.
    val invalidate = analysisLost || analysisGained || liveEnded || scopeChanged || launched
    val discard = liveEnded || scopeChanged || launched
    val indicators = launched || before.isRecording != after.isRecording || before.canAutoAnalyze != after.canAutoAnalyze
    val epoch = if (invalidate) snapshot.session.epoch + 1 else snapshot.session.epoch

    val effects = ArrayList<ProtectionEffect>(11)
    if (stopCapture) effects += ProtectionEffect.StopOsCapture
    if (analysisLost) effects += ProtectionEffect.SuspendAnalysis
    if (invalidate) {
        effects += ProtectionEffect.ClearFrameBuffers
        effects += ProtectionEffect.InvalidatePending(epoch)
    }
    if (discard) effects += ProtectionEffect.DiscardQueuedContent
    if (analysisGained) effects += ProtectionEffect.ResumeAnalysis
    effects += outcome.eventEffects
    if (indicators) effects += ProtectionEffect.UpdateIndicators(recording = after.isRecording, analyzing = after.canAutoAnalyze)
    if (persistedFieldsChanged(snapshot, next)) effects += ProtectionEffect.PersistSettings

    return ProtectionTransition(
        snapshot = if (epoch == next.session.epoch) next else next.copy(session = next.session.copy(epoch = epoch)),
        effects = effects.toList(),
        wakeResult = outcome.wakeResult,
        rejected = null,
    )
}

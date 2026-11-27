package com.cognitivefirewall.android.core.session

import com.cognitivefirewall.android.core.contracts.AccessibilityServiceReport
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.LaunchReason
import com.cognitivefirewall.android.core.contracts.OsSessionEndCause
import com.cognitivefirewall.android.core.contracts.PausedBy
import com.cognitivefirewall.android.core.contracts.PersistedProtectionState
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionEffectType
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionEventType
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.ProtectionSettings
import com.cognitivefirewall.android.core.contracts.ProtectionTransition
import com.cognitivefirewall.android.core.contracts.RejectionReason
import com.cognitivefirewall.android.core.contracts.SelectableMode
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.StartTrigger
import com.cognitivefirewall.android.core.contracts.UserProtectionAction
import com.cognitivefirewall.android.core.contracts.WakeIntent
import com.cognitivefirewall.android.core.contracts.WakeSource
import com.cognitivefirewall.android.core.contracts.sessionAuthorizationsFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic 32-bit PRNG (mulberry32, same algorithm as session/fuzz.test.ts). */
class Mulberry32(seed: Int) {
    private var a: Int = seed

    fun next(): Double {
        a += 0x6d2b79f5
        var t = a
        t = (t xor (t ushr 15)) * (t or 1)
        t = t xor (t + (t xor (t ushr 7)) * (t or 61))
        return ((t xor (t ushr 14)).toLong() and 0xffffffffL).toDouble() / 4294967296.0
    }

    fun <T> pick(items: List<T>): T = items[(next() * items.size).toInt()]

    fun chance(p: Double): Boolean = next() < p
}

/**
 * Kotlin port of the key invariants in packages/risk-core/src/session/fuzz.test.ts, over seeded
 * random event sequences (the sequences themselves differ from the TS run; the invariants do not).
 */
class ProtectionFuzzTest {
    private val sources = ActionSource.entries
    private val auths = SessionAuthorization.entries
    private val caps = GlobalCaptureCapability.entries
    private val ids = listOf("fake-fuzz-session-1", "fake-fuzz-session-2", "fake-fuzz-session-3")
    private val outdatedPolicyVersion = "consent-1999-01-01.v0"

    /** Weighted so sequences regularly reach active/paused/interrupted sessions (same weights as TS). */
    private val weights: List<Pair<ProtectionEventType, Int>> = listOf(
        ProtectionEventType.APP_LAUNCHED to 2,
        ProtectionEventType.ACCESSIBILITY_SERVICE_AVAILABLE to 3,
        ProtectionEventType.ACCESSIBILITY_SERVICE_LOST to 1,
        ProtectionEventType.ALWAYS_ON_SET to 1,
        ProtectionEventType.CAPABILITY_REPORTED to 1,
        ProtectionEventType.DISCLOSURE_ACCEPTED to 3,
        ProtectionEventType.DISCLOSURE_REVOKED to 1,
        ProtectionEventType.MODE_SELECTED to 3,
        ProtectionEventType.SELECTIVE_APPS_SET to 1,
        ProtectionEventType.START_SESSION_REQUESTED to 4,
        ProtectionEventType.OS_CONSENT_GRANTED to 4,
        ProtectionEventType.OS_CONSENT_DENIED to 1,
        ProtectionEventType.OS_SESSION_INTERRUPTED to 2,
        ProtectionEventType.OS_SESSION_RESTORED to 2,
        ProtectionEventType.OS_SESSION_ENDED to 1,
        ProtectionEventType.PAUSE_REQUESTED to 2,
        ProtectionEventType.RESUME_REQUESTED to 2,
        ProtectionEventType.STOP_REQUESTED to 1,
        ProtectionEventType.SCREEN_CHANGED to 2,
        ProtectionEventType.WAKE_TRIGGER to 4,
        ProtectionEventType.AUTO_SCAN_SET to 2,
        ProtectionEventType.AUTOMATIC_ALERTS_SET to 1,
        ProtectionEventType.ALERT_THRESHOLD_SET to 1,
    )
    private val totalWeight = weights.sumOf { it.second }

    private fun randomType(rng: Mulberry32): ProtectionEventType {
        var r = rng.next() * totalWeight
        for ((type, w) in weights) {
            r -= w
            if (r < 0) return type
        }
        return ProtectionEventType.APP_LAUNCHED
    }

    private fun randomEvent(rng: Mulberry32, s: ProtectionSnapshot): ProtectionEvent = when (randomType(rng)) {
        // Half the launches find the accessibility service already bound (always-on boot path).
        ProtectionEventType.APP_LAUNCHED ->
            if (rng.chance(0.5)) {
                ProtectionEvent.AppLaunched(rng.pick(LaunchReason.entries), AccessibilityServiceReport(rng.pick(ids)))
            } else {
                ProtectionEvent.AppLaunched(rng.pick(LaunchReason.entries))
            }
        ProtectionEventType.ACCESSIBILITY_SERVICE_AVAILABLE -> ProtectionEvent.AccessibilityServiceAvailable(rng.pick(ids))
        ProtectionEventType.ACCESSIBILITY_SERVICE_LOST -> ProtectionEvent.AccessibilityServiceLost
        ProtectionEventType.ALWAYS_ON_SET -> ProtectionEvent.AlwaysOnSet(rng.chance(0.5))
        ProtectionEventType.CAPABILITY_REPORTED -> ProtectionEvent.CapabilityReported(rng.pick(caps))
        ProtectionEventType.DISCLOSURE_ACCEPTED ->
            ProtectionEvent.DisclosureAccepted(if (rng.chance(0.8)) CONSENT_POLICY_VERSION else outdatedPolicyVersion)
        ProtectionEventType.DISCLOSURE_REVOKED -> ProtectionEvent.DisclosureRevoked
        ProtectionEventType.OS_CONSENT_DENIED -> ProtectionEvent.OsConsentDenied
        ProtectionEventType.OS_SESSION_INTERRUPTED -> ProtectionEvent.OsSessionInterrupted
        ProtectionEventType.MODE_SELECTED ->
            ProtectionEvent.ModeSelected(if (rng.chance(0.6)) SelectableMode.GLOBAL_PROTECTION else SelectableMode.PRIVATE_MANUAL)
        ProtectionEventType.SELECTIVE_APPS_SET -> ProtectionEvent.SelectiveAppsSet(rng.chance(0.5))
        ProtectionEventType.START_SESSION_REQUESTED -> ProtectionEvent.StartSessionRequested(
            if (rng.chance(0.75)) StartTrigger.USER_ACTION else StartTrigger.WAKE,
            // v2.5: the Android authorization may be named (AndroidSessionAuthorizationSchema subset only).
            when {
                rng.chance(0.5) -> null
                rng.chance(0.5) -> SessionAuthorization.ANDROID_ACCESSIBILITY
                else -> SessionAuthorization.ANDROID_MEDIA_PROJECTION
            },
        )
        ProtectionEventType.OS_CONSENT_GRANTED -> ProtectionEvent.OsConsentGranted(
            captureSessionId = rng.pick(ids),
            authorization = if (rng.chance(0.7)) expectedAuthorization(s) ?: rng.pick(auths) else rng.pick(auths),
        )
        ProtectionEventType.OS_SESSION_RESTORED -> {
            val current = s.session.captureSessionId
            ProtectionEvent.OsSessionRestored(if (rng.chance(0.7) && current != null) current else rng.pick(ids))
        }
        ProtectionEventType.OS_SESSION_ENDED -> ProtectionEvent.OsSessionEnded(rng.pick(OsSessionEndCause.entries))
        ProtectionEventType.PAUSE_REQUESTED -> ProtectionEvent.PauseRequested(rng.pick(sources))
        ProtectionEventType.RESUME_REQUESTED -> ProtectionEvent.ResumeRequested(rng.pick(sources))
        ProtectionEventType.STOP_REQUESTED -> ProtectionEvent.StopRequested(rng.pick(sources))
        ProtectionEventType.SCREEN_CHANGED -> ProtectionEvent.ScreenChanged(interactive = rng.chance(0.7), locked = rng.chance(0.3))
        ProtectionEventType.WAKE_TRIGGER -> ProtectionEvent.WakeTrigger(
            source = rng.pick(WakeSource.entries),
            intent = rng.pick(listOf(WakeIntent.PREPARE, WakeIntent.PREPARE, WakeIntent.PAUSE, WakeIntent.OPEN_SETUP)),
        )
        ProtectionEventType.AUTO_SCAN_SET -> ProtectionEvent.AutoScanSet(rng.chance(0.6))
        ProtectionEventType.AUTOMATIC_ALERTS_SET -> ProtectionEvent.AutomaticAlertsSet(rng.chance(0.6))
        ProtectionEventType.ALERT_THRESHOLD_SET -> ProtectionEvent.AlertThresholdSet((rng.next() * 101).toInt())
    }

    /**
     * Disclosure + Global A + user start + matching OS grant: the user-driven path to an active session (the
     * only other one is the always-on auto-start). Android Global A defaults to Selective Apps;
     * `selectiveApps = false` adds the explicit "all apps except sensitive" choice before the start.
     */
    private fun goLive(authorization: SessionAuthorization, captureSessionId: String, selectiveApps: Boolean = false): List<ProtectionEvent> = buildList {
        add(ProtectionEvent.DisclosureAccepted(CONSENT_POLICY_VERSION))
        add(ProtectionEvent.ModeSelected(SelectableMode.GLOBAL_PROTECTION))
        if (authorization != SessionAuthorization.IOS_SCREEN_CAPTURE_KIT && !selectiveApps) add(ProtectionEvent.SelectiveAppsSet(false))
        add(
            ProtectionEvent.StartSessionRequested(
                StartTrigger.USER_ACTION,
                if (authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION) authorization else null,
            ),
        )
        add(ProtectionEvent.OsConsentGranted(captureSessionId, authorization))
    }

    private class InvariantViolation(message: String) : AssertionError(message)

    private fun check(condition: Boolean, message: String) {
        if (!condition) throw InvariantViolation(message)
    }

    private val teardownTypes = setOf(
        ProtectionEffectType.STOP_OS_CAPTURE,
        ProtectionEffectType.SUSPEND_ANALYSIS,
        ProtectionEffectType.CLEAR_FRAME_BUFFERS,
        ProtectionEffectType.INVALIDATE_PENDING,
        ProtectionEffectType.DISCARD_QUEUED_CONTENT,
    )

    private fun checkStep(prev: ProtectionSnapshot, event: ProtectionEvent, t: ProtectionTransition) {
        val next = t.snapshot
        val before = protectionGates(prev)
        val after = protectionGates(next)
        val types = t.effects.map { it.effectType }
        fun has(type: ProtectionEffectType) = type in types

        // (i) contract shape, canonical order, each effect type at most once
        check(next.validate().isEmpty(), "(i) snapshot violates ProtectionSnapshotSchema: ${next.validate()}")
        check(isCanonicalEffectList(t.effects), "effects not in canonical order or duplicated: $types")

        // (a) OS consent is only ever requested by an explicit user start, for the expected authorization
        val request = t.effects.filterIsInstance<ProtectionEffect.RequestOsConsent>().firstOrNull()
        val userStart = event is ProtectionEvent.StartSessionRequested && event.trigger == StartTrigger.USER_ACTION
        if (request != null) {
            check(userStart, "(a) REQUEST_OS_CONSENT from a non-user-start event ${event.eventType}")
            val named = (event as ProtectionEvent.StartSessionRequested).authorization
            check(request.authorization == requestedAuthorization(prev, named), "(a) wrong authorization")
            check(next.session.authorization == request.authorization, "(a) requested authorization not remembered")
            check(next.session.state == CaptureSessionState.AWAITING_OS_CONSENT, "(a) consent requested without awaiting state")
            check(!has(ProtectionEffectType.SHOW_START_PROTECTION_ACTION), "consent request and start CTA together")
        }
        if (userStart && t.rejected == null) check(request != null, "(a) accepted user start without consent request")
        if (request != null || has(ProtectionEffectType.SHOW_START_PROTECTION_ACTION)) {
            check(teardownTypes.none { has(it) }, "consent request / start CTA emitted together with teardown")
        }

        // (b) automatic analysis implies every consent condition
        if (after.canAutoAnalyze) {
            check(
                next.mode == PrivacyMode.GLOBAL_PROTECTION &&
                    hasCurrentDisclosure(next) &&
                    next.globalCapability != GlobalCaptureCapability.UNSUPPORTED &&
                    next.session.state == CaptureSessionState.ACTIVE &&
                    next.settings.autoScan &&
                    next.screen.interactive &&
                    !next.screen.locked,
                "(b) canAutoAnalyze without every condition",
            )
        }
        check(!after.canAutoAlert || (after.canAutoAnalyze && next.settings.automaticAlerts), "canAutoAlert without analysis + toggle")
        check(after.canManualAnalyze, "manual analysis must always be allowed")

        // (c) epoch is monotonic and moves exactly with INVALIDATE_PENDING
        val invalidations = t.effects.filterIsInstance<ProtectionEffect.InvalidatePending>()
        check(next.session.epoch >= prev.session.epoch, "(c) epoch went backwards")
        check(next.session.epoch == prev.session.epoch + invalidations.size, "(c) epoch moved without INVALIDATE_PENDING")
        for (inv in invalidations) check(inv.epoch == next.session.epoch, "(c) INVALIDATE_PENDING.epoch != snapshot epoch")

        // (d) losing automatic analysis always suspends, clears buffers and invalidates
        if (before.canAutoAnalyze && !after.canAutoAnalyze) {
            check(
                has(ProtectionEffectType.SUSPEND_ANALYSIS) && has(ProtectionEffectType.CLEAR_FRAME_BUFFERS) && has(ProtectionEffectType.INVALIDATE_PENDING),
                "(d) analysis lost without teardown",
            )
        }
        check(has(ProtectionEffectType.SUSPEND_ANALYSIS) == (before.canAutoAnalyze && !after.canAutoAnalyze), "SUSPEND_ANALYSIS iff analysis lost")
        check(has(ProtectionEffectType.RESUME_ANALYSIS) == (!before.canAutoAnalyze && after.canAutoAnalyze), "RESUME_ANALYSIS iff analysis gained")
        // Frames recorded while analysis was off carry the old epoch: resuming always starts a fresh one first.
        if (has(ProtectionEffectType.RESUME_ANALYSIS)) {
            check(has(ProtectionEffectType.CLEAR_FRAME_BUFFERS) && has(ProtectionEffectType.INVALIDATE_PENDING), "resume without a buffer clear and a fresh epoch")
        }

        // Automation (wake / App Intent / OS restore) only ever lifts an automation pause, on a usable screen.
        val userResume = event is ProtectionEvent.ResumeRequested &&
            (event.source == ActionSource.USER_IN_APP || event.source == ActionSource.NOTIFICATION_ACTION)
        if (prev.session.state == CaptureSessionState.PAUSED && next.session.state == CaptureSessionState.ACTIVE && !userResume) {
            check(prev.session.pausedBy == PausedBy.AUTOMATION, "automation lifted a user pause")
            check(prev.screen.interactive && !prev.screen.locked, "automation resumed on a locked or dark screen")
        }
        // A notification tap is the user: its pause can only be lifted by the user.
        if (event is ProtectionEvent.WakeTrigger && event.intent == WakeIntent.PAUSE && event.source == WakeSource.NOTIFICATION_TAP) {
            if (next.session.state == CaptureSessionState.PAUSED || next.session.state == CaptureSessionState.INTERRUPTED) {
                check(next.session.pausedBy == PausedBy.USER, "notification-tap pause not recorded as a user pause")
            }
        }

        // (e) outside Global A nothing records or analyzes
        if (next.mode != PrivacyMode.GLOBAL_PROTECTION) {
            check(!after.isRecording && !after.canAutoAnalyze && !isLiveState(next.session.state), "(e) capture outside Global A")
        }

        // (f) Selective Apps is Android + Global only
        check(!(next.platform == Platform.IOS && next.selectiveApps), "(f) selectiveApps on iOS")
        check(!next.selectiveApps || next.mode == PrivacyMode.GLOBAL_PROTECTION, "selectiveApps outside Global A")

        // (g) wake triggers grant nothing
        if (event is ProtectionEvent.WakeTrigger) {
            check(t.rejected == null && t.wakeResult != null, "(g) wake must be accepted with a wakeResult")
            check(
                next.mode == prev.mode &&
                    next.disclosureAcceptedVersion == prev.disclosureAcceptedVersion &&
                    next.settings == prev.settings &&
                    next.selectiveApps == prev.selectiveApps &&
                    next.globalCapability == prev.globalCapability &&
                    next.screen == prev.screen &&
                    next.session.captureSessionId == prev.session.captureSessionId,
                "(g) wake changed mode, disclosure, settings or scope",
            )
            val moved = prev.session.state != next.session.state
            val move = "${prev.session.state}->${next.session.state}"
            if (moved) {
                check(
                    (prev.session.state == CaptureSessionState.PAUSED && next.session.state == CaptureSessionState.ACTIVE) ||
                        (prev.session.state == CaptureSessionState.ACTIVE && next.session.state == CaptureSessionState.PAUSED),
                    "(g) wake moved session $move",
                )
            }
            if (prev.session.state == CaptureSessionState.PAUSED && next.session.state == CaptureSessionState.ACTIVE) {
                check(prev.session.pausedBy == PausedBy.AUTOMATION, "(g) wake resumed a user pause")
            }
            check(
                !has(ProtectionEffectType.REQUEST_OS_CONSENT) && !has(ProtectionEffectType.STOP_OS_CAPTURE) && !has(ProtectionEffectType.SHOW_RECONSENT_PROMPT),
                "(g) wake emitted a forbidden effect",
            )
            // The only persisted change a wake may make: a notification-tap (user) pause recorded as lastUserAction.
            val tapPause = event.source == WakeSource.NOTIFICATION_TAP && event.intent == WakeIntent.PAUSE
            if (has(ProtectionEffectType.PERSIST_SETTINGS)) {
                check(tapPause && next.lastUserAction == UserProtectionAction.PAUSE && prev.lastUserAction != UserProtectionAction.PAUSE, "(g) wake persisted something")
            }
        } else {
            check(t.wakeResult == null, "non-wake event returned a wakeResult")
        }

        // (j) Always-on: auto-start only via a service report, never over a user Pause/Stop, never consent
        val report = event is ProtectionEvent.AccessibilityServiceAvailable || (event is ProtectionEvent.AppLaunched && event.accessibilityService != null)
        val becameLive = !isLiveState(prev.session.state) && isLiveState(next.session.state)
        if (becameLive) {
            if (report) {
                check(next.session.state == CaptureSessionState.ACTIVE && next.session.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY, "(j) auto-start not an active accessibility session")
                check(next.platform == Platform.ANDROID && next.mode == PrivacyMode.GLOBAL_PROTECTION && next.settings.alwaysOn, "(j) auto-start outside Android Global A always-on")
                check(hasCurrentDisclosure(next) && next.globalCapability != GlobalCaptureCapability.UNSUPPORTED, "(j) auto-start without current disclosure / capability")
                check(prev.lastUserAction != UserProtectionAction.PAUSE && prev.lastUserAction != UserProtectionAction.STOP, "(j) auto-start overrode a user pause/stop")
                check(!has(ProtectionEffectType.REQUEST_OS_CONSENT) && !has(ProtectionEffectType.SHOW_START_PROTECTION_ACTION), "(j) auto-start emitted a consent request or CTA")
                check(next.lastUserAction == prev.lastUserAction, "(j) auto-start recorded a user action")
            } else {
                check(userStart && next.session.state == CaptureSessionState.AWAITING_OS_CONSENT, "(j) ${event.eventType} made a session live")
            }
        }
        if (next.session.state == CaptureSessionState.ACTIVE && prev.session.state != CaptureSessionState.ACTIVE) {
            val via = setOf(
                ProtectionEventType.OS_CONSENT_GRANTED, ProtectionEventType.RESUME_REQUESTED, ProtectionEventType.WAKE_TRIGGER,
                ProtectionEventType.ACCESSIBILITY_SERVICE_AVAILABLE, ProtectionEventType.APP_LAUNCHED,
            )
            check(event.eventType in via, "(j) ${event.eventType} activated a session")
        }
        if (report) {
            check(t.rejected == null && !has(ProtectionEffectType.REQUEST_OS_CONSENT) && !has(ProtectionEffectType.SHOW_START_PROTECTION_ACTION), "(j) service report rejected or asked for consent")
            // A live session is never replaced or re-identified by a report.
            if (event is ProtectionEvent.AccessibilityServiceAvailable && isLiveState(prev.session.state)) {
                check(next == prev && types.isEmpty(), "(j) report touched a live session")
            }
            val launchedFromLive = event is ProtectionEvent.AppLaunched && isLiveState(prev.session.state)
            val outdatedOnly = !launchedFromLive && autoStartBlocker(if (event is ProtectionEvent.AppLaunched) next else prev) == AutoStartBlocker.DISCLOSURE_OUTDATED
            check(has(ProtectionEffectType.SHOW_RECONSENT_PROMPT) == outdatedOnly, "(j) re-consent prompt iff only the disclosure is outdated")
        } else {
            check(!has(ProtectionEffectType.SHOW_RECONSENT_PROMPT), "(j) ${event.eventType} asked for re-consent")
        }
        if (has(ProtectionEffectType.SHOW_RECONSENT_PROMPT)) check(!isLiveState(next.session.state) && !after.isRecording, "(j) re-consent prompt with a live session")
        if (event is ProtectionEvent.AccessibilityServiceLost) {
            check(!(isLiveState(next.session.state) && next.session.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY), "(j) accessibility session survived service loss")
            if (prev.session.authorization != SessionAuthorization.ANDROID_ACCESSIBILITY) check(next == prev && types.isEmpty(), "(j) service loss touched another session")
        }
        if (event is ProtectionEvent.AlwaysOnSet) check(next.session == prev.session, "(j) always-on toggle changed the session")
        // lastUserAction changes only through an explicit user start / pause / resume / stop.
        if (next.lastUserAction != prev.lastUserAction) {
            fun user(src: ActionSource) = src == ActionSource.USER_IN_APP || src == ActionSource.NOTIFICATION_ACTION
            val expected: UserProtectionAction? = when {
                event is ProtectionEvent.StartSessionRequested && event.trigger == StartTrigger.USER_ACTION -> UserProtectionAction.START
                event is ProtectionEvent.ResumeRequested && user(event.source) -> UserProtectionAction.START
                event is ProtectionEvent.PauseRequested && user(event.source) -> UserProtectionAction.PAUSE
                event is ProtectionEvent.StopRequested && user(event.source) && prev.mode == PrivacyMode.GLOBAL_PROTECTION -> UserProtectionAction.STOP
                event is ProtectionEvent.WakeTrigger && event.source == WakeSource.NOTIFICATION_TAP && event.intent == WakeIntent.PAUSE -> UserProtectionAction.PAUSE
                else -> null
            }
            check(expected != null && next.lastUserAction == expected, "(j) ${event.eventType} changed lastUserAction to ${next.lastUserAction}")
        }

        // (h) rejections leave the snapshot untouched; at most a defensive stop
        if (t.rejected != null) {
            check(next == prev, "(h) rejected transition changed the snapshot")
            check(types.all { it == ProtectionEffectType.STOP_OS_CAPTURE }, "(h) rejected transition emitted more than a stop")
        }

        // Indicators always reflect the new gates and are refreshed whenever they change
        val indicators = t.effects.filterIsInstance<ProtectionEffect.UpdateIndicators>().firstOrNull()
        if (indicators != null) {
            check(indicators == ProtectionEffect.UpdateIndicators(after.isRecording, after.canAutoAnalyze), "stale indicators")
        }
        if (before.isRecording != after.isRecording || before.canAutoAnalyze != after.canAutoAnalyze) {
            check(indicators != null, "gate change without UPDATE_INDICATORS")
        }

        // Releasing a granted OS session always emits STOP_OS_CAPTURE first
        if (holdsOsCapture(prev.session.state) && !isLiveState(next.session.state)) {
            check(types.firstOrNull() == ProtectionEffectType.STOP_OS_CAPTURE, "capture released without STOP_OS_CAPTURE")
        }

        // Structural invariants of every reachable snapshot
        check((next.session.state == CaptureSessionState.UNSUPPORTED) == (next.globalCapability == GlobalCaptureCapability.UNSUPPORTED),
            "unsupported state/capability drift")
        if (isLiveState(next.session.state)) check(hasCurrentDisclosure(next), "live session without current disclosure")
        val holds = holdsOsCapture(next.session.state)
        check((next.session.captureSessionId != null) == holds, "captureSessionId present iff OS capture held")
        // v2.5: the requested authorization is remembered from awaiting_os_consent on.
        check((next.session.authorization != null) == isLiveState(next.session.state), "authorization present iff a session is live")
        next.session.authorization?.let { a ->
            check(a in sessionAuthorizationsFor(next.platform), "authorization not valid for the platform")
            check(a == expectedAuthorization(next), "expectedAuthorization drifted from the live session")
            check(!(a == SessionAuthorization.ANDROID_MEDIA_PROJECTION && next.selectiveApps), "recording mode live under Selective Apps")
        }
        // A grant is adopted only for exactly what was requested; a live session never changes authorization.
        if (isLiveState(prev.session.state) && isLiveState(next.session.state)) {
            check(next.session.authorization == prev.session.authorization, "authorization changed inside a live session")
        }
        if (next.session.state == CaptureSessionState.PAUSED) check(next.session.pausedBy != null, "paused without pausedBy")
        if (next.session.pausedBy != null) {
            check(next.session.state == CaptureSessionState.PAUSED || next.session.state == CaptureSessionState.INTERRUPTED,
                "pausedBy outside paused/interrupted")
        }
        // Always-on structural invariants
        check(!next.settings.alwaysOn || (next.platform == Platform.ANDROID && next.mode == PrivacyMode.GLOBAL_PROTECTION), "alwaysOn outside Android Global A")
        check(!(next.lastUserAction == UserProtectionAction.STOP && isLiveState(next.session.state)), "live session after a user stop")
        check(!(next.session.state == CaptureSessionState.ACTIVE && next.lastUserAction == UserProtectionAction.PAUSE), "active session after a user pause")
        check(next.session.pausedBy != PausedBy.USER || next.lastUserAction == UserProtectionAction.PAUSE, "user pause not recorded")
    }

    /** A random (possibly impossible) restored store: what a new process overlays before APP_LAUNCHED. */
    private fun randomPersisted(rng: Mulberry32): PersistedProtectionState = PersistedProtectionState(
        mode = rng.pick(listOf(PrivacyMode.UNSELECTED, PrivacyMode.PRIVATE_MANUAL, PrivacyMode.GLOBAL_PROTECTION, PrivacyMode.GLOBAL_PROTECTION)),
        disclosureAcceptedVersion = rng.pick(listOf(null, CONSENT_POLICY_VERSION, CONSENT_POLICY_VERSION, outdatedPolicyVersion)),
        selectiveApps = rng.chance(0.5),
        lastUserAction = rng.pick(listOf(null, UserProtectionAction.START, UserProtectionAction.START, UserProtectionAction.PAUSE, UserProtectionAction.STOP)),
        settings = ProtectionSettings(
            autoScan = rng.chance(0.8),
            automaticAlerts = rng.chance(0.8),
            alertThreshold = (rng.next() * 101).toInt(),
            alwaysOn = rng.chance(0.7),
        ),
    )

    @Test
    fun holdsEveryInvariantOverSeededRandomSequences() {
        val sequences = 6000
        val maxLength = 40
        val rng = Mulberry32(0x2b5c0de)
        val seenStates = mutableSetOf<String>()
        val seenWake = mutableSetOf<String>()
        val seenRejections = mutableSetOf<String>()
        val seenEvents = mutableSetOf<ProtectionEventType>()
        var consentRequests = 0
        var autoStarts = 0
        var launchStarts = 0
        var blockedByUser = 0
        var reconsents = 0
        var steps = 0
        for (i in 0 until sequences) {
            val platform = if (rng.chance(0.5)) Platform.ANDROID else Platform.IOS
            val capability = if (rng.chance(0.2)) GlobalCaptureCapability.UNSUPPORTED else rng.pick(listOf(GlobalCaptureCapability.SUPPORTED, GlobalCaptureCapability.EXPERIMENTAL))
            // A quarter of the sequences boot from a restored store: APP_LAUNCHED comes first.
            val restored = rng.chance(0.25)
            var snapshot = if (restored) {
                restoreProtectionSnapshot(platform, capability, randomPersisted(rng))
            } else {
                initialProtectionSnapshot(platform, capability)
            }
            val length = 1 + (rng.next() * maxLength).toInt()
            val launch: ProtectionEvent = if (rng.chance(0.6)) {
                ProtectionEvent.AppLaunched(rng.pick(LaunchReason.entries), AccessibilityServiceReport(rng.pick(ids)))
            } else {
                ProtectionEvent.AppLaunched(rng.pick(LaunchReason.entries))
            }
            // Half the other sequences start inside a live session so pause/resume/wake paths are explored densely.
            val prefix: List<ProtectionEvent> = when {
                restored -> listOf(launch)
                capability != GlobalCaptureCapability.UNSUPPORTED && rng.chance(0.5) -> when {
                    platform == Platform.IOS -> goLive(SessionAuthorization.IOS_SCREEN_CAPTURE_KIT, rng.pick(ids))
                    rng.chance(0.3) -> goLive(SessionAuthorization.ANDROID_MEDIA_PROJECTION, rng.pick(ids))
                    else -> goLive(SessionAuthorization.ANDROID_ACCESSIBILITY, rng.pick(ids), rng.chance(0.4))
                }
                else -> emptyList()
            }
            val trail = mutableListOf<ProtectionEvent>()
            for (j in 0 until prefix.size + length) {
                val event = prefix.getOrNull(j) ?: randomEvent(rng, snapshot)
                trail += event
                try {
                    val t = reduceProtection(snapshot, event)
                    checkStep(snapshot, event, t)
                    if (j % 7 == 0) check(reduceProtection(snapshot, event) == t, "reducer is not deterministic")
                    seenStates += t.snapshot.session.state.name + (t.snapshot.session.pausedBy?.let { "/${it.name}" } ?: "")
                    t.wakeResult?.let { seenWake += it.name }
                    t.rejected?.let { seenRejections += it.name }
                    seenEvents += event.eventType
                    if (t.effects.any { it is ProtectionEffect.RequestOsConsent }) consentRequests++
                    val report = event is ProtectionEvent.AccessibilityServiceAvailable ||
                        (event is ProtectionEvent.AppLaunched && event.accessibilityService != null)
                    if (report && !isLiveState(snapshot.session.state) && isLiveState(t.snapshot.session.state)) {
                        autoStarts++
                        if (event is ProtectionEvent.AppLaunched) launchStarts++
                    }
                    val blocker = autoStartBlocker(snapshot)
                    if (report && (blocker == AutoStartBlocker.USER_PAUSED || blocker == AutoStartBlocker.USER_STOPPED)) blockedByUser++
                    if (t.effects.any { it is ProtectionEffect.ShowReconsentPrompt }) reconsents++
                    snapshot = t.snapshot
                } catch (e: InvariantViolation) {
                    val events = trail.joinToString(",") { ContractJson.json.encodeToString(ProtectionEvent.serializer(), it) }
                    throw AssertionError("sequence $i step $j ($platform/$capability): ${e.message}\nevents=[$events]")
                }
                steps++
            }
        }
        // The generator must actually explore the machine, or the invariants prove nothing.
        assertTrue("only $steps steps", steps > sequences * 10)
        assertTrue("sequences must be >= 2000", sequences >= 2000)
        assertEquals(ProtectionEventType.entries.toSet(), seenEvents)
        assertEquals(
            sortedSetOf(
                "ACTIVE", "AWAITING_OS_CONSENT", "ENDED", "INACTIVE", "INTERRUPTED", "INTERRUPTED/AUTOMATION", "INTERRUPTED/USER",
                "PAUSED/AUTOMATION", "PAUSED/USER", "UNSUPPORTED",
            ),
            seenStates.toSortedSet(),
        )
        assertEquals(6, seenWake.size)
        assertEquals(RejectionReason.entries.map { it.name }.toSortedSet(), seenRejections.toSortedSet())
        assertTrue(consentRequests > 0)
        for ((k, n) in listOf("autoStarts" to autoStarts, "launchStarts" to launchStarts, "blockedByUser" to blockedByUser, "reconsents" to reconsents)) {
            assertTrue("$k = $n", n > 20)
        }
        println(
            "protection fuzz: $sequences sequences / $steps steps, $consentRequests consent requests (all from user starts), " +
                "$autoStarts always-on auto-starts ($launchStarts at launch), $blockedByUser reports blocked by a user pause/stop, $reconsents re-consent prompts",
        )
    }
}

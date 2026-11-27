package com.cognitivefirewall.android.core.session

import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionEffectType
import com.cognitivefirewall.android.core.contracts.ProtectionEventType

/*
 * Port of the TypeScript reference session constants.
 */

/**
 * Session states in which an OS capture flow exists or may still appear (consent dialog open,
 * stream running, paused, or interrupted). Leaving one of these must tear everything down.
 */
val LIVE_STATES: List<CaptureSessionState> = listOf(
    CaptureSessionState.AWAITING_OS_CONSENT,
    CaptureSessionState.ACTIVE,
    CaptureSessionState.PAUSED,
    CaptureSessionState.INTERRUPTED,
)

/** Live states in which the OS has actually granted a capture session that must be released. */
val CAPTURE_HOLDING_STATES: List<CaptureSessionState> = listOf(
    CaptureSessionState.ACTIVE,
    CaptureSessionState.PAUSED,
    CaptureSessionState.INTERRUPTED,
)

/** States that drive the recording indicator (OS capture authorization is live and not interrupted). */
val RECORDING_STATES: List<CaptureSessionState> = listOf(CaptureSessionState.ACTIVE, CaptureSessionState.PAUSED)

/**
 * Teardown events: user-visible scope changes plus a capability downgrade. When one of them ends a
 * live session STOP_OS_CAPTURE is emitted even from `awaiting_os_consent`, so a consent dialog that
 * is still open is abandoned and can never complete into capture.
 */
val TEARDOWN_EVENTS: List<ProtectionEventType> = listOf(
    ProtectionEventType.STOP_REQUESTED,
    ProtectionEventType.MODE_SELECTED,
    ProtectionEventType.DISCLOSURE_REVOKED,
    ProtectionEventType.SELECTIVE_APPS_SET,
    ProtectionEventType.CAPABILITY_REPORTED,
)

/**
 * Canonical effect order. Capture stops first, then analysis is suspended BEFORE buffers are
 * cleared and the epoch moves, so no frame can be analyzed or tagged with the new epoch in between.
 */
val CANONICAL_EFFECT_ORDER: List<ProtectionEffectType> = listOf(
    ProtectionEffectType.STOP_OS_CAPTURE,
    ProtectionEffectType.SUSPEND_ANALYSIS,
    ProtectionEffectType.CLEAR_FRAME_BUFFERS,
    ProtectionEffectType.INVALIDATE_PENDING,
    ProtectionEffectType.DISCARD_QUEUED_CONTENT,
    ProtectionEffectType.RESUME_ANALYSIS,
    ProtectionEffectType.REQUEST_OS_CONSENT,
    ProtectionEffectType.SHOW_START_PROTECTION_ACTION,
    ProtectionEffectType.SHOW_RECONSENT_PROMPT,
    ProtectionEffectType.UPDATE_INDICATORS,
    ProtectionEffectType.PERSIST_SETTINGS,
)

fun isLiveState(state: CaptureSessionState): Boolean = state in LIVE_STATES

fun holdsOsCapture(state: CaptureSessionState): Boolean = state in CAPTURE_HOLDING_STATES

fun isRecordingState(state: CaptureSessionState): Boolean = state in RECORDING_STATES

fun isTeardownEvent(type: ProtectionEventType): Boolean = type in TEARDOWN_EVENTS

/** Position of an effect type in [CANONICAL_EFFECT_ORDER]. */
fun effectRank(type: ProtectionEffectType): Int = CANONICAL_EFFECT_ORDER.indexOf(type)

/** Stable sort into canonical order (for platforms that merge effect lists). Does not deduplicate. */
fun canonicalizeEffects(effects: List<ProtectionEffect>): List<ProtectionEffect> =
    effects.sortedBy { effectRank(it.effectType) } // sortedBy is stable

/** True when effects are in canonical order with each type at most once (the reducer's guarantee). */
fun isCanonicalEffectList(effects: List<ProtectionEffect>): Boolean =
    effects.zipWithNext().all { (prev, cur) -> effectRank(prev.effectType) < effectRank(cur.effectType) }

package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.ContractIssue
import com.cognitivefirewall.android.core.contracts.DEFAULT_MIN_DWELL_MS
import com.cognitivefirewall.android.core.contracts.DEFAULT_MIN_VISIBLE_FRACTION
import com.cognitivefirewall.android.core.contracts.IssueCollector
import com.cognitivefirewall.android.core.contracts.requireValid
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Port of the TypeScript reference eligibility rules.
 *
 * Visible-content eligibility. Qualification means only that content was
 * meaningfully visible on an unlocked, stable foreground for long enough. Visible does NOT prove the
 * user read it, and we never infer gaze. Unseen preload, secure/black frames, overlays/notification
 * shade and locked/off screens never qualify, so no OCR or analysis is spent on them.
 *
 * Timestamps (`at`) come from an injected MONOTONIC millisecond clock (on Android:
 * SystemClock.elapsedRealtime(), supplied by the platform layer — this file never reads a clock), so
 * dwell is immune to wall-clock jumps. Kotlin uses integral milliseconds (`Long`) where the TS
 * reference accepts any finite number; non-negative is still required. `timeToQualifyMs` is a metric
 * reported separately: post-eligibility latency starts at `qualifiedAt` and never includes dwell.
 *
 * Content keys are salted hashes kept in memory only; never log them together with text.
 */

@Serializable
data class EligibilityConfig(
    /** Minimum fraction of the item on screen (inclusive). Must be > 0: zero would qualify unseen content. */
    val minVisibleFraction: Double,
    /** Minimum continuous eligible dwell (inclusive). */
    val minDwellMs: Long,
    /**
     * Longest a visibility observation is trusted. A larger gap between observations breaks
     * continuity (dwell restarts), and a qualified item older than this is no longer current.
     */
    val maxContentAgeMs: Long,
    /** Foreground must have been continuously stable this long (binds only when > minDwellMs). */
    val requireForegroundStableMs: Long,
    /** An emitted item re-qualifies only after being gone (not eligibly visible) at least this long. */
    val reemitAfterGoneMs: Long,
    /** Bound on remembered emitted keys (hashes, memory only). */
    val maxRememberedItems: Int,
) {
    init {
        requireValid(validate())
    }

    fun validate(): List<ContractIssue> = IssueCollector().apply {
        check(minVisibleFraction > 0.0 && minVisibleFraction <= 1.0, "minVisibleFraction", "must be in (0, 1]")
        intRange(minDwellMs, "minDwellMs", min = 0)
        intRange(maxContentAgeMs, "maxContentAgeMs", min = 1)
        intRange(requireForegroundStableMs, "requireForegroundStableMs", min = 0)
        intRange(reemitAfterGoneMs, "reemitAfterGoneMs", min = 0)
        intRange(maxRememberedItems.toLong(), "maxRememberedItems", min = 1, max = 10_000)
    }.result()
}

val DEFAULT_ELIGIBILITY_CONFIG: EligibilityConfig = EligibilityConfig(
    minVisibleFraction = DEFAULT_MIN_VISIBLE_FRACTION,
    minDwellMs = DEFAULT_MIN_DWELL_MS,
    maxContentAgeMs = 3000,
    requireForegroundStableMs = 1000,
    reemitAfterGoneMs = 60_000,
    maxRememberedItems = 256,
)

/** One visibility observation of the focused item. Carries no text. */
@Serializable
data class VisibilityObservation(
    /** Stable, non-reversible identity (node id + salted content hash). Never raw text. null = unknown. */
    val contentKey: String?,
    val visibleFraction: Double,
    val screenInteractive: Boolean,
    val screenLocked: Boolean,
    val foregroundStable: Boolean,
    /** Item exists in the tree/buffer but is not on screen (prefetched feed rows). */
    val offscreenPreload: Boolean,
    /** FLAG_SECURE / DRM black frame: the OS withheld the pixels. */
    val secureOrBlackFrame: Boolean,
    val overlayOrShadeVisible: Boolean,
    /** Monotonic milliseconds. */
    val at: Long,
) {
    /** VisibilityObservationSchema: key null or 1..256 chars, fraction in [0, 1] (NaN fails), at >= 0. */
    fun isValid(): Boolean =
        (contentKey == null || contentKey.length in 1..256) &&
            visibleFraction >= 0.0 && visibleFraction <= 1.0 &&
            at >= 0
}

@Serializable
enum class EligibilityStateKind {
    @SerialName("qualified") QUALIFIED,
    @SerialName("pending") PENDING,
    @SerialName("already_emitted") ALREADY_EMITTED,
    @SerialName("ineligible") INELIGIBLE,
}

@Serializable
enum class EligibilityReason {
    @SerialName("qualified") QUALIFIED,
    @SerialName("dwell_pending") DWELL_PENDING,
    @SerialName("foreground_settling") FOREGROUND_SETTLING,
    @SerialName("already_emitted") ALREADY_EMITTED,
    @SerialName("invalid_observation") INVALID_OBSERVATION,
    @SerialName("clock_regression") CLOCK_REGRESSION,
    @SerialName("screen_off") SCREEN_OFF,
    @SerialName("screen_locked") SCREEN_LOCKED,
    @SerialName("secure_or_black_frame") SECURE_OR_BLACK_FRAME,
    @SerialName("overlay_or_shade_visible") OVERLAY_OR_SHADE_VISIBLE,
    @SerialName("offscreen_preload") OFFSCREEN_PRELOAD,
    @SerialName("foreground_unstable") FOREGROUND_UNSTABLE,
    @SerialName("content_identity_missing") CONTENT_IDENTITY_MISSING,
    @SerialName("insufficient_visibility") INSUFFICIENT_VISIBILITY,
}

@Serializable
data class EligibilityResult(
    val state: EligibilityStateKind,
    val reason: EligibilityReason,
    val contentKey: String?,
    /** Continuous eligible dwell so far (0 when not accruing). */
    val dwellMs: Long,
    /** Only on QUALIFIED: first appearance of this identity -> qualification. Metric, not latency. */
    val timeToQualifyMs: Long?,
    val qualifiedAt: Long?,
    /** Only on PENDING: earliest time a fresh observation could qualify (schedule a re-check, don't poll). */
    val nextCheckAt: Long?,
)

data class EligibilityCandidate(
    val contentKey: String,
    val firstSeenAt: Long,
    val dwellStartAt: Long?,
    val lastObservedAt: Long,
    val emitted: Boolean,
)

data class RememberedItem(val contentKey: String, val lastSeenAt: Long)

data class EligibilityState(
    val lastAt: Long?,
    val foregroundStableSince: Long?,
    val current: EligibilityCandidate?,
    /** Emitted keys, least recently seen first. */
    val remembered: List<RememberedItem>,
)

val INITIAL_ELIGIBILITY_STATE: EligibilityState = EligibilityState(lastAt = null, foregroundStableSince = null, current = null, remembered = emptyList())

data class EligibilityStep(val state: EligibilityState, val result: EligibilityResult)

private fun out(
    state: EligibilityState,
    kind: EligibilityStateKind,
    reason: EligibilityReason,
    contentKey: String?,
    dwellMs: Long = 0,
    timeToQualifyMs: Long? = null,
    qualifiedAt: Long? = null,
    nextCheckAt: Long? = null,
): EligibilityStep = EligibilityStep(state, EligibilityResult(kind, reason, contentKey, dwellMs, timeToQualifyMs, qualifiedAt, nextCheckAt))

private fun hardGate(o: VisibilityObservation): EligibilityReason? = when {
    !o.screenInteractive -> EligibilityReason.SCREEN_OFF
    o.screenLocked -> EligibilityReason.SCREEN_LOCKED
    o.secureOrBlackFrame -> EligibilityReason.SECURE_OR_BLACK_FRAME
    o.overlayOrShadeVisible -> EligibilityReason.OVERLAY_OR_SHADE_VISIBLE
    o.offscreenPreload -> EligibilityReason.OFFSCREEN_PRELOAD
    !o.foregroundStable -> EligibilityReason.FOREGROUND_UNSTABLE
    o.contentKey.isNullOrEmpty() -> EligibilityReason.CONTENT_IDENTITY_MISSING
    else -> null
}

/** Gates that imply the foreground may have changed underneath us. */
private val RESETS_FOREGROUND: Set<EligibilityReason> =
    setOf(EligibilityReason.SCREEN_OFF, EligibilityReason.SCREEN_LOCKED, EligibilityReason.FOREGROUND_UNSTABLE)

private fun remember(list: List<RememberedItem>, contentKey: String, at: Long, cap: Int): List<RememberedItem> =
    (list.filter { it.contentKey != contentKey } + RememberedItem(contentKey, at)).takeLast(cap)

/** Pure reducer: one observation in, next state and a result out. Deterministic; no clock reads. */
fun reduceEligibility(
    state: EligibilityState,
    obs: VisibilityObservation,
    config: EligibilityConfig = DEFAULT_ELIGIBILITY_CONFIG,
): EligibilityStep {
    if (!obs.isValid()) {
        return out(state.copy(current = null, foregroundStableSince = null), EligibilityStateKind.INELIGIBLE, EligibilityReason.INVALID_OBSERVATION, null)
    }
    val at = obs.at
    // A monotonic clock never goes backwards; if it does, trust nothing that came before.
    if (state.lastAt != null && at < state.lastAt) {
        return out(INITIAL_ELIGIBILITY_STATE.copy(lastAt = at), EligibilityStateKind.INELIGIBLE, EligibilityReason.CLOCK_REGRESSION, obs.contentKey)
    }

    var fgSince = state.foregroundStableSince
    var current = state.current
    // Unobserved gap: we cannot assume the content stayed visible or the foreground stayed put.
    if (state.lastAt != null && at - state.lastAt > config.maxContentAgeMs) {
        fgSince = null
        current = null
    }
    val remembered = state.remembered.filter { at - it.lastSeenAt < config.reemitAfterGoneMs }
    val base = EligibilityState(lastAt = at, foregroundStableSince = fgSince, current = current, remembered = remembered)

    val gate = hardGate(obs)
    if (gate != null) {
        val next = base.copy(current = null, foregroundStableSince = if (gate in RESETS_FOREGROUND) null else fgSince)
        return out(next, EligibilityStateKind.INELIGIBLE, gate, obs.contentKey)
    }
    val key = obs.contentKey!! // non-empty: checked by hardGate
    val stableSince = fgSince ?: at

    var cand = if (current != null && current.contentKey == key) {
        current.copy(lastObservedAt = at)
    } else {
        EligibilityCandidate(contentKey = key, firstSeenAt = at, dwellStartAt = null, lastObservedAt = at, emitted = false)
    }
    // "Gone" means the identity stopped being the current item; partial visibility is not gone.
    if (remembered.any { it.contentKey == key }) cand = cand.copy(emitted = true)
    val mem = if (cand.emitted) remember(remembered, key, at, config.maxRememberedItems) else remembered
    fun withCand(c: EligibilityCandidate, m: List<RememberedItem> = mem) =
        EligibilityState(lastAt = at, foregroundStableSince = stableSince, current = c, remembered = m)

    if (obs.visibleFraction < config.minVisibleFraction) {
        return out(withCand(cand.copy(dwellStartAt = null)), EligibilityStateKind.INELIGIBLE, EligibilityReason.INSUFFICIENT_VISIBILITY, key)
    }

    val dwellStartAt = cand.dwellStartAt ?: at
    val dwellMs = at - dwellStartAt
    cand = cand.copy(dwellStartAt = dwellStartAt)
    if (cand.emitted) return out(withCand(cand), EligibilityStateKind.ALREADY_EMITTED, EligibilityReason.ALREADY_EMITTED, key, dwellMs = dwellMs)

    if (dwellMs >= config.minDwellMs && at - stableSince >= config.requireForegroundStableMs) {
        val emitted = cand.copy(emitted = true)
        return out(
            withCand(emitted, remember(remembered, key, at, config.maxRememberedItems)),
            EligibilityStateKind.QUALIFIED,
            EligibilityReason.QUALIFIED,
            key,
            dwellMs = dwellMs,
            timeToQualifyMs = at - cand.firstSeenAt,
            qualifiedAt = at,
        )
    }

    val reason = if (dwellMs >= config.minDwellMs) EligibilityReason.FOREGROUND_SETTLING else EligibilityReason.DWELL_PENDING
    return out(
        withCand(cand),
        EligibilityStateKind.PENDING,
        reason,
        key,
        dwellMs = dwellMs,
        nextCheckAt = maxOf(dwellStartAt + config.minDwellMs, stableSince + config.requireForegroundStableMs),
    )
}

/**
 * Pre-send / pre-alert re-check: true only while `contentKey` is the qualified item currently and
 * eligibly visible per a recent observation. Use it to drop stale results.
 */
fun isStillQualified(
    state: EligibilityState,
    contentKey: String,
    now: Long,
    config: EligibilityConfig = DEFAULT_ELIGIBILITY_CONFIG,
): Boolean {
    val c = state.current ?: return false
    if (c.contentKey != contentKey || !c.emitted || c.dwellStartAt == null) return false
    val age = now - c.lastObservedAt
    return age >= 0 && age <= config.maxContentAgeMs
}

/**
 * Stateful convenience wrapper over [reduceEligibility]. Timestamps come from the caller's injected
 * monotonic clock. Not thread-safe: confine one tracker to one thread/dispatcher.
 */
class EligibilityTracker(val config: EligibilityConfig = DEFAULT_ELIGIBILITY_CONFIG) {
    var state: EligibilityState = INITIAL_ELIGIBILITY_STATE
        private set

    fun observe(observation: VisibilityObservation): EligibilityResult {
        val step = reduceEligibility(state, observation, config)
        state = step.state
        return step.result
    }

    fun isStillQualified(contentKey: String, now: Long): Boolean = isStillQualified(state, contentKey, now, config)

    /** App switch / pause: drop the candidate and foreground stability; keep emitted memory (no re-alerts). */
    fun reset() {
        state = state.copy(current = null, foregroundStableSince = null)
    }

    /** Stop / mode change: forget everything, including remembered content identities. */
    fun clear() {
        state = INITIAL_ELIGIBILITY_STATE
    }
}

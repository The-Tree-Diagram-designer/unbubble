package com.cognitivefirewall.android.core.reading

import com.cognitivefirewall.android.core.contracts.DEFAULT_MIN_DWELL_MS

/**
 * "Is the user really reading this?" (the start gate). Pure logic, no Android types, no text kept: the host
 * passes monotonic milliseconds and a [ReadingFingerprint.stabilityKey] of the visible text, never the text itself.
 *
 * WHEN THE 1.5 s START. The dwell clock [DwellStatus.startAt] is the moment of the LAST RESET:
 *  - a scroll event (TYPE_VIEW_SCROLLED of the read app): start = that event's time. While the user keeps scrolling every new
 *    scroll event moves the start, so a fling or a slow continuous drag never qualifies;
 *  - a window change (another window id / package / activity in front): start = that event's time;
 *  - a text change in place: an observation whose stability key differs from the previous observation made AFTER the last
 *    reset (the screen changed under a still finger: a new post loaded, an expand tap, a carousel). We only learn about it
 *    when we read, so start = the time of the observation that first saw the new key (conservative: the change happened
 *    somewhere between the two reads; we take the later end);
 *  - [leave] (screen off, locked, another app, Pause / Stop, consent gone): everything is forgotten (IDLE).
 * The FIRST observation after a scroll or window reset adopts its key without moving the start: nothing in the window could
 * have changed between the reset and that read without another event, so the content seen is the content shown since the
 * reset. Content-changed events alone do NOT reset (videos, timers and animations fire them all the time); only a changed
 * stability key does, and [ReadingFingerprint.stabilityKey] ignores digit-only churn ("3 分钟前" -> "4 分钟前", like counts).
 *
 * WHEN IT COUNTS. An observation at time t QUALIFIES when it shows the same key as at [DwellStatus.startAt] and
 * t − startAt ≥ [DwellConfig.minDwellMs] (inclusive, as EligibilityConfig.minDwellMs). Since the start is never earlier than
 * the last scroll event, a qualifying observation is always ≥ 1.5 s after the last scroll. The first qualifying observation
 * of a (key, start) pair reports [DwellStatus.qualifiedNow] once; later observations of the same pair report DWELLED but not
 * qualifiedNow, so the host starts at most one analysis per dwell.
 *
 * GAPS. Reads normally come every ≤ 800 ms while an item dwells (ReadCadence). If two observations after the last reset are
 * more than [DwellConfig.maxObservationGapMs] apart (events may have been lost: process paused, binder hiccup), the start
 * moves to the later observation: continuity is not assumed across a blind spot (same 3 s as EligibilityConfig.maxContentAgeMs).
 *
 * SETTLED. Inside an article session that already passed its 1.5 s, each screen is read when the scroll settles,
 * without a new dwell. [DwellStatus.settled] = no scroll event in the last [DwellConfig.scrollSettleMs] (600 ms, the same as
 * ReadCadence.scrollQuietMs, the read that follows a scroll).
 *
 * Not thread-safe: confine to the reading thread.
 */
data class DwellConfig(
    /** 1.5 s (DEFAULT_MIN_DWELL_MS). */
    val minDwellMs: Long = DEFAULT_MIN_DWELL_MS,
    /** A scroll has settled when no scroll event came for this long (ReadCadence.Config.scrollQuietMs). */
    val scrollSettleMs: Long = 600,
    /** Observations further apart than this (after the last reset) restart the dwell (EligibilityConfig.maxContentAgeMs). */
    val maxObservationGapMs: Long = 3_000,
) {
    init {
        require(minDwellMs >= 0 && scrollSettleMs >= 0) { "negative dwell config" }
        require(maxObservationGapMs > 0) { "maxObservationGapMs must be > 0" }
    }
}

enum class DwellPhase {
    /** Nothing observed since the last leave(). */
    IDLE,
    /** A reset happened (scroll, window change) and no observation has been made since. */
    RESET,
    /** Observing a key, not yet 1.5 s. */
    PENDING,
    /** The current key has been stable for ≥ 1.5 s. */
    DWELLED,
}

/** Why the dwell clock last restarted (counters only; never text). */
enum class DwellResetCause { NONE, SCROLL, WINDOW, TEXT_CHANGED, GAP, LEAVE }

data class DwellStatus(
    val phase: DwellPhase,
    /** Stability key of the content being dwelled on (a hash, never text); null in IDLE / RESET. */
    val key: String?,
    /** Monotonic ms the 1.5 s count from; null in IDLE. */
    val startAt: Long?,
    /** Continuous dwell so far at the observation time (0 when not observing). */
    val dwellMs: Long,
    /** True exactly once per (key, startAt): the first observation that reached [DwellConfig.minDwellMs]. */
    val qualifiedNow: Boolean,
    /** No scroll event within [DwellConfig.scrollSettleMs] before the observation. */
    val settled: Boolean,
    /** When the host should read again for this key to qualify (null when DWELLED or nothing observed). */
    val nextCheckAt: Long?,
    val lastReset: DwellResetCause,
)

class DwellGate(val config: DwellConfig = DwellConfig()) {
    private var startAt: Long? = null
    private var resetAt: Long? = null
    private var lastScrollAt: Long? = null
    private var window: String? = null
    private var obsKey: String? = null
    private var obsAt: Long? = null
    private var qualified: Pair<String, Long>? = null
    private var cause: DwellResetCause = DwellResetCause.NONE

    /** The dwell state without a new observation. */
    val phase: DwellPhase get() = when {
        startAt == null -> DwellPhase.IDLE
        obsKey == null -> DwellPhase.RESET
        qualified?.let { it.first == obsKey && it.second == startAt } == true -> DwellPhase.DWELLED
        else -> DwellPhase.PENDING
    }

    /** A scroll event of the read app at [at]: the user is not dwelling; the 1.5 s restart from here. */
    fun onScroll(at: Long) {
        lastScrollAt = at
        reset(at, DwellResetCause.SCROLL)
    }

    /** The window in front is [windowKey] (any opaque id: window id + package). A different window restarts the dwell. */
    fun onWindow(windowKey: String, at: Long) {
        if (windowKey == window) return
        window = windowKey
        reset(at, DwellResetCause.WINDOW)
    }

    /** A window event whose new window identity is not known yet (TYPE_WINDOW_STATE_CHANGED before the next read). */
    fun onWindowChange(at: Long) {
        window = null
        reset(at, DwellResetCause.WINDOW)
    }

    /** Nothing in front may be read any more (screen off, other app, Pause / Stop, consent gone): forget everything. */
    fun leave() {
        startAt = null; resetAt = null; lastScrollAt = null; window = null
        obsKey = null; obsAt = null; qualified = null; cause = DwellResetCause.LEAVE
    }

    /** A read of the visible content at [at] whose stability key is [key]. */
    fun onObservation(key: String, at: Long): DwellStatus {
        val r = resetAt
        val prevAt = obsAt
        val afterReset = prevAt != null && (r == null || prevAt >= r)
        when {
            startAt == null -> { startAt = at; cause = DwellResetCause.NONE } // first read ever: dwell from now
            !afterReset -> Unit // first read after a scroll / window reset: the content has been shown since the reset
            at - prevAt > config.maxObservationGapMs -> { startAt = at; cause = DwellResetCause.GAP }
            key != obsKey -> { startAt = at; cause = DwellResetCause.TEXT_CHANGED }
        }
        obsKey = key
        obsAt = at
        val start = startAt!!
        val dwell = (at - start).coerceAtLeast(0)
        val settled = lastScrollAt?.let { at - it >= config.scrollSettleMs } ?: true
        val reached = dwell >= config.minDwellMs
        val first = reached && qualified != (key to start)
        if (first) qualified = key to start
        return DwellStatus(
            phase = if (reached) DwellPhase.DWELLED else DwellPhase.PENDING,
            key = key, startAt = start, dwellMs = dwell, qualifiedNow = first, settled = settled,
            nextCheckAt = if (reached) null else start + config.minDwellMs, lastReset = cause,
        )
    }

    private fun reset(at: Long, why: DwellResetCause) {
        startAt = at
        resetAt = at
        obsKey = null
        qualified = null
        cause = why
    }
}

package com.cognitivefirewall.android.platform.accessibility

import android.view.accessibility.AccessibilityEvent
import com.cognitivefirewall.android.core.contracts.DEFAULT_MIN_DWELL_MS
import com.cognitivefirewall.android.core.gating.DEFAULT_ELIGIBILITY_CONFIG

/*
 * When the reading companion reads the permitted app's node STRUCTURE (battery / perf). One guarded structure read
 * costs two getWindows() passes, one window root per application window, getRootInActiveWindow() and up to 400
 * getChild calls; reading per window event AND per 1 s tick for as long as a permitted app is in front would mean up
 * to ~400 binder calls a second while the user simply looks at a static page. So reads are EVENT-DRIVEN and
 * DWELL-ALIGNED:
 *
 *  - Nothing at all is scheduled unless a permitted app is in front (a fresh `scan` decision on the main thread).
 *    Leaving it (another app, a blocked app, Pause/Stop, screen off or locked, no engine) cancels everything.
 *  - Content events (TYPE_WINDOW_CONTENT_CHANGED / TYPE_VIEW_SCROLLED, subscribed only while a permitted app is in
 *    front, see [ContentEventSubscription]) count only when the OS-provided event package IS the permitted app.
 *    A burst is debounced into ONE read after [Config.debounceMs] of quiet; while the user scrolls (rapid scrolling
 *    is not dwelling) the read waits [Config.scrollQuietMs] after the last scroll event. Continuous churn (video,
 *    animations) still gets a read at most [Config.maxEventWaitMs] / [Config.maxScrollWaitMs] after it began.
 *  - Dwell alignment: the ScanCoordinator qualifies an item after [DEFAULT_MIN_DWELL_MS] of continuous observation
 *    with gaps of at most `maxContentAgeMs` (3 s), and the first read after entering an app only establishes
 *    foreground stability. So a NEW item key gets follow-up reads every [Config.dwellFollowUpMs] until it has been
 *    seen for long enough to qualify, then reads STOP ("settled").
 *  - Keep-fresh: while the pipeline still processes an item (OCR, model run), the coordinator re-checks that the
 *    item is still on screen (`isStillQualified`, last observation ≤ 3 s old). One cheap probe [Config.keepFreshMs]
 *    after settling asks the pipeline whether it is busy; only then is another read made, bounded by
 *    [Config.maxKeepFreshMs]. An idle pipeline means no further reads until the next event.
 *  - A read that finds no item is retried at most [Config.maxEmptyRetries] times ([Config.emptyRetryMs] apart):
 *    a freshly launched window may still be animating in or laying out.
 *  - While the user scrolls, dwell follow-ups and keep-fresh reads wait for the read after the scrolling.
 *  - Never two reads closer than [Config.minIntervalMs].
 *
 * Pure (no Android, no clock): monotonic milliseconds are passed in. Confined to the service's main thread.
 */
class ReadCadence(private val config: Config = Config()) {
    data class Config(
        val debounceMs: Long = 400,
        val scrollQuietMs: Long = 600,
        val maxEventWaitMs: Long = 2_000,
        val maxScrollWaitMs: Long = 5_000,
        val minIntervalMs: Long = 500,
        val dwellFollowUpMs: Long = 800,
        /** A key first seen by the first read after entering the app: that read only establishes stability. */
        val enterDwellSpanMs: Long = 800 + DEFAULT_MIN_DWELL_MS + 100,
        /** Any later new key: its first read already counts toward the dwell. */
        val dwellSpanMs: Long = DEFAULT_MIN_DWELL_MS + 100,
        val maxDwellFollowUps: Int = 6,
        val keepFreshMs: Long = 1_500,
        val maxKeepFreshMs: Long = 30_000,
        /**
         * A read that found no item (window still animating in, guard refused a changing tree, layout not done) is
         * retried this often before reads wait for the next event (a freshly launched app can be read before its
         * content exists and then never again until the user touches it).
         */
        val emptyRetryMs: Long = 1_000,
        val maxEmptyRetries: Int = 2,
        /** Production reading sessions read only settled screens, including during a long continuous scroll. */
        val requireScrollSettle: Boolean = false,
    ) {
        init {
            require(debounceMs >= 0 && scrollQuietMs >= 0 && minIntervalMs >= 0)
            require(dwellFollowUpMs > 0 && keepFreshMs > 0)
            // Observation gaps must stay inside the coordinator's continuity window, or dwell restarts forever.
            require(dwellFollowUpMs < DEFAULT_ELIGIBILITY_CONFIG.maxContentAgeMs && keepFreshMs < DEFAULT_ELIGIBILITY_CONFIG.maxContentAgeMs)
            require(maxDwellFollowUps >= 1 && maxEmptyRetries >= 0 && emptyRetryMs > 0)
        }
    }

    enum class Reason { EVENT, DWELL, KEEP_FRESH }

    /** The permitted package reads may happen for; null = nothing in front may be read (no timers at all). */
    var activePackage: String? = null
        private set

    /** Whether content/scroll events should be delivered by the OS at all right now. */
    val wantsContentEvents: Boolean get() = activePackage != null

    private var pendingSince: Long? = null
    private var lastEventAt: Long? = null
    private var lastScrollAt: Long? = null
    private var lastReadAt: Long? = null
    private var readsSinceEnter = 0
    private var trackedKey: String? = null
    private var trackedSince: Long = 0
    private var trackedFromEnterRead = false
    private var followUps = 0
    private var emptyRetries = 0
    private var dwellDueAt: Long? = null
    private var keepFreshAt: Long? = null
    private var keepFreshUntil: Long? = null

    /** A fresh window sample says [pkg] is the permitted foreground app (scan). Entering it schedules one read. */
    fun onPermittedForeground(pkg: String, now: Long) {
        if (pkg != activePackage) {
            leave()
            activePackage = pkg
        }
        markEvent(now, scroll = false)
    }

    /** A content/scroll event. Returns false (ignored) unless it comes from the active permitted package. */
    fun onContentEvent(eventPackage: String?, scroll: Boolean, now: Long): Boolean {
        val active = activePackage ?: return false
        if (eventPackage != active) return false
        markEvent(now, scroll)
        return true
    }

    /** Nothing in front may be read (other app, blocked app, gates closed, screen off): forget everything. */
    fun leave() {
        activePackage = null
        pendingSince = null
        lastEventAt = null
        lastScrollAt = null
        lastReadAt = null
        readsSinceEnter = 0
        trackedKey = null
        trackedSince = 0
        trackedFromEnterRead = false
        followUps = 0
        emptyRetries = 0
        dwellDueAt = null
        keepFreshAt = null
        keepFreshUntil = null
    }

    private fun markEvent(now: Long, scroll: Boolean) {
        emptyRetries = 0
        if (pendingSince == null) pendingSince = now
        lastEventAt = now
        if (scroll) lastScrollAt = now
    }

    private fun eventDueAt(): Long? {
        val since = pendingSince ?: return null
        val last = lastEventAt ?: since
        val scroll = lastScrollAt
        val quiet = if (scroll != null) maxOf(last + config.debounceMs, scroll + config.scrollQuietMs) else last + config.debounceMs
        if (config.requireScrollSettle && scroll != null) return quiet
        val cap = since + if (scroll != null) config.maxScrollWaitMs else config.maxEventWaitMs
        return minOf(quiet, cap)
    }

    private fun floor(at: Long): Long {
        val last = lastReadAt ?: return at
        return maxOf(at, last + config.minIntervalMs)
    }

    // While the user is scrolling nothing can dwell: follow-ups and keep-fresh reads wait for the scroll read.
    private val scrolling: Boolean get() = lastScrollAt != null

    private fun dwellDue(): Long? = if (scrolling) null else dwellDueAt

    private fun keepFreshDue(): Long? = if (scrolling) null else keepFreshAt

    /** When the next timer should fire; null = no timer (nothing to read until an event arrives). */
    fun nextAt(): Long? {
        if (activePackage == null) return null
        val due = listOfNotNull(eventDueAt(), dwellDue(), keepFreshDue()).minOrNull() ?: return null
        return floor(due)
    }

    /** What a timer firing at [now] should do (null: nothing due yet). EVENT and DWELL beat KEEP_FRESH. */
    fun reasonAt(now: Long): Reason? {
        if (activePackage == null) return null
        fun due(at: Long?): Boolean = at != null && floor(at) <= now
        return when {
            due(eventDueAt()) -> Reason.EVENT
            due(dwellDue()) -> Reason.DWELL
            due(keepFreshDue()) -> Reason.KEEP_FRESH
            else -> null
        }
    }

    /** The keep-fresh probe found the pipeline idle: the item is done, stop reading until the next event. */
    fun onPipelineIdle() {
        keepFreshAt = null
        keepFreshUntil = null
    }

    /**
     * A structure read happened at [now] (the sample time) and submitted [itemKey] (null: no item, e.g. no text or
     * no target window). Consumes pending events and plans the dwell follow-ups / keep-fresh probe.
     */
    fun onRead(now: Long, itemKey: String?) {
        if (activePackage == null) return
        val firstAfterEnter = readsSinceEnter == 0
        readsSinceEnter++
        lastReadAt = now
        pendingSince = null
        lastEventAt = null
        lastScrollAt = null
        if (itemKey == null) {
            trackedKey = null
            keepFreshAt = null
            keepFreshUntil = null
            dwellDueAt = if (emptyRetries < config.maxEmptyRetries) {
                emptyRetries++
                now + config.emptyRetryMs
            } else {
                null
            }
            return
        }
        emptyRetries = 0
        if (itemKey != trackedKey) {
            trackedKey = itemKey
            trackedSince = now
            trackedFromEnterRead = firstAfterEnter
            followUps = 0
            dwellDueAt = now + config.dwellFollowUpMs
            keepFreshAt = null
            keepFreshUntil = null
            return
        }
        val need = if (trackedFromEnterRead) config.enterDwellSpanMs else config.dwellSpanMs
        if (now - trackedSince >= need || followUps >= config.maxDwellFollowUps) {
            // Settled: the item has been visible long enough to qualify. One probe decides whether to keep it fresh.
            dwellDueAt = null
            val until = keepFreshUntil ?: (now + config.maxKeepFreshMs).also { keepFreshUntil = it }
            val probe = now + config.keepFreshMs
            keepFreshAt = if (probe <= until) probe else null
        } else {
            followUps++
            dwellDueAt = now + config.dwellFollowUpMs
        }
    }
}

/**
 * The service's event subscription. The static XML config asks only for window METADATA events; content-changed
 * and scrolled events are added at runtime ONLY while a permitted app is in front (setServiceInfo), so a
 * non-permitted foreground app never wakes this process with its content churn.
 */
object ContentEventSubscription {
    const val METADATA_EVENTS: Int = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED
    const val CONTENT_EVENTS: Int = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED

    fun eventTypes(current: Int, wantContent: Boolean): Int =
        if (wantContent) current or METADATA_EVENTS or CONTENT_EVENTS else (current or METADATA_EVENTS) and CONTENT_EVENTS.inv()

    fun isContentEvent(type: Int): Boolean = type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED || type == AccessibilityEvent.TYPE_VIEW_SCROLLED
}

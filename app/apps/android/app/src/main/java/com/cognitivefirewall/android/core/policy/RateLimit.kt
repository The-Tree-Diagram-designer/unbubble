package com.cognitivefirewall.android.core.policy

import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_RATE_LIMIT

/*
 * Port of the TypeScript reference alert and nudge rate limits.
 *
 * Limiters store event timestamps only (epoch ms from an injected clock). An event at `t` counts while
 * `now < t + windowMs`. A timestamp in the future (clock moved back) is re-anchored to `now`: it counts for one
 * more full window, never for the size of the skew. Denied attempts are not recorded. Kotlin clocks are `Long`
 * (always finite), so the TS non-finite-clock branch cannot occur. Not thread-safe: confine to one thread.
 */

typealias WallClock = () -> Long

data class RateLimitRule(val name: String, val windowMs: Long, val max: Int) {
    init {
        require(windowMs > 0) { "$name: windowMs must be positive" }
        require(max >= 0) { "$name: max must be a non-negative integer" }
    }
}

data class RateLimitVerdict(
    val allowed: Boolean,
    /** 0 when allowed; otherwise the wait until every rule would allow one more event. */
    val retryAfterMs: Long,
    /** Rule causing the longest wait, or null when allowed. */
    val rule: String?,
)

private val ALLOWED = RateLimitVerdict(true, 0, null)

class SlidingWindowLimiter(val rule: RateLimitRule, private val clock: WallClock) {
    private var events = ArrayList<Long>()

    fun check(): RateLimitVerdict {
        val now = clock()
        prune(now)
        if (events.size < rule.max) return ALLOWED
        // The (size - max + 1)-th oldest event must expire before one more fits.
        val blocking = events.getOrNull(events.size - rule.max)
        val retry = if (blocking == null) rule.windowMs else maxOf(1L, blocking + rule.windowMs - now)
        return RateLimitVerdict(false, retry, rule.name)
    }

    fun record() {
        val now = clock()
        prune(now)
        events.add(now)
        events.sort()
        val keep = maxOf(1, rule.max)
        if (events.size > keep) events = ArrayList(events.subList(events.size - keep, events.size))
    }

    fun tryAcquire(): RateLimitVerdict = check().also { if (it.allowed) record() }

    fun count(): Int {
        prune(clock())
        return events.size
    }

    fun reset() = events.clear()

    private fun prune(now: Long) {
        val last = events.lastOrNull()
        if (last != null && last > now) events = ArrayList(events.map { minOf(it, now) })
        val cutoff = now - rule.windowMs
        var drop = 0
        while (drop < events.size && events[drop] <= cutoff) drop++
        if (drop > 0) events = ArrayList(events.subList(drop, events.size))
    }
}

/** All rules must allow; recording consumes one slot in every rule. */
open class ComposedRateLimiter(rules: List<RateLimitRule>, clock: WallClock) {
    private val limiters = rules.map { SlidingWindowLimiter(it, clock) }

    fun check(): RateLimitVerdict {
        var worst = ALLOWED
        for (l in limiters) {
            val v = l.check()
            if (!v.allowed && (worst.allowed || v.retryAfterMs > worst.retryAfterMs)) worst = v
        }
        return worst
    }

    fun record() = limiters.forEach { it.record() }

    fun tryAcquire(): RateLimitVerdict = check().also { if (it.allowed) record() }

    fun reset() = limiters.forEach { it.reset() }
}

/** "At most one per minIntervalMs, maxPerWindow per windowMs, maxPerDay per rolling 24 h". */
data class ThrottleConfig(val minIntervalMs: Long, val windowMs: Long, val maxPerWindow: Int, val maxPerDay: Int) {
    init {
        require(minIntervalMs >= 0 && windowMs > 0 && maxPerWindow >= 0 && maxPerDay >= 0) { "invalid throttle config" }
    }
}

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS
private const val DAY_MS = 24 * HOUR_MS

/** Starting parameters (measure before tuning), not validated values. */
val DEFAULT_ALERT_THROTTLE: ThrottleConfig = ThrottleConfig(minIntervalMs = 30_000, windowMs = 10 * MINUTE_MS, maxPerWindow = 4, maxPerDay = 20)

val DEFAULT_PROMPT_THROTTLE: ThrottleConfig = ThrottleConfig(minIntervalMs = 5 * MINUTE_MS, windowMs = 60 * MINUTE_MS, maxPerWindow = 3, maxPerDay = 6)

fun throttleRules(c: ThrottleConfig): List<RateLimitRule> = buildList {
    if (c.minIntervalMs > 0) add(RateLimitRule("min_interval", c.minIntervalMs, 1))
    add(RateLimitRule("window", c.windowMs, c.maxPerWindow))
    add(RateLimitRule("daily", DAY_MS, c.maxPerDay))
}

/** Automatic alerts. check() before decideAlert, record() only after notifying. */
class AlertRateLimiter(clock: WallClock, config: ThrottleConfig = DEFAULT_ALERT_THROTTLE) : ComposedRateLimiter(throttleRules(config), clock)

class PromptRateLimiter(clock: WallClock, config: ThrottleConfig = DEFAULT_PROMPT_THROTTLE) : ComposedRateLimiter(throttleRules(config), clock)

data class RequestRateConfig(val maxPerMinute: Int = 20, val maxTrackedInstalls: Int = 10_000) {
    init {
        require(maxPerMinute >= 0 && maxTrackedInstalls > 0) { "invalid request rate config" }
    }
}

/** Per-install request rate (proxy-side in TS; kept for parity). Keys in memory only; idle pruned first, then LRU. */
class RequestRateLimiter(private val clock: WallClock, private val config: RequestRateConfig = RequestRateConfig()) {
    private val rule = RateLimitRule("per_minute", MINUTE_MS, config.maxPerMinute)
    private val limiters = LinkedHashMap<String, SlidingWindowLimiter>()

    fun check(installId: String): RateLimitVerdict = (limiters[installId] ?: SlidingWindowLimiter(rule, clock)).check()

    fun tryAcquire(installId: String): RateLimitVerdict = limiterFor(installId).tryAcquire()

    val trackedInstalls: Int get() = limiters.size

    private fun limiterFor(installId: String): SlidingWindowLimiter {
        limiters.remove(installId)?.let {
            limiters[installId] = it
            return it
        }
        if (limiters.size >= config.maxTrackedInstalls) limiters.entries.removeAll { it.value.count() == 0 }
        while (limiters.size >= config.maxTrackedInstalls) limiters.remove(limiters.keys.first())
        return SlidingWindowLimiter(rule, clock).also { limiters[installId] = it }
    }
}

// ---------------------------------------------------------------------------------------------
// nudgeRateLimit.ts
// ---------------------------------------------------------------------------------------------

data class NudgeThrottleConfig(
    /** 0 disables the minimum spacing rule. */
    val minIntervalMs: Long = DEFAULT_NUDGE_RATE_LIMIT.minIntervalMs,
    val maxPerHour: Int = DEFAULT_NUDGE_RATE_LIMIT.maxPerHour,
    /** How long "already nudged for this item" is remembered. */
    val itemMemoryMs: Long = 24 * HOUR_MS,
    /** Bound on remembered item keys (oldest forgotten first). */
    val maxRememberedItems: Int = 1024,
) {
    init {
        require(minIntervalMs >= 0 && maxPerHour >= 0 && itemMemoryMs > 0 && maxRememberedItems in 1..100_000) { "invalid nudge throttle config" }
    }
}

val DEFAULT_NUDGE_THROTTLE: NudgeThrottleConfig = NudgeThrottleConfig()

fun nudgeThrottleRules(c: NudgeThrottleConfig): List<RateLimitRule> = buildList {
    if (c.minIntervalMs > 0) add(RateLimitRule("min_interval", c.minIntervalMs, 1))
    add(RateLimitRule("hourly", HOUR_MS, c.maxPerHour))
}

/**
 * Instant-nudge throttle, separate from AlertRateLimiter: time rules + "once per stable item". Item keys are
 * opaque dedupe digests held in memory only. An empty key counts as already nudged (fail closed).
 */
class NudgeRateLimiter(private val clock: WallClock, val config: NudgeThrottleConfig = DEFAULT_NUDGE_THROTTLE) {
    private val time = ComposedRateLimiter(nudgeThrottleRules(config), clock)

    /** item key -> wall ms when nudged; insertion order = age. */
    private val items = LinkedHashMap<String, Long>()

    /** Time rules only (`min_interval`, `hourly`); never consumes. */
    fun check(): RateLimitVerdict = time.check()

    fun hasNudged(itemKey: String): Boolean {
        if (itemKey.isEmpty()) return true
        prune(clock())
        return itemKey in items
    }

    fun checkItem(itemKey: String): RateLimitVerdict =
        if (hasNudged(itemKey)) RateLimitVerdict(false, config.itemMemoryMs, "once_per_item") else check()

    /** Only after the nudge was actually delivered: consumes one slot and remembers the item. */
    fun record(itemKey: String) {
        if (itemKey.isEmpty()) return
        val now = clock()
        time.record()
        prune(now)
        items.remove(itemKey)
        items[itemKey] = now
        while (items.size > config.maxRememberedItems) items.remove(items.keys.first())
    }

    val rememberedItems: Int get() = items.size

    /** DISCARD_QUEUED_CONTENT / Stop: forget per-item memory; time slots are kept (no stop/start spam). */
    fun forgetItems() = items.clear()

    fun reset() {
        items.clear()
        time.reset()
    }

    private fun prune(now: Long) {
        val it = items.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val t = minOf(e.value, now)
            if (t != e.value) e.setValue(t)
            if (now >= t + config.itemMemoryMs) it.remove()
        }
    }
}

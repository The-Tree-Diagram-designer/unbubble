package com.cognitivefirewall.android.core.policy

import com.cognitivefirewall.android.core.contracts.UsageMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Staleness tracker, throttles, nudge limiter, budget, backoff, latency metrics. */
class ThrottlesAndGuardsTest {
    @Test
    fun trackerSettlesOnceAndFailsClosed() {
        val t = PendingRequestTracker()
        assertTrue(t.register("r1", "c1", 1, "app.a").isEmpty())
        assertEquals(listOf("r1"), t.register("r2", "c2", 1, "app.a")) // max 1 per view: superseded
        assertEquals(PendingSettleResult(false, PendingSettleReason.SUPERSEDED), t.settle("r1", 1, setOf("c1")))
        assertEquals(PendingSettleResult(true, PendingSettleReason.ACCEPTED), t.settle("r2", 1, setOf("c2"), CurrentApp.Is("app.a")))
        assertEquals(PendingSettleReason.ALREADY_SETTLED, t.settle("r2", 1, setOf("c2")).reason)
        assertEquals(PendingSettleReason.UNKNOWN_REQUEST, t.settle("nope", 1, emptySet()).reason)
        try {
            t.register("r2", "c", 1)
            error("reuse must throw")
        } catch (_: IllegalArgumentException) {
        }

        t.register("r3", "c3", 2, "app.a")
        assertEquals(PendingSettleReason.STALE_EPOCH, t.settle("r3", 3, setOf("c3")).reason)
        t.register("r4", "c4", 3, "app.a")
        assertEquals(PendingSettleReason.APP_CHANGED, t.settle("r4", 3, setOf("c4"), CurrentApp.Is(null)).reason)
        t.register("r5", "c5", 3, null)
        assertEquals(PendingSettleReason.APP_CHANGED, t.settle("r5", 3, setOf("c5"), CurrentApp.Is("app.a")).reason)
        t.register("r6", "c6", 3)
        assertEquals(PendingSettleReason.CONTENT_NOT_VISIBLE, t.settle("r6", 3, setOf("other")).reason)

        t.register("r7", "c7", 3)
        assertEquals(listOf("r7"), t.invalidateBelow(4))
        assertEquals(PendingSettleReason.EPOCH_INVALIDATED, t.settle("r7", 4, setOf("c7")).reason)
        assertEquals(listOf("r8"), t.register("r8", "c8", 3)) // below the floor: never sent
        t.register("r9", "c9", 4)
        assertTrue(t.hasPendingContent("c9"))
        assertEquals(listOf("r9"), t.onContentChanged("c9"))
        t.register("r10", "c10", 4)
        assertEquals(listOf("r10"), t.onAppChanged())
        assertEquals(PendingSettleReason.APP_CHANGED, t.settle("r10", 4, setOf("c10")).reason)
        t.register("r11", "c11", 4)
        assertTrue(t.abort("r11"))
        assertFalse(t.abort("r11"))
        assertEquals(PendingSettleReason.ABORTED, t.settle("r11", 4, setOf("c11")).reason)
        assertEquals(0, t.pendingCount)
    }

    @Test
    fun trackerRemembersAtMost256Outcomes() {
        val t = PendingRequestTracker()
        for (i in 0 until MAX_SETTLED_REQUESTS + 10) {
            t.register("r$i", "c$i", 0)
            t.abort("r$i")
        }
        assertEquals(PendingSettleReason.UNKNOWN_REQUEST, t.settle("r0", 0, emptySet()).reason)
        assertEquals(PendingSettleReason.ABORTED, t.settle("r${MAX_SETTLED_REQUESTS + 9}", 0, emptySet()).reason)
    }

    @Test
    fun alertAndPromptLimitersFollowTheTable() {
        var now = 1_000_000L
        val a = AlertRateLimiter({ now })
        assertTrue(a.tryAcquire().allowed)
        val blocked = a.check()
        assertFalse(blocked.allowed)
        assertEquals("min_interval", blocked.rule)
        assertEquals(30_000L, blocked.retryAfterMs)
        repeat(3) {
            now += 30_000
            assertTrue(a.tryAcquire().allowed)
        }
        now += 30_000
        val window = a.check()
        assertEquals("window", window.rule) // 4 per 10 min
        assertEquals(600_000L - 4 * 30_000L, window.retryAfterMs)
        // Clock moved back: re-anchored, never locked out for longer than one window.
        now -= 5_000_000
        assertTrue(a.check().retryAfterMs <= 600_000)
        val p = PromptRateLimiter({ now })
        assertTrue(p.tryAcquire().allowed)
        assertEquals("min_interval", p.check().rule)
        val rules = throttleRules(DEFAULT_ALERT_THROTTLE)
        assertEquals(listOf("min_interval", "window", "daily"), rules.map { it.name })
        assertEquals(listOf("window", "daily"), throttleRules(DEFAULT_ALERT_THROTTLE.copy(minIntervalMs = 0)).map { it.name })
        val zero = SlidingWindowLimiter(RateLimitRule("z", 1000, 0), { now })
        assertFalse(zero.check().allowed)
    }

    @Test
    fun requestRateLimiterPerInstall() {
        var now = 0L
        val r = RequestRateLimiter({ now }, RequestRateConfig(maxPerMinute = 2, maxTrackedInstalls = 2))
        assertTrue(r.tryAcquire("a").allowed)
        assertTrue(r.tryAcquire("a").allowed)
        assertEquals("per_minute", r.tryAcquire("a").rule)
        assertTrue(r.tryAcquire("b").allowed)
        assertTrue(r.tryAcquire("c").allowed) // evicts the LRU
        assertEquals(2, r.trackedInstalls)
        now += 60_000
        assertTrue(r.check("a").allowed)
    }

    @Test
    fun nudgeLimiterIsSeparateAndOncePerItem() {
        var now = 10_000_000L
        val n = NudgeRateLimiter({ now })
        assertTrue(n.check().allowed)
        assertFalse(n.hasNudged("k1"))
        n.record("k1")
        assertTrue(n.hasNudged("k1"))
        assertEquals(RateLimitVerdict(false, n.config.itemMemoryMs, "once_per_item"), n.checkItem("k1"))
        assertEquals("min_interval", n.check().rule)
        now += 120_000
        assertTrue(n.check().allowed)
        repeat(9) {
            n.record("k$it-x")
            now += 120_000
        }
        assertEquals("hourly", n.check().rule)
        assertTrue(n.hasNudged(""))
        n.forgetItems()
        assertFalse(n.hasNudged("k1"))
        assertFalse(n.check().allowed) // time slots are kept
        now += 24 * 60 * 60 * 1000L
        assertTrue(n.check().allowed)
        assertEquals(listOf("min_interval", "hourly"), nudgeThrottleRules(DEFAULT_NUDGE_THROTTLE).map { it.name })
        val small = NudgeRateLimiter({ now }, NudgeThrottleConfig(minIntervalMs = 0, maxRememberedItems = 2))
        small.record("a")
        small.record("b")
        small.record("c")
        assertFalse(small.hasNudged("a"))
        assertEquals(2, small.rememberedItems)
    }

    @Test
    fun budgetHardStopAndPricing() {
        var now = 86_400_000L * 20_000 + 5
        val b = DailyBudget({ now }, BudgetConfig(maxRequestsPerDay = 2, maxUsdPerDay = 0.00001))
        assertFalse(b.check().exhausted)
        b.recordUsage(UsageMeter(100, 0, 0.000004, "src"))
        assertEquals(0.000006, b.check().remainingUsd!!, 1e-12)
        b.recordUsage(UsageMeter(100, 0, 0.000007, "src"))
        val v = b.check()
        assertTrue(v.exhausted)
        assertEquals(BudgetExhaustedBy.REQUESTS, v.exhaustedBy)
        assertEquals((20_001L) * 86_400_000L, v.resetAtMs)
        now -= 10 // clock back: spent budget is never restored
        assertTrue(b.check().exhausted)
        now += 2 * 86_400_000L
        assertFalse(b.check().exhausted)
        b.recordUsage(UsageMeter(1, 0, null, null))
        assertNull(b.check().remainingUsd) // unpriced usage: unknown remainder
        b.recordUnreportedAttempts(0)
        b.recordUnreportedAttempts(1)
        assertTrue(b.check().exhausted)
        val usd = DailyBudget({ now }, BudgetConfig(10, 0.0))
        assertEquals(BudgetExhaustedBy.USD, usd.check().exhaustedBy)

        assertEquals(UsageMeter(1_000_000, 0, 0.042, "https://docs.typesafe.ai/models"), estimateCostUsd(1_000_000, 0, DEFAULT_PRICE_CONFIG))
        assertNull(estimateCostUsd(10, 0, DEFAULT_PRICE_CONFIG.copy(source = "")).estimatedCostUsd)
        assertNull(estimateCostUsd(10, 5, DEFAULT_PRICE_CONFIG.copy(usdPerMTokOutput = null)).estimatedCostUsd)
        assertEquals(0.0000042, estimateCostUsd(100, 0, DEFAULT_PRICE_CONFIG.copy(usdPerMTokOutput = null)).estimatedCostUsd!!, 1e-15)
    }

    @Test
    fun backoffAndRetryAfter() {
        assertEquals(2000L, computeBackoffMs(0, 2000, 300_000, { 1.0 }))
        assertEquals(16_000L, computeBackoffMs(3, 2000, 300_000, { 1.0 }))
        assertEquals(300_000L, computeBackoffMs(30, 2000, 300_000, { 1.0 }))
        assertEquals(300_000L, computeBackoffMs(500, 2000, 300_000, { 1.0 }))
        assertEquals(0L, computeBackoffMs(2, 2000, 300_000, { -3.0 }))
        assertEquals(4000L, computeBackoffMs(1, 2000, 300_000, { Double.NaN }))
        assertEquals(1000L, computeBackoffMs(0, 2000, 300_000, { 0.5 }))
        assertEquals(900_001L, computeBackoffMs(0, 2000, 300_000, { 0.0 }, retryAfterMs = 900_000.5))
        assertEquals(5000L, parseRetryAfterMs(" 5 ", 0))
        assertEquals(9_007_199_254_740_991L, parseRetryAfterMs("99999999999999999999", 0))
        assertNull(parseRetryAfterMs("-1", 0))
        assertNull(parseRetryAfterMs(null, 0))
        assertEquals(1000L, parseRetryAfterMs("Wed, 21 Oct 2015 07:28:01 GMT", 1_445_412_480_000L))
        assertEquals(0L, parseRetryAfterMs("Wed, 21 Oct 2015 07:28:01 GMT", 1_445_412_490_000L))
        assertNull(parseRetryAfterMs("not a date", 0))
        assertTrue(isRetryableStatus(429) && isRetryableStatus(529) && !isRetryableStatus(503))
    }

    @Test
    fun latencyPercentilesAreNearestRankPerStage() {
        val r = LatencyRecorder(capacity = 4)
        assertNull(r.summary(LatencyStage.NETWORK).p50)
        for (v in listOf(10.0, 20.0, 30.0, 40.0, 50.0)) r.record(LatencyStage.NETWORK, v) // ring keeps the last 4
        assertFalse(r.record(LatencyStage.NETWORK, -1.0))
        assertFalse(r.record(LatencyStage.NETWORK, Double.NaN))
        assertEquals(LatencySummary(30.0, 50.0, 4), r.summary(LatencyStage.NETWORK))
        assertEquals(0, r.summary(LatencyStage.QUALIFY).samples)
        val sorted = DoubleArray(750) { it.toDouble() }
        assertEquals(32.0, nearestRankPercentile(sorted, 4.4)!!, 0.0) // 4.4% of 750 is exactly rank 33
        assertEquals(0.0, nearestRankPercentile(sorted, 0.0)!!, 0.0)
        assertNull(nearestRankPercentile(sorted, 101.0))
        r.reset()
        assertEquals(0, r.summary(LatencyStage.NETWORK).samples)
    }
}

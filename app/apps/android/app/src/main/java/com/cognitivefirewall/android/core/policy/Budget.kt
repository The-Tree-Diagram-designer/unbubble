package com.cognitivefirewall.android.core.policy

import com.cognitivefirewall.android.core.contracts.UsageMeter
import kotlin.math.roundToLong

/*
 * Port of the TypeScript reference budget rules: cost estimates from provider-reported
 * tokens only, and the on-device daily hard stop for automatic scans (resets at the UTC day boundary; a clock
 * moving back never restores spent budget). Not thread-safe: confine to one thread.
 */

private const val DAY_MS = 24 * 60 * 60 * 1000L

/** USD per 1M tokens; null = unknown. A price without a source is treated as unknown. */
data class PriceConfig(val usdPerMTokInput: Double?, val usdPerMTokOutput: Double?, val source: String?, val checkedAt: String? = null)

/** Configuration (re-check the source before relying on it). */
val DEFAULT_PRICE_CONFIG: PriceConfig = PriceConfig(0.042, 0.0, "https://docs.typesafe.ai/models", "2026-10-15")

private fun isPrice(p: Double?): Boolean = p != null && p.isFinite() && p >= 0

/** round(x * 1e12) / 1e12: removes float noise without biasing totals. */
internal fun roundUsd(usd: Double): Double = (usd * 1e12).roundToLong() / 1e12

fun estimateCostUsd(inputTokens: Long, outputTokens: Long, price: PriceConfig): UsageMeter {
    require(inputTokens >= 0 && outputTokens >= 0) { "token counts must be non-negative integers reported by the provider" }
    val source = price.source.let { s -> if (s.isNullOrEmpty()) null else s.take(200) }
    val outputKnown = isPrice(price.usdPerMTokOutput) || outputTokens == 0L
    if (source == null || !isPrice(price.usdPerMTokInput) || !outputKnown) return UsageMeter(inputTokens, outputTokens, null, null)
    val outputPrice = if (isPrice(price.usdPerMTokOutput)) price.usdPerMTokOutput!! else 0.0
    val usd = (inputTokens * price.usdPerMTokInput!! + outputTokens * outputPrice) / 1_000_000
    return UsageMeter(inputTokens, outputTokens, roundUsd(usd), source)
}

data class BudgetConfig(val maxRequestsPerDay: Int, val maxUsdPerDay: Double?) {
    init {
        require(maxRequestsPerDay >= 0 && (maxUsdPerDay == null || (maxUsdPerDay.isFinite() && maxUsdPerDay >= 0))) { "invalid budget config" }
    }
}

/** Modest research defaults per install (starting parameters). */
val DEFAULT_INSTALL_BUDGET: BudgetConfig = BudgetConfig(maxRequestsPerDay = 300, maxUsdPerDay = 0.1)

enum class BudgetExhaustedBy { REQUESTS, USD }

data class BudgetVerdict(
    val exhausted: Boolean,
    val exhaustedBy: BudgetExhaustedBy?,
    val remainingRequests: Int,
    /** null without a USD cap OR when today's usage includes unpriced requests (never a fabricated figure). */
    val remainingUsd: Double?,
    val resetAtMs: Long,
)

data class BudgetSnapshot(
    val utcDay: Long,
    val requests: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val spentUsd: Double,
    val unpricedRequests: Int,
)

fun utcDayOf(epochMs: Long): Long = Math.floorDiv(epochMs, DAY_MS)

class DailyBudget(private val clock: WallClock, private val config: BudgetConfig = DEFAULT_INSTALL_BUDGET) {
    private var state = empty(utcDayOf(clock()))

    fun check(): BudgetVerdict {
        val s = current()
        val remainingRequests = maxOf(0, config.maxRequestsPerDay - s.requests)
        val cap = config.maxUsdPerDay
        val remainingUsd = if (cap == null || s.unpricedRequests > 0) null else maxOf(0.0, roundUsd(cap - s.spentUsd))
        val by = when {
            remainingRequests == 0 -> BudgetExhaustedBy.REQUESTS
            cap != null && s.spentUsd >= cap -> BudgetExhaustedBy.USD
            else -> null
        }
        return BudgetVerdict(by != null, by, remainingRequests, remainingUsd, (s.utcDay + 1) * DAY_MS)
    }

    /** One provider-reported call; `attempts` (< 1 → 1) counts possible billed retries against the request cap. */
    fun recordUsage(meter: UsageMeter, attempts: Int = 1) {
        val s = current()
        state = s.copy(
            requests = s.requests + maxOf(1, attempts),
            inputTokens = s.inputTokens + maxOf(0, meter.inputTokens),
            outputTokens = s.outputTokens + maxOf(0, meter.outputTokens),
            spentUsd = if (isPrice(meter.estimatedCostUsd)) roundUsd(s.spentUsd + meter.estimatedCostUsd!!) else s.spentUsd,
            unpricedRequests = if (isPrice(meter.estimatedCostUsd)) s.unpricedRequests else s.unpricedRequests + 1,
        )
    }

    /** Analysis calls that may have run without reported usage; non-positive counts are ignored. */
    fun recordUnreportedAttempts(attempts: Int) {
        if (attempts < 1) return
        val s = current()
        state = s.copy(requests = s.requests + attempts, unpricedRequests = s.unpricedRequests + attempts)
    }

    fun snapshot(): BudgetSnapshot = current()

    private fun current(): BudgetSnapshot {
        val day = utcDayOf(clock())
        if (day > state.utcDay) state = empty(day)
        return state
    }

    private companion object {
        fun empty(day: Long) = BudgetSnapshot(day, 0, 0, 0, 0.0, 0)
    }
}

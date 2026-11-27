package com.cognitivefirewall.android.core.policy

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow

/*
 * Port of the TypeScript reference backoff and metrics.
 */

private const val MAX_EXPONENT = 52

/** JEV_RETRYABLE_STATUSES. */
val JEV_RETRYABLE_STATUSES: Set<Int> = setOf(429, 529)

fun isRetryableStatus(status: Int): Boolean = status in JEV_RETRYABLE_STATUSES

/**
 * floor(jitter() * min(maxMs, baseMs * 2^n)) with n = clamp(attempt, 0, 52); jitter clamped to [0, 1] (NaN → 1);
 * raised to ceil(retryAfterMs) when finite and > 0 (may exceed maxMs: give up rather than retry early).
 */
fun computeBackoffMs(attempt: Int, baseMs: Long, maxMs: Long, jitter: () -> Double, retryAfterMs: Double? = null): Long {
    val base = maxOf(0L, baseMs).toDouble()
    val max = maxOf(0L, maxMs).toDouble()
    val n = attempt.coerceIn(0, MAX_EXPONENT)
    val ceiling = minOf(max, base * 2.0.pow(n))
    val raw = jitter()
    val j = if (raw.isNaN()) 1.0 else raw.coerceIn(0.0, 1.0)
    val jittered = floor(j * ceiling).toLong()
    return if (retryAfterMs != null && retryAfterMs.isFinite() && retryAfterMs > 0) maxOf(jittered, ceil(retryAfterMs).toLong()) else jittered
}

private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

/** HTTP Retry-After: delta-seconds (capped, never "infinite") or an HTTP-date relative to [nowMs]. */
fun parseRetryAfterMs(value: String?, nowMs: Long): Long? {
    val trimmed = value?.trim() ?: return null
    if (trimmed.isNotEmpty() && trimmed.all { it in '0'..'9' }) {
        val seconds = trimmed.toBigInteger()
        val ms = seconds.multiply(1000.toBigInteger())
        return if (ms > MAX_SAFE_INTEGER.toBigInteger()) MAX_SAFE_INTEGER else ms.toLong()
    }
    if (trimmed.none { it.isLetter() && it.code < 128 }) return null
    return try {
        val at = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        maxOf(0L, at - nowMs)
    } catch (_: DateTimeParseException) {
        null
    }
}

// ---------------------------------------------------------------------------------------------
// metrics.ts — latency per stage; durations only, never summed.
// ---------------------------------------------------------------------------------------------

/** Device stages plus the server-only `proxy` stage (never fed on the device). */
enum class LatencyStage(val wire: String) { QUALIFY("qualify"), EXTRACT("extract"), NETWORK("network"), DISPATCH("dispatch"), PROXY("proxy") }

data class LatencySummary(val p50: Double?, val p95: Double?, val samples: Int)

const val DEFAULT_LATENCY_CAPACITY: Int = 512

/** Nearest rank: value at rank max(1, ceil(round9(p * n / 100))) of the ascending samples; null when empty. */
fun nearestRankPercentile(sortedAscending: DoubleArray, p: Double): Double? {
    val n = sortedAscending.size
    if (n == 0 || !p.isFinite() || p < 0 || p > 100) return null
    // JS Number#toFixed(9): nearest of the exact binary value, ties to the larger (HALF_UP for p >= 0).
    val exact = java.math.BigDecimal(p * n / 100).setScale(9, java.math.RoundingMode.HALF_UP).toDouble()
    val rank = maxOf(1, ceil(exact).toInt())
    return sortedAscending[minOf(n, rank) - 1]
}

class LatencyRecorder(val capacity: Int = DEFAULT_LATENCY_CAPACITY) {
    private class Ring(capacity: Int) {
        val values = DoubleArray(capacity)
        var next = 0
        var size = 0

        fun push(v: Double) {
            values[next] = v
            next = (next + 1) % values.size
            size = minOf(size + 1, values.size)
        }

        fun sorted(): DoubleArray = values.copyOfRange(0, size).also { it.sort() }
    }

    private val rings = LatencyStage.entries.associateWith { Ring(capacity) }

    init {
        require(capacity >= 1) { "capacity must be a positive integer" }
    }

    /** False (nothing stored) for non-finite or negative durations. */
    fun record(stage: LatencyStage, durationMs: Double): Boolean {
        if (!durationMs.isFinite() || durationMs < 0) return false
        rings.getValue(stage).push(durationMs)
        return true
    }

    fun percentile(stage: LatencyStage, p: Double): Double? = nearestRankPercentile(rings.getValue(stage).sorted(), p)

    fun summary(stage: LatencyStage): LatencySummary {
        val s = rings.getValue(stage).sorted()
        return LatencySummary(nearestRankPercentile(s, 50.0), nearestRankPercentile(s, 95.0), s.size)
    }

    fun snapshot(): Map<LatencyStage, LatencySummary> = LatencyStage.entries.associateWith { summary(it) }

    fun reset() = rings.values.forEach {
        it.next = 0
        it.size = 0
    }
}

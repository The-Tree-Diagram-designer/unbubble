package com.cognitivefirewall.android.core.text

import kotlin.math.abs
import kotlin.math.floor

/*
 * Port of the TypeScript reference distance.ts: edit-distance helpers for OCR jitter
 * tolerance, over UTF-16 code units.
 */

/** Levenshtein distance; returns `limit + 1` as soon as the distance must exceed [limit]. */
internal fun editDistance(a: String, b: String, limit: Int = Int.MAX_VALUE / 2): Int {
    if (abs(a.length - b.length) > limit) return limit + 1
    var prev = IntArray(b.length + 1) { it }
    var cur = IntArray(b.length + 1)
    for (i in 1..a.length) {
        cur[0] = i
        var rowMin = i
        val ca = a[i - 1]
        for (j in 1..b.length) {
            val cost = if (ca == b[j - 1]) 0 else 1
            val v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            cur[j] = v
            if (v < rowMin) rowMin = v
        }
        if (rowMin > limit) return limit + 1
        val t = prev
        prev = cur
        cur = t
    }
    return prev[b.length]
}

internal data class PrefixDistance(val distance: Int, val length: Int)

/**
 * Smallest edit distance between [a] and any prefix of [b], with the length of that prefix
 * (shortest on ties). Answers "is `a` a jittered copy of the start of `b`?".
 */
internal fun prefixEditDistance(a: String, b: String): PrefixDistance {
    var prev = IntArray(b.length + 1) { it }
    var cur = IntArray(b.length + 1)
    for (i in 1..a.length) {
        cur[0] = i
        val ca = a[i - 1]
        for (j in 1..b.length) {
            val cost = if (ca == b[j - 1]) 0 else 1
            cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
        }
        val t = prev
        prev = cur
        cur = t
    }
    var best = PrefixDistance(prev[0], 0)
    for (j in 1..b.length) {
        if (prev[j] < best.distance) best = PrefixDistance(prev[j], j)
    }
    return best
}

/** Edits tolerated as "the same line" for a string of [length] code units (0 below 4 chars). */
internal fun jitterLimit(length: Int, ratio: Double): Int {
    if (length < 4) return 0
    return maxOf(1, floor(length * ratio).toInt())
}

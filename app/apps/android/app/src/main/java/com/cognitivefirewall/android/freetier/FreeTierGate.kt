package com.cognitivefirewall.android.freetier

import java.security.MessageDigest

/**
 * When the free tier may run the student at all (memory and battery). Every threshold is a field of
 * [FreeTierGateConfig]. The gates that the shared pipeline already applies BEFORE any transport are not repeated here: the
 * text must have stayed on screen continuously for EligibilityConfig.minDwellMs (default 1,500 ms, DEFAULT_MIN_DWELL_MS) with a
 * stable foreground (so scrolling text never qualifies), UI chrome and ad labels are stripped (core/text/Chrome.kt), chit-chat
 * and UI text are dropped by the claim-likeness prefilter, and each item is emitted once. On top of that this gate adds:
 *   - a text-hash cache, so a post is never judged twice (also across scroll-backs and restarts of the reading flow);
 *   - sponsored / ad posts are not judged;
 *   - a debounce (minimum interval between model runs) and a per-minute cap;
 *   - a pause under Battery Saver and below a battery floor (unless charging);
 *   - a token cap for very long posts (the encoder's max length) and an idle unload of the model (FreeTierBinding).
 * Pure Kotlin (no Android types): the power state is passed in.
 */
data class FreeTierGateConfig(
    val minIntervalMs: Long = 1_000,
    val maxRunsPerMinute: Int = 20,
    val batteryFloorPct: Int = 15,
    val pauseOnBatterySaver: Boolean = true,
    val runWhileCharging: Boolean = true,
    val cacheEntries: Int = 512,
    val skipSponsored: Boolean = true,
    /** Encoder token cap (the student was trained at 2,048). */
    val maxTokens: Int = 2048,
    /** Unload the model after this long without a run (reload takes ~3 s). 0 = never. */
    val idleUnloadMs: Long = 5 * 60_000,
)

class PowerState(val batterySaver: Boolean, val levelPct: Int, val charging: Boolean)

class FreeTierGate(val config: FreeTierGateConfig = FreeTierGateConfig(), private val clock: () -> Long = System::currentTimeMillis) {
    sealed class Decision {
        object Run : Decision()
        class Cached(val result: OnDeviceResult) : Decision()
        class Skip(val reason: String) : Decision()
    }

    private val cache = object : LinkedHashMap<String, OnDeviceResult>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OnDeviceResult>?) = size > config.cacheEntries
    }
    private var lastRunAt = Long.MIN_VALUE / 2
    private val runs = ArrayDeque<Long>()

    fun key(text: String, language: String?): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update((language ?: "").toByteArray()); md.update(0); md.update(text.toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Synchronized
    fun check(key: String, text: String, power: PowerState?): Decision {
        cache[key]?.let { return Decision.Cached(it) }
        if (config.skipSponsored && isSponsored(text)) return Decision.Skip("sponsored")
        if (power != null && !(config.runWhileCharging && power.charging)) {
            if (config.pauseOnBatterySaver && power.batterySaver) return Decision.Skip("battery_saver")
            if (power.levelPct in 0 until config.batteryFloorPct) return Decision.Skip("battery_low")
        }
        val now = clock()
        if (now - lastRunAt < config.minIntervalMs) return Decision.Skip("debounce")
        while (runs.isNotEmpty() && now - runs.first() >= 60_000) runs.removeFirst()
        if (runs.size >= config.maxRunsPerMinute) return Decision.Skip("rate")
        lastRunAt = now; runs.addLast(now)
        return Decision.Run
    }

    @Synchronized
    fun remember(key: String, result: OnDeviceResult) { cache[key] = result }

    companion object {
        private val SPONSORED = setOf("sponsored", "promoted", "ad", "advertisement", "paid partnership", "广告", "推广", "赞助", "赞助内容")
        /** A post that carries an ad label on a line of its own (platform chrome usually strips it before; this is the fallback). */
        fun isSponsored(text: String): Boolean = text.lineSequence().take(4).any { it.trim().trimEnd('·', '•', ' ').lowercase() in SPONSORED }
    }
}

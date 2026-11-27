package com.cognitivefirewall.android.freetier.runtime

import java.util.concurrent.atomic.AtomicLongArray

/** Resident memory of this process in bytes (VmRSS / VmHWM on Android, platform/ondevice/ProcessMemory.kt); -1 = unknown. */
interface MemorySampler {
    fun residentBytes(): Long
    /** The process's high-water mark since start (VmHWM), -1 = unknown. */
    fun peakBytes(): Long = -1
}

/**
 * Stage timings and memory of the on-device model chain, for the energy measurement: COUNTS
 * ONLY (a closed set of keys, numbers; no text, no app, no sentence, nothing per item that could identify content). Thread-safe.
 * Stages: normalize (cf-model-input-1 + piece / sentence split), tokenize (per layer), model (per layer: the ORT run), l2_load
 * (session creation), decode (outputs -> facts), law (decide + decideUnsure), analyze (the whole unit). Memory: the resident size
 * sampled after each model run and around each layer-2 load, and the process high-water mark at snapshot time.
 */
class ModelRunStats(private val memory: MemorySampler? = null) {
    enum class K {
        UNITS, PIECES, RUN_FAILED,
        L1_RUNS, L2_FORWARDED, L2_RUNS, L2_USED, L2_MODE_OFF, L2_SKIPPED_MEMORY, L2_LOAD_FAILED, L2_LOADS, L2_RELEASES, L2_FAILED,
        NORMALIZE_NS, TOKENIZE_L1_NS, TOKENIZE_L2_NS, MODEL_L1_NS, MODEL_L2_NS, L2_LOAD_NS, DECODE_NS, LAW_NS, ANALYZE_NS,
        MODEL_L1_NS_MAX, MODEL_L2_NS_MAX, L2_LOAD_NS_MAX, ANALYZE_NS_MAX,
        TOKENS_L1, TOKENS_L2, TOKENS_MAX,
        RSS_MAX_BYTES, RSS_BEFORE_L2_LOAD_MAX_BYTES, RSS_AFTER_L2_LOAD_MAX_BYTES,
        /** seg-1: pieces judged whole + in windows, windows judged, windows over max_windows (never judged), windows
         *  skipped by the memory gate, windows that failed, pieces whose merged answer came from a window. */
        SEG_PIECES, SEG_WINDOWS, SEG_WINDOWS_CAPPED, SEG_WINDOWS_SKIPPED, SEG_WINDOW_FAILED, SEG_FROM_WINDOW,
        /** seg-guard-266: window nudges below window_nudge_min_level left out of the merge. */
        SEG_WINDOW_GUARDED,
    }

    private val v = AtomicLongArray(K.entries.size)

    fun add(k: K, n: Long = 1) { v.addAndGet(k.ordinal, n) }
    fun max(k: K, n: Long) { while (true) { val c = v.get(k.ordinal); if (n <= c || v.compareAndSet(k.ordinal, c, n)) return } }

    /** Adds [ns] to [sum] and keeps the maximum in [maxKey]. */
    fun time(sum: K, ns: Long, maxKey: K? = null) { add(sum, ns); if (maxKey != null) max(maxKey, ns) }

    /** Samples the resident size into [K.RSS_MAX_BYTES] (and [also], e.g. around a layer-2 load). */
    fun sampleMemory(also: K? = null) {
        val r = memory?.residentBytes() ?: return
        if (r < 0) return
        max(K.RSS_MAX_BYTES, r); if (also != null) max(also, r)
    }

    /** All counters by lower-case name, plus `process_peak_bytes` (VmHWM) when known. */
    fun snapshot(): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for (k in K.entries) out[k.name.lowercase()] = v.get(k.ordinal)
        memory?.peakBytes()?.takeIf { it >= 0 }?.let { out["process_peak_bytes"] = it }
        return out
    }

    fun reset() { for (i in 0 until v.length()) v.set(i, 0) }

    override fun toString(): String = "ModelRunStats(units=${v.get(K.UNITS.ordinal)}, l2_used=${v.get(K.L2_USED.ordinal)})"
}

package com.cognitivefirewall.android.core.reading

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Energy and flow counters of the reading flow (what to measure on a test phone). COUNTS ONLY: a closed vocabulary
 * ([NAMES]); any other name is refused, so no code path can turn a counter into a channel for text, ids or apps. Local only:
 * nothing here is uploaded; the debug build may print [snapshot] for a measurement run. Thread-safe.
 *
 * How the energy test reads them: model_calls and model_ms_total over a timed reading
 * session give the model's share; analyses / observations and the skipped_* counters show how much the gates saved;
 * stitch_* how much the long-post path did; the model_ms_le_* histogram the per-call cost spread on that phone.
 */
class ReadingCounters {
    private val values = ConcurrentHashMap<String, AtomicLong>()

    fun count(name: String, by: Long = 1) {
        require(name in NAMES) { "unknown reading counter" }
        values.computeIfAbsent(name) { AtomicLong() }.addAndGet(by)
    }

    /** One analysis: [calls] student runs taking [nanos] in total. Records the total, the max and the per-call histogram. */
    fun model(calls: Int, nanos: Long) {
        if (calls <= 0) return
        count("model_calls", calls.toLong())
        val ms = nanos / 1_000_000
        count("model_ms_total", ms)
        values.computeIfAbsent("model_ms_max") { AtomicLong() }.accumulateAndGet(ms / calls, ::maxOf)
        val per = ms / calls
        count(BUCKETS.firstOrNull { per <= it.first }?.second ?: "model_ms_gt_2000", calls.toLong())
    }

    /** A decoder anomaly by its analyzer flag name (unknown names count as decode_other). */
    fun decodeFlag(flag: String, by: Int) {
        val n = "decode_$flag"
        count(if (n in NAMES) n else "decode_other", by.toLong())
    }

    fun get(name: String): Long = values[name]?.get() ?: 0

    /** Every counter (zeros included), in [NAMES] order. */
    fun snapshot(): Map<String, Long> = NAMES.associateWith { get(it) }

    fun reset() = values.clear()

    companion object {
        private val BUCKETS = listOf(50L to "model_ms_le_50", 100L to "model_ms_le_100", 200L to "model_ms_le_200", 500L to "model_ms_le_500",
            1_000L to "model_ms_le_1000", 2_000L to "model_ms_le_2000")

        val NAMES: List<String> = listOf(
            // reads and the dwell gate
            "observations", "dwell_qualified", "dwell_reset_scroll", "dwell_reset_window", "dwell_reset_text", "dwell_reset_gap",
            // why a read led to no model run
            "skipped_not_authorized", "skipped_not_dwelled", "skipped_not_settled", "skipped_no_claim", "skipped_no_new_text",
            "skipped_no_new_claim", "skipped_cap", "skipped_power", "skipped_seen", "skipped_literature_site", "skipped_literature_text",
            // long posts
            "sessions_opened", "sessions_ended_app", "sessions_ended_title", "sessions_ended_timeout", "sessions_ended_left",
            "stitch_appends", "stitch_sentences", "stitch_truncated", "units_single",
            // analyses and the model (energy)
            "analyses", "analysis_failed", "analysis_fake", "model_calls", "model_ms_total", "model_ms_max",
            "model_ms_le_50", "model_ms_le_100", "model_ms_le_200", "model_ms_le_500", "model_ms_le_1000", "model_ms_le_2000", "model_ms_gt_2000",
            // decoder anomalies (MultiClaimDecoder flags, OnDeviceUnitAnalyzer)
            "decode_count_exceeds_slots", "decode_pointer_out_of_range", "decode_duplicate_pointer", "decode_no_claim_sentence",
            "decode_law_or_decode_error", "decode_piece_failed", "decode_other",
            // segmented judging of long units (seg-1; OnDeviceUnitAnalyzer)
            "decode_seg_pieces", "decode_seg_windows", "decode_seg_windows_capped", "decode_seg_windows_skipped", "decode_seg_window_failed",
            "decode_seg_from_window", "decode_seg_window_guarded",
            // reminders
            "reminders_delivered", "reminders_held", "reminders_released", "reminders_dropped_unseen", "reminders_deduped", "reminders_fake",
            // "not right" marks
            "reminders_suppressed_wrong",
        )
    }
}

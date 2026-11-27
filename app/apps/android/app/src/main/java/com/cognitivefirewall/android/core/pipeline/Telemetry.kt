package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.wireName
import com.cognitivefirewall.android.core.policy.AlertDecisionReason
import com.cognitivefirewall.android.core.policy.LatencyRecorder
import com.cognitivefirewall.android.core.policy.LatencyStage
import com.cognitivefirewall.android.core.policy.LatencySummary
import com.cognitivefirewall.android.core.policy.NudgeDecisionReason
import com.cognitivefirewall.android.core.policy.OverlayDecisionReason
import com.cognitivefirewall.android.core.policy.PendingSettleReason
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/*
 * Port of the TypeScript reference telemetry.ts: closed counter vocabulary (telemetry = counters /
 * latency only). Names come from [PIPELINE_COUNTERS]; anything else is refused at runtime, so no code path can
 * turn a counter name into a channel for text or ids. Local only: nothing here is uploaded.
 */

private val BASE_COUNTERS = listOf(
    "observations",
    "ocr_invocations",
    "ocr_failed",
    "prompt_emitted",
    "app_change_invalidations",
    "ios_app_identity_ignored",
    "caption_buffered",
    "caption_claims_superseded",
    "quick_scan_sent",
    "quick_scan_aborted",
    "quick_scan_failed",
    "quick_scan_timeout",
    "quick_scan_invalid_response",
    "alert_dispatch_failed",
    "history_recorded",
    "history_rejected",
    "manual_requested",
    "manual_sent",
    "manual_completed",
    "manual_abstained",
    "manual_skipped_sensitive",
    "manual_unavailable",
    "manual_invalid_input",
    "manual_cancelled",
    "effects_applied",
    "requests_invalidated",
    "nudge_dispatch_failed",
    "overlay_dispatch_failed",
    "overlay_cleared",
    "digest_recorded",
    "digest_rejected",
    "digest_deleted",
    // Results on a topic the user turned off (counts only; never which topic)
    "digest_topic_disabled",
    "history_topic_disabled",
    "claim_prefilter_unavailable",
    "claim_prefilter_failed",
    "window_ocr_unverified",
    "window_ocr_discarded",
    // Kotlin-only (no literary work is read): items dropped as literature (counts only)
    "claim_prefilter_literature",
    "article_literature_skipped",
    // Kotlin-only (the reading flow on the real read path; counts only)
    "reading_reads",
    "reading_ocr_reads",
    "video_subtitle_reads",
    "reading_sensitive_skipped",
    "reading_flow_cleared",
)

/** PIPELINE_COUNTERS: the closed vocabulary (same strings and order as TS). */
val PIPELINE_COUNTERS: List<String> = BASE_COUNTERS +
    AutomaticDropReason.entries.map { "dropped_${it.wireName()}" } +
    AutomaticSkipReason.entries.map { "skipped_${it.wireName()}" } +
    PendingSettleReason.entries.map { "result_${it.wireName()}" } +
    AlertDecisionReason.entries.map { "alert_${it.wireName()}" } +
    NudgeDecisionReason.entries.map { "nudge_${it.wireName()}" } +
    OverlayDecisionReason.entries.map { "overlay_${it.wireName()}" }

private val COUNTER_SET: Set<String> = PIPELINE_COUNTERS.toHashSet()

fun isPipelineCounter(name: String): Boolean = name in COUNTER_SET

enum class LatencyOrigin { AUTOMATIC, MANUAL }

/** Receives ONLY counter names from the closed vocabulary and stage durations. Never text or ids. */
interface TelemetrySink {
    fun counter(name: String, increment: Long)

    fun latency(origin: LatencyOrigin, stage: LatencyStage, durationMs: Long)
}

data class PipelineMetrics(
    val counters: Map<String, Long>,
    val automatic: Map<LatencyStage, LatencySummary>,
    val manual: Map<LatencyStage, LatencySummary>,
)

/** Local counters + per-stage latency, forwarded to an optional sink. Sink failures never break scanning. */
class PipelineTelemetry(private val sink: TelemetrySink? = null) {
    private val counters = ConcurrentHashMap<String, AtomicLong>()
    private val automatic = LatencyRecorder()
    private val manual = LatencyRecorder()

    fun count(name: String, increment: Long = 1) {
        if (!isPipelineCounter(name) || increment <= 0) return
        counters.getOrPut(name) { AtomicLong() }.addAndGet(increment)
        try {
            sink?.counter(name, increment)
        } catch (_: RuntimeException) {
            // best effort
        }
    }

    fun latency(origin: LatencyOrigin, stage: LatencyStage, durationMs: Long) {
        val recorder = if (origin == LatencyOrigin.MANUAL) manual else automatic
        val ok = synchronized(recorder) { recorder.record(stage, durationMs.toDouble()) }
        if (!ok) return
        try {
            sink?.latency(origin, stage, durationMs)
        } catch (_: RuntimeException) {
            // best effort
        }
    }

    operator fun get(name: String): Long = counters[name]?.get() ?: 0L

    fun counterSnapshot(): Map<String, Long> = counters.mapValues { it.value.get() }.toSortedMap()

    fun snapshot(): PipelineMetrics = PipelineMetrics(
        counterSnapshot(),
        synchronized(automatic) { automatic.snapshot() },
        synchronized(manual) { manual.snapshot() },
    )
}

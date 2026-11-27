package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.gating.DEFAULT_ELIGIBILITY_CONFIG
import com.cognitivefirewall.android.core.gating.EligibilityConfig
import com.cognitivefirewall.android.core.policy.BudgetConfig
import com.cognitivefirewall.android.core.policy.DEFAULT_ALERT_THROTTLE
import com.cognitivefirewall.android.core.policy.DEFAULT_INSTALL_BUDGET
import com.cognitivefirewall.android.core.policy.DEFAULT_NUDGE_THROTTLE
import com.cognitivefirewall.android.core.policy.NudgeThrottleConfig
import com.cognitivefirewall.android.core.policy.ThrottleConfig
import com.cognitivefirewall.android.core.scoring.SCORING_THRESHOLDS
import com.cognitivefirewall.android.core.scoring.ScoringThresholds
import com.cognitivefirewall.android.core.text.DEFAULT_CAPTION_JITTER_RATIO
import com.cognitivefirewall.android.core.text.DEFAULT_CAPTION_MAX_CLAIM_CHARS
import com.cognitivefirewall.android.core.text.DEFAULT_CAPTION_SILENCE_GAP_MS
import com.cognitivefirewall.android.core.text.DEFAULT_MAX_CLAIM_SENTENCES

/*
 * Port of the TypeScript reference pipeline config. All values are STARTING parameters.
 */

private const val MINUTE_MS = 60_000L

/** Which automatic results leave a history row. ALERTS = shown to the user: a notification, a delivered instant nudge or an
 *  overlay label / chip. */
enum class AutomaticHistoryPolicy { ALERTS, SETTLED, NONE }

data class CacheConfig(val ttlMs: Long, val maxEntries: Int) {
    init {
        require(ttlMs > 0 && maxEntries in 1..100_000) { "invalid cache config" }
    }
}

data class BackoffConfig(val baseMs: Long = 2000, val maxMs: Long = 5 * MINUTE_MS) {
    init {
        require(baseMs >= 0 && maxMs >= 0) { "invalid backoff config" }
    }
}

data class HistoryPolicyConfig(val recordAutomatic: AutomaticHistoryPolicy = AutomaticHistoryPolicy.ALERTS, val recordManual: Boolean = true)

data class CaptionConfig(
    val silenceGapMs: Long = DEFAULT_CAPTION_SILENCE_GAP_MS,
    val maxClaimChars: Int = DEFAULT_CAPTION_MAX_CLAIM_CHARS,
    val jitterRatio: Double = DEFAULT_CAPTION_JITTER_RATIO,
)

data class ScanCoordinatorConfig(
    val locale: UiLocale = UiLocale.EN_US,
    /** Quick scan / manual analyze give up after this (degrade silently, never block browsing). */
    val networkTimeoutMs: Long = 8000,
    /** "Do not send the same claim + app + session again". */
    val scanDedupe: CacheConfig = CacheConfig(10 * MINUTE_MS, 512),
    /** "Warn no more than once per stable content item". */
    val warnDedupe: CacheConfig = CacheConfig(60 * MINUTE_MS, 512),
    val completedItemMemory: Int = 256,
    val backoff: BackoffConfig = BackoffConfig(),
    val history: HistoryPolicyConfig = HistoryPolicyConfig(),
    /** Claim prefilter: at most this many assertion-like sentences are sent. */
    val claimMaxSentences: Int = DEFAULT_MAX_CLAIM_SENTENCES,
    /** Overlay labels: "once per stable item" window. */
    val labelDedupe: CacheConfig = CacheConfig(60 * MINUTE_MS, 512),
    val eligibility: EligibilityConfig = DEFAULT_ELIGIBILITY_CONFIG,
    val alertThrottle: ThrottleConfig = DEFAULT_ALERT_THROTTLE,
    val nudgeThrottle: NudgeThrottleConfig = DEFAULT_NUDGE_THROTTLE,
    val scoringThresholds: ScoringThresholds = SCORING_THRESHOLDS,
    /** On-device daily hard stop for AUTOMATIC scans; null disables. */
    val budget: BudgetConfig? = DEFAULT_INSTALL_BUDGET,
    val captions: CaptionConfig = CaptionConfig(),
) {
    init {
        require(networkTimeoutMs in 1..120_000) { "networkTimeoutMs out of range" }
        require(completedItemMemory in 1..10_000) { "completedItemMemory out of range" }
        require(claimMaxSentences in 1..50) { "claimMaxSentences out of range" }
    }
}

val DEFAULT_SCAN_COORDINATOR_CONFIG: ScanCoordinatorConfig = ScanCoordinatorConfig()

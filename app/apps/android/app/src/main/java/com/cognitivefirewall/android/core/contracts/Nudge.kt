@file:OptIn(ExperimentalSerializationApi::class)

package com.cognitivefirewall.android.core.contracts

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/*
 * Mirror of the TypeScript nudge contracts: epistemic nudges and the on-device reading digest.
 * Literal values and defaults are the cross-platform protocol.
 *
 * Nothing in this file is ever uploaded: no API accepts nudge preferences or digest data, and neither
 * schema has a free-text slot (no content, URL or self-question text can be stored in them).
 */

/**
 * User-selectable topics: the order of the topic list in onboarding and Settings (TOPIC_DISPLAY_ORDER). Every [Topic] exactly
 * once. Display names: scoring TOPIC_LABELS. A topic is a coarse
 * subject, never a stance. Declared first: [NudgePreferences]' default reads it.
 */
val TOPIC_DISPLAY_ORDER: List<Topic> = listOf(
    Topic.POLITICS_GOVERNMENT,
    Topic.INTERNATIONAL,
    Topic.ECONOMY_FINANCE,
    Topic.HEALTH_MEDICINE,
    Topic.SCIENCE_TECHNOLOGY,
    Topic.SOCIETY_PUBLIC_SAFETY,
    Topic.ENVIRONMENT,
    Topic.CULTURE_ENTERTAINMENT,
    Topic.SPORTS,
    Topic.PERSONAL_LIFE,
    Topic.OTHER,
)

/**
 * SERIOUS_NEWS_TOPICS: the "Serious news only" shortcut (for example: keep politics, international, health…; turn
 * gossip off). Offered as a one-tap preset; never applied without the user choosing it.
 */
val SERIOUS_NEWS_TOPICS: List<Topic> = listOf(
    Topic.POLITICS_GOVERNMENT,
    Topic.INTERNATIONAL,
    Topic.ECONOMY_FINANCE,
    Topic.HEALTH_MEDICINE,
    Topic.SOCIETY_PUBLIC_SAFETY,
)

/**
 * The topic a result is filed under for topic filtering: its coarse `topic`, or OTHER when it is null (not assessed: abstention,
 * rubric v1). TS `effectiveTopic` also maps unknown codes to `other`; a decoded Kotlin [Topic] is always known (see
 * [effectiveTopicOfWire] for raw codes).
 */
fun effectiveTopic(topic: Topic?): Topic = topic ?: Topic.OTHER

/** effectiveTopic for a raw wire code (vectors, stored values): unknown or null → OTHER. */
fun effectiveTopicOfWire(code: String?): Topic = Topic.entries.firstOrNull { it.wireName() == code } ?: Topic.OTHER

/**
 * Does the user want judgments (nudges, labels, digest rows) for this topic? Fails closed: null (unreadable)
 * preferences enable nothing. Scam alerts never consult this (topic-independent).
 */
fun isTopicEnabled(preferences: NudgePreferences?, topic: Topic?): Boolean =
    preferences != null && effectiveTopic(topic) in preferences.enabledTopics

/**
 * The user's nudge delivery choices (NudgePreferencesSchema). Each form is independently user-selectable
 * (all three are offered; the user chooses). Scam alerts keep their own settings
 * (ProtectionSnapshot.settings). Every field has a zod `.default()`: a missing key decodes to the default,
 * and every field is always encoded (like the parsed TS value). The topic choice ([enabledTopics])
 * and a separate switch for opinion labels ([opinionLabels]) both default so that stored v2.5.0 preferences (and
 * `{}`) decode unchanged: all topics on, opinion labels on. Topic preferences reveal interests: they stay on the
 * device (no request, log or API carries them).
 */
@Serializable
data class NudgePreferences(
    /**
     * Instant light nudge: a notification (on Android a pop-up without sound or vibration by default, or quiet)
     * or in-app chip (signal + one self-question).
     */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val instantNudges: Boolean = true,
    /** Daily/weekly reading digest, computed and stored only on the device. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val readingDigest: Boolean = true,
    /**
     * Accessibility-overlay chip near the content. Android only, experimental, off by default; needs a
     * Google Play policy review before any store release. Always false on iOS ([nudgePreferencesForPlatform]).
     */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val overlayLabels: Boolean = false,
    /**
     * Minimum evidence-gap score for an `epistemic_nudge` (0..100). Default [DEFAULT_NUDGE_THRESHOLD] (75:
     * balances catching more claims against occasional false prompts); the user may raise it for fewer prompts or lower
     * it for more. Stored values are kept as stored.
     */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val nudgeThreshold: Int = DEFAULT_NUDGE_THRESHOLD,
    /**
     * Topics the user wants nudges and labels for (default: every topic, display order). Content whose
     * topic is disabled gets no instant nudge, no overlay label and no digest row; a null topic follows OTHER. Scam
     * alerts ignore it. Unique codes, any order (EnabledTopicsSchema). Local only, never uploaded.
     */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val enabledTopics: List<Topic> = TOPIC_DISPLAY_ORDER,
    /** Opinion / satire / quotation labels on the overlay surface (default on). Nudges are unaffected. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val opinionLabels: Boolean = true,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        intRange(nudgeThreshold.toLong(), "nudgeThreshold", min = 0, max = 100)
        check(enabledTopics.size <= Topic.entries.size, "enabledTopics", "too many topics")
        check(enabledTopics.toSet().size == enabledTopics.size, "enabledTopics", "enabledTopics must be unique")
    }.result()
}

/** DEFAULT_NUDGE_PREFERENCES = NudgePreferencesSchema.parse({}). */
val DEFAULT_NUDGE_PREFERENCES: NudgePreferences = NudgePreferences()

/** Platform narrowing: overlay labels exist only on Android (no accessibility overlay on iOS). */
fun nudgePreferencesForPlatform(preferences: NudgePreferences, platform: Platform): NudgePreferences =
    if (platform == Platform.ANDROID || !preferences.overlayLabels) preferences else preferences.copy(overlayLabels = false)

/**
 * Initial nudge rate limits, separate from scam-alert limits: at least [minIntervalMs] apart, at most
 * [maxPerHour] per rolling hour, and once per stable item (dedupe key). Starting parameters.
 */
data class NudgeRateLimit(val minIntervalMs: Long, val maxPerHour: Int)

val DEFAULT_NUDGE_RATE_LIMIT: NudgeRateLimit = NudgeRateLimit(minIntervalMs = 2 * 60 * 1000L, maxPerHour = 10)

/**
 * DigestSourceLabelSchema: the same closed grammar as local history rows — `android:<OS-verified package>`
 * or one of `android_global_screen`, `ios_global_screen`, `manual`, `share`. Never a window title or an
 * OCR'd name; iOS never names an app. Whole-string match, at most 8 + 256 UTF-16 code units.
 */
object DigestSourceLabel {
    private val PATTERN = Regex(
        "(?:android:[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+|android_global_screen|ios_global_screen|manual|share)",
    )
    const val MAX_LENGTH: Int = 8 + 256

    fun isValid(label: String): Boolean = label.length <= MAX_LENGTH && PATTERN.matches(label)
}

/**
 * Reading-digest summary for one period (DigestSummarySchema). **Local-only**: computed and stored on the
 * device, deletable, never uploaded (no API accepts it). Counts only.
 *
 * - [nudges] / [scamAlerts] / [opinionLabels]: items shown with that tier (each item counts once).
 * - [bySignal]: nudges carrying each signal (a nudge with two signals counts under both).
 * - [byTopic], [bySourceLabel]: nudges per coarse topic / per source label.
 * - [contentKindCounts]: analyzed items per content kind (opinion vs fact ratio).
 */
@Serializable
data class DigestSummary(
    val periodStart: String,
    val periodEnd: String,
    val itemsAnalyzed: Long,
    val nudges: Long,
    val scamAlerts: Long,
    val opinionLabels: Long,
    val bySignal: Map<EpistemicSignal, Long>,
    val byTopic: Map<Topic, Long>,
    val bySourceLabel: Map<String, Long>,
    val contentKindCounts: Map<ContentKind, Long>,
) {
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        isoDateTime(periodStart, "periodStart")
        isoDateTime(periodEnd, "periodEnd")
        intRange(itemsAnalyzed, "itemsAnalyzed", min = 0)
        intRange(nudges, "nudges", min = 0)
        intRange(scamAlerts, "scamAlerts", min = 0)
        intRange(opinionLabels, "opinionLabels", min = 0)
        bySignal.forEach { (k, v) -> intRange(v, "bySignal.${k.wireName()}", min = 0) }
        byTopic.forEach { (k, v) -> intRange(v, "byTopic.${k.wireName()}", min = 0) }
        bySourceLabel.forEach { (k, v) ->
            check(DigestSourceLabel.isValid(k), "bySourceLabel", "invalid source label")
            intRange(v, "bySourceLabel[]", min = 0)
        }
        contentKindCounts.forEach { (k, v) -> intRange(v, "contentKindCounts.${k.wireName()}", min = 0) }

        // superRefine (unparsable dates compare false in JS, so they fail here too).
        val start = IsoTime.parseMillis(periodStart)
        val end = IsoTime.parseMillis(periodEnd)
        if (start == null || end == null || end <= start) add("periodEnd", "periodEnd must be after periodStart")
        if (nudges + scamAlerts + opinionLabels > itemsAnalyzed) add("itemsAnalyzed", "each analyzed item has at most one tier")
        if (contentKindCounts.values.sum() > itemsAnalyzed) add("contentKindCounts", "content kinds cannot exceed items analyzed")
        if (bySignal.values.any { it > nudges }) add("bySignal", "a signal count cannot exceed nudges")
        if (byTopic.values.sum() > nudges) add("byTopic", "topic counts cannot exceed nudges")
        if (bySourceLabel.size > 256 || bySourceLabel.values.sum() > nudges) {
            add("bySourceLabel", "source counts cannot exceed nudges (max 256 labels)")
        }
    }.result()
}

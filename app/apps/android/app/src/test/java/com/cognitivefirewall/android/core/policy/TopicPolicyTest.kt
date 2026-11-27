package com.cognitivefirewall.android.core.policy

import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.SERIOUS_NEWS_TOPICS
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.effectiveTopic
import com.cognitivefirewall.android.core.contracts.effectiveTopicOfWire
import com.cognitivefirewall.android.core.contracts.isTopicEnabled
import com.cognitivefirewall.android.core.pipeline.abstainedRisk
import com.cognitivefirewall.android.core.pipeline.labelV2Risk
import com.cognitivefirewall.android.core.pipeline.nudgeV2Risk
import com.cognitivefirewall.android.core.pipeline.scamV2Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/policy/topicPolicy.test.ts. */
class TopicPolicyTest {
    private val open = ProtectionGates(isRecording = true, canAutoAnalyze = true, canAutoAlert = true, canManualAnalyze = true)
    private val allOn = NudgePreferences(instantNudges = true, readingDigest = true, overlayLabels = true, nudgeThreshold = 60)
    private val serious = allOn.copy(enabledTopics = SERIOUS_NEWS_TOPICS)

    private fun decide(risk: PreliminaryRisk, prefs: NudgePreferences?, nudged: Boolean = false, rate: Boolean = true, labeled: Boolean = false) =
        decideNudge(NudgeDecisionInput(risk, prefs, Platform.ANDROID, UiLocale.EN_US, open, 3, 3, true, null, nudged, rate, labeled, "anchor-content-id-0001", AlertOrigin.AUTOMATIC))

    private fun alert(risk: PreliminaryRisk) =
        decideAlert(AlertDecisionInput(risk, 80, open, 3, 3, true, false, true, null, AlertOrigin.AUTOMATIC))

    @Test
    fun effectiveTopicAndIsTopicEnabledFailClosed() {
        assertEquals(Topic.OTHER, effectiveTopic(null))
        assertEquals(Topic.SPORTS, effectiveTopic(Topic.SPORTS))
        assertEquals(Topic.OTHER, effectiveTopicOfWire("celebrity"))
        assertEquals(Topic.OTHER, effectiveTopicOfWire(null))
        assertEquals(Topic.SPORTS, effectiveTopicOfWire("sports"))
        assertFalse("unreadable preferences enable nothing", isTopicEnabled(null, Topic.POLITICS_GOVERNMENT))
        assertTrue(isTopicEnabled(serious, Topic.POLITICS_GOVERNMENT))
        assertFalse(isTopicEnabled(serious, Topic.CULTURE_ENTERTAINMENT))
        assertFalse("null follows Other", isTopicEnabled(serious, null))
        assertTrue(isTopicEnabled(allOn.copy(enabledTopics = listOf(Topic.OTHER)), null))
    }

    @Test
    fun topicDisabledComesAfterAbstentionAndBeforeEveryTierScoreAndRateRow() {
        val sports = nudgeV2Risk(10).copy(topic = Topic.SPORTS)
        assertEquals(NudgeDecisionReason.ABSTAINED, decide(abstainedRisk(), allOn.copy(enabledTopics = emptyList())).reason)
        assertEquals(NudgeDecisionReason.INSTANT_NUDGES_OFF, decide(sports, serious.copy(instantNudges = false)).reason)
        assertEquals(OverlayDecisionReason.TOPIC_DISABLED, decide(sports, serious.copy(instantNudges = false)).overlay.reason)
        val d = decide(sports, serious, nudged = true, rate = false, labeled = true)
        assertEquals(NudgeDecisionReason.TOPIC_DISABLED, d.reason)
        assertEquals(OverlayDecision(false, OverlayDecisionReason.TOPIC_DISABLED, null), d.overlay)
        // A scam on a disabled topic: the nudge path says topic_disabled, the alert path still notifies.
        val scam = scamV2Risk(92).copy(topic = Topic.CULTURE_ENTERTAINMENT)
        assertEquals(NudgeDecisionReason.TOPIC_DISABLED, decide(scam, allOn.copy(enabledTopics = emptyList())).reason)
        assertEquals(AlertDecisionReason.NOTIFY, alert(scam).reason)
        assertTrue(alert(scam.copy(topic = null)).notify)
    }

    @Test
    fun opinionLabelsOffOnlyHidesOpinionChips() {
        val off = allOn.copy(opinionLabels = false)
        assertEquals(OverlayDecisionReason.OPINION_LABELS_OFF, decide(labelV2Risk(ContentKind.SATIRE_OR_PARODY), off).overlay.reason)
        assertEquals(OverlayDecisionReason.NO_LABEL_TIER, decide(labelV2Risk().copy(contentKind = ContentKind.FACTUAL_CLAIM), off).overlay.reason)
        assertEquals(OverlayDecisionReason.LABEL, decide(nudgeV2Risk(), off).overlay.reason)
        assertEquals(NudgeDecisionReason.NUDGE, decide(nudgeV2Risk(), off).reason)
    }

    @Test
    fun duplicateTopicsAreInvalidPreferences() {
        val dup = allOn.copy(enabledTopics = listOf(Topic.HEALTH_MEDICINE, Topic.HEALTH_MEDICINE))
        assertFalse(dup.validate().isEmpty())
        assertEquals(NudgeDecisionReason.INVALID_PREFERENCES, decide(nudgeV2Risk(), dup).reason)
        assertEquals(OverlayDecisionReason.INVALID_PREFERENCES, decide(nudgeV2Risk(), dup).overlay.reason)
    }

    @Test
    fun filteredByTopicNeverFiltersAScamAlert() {
        val gossip = nudgeV2Risk().copy(topic = Topic.CULTURE_ENTERTAINMENT)
        assertTrue(filteredByTopic(NudgeTier.EPISTEMIC_NUDGE, gossip, serious))
        assertTrue(filteredByTopic(NudgeTier.NONE, gossip, serious))
        assertTrue(filteredByTopic(NudgeTier.OPINION_LABEL, gossip, serious))
        assertFalse(filteredByTopic(NudgeTier.SCAM_ALERT, gossip, serious))
        assertFalse(filteredByTopic(NudgeTier.SCAM_ALERT, gossip, null))
        assertTrue("unreadable preferences filter stored state", filteredByTopic(NudgeTier.EPISTEMIC_NUDGE, nudgeV2Risk(), null))
        assertFalse(filteredByTopic(NudgeTier.EPISTEMIC_NUDGE, nudgeV2Risk(), serious))
        assertTrue("null follows Other", filteredByTopic(NudgeTier.NONE, null, serious))
    }
}

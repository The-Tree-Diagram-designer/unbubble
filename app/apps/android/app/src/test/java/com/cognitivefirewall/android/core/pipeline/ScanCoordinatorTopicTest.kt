package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.QuickScanRequest
import com.cognitivefirewall.android.core.contracts.ManualAnalyzeRequest
import com.cognitivefirewall.android.core.contracts.SERIOUS_NEWS_TOPICS
import com.cognitivefirewall.android.core.contracts.TOPIC_DISPLAY_ORDER
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.wireName
import com.cognitivefirewall.android.core.digest.DigestRecorder
import com.cognitivefirewall.android.core.digest.DigestRiskCodes
import com.cognitivefirewall.android.core.digest.digestRowCounted
import com.cognitivefirewall.android.core.policy.AlertDecisionReason
import com.cognitivefirewall.android.core.policy.NudgeDecisionReason
import com.cognitivefirewall.android.core.policy.OverlayDecisionReason
import com.cognitivefirewall.android.data.HistoryOrigin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of packages/risk-core/src/pipeline/topics.test.ts plus the topic part of tests/privacy/a10-user-selectable-topics:
 * a disabled topic gets no nudge, no label, no digest row and no automatic history row; scam alerts are
 * unaffected; manual analysis shows everything and marks the topic; topic preferences never reach the wire or a
 * counter name. Fakes and mocks only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanCoordinatorTopicTest {
    // Thresholds are explicit (never the default), like every topic vector.
    private val allOn = NudgePreferences(instantNudges = true, readingDigest = true, overlayLabels = true, nudgeThreshold = 60)
    private val serious = allOn.copy(enabledTopics = SERIOUS_NEWS_TOPICS)
    private val claim = "Studies show 80% of people recover in 3 days because of this tea."
    private var keys = 0

    private fun gossip(gap: Int = 90): PreliminaryRisk = nudgeV2Risk(gap).copy(topic = Topic.CULTURE_ENTERTAINMENT)

    private suspend fun TestScope.once(p: TestPipeline, risk: PreliminaryRisk, rawText: String = claim): AutomaticOutcome.Completed {
        p.transport.autoRisk = risk
        val n = (++keys).toString().padStart(4, '0')
        // Distinct item key and text per call: the scan dedupe key is derived from the claim.
        val out = qualifyAndObserve(p) { p.text(itemKey = "fake-topic-item-$n", rawText = "$rawText Case $n.") }.second.await()
        return out as AutomaticOutcome.Completed
    }

    private fun manual(text: String = claim, locale: UiLocale? = null) = ManualAnalysisInput(text, null, null, ContentSource.MANUAL_PASTE, locale)

    @Test
    fun aDisabledTopicGetsNoNudgeLabelDigestOrHistoryRowEvenUnderTheSettledPolicy() = runTest {
        val p = makePipeline(nudgePreferences = serious, config = ScanCoordinatorConfig(history = HistoryPolicyConfig(AutomaticHistoryPolicy.SETTLED, true)))
        val out = once(p, gossip())
        assertFalse(out.notified)
        assertEquals(NudgeOutcome(NudgeDecisionReason.TOPIC_DISABLED, false), out.nudge)
        assertEquals(OverlayOutcome(OverlayDecisionReason.TOPIC_DISABLED, false), out.overlay)
        assertEquals(NudgeTier.NONE, out.shownTier)
        assertFalse(out.digestRecorded)
        assertNull(out.historyRowId)
        assertEquals(listOf(0, 0, 0, 0), listOf(p.nudgeSink.nudges.size, p.overlaySink.shown.size, p.coordinator.digest.size, p.history.rows.size))
        for (c in listOf("nudge_topic_disabled", "overlay_topic_disabled", "digest_topic_disabled", "history_topic_disabled")) assertEquals(c, 1L, p.telemetry.total(c))
        // The same pipeline still nudges an enabled topic, and stores its topic.
        val politics = once(p, nudgeV2Risk(90).copy(topic = Topic.POLITICS_GOVERNMENT))
        assertEquals(NudgeOutcome(NudgeDecisionReason.NUDGE, true), politics.nudge)
        assertTrue(politics.digestRecorded)
        val row = p.history.rows.single()
        assertEquals(Topic.POLITICS_GOVERNMENT, row.topic)
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, row.nudgeTier)
    }

    @Test
    fun opinionLabelsFollowTheTopicChoiceAndTheirOwnSwitch() = runTest {
        val p = makePipeline(nudgePreferences = serious)
        val sports = once(p, labelV2Risk().copy(topic = Topic.SPORTS))
        assertEquals(OverlayOutcome(OverlayDecisionReason.TOPIC_DISABLED, false), sports.overlay)
        assertFalse(sports.digestRecorded)
        val politics = once(p, labelV2Risk())
        assertEquals(OverlayOutcome(OverlayDecisionReason.LABEL, true), politics.overlay)
        assertEquals(NudgeTier.OPINION_LABEL, politics.shownTier)
        assertTrue(politics.digestRecorded)
        // opinionLabels off: no chip, but the digest still counts the label (like a switched-off instant nudge).
        p.nudgePrefs = allOn.copy(opinionLabels = false)
        val off = once(p, labelV2Risk())
        assertEquals(OverlayOutcome(OverlayDecisionReason.OPINION_LABELS_OFF, false), off.overlay)
        assertTrue(off.digestRecorded)
        // ...and epistemic chips are unaffected.
        assertEquals(OverlayOutcome(OverlayDecisionReason.LABEL, true), once(p, nudgeV2Risk()).overlay)
    }

    @Test
    fun aNullTopicFollowsTheOtherSwitch() = runTest {
        val p = makePipeline(nudgePreferences = serious)
        assertEquals(NudgeDecisionReason.TOPIC_DISABLED, once(p, nudgeV2Risk(90).copy(topic = null)).nudge.reason)
        val q = makePipeline(nudgePreferences = allOn.copy(enabledTopics = listOf(Topic.OTHER)))
        assertEquals(NudgeOutcome(NudgeDecisionReason.NUDGE, true), once(q, nudgeV2Risk(90).copy(topic = null)).nudge)
    }

    @Test
    fun preferencesAreReadAtDecisionTimeSoAMidFlightChangeSuppressesTheLateResult() = runTest {
        val p = makePipeline(nudgePreferences = allOn)
        val (_, pending) = qualifyAndObserve(p) { p.text(itemKey = "fake-topic-midflight-01", rawText = claim) }
        assertEquals(1, p.transport.quick.size)
        p.nudgePrefs = allOn.copy(enabledTopics = listOf(Topic.POLITICS_GOVERNMENT))
        p.transport.resolveQuick(0, gossip())
        runCurrent()
        val out = pending.await() as AutomaticOutcome.Completed
        assertEquals(NudgeDecisionReason.TOPIC_DISABLED, out.nudge.reason)
        assertFalse(out.digestRecorded)
        assertTrue(p.nudgeSink.nudges.isEmpty())
    }

    @Test
    fun noTopicEnabledLeavesOnlyScamAlerts() = runTest {
        val p = makePipeline(nudgePreferences = allOn.copy(enabledTopics = emptyList()))
        for (topic in TOPIC_DISPLAY_ORDER) assertEquals(topic.name, NudgeDecisionReason.TOPIC_DISABLED, once(p, nudgeV2Risk(95).copy(topic = topic)).nudge.reason)
        assertTrue(p.nudgeSink.nudges.isEmpty())
        assertEquals(0, p.coordinator.digest.size)
        val scam = once(p, scamV2Risk(92).copy(topic = Topic.CULTURE_ENTERTAINMENT), SCAM_TEXT)
        assertTrue(scam.notified)
    }

    @Test
    fun scamAlertsAreTopicIndependentAndKeptWithoutTheDisabledTopic() = runTest {
        for (enabled in listOf(emptyList(), SERIOUS_NEWS_TOPICS)) {
            val p = makePipeline(nudgePreferences = allOn.copy(enabledTopics = enabled))
            val out = once(p, scamV2Risk(92).copy(topic = Topic.CULTURE_ENTERTAINMENT), SCAM_TEXT)
            assertTrue(out.notified)
            assertEquals(NudgeTier.SCAM_ALERT, out.shownTier)
            assertTrue(out.digestRecorded)
            assertEquals(1, p.notifier.alerts.size)
            val digestRow = p.coordinator.digest.rows().single()
            assertEquals(NudgeTier.SCAM_ALERT, digestRow.tier)
            assertNull(digestRow.topic)
            val row = p.history.rows.single()
            assertTrue(row.validate().isEmpty())
            assertEquals(NudgeTier.SCAM_ALERT, row.nudgeTier)
            assertNull("a stored row never holds a disabled topic", row.topic)
            assertEquals(AlertKind.POSSIBLE_SCAM, row.alertKind)
            assertEquals(0L, p.telemetry.total("history_topic_disabled"))
        }
    }

    /** topics.test.ts: a scam result that is not notified (rate-limited) keeps its SETTLED history row, without the topic. */
    @Test
    fun aRateLimitedScamResultOnADisabledTopicKeepsItsSettledHistoryRow() = runTest {
        val p = makePipeline(nudgePreferences = serious, config = ScanCoordinatorConfig(history = HistoryPolicyConfig(AutomaticHistoryPolicy.SETTLED, true)))
        val scam = scamV2Risk(92).copy(topic = Topic.CULTURE_ENTERTAINMENT)
        assertTrue(once(p, scam, SCAM_TEXT).notified)
        val second = once(p, scam, SCAM_TEXT)
        assertEquals(AlertDecisionReason.RATE_LIMITED, second.reason)
        assertFalse(second.notified)
        assertTrue(second.digestRecorded)
        assertTrue(second.historyRowId != null)
        assertEquals(1, p.notifier.alerts.size)
        // Newest first; the rate-limited row records what was shown (nothing).
        assertEquals(listOf(NudgeTier.NONE to null, NudgeTier.SCAM_ALERT to null), p.history.rows.map { it.nudgeTier to it.topic })
        assertEquals(0L, p.telemetry.total("history_topic_disabled"))
        // Below the scam threshold it counts as nothing, so the topic choice applies again.
        assertNull(once(p, scamV2Risk(40).copy(topic = Topic.CULTURE_ENTERTAINMENT), SCAM_TEXT).historyRowId)
        assertEquals(1L, p.telemetry.total("history_topic_disabled"))
    }

    @Test
    fun unreadablePreferencesRecordNoAutomaticHistoryEvenUnderTheSettledPolicy() = runTest {
        val p = makePipeline(nudgePreferences = allOn, config = ScanCoordinatorConfig(history = HistoryPolicyConfig(AutomaticHistoryPolicy.SETTLED, true)))
        p.nudgePrefs = null
        val out = once(p, nudgeV2Risk(90).copy(topic = Topic.POLITICS_GOVERNMENT))
        assertEquals(NudgeDecisionReason.INVALID_PREFERENCES, out.nudge.reason)
        assertNull(out.historyRowId)
        assertEquals(1L, p.telemetry.total("history_topic_disabled"))
    }

    @Test
    fun manualOnADisabledTopicShowsEverythingMarksTheTopicAndStoresNoTopic() = runTest {
        val p = makePipeline(nudgePreferences = serious)
        p.transport.autoRisk = gossip()
        val result = p.coordinator.analyzeManual(manual(locale = UiLocale.ZH_CN))
        assertEquals(ManualStatus.COMPLETED, result.status)
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, result.nudge?.tier)
        assertEquals(ManualTopicMark(Topic.CULTURE_ENTERTAINMENT, "文化娱乐", false), result.topic)
        val row = p.history.rows.single()
        assertEquals(HistoryOrigin.MANUAL, row.origin)
        assertNull(row.topic)
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, row.nudgeTier)
        assertEquals(0, p.coordinator.digest.size)
        assertEquals(1L, p.telemetry.total("digest_topic_disabled"))
    }

    @Test
    fun manualOnAnEnabledTopicIsMarkedOnAndStoredAsUsualAbstentionsCarryNoMark() = runTest {
        val p = makePipeline(nudgePreferences = serious)
        p.transport.autoRisk = nudgeV2Risk(72).copy(topic = Topic.POLITICS_GOVERNMENT)
        val result = p.coordinator.analyzeManual(manual())
        assertEquals(ManualTopicMark(Topic.POLITICS_GOVERNMENT, "Politics & government", true), result.topic)
        assertEquals(Topic.POLITICS_GOVERNMENT, p.history.rows.single().topic)
        assertEquals(1, p.coordinator.digest.size)
        assertNull(p.coordinator.analyzeManual(manual(text = "   ")).topic)
    }

    @Test
    fun manualWithUnreadablePreferencesMarksTheTopicOffAndStoresNone() = runTest {
        val p = makePipeline(nudgePreferences = allOn)
        p.nudgePrefs = null
        p.transport.autoRisk = nudgeV2Risk(72).copy(topic = Topic.HEALTH_MEDICINE)
        val result = p.coordinator.analyzeManual(manual())
        assertEquals(Topic.HEALTH_MEDICINE, result.topic?.code)
        assertEquals(false, result.topic?.enabled)
        assertNull(p.history.rows.single().topic)
    }

    /**
     * The test harness draws request ids and history row ids from ONE counter, so a skipped history row shifts the
     * next request id; production ids are random (SecureIds.opaqueId), which closes that side channel. Compared
     * without the id.
     */
    private fun withoutRequestId(json: String): String =
        kotlinx.serialization.json.JsonObject(ContractJson.json.parseToJsonElement(json).let { it as kotlinx.serialization.json.JsonObject } - "clientRequestId").toString()

    /** tests/privacy/a10: the same content under four topic settings produces identical requests (ids aside). */
    @Test
    fun topicPreferencesNeverReachTheWireOrACounterName() = runTest {
        val settings = listOf(allOn, serious, allOn.copy(enabledTopics = emptyList()), allOn.copy(enabledTopics = listOf(Topic.SPORTS), opinionLabels = false))
        val quick = ArrayList<String>()
        val manualWire = ArrayList<String>()
        for (prefs in settings) {
            keys = 0
            val p = makePipeline(nudgePreferences = prefs)
            once(p, gossip())
            p.transport.autoRisk = gossip()
            p.coordinator.analyzeManual(manual())
            quick += withoutRequestId(ContractJson.json.encodeToString(QuickScanRequest.serializer(), p.transport.quick.single().request))
            manualWire += withoutRequestId(ContractJson.json.encodeToString(ManualAnalyzeRequest.serializer(), p.transport.manual.single().request))
            val names = p.telemetry.counters.map { it.first } + p.coordinator.counters().keys
            for (t in Topic.entries) assertTrue("counter names never name a topic", names.none { it.contains(t.wireName()) })
        }
        assertEquals("quick-scan requests are identical whatever the topic choice", 1, quick.toSet().size)
        assertEquals("manual requests are identical whatever the topic choice", 1, manualWire.toSet().size)
        for (t in Topic.entries) assertFalse(quick.first().contains(t.wireName()) || manualWire.first().contains(t.wireName()))
        assertFalse(quick.first().contains("enabledTopics") || quick.first().contains("opinionLabels"))
    }

    /** Display rule (TS topics.test.ts digestRowCounted): older nudge rows on a now-disabled topic are not counted while it stays off. */
    @Test
    fun theDigestSummaryCountsOnlyNudgeRowsOnEnabledTopics() {
        val clock = { T0_WALL }
        val d = DigestRecorder(clock = clock)
        val health = nudgeV2Risk()
        d.record(T0_WALL, NudgeTier.EPISTEMIC_NUDGE, DigestRiskCodes.of(health), "android:com.example.newsreader")
        d.record(T0_WALL, NudgeTier.EPISTEMIC_NUDGE, DigestRiskCodes.of(gossip()), "android:com.example.newsreader")
        d.record(T0_WALL, NudgeTier.SCAM_ALERT, DigestRiskCodes.of(scamV2Risk()), "android:com.example.newsreader")
        d.record(T0_WALL, NudgeTier.OPINION_LABEL, DigestRiskCodes.of(labelV2Risk()), "manual")
        val start = "2026-10-15T00:00:00.000Z"
        val end = "2026-10-16T00:00:00.000Z"
        val all = d.summarize(start, end, allOn)
        assertEquals(all, d.summarize(start, end))
        assertEquals(listOf(4L, 2L, 1L, 1L), listOf(all.itemsAnalyzed, all.nudges, all.scamAlerts, all.opinionLabels))
        val s = d.summarize(start, end, serious)
        assertEquals(listOf(3L, 1L, 1L, 1L), listOf(s.itemsAnalyzed, s.nudges, s.scamAlerts, s.opinionLabels))
        assertEquals(mapOf(Topic.HEALTH_MEDICINE to 1L), s.byTopic)
        assertEquals("rows are kept (turning the topic back on counts them again)", 4, d.size)
        val none = d.summarize(start, end, allOn.copy(enabledTopics = emptyList()))
        assertEquals(listOf(2L, 0L, 1L, 1L), listOf(none.itemsAnalyzed, none.nudges, none.scamAlerts, none.opinionLabels))
        assertTrue(d.rows().filter { it.tier != NudgeTier.EPISTEMIC_NUDGE }.all { digestRowCounted(it, null) })
    }
}

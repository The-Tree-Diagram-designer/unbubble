package com.cognitivefirewall.android.ui.settings

import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.DigestSummary
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.SERIOUS_NEWS_TOPICS
import com.cognitivefirewall.android.core.contracts.TOPIC_DISPLAY_ORDER
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.gating.DEFAULT_SELECTIVE_APPS_CONFIG
import com.cognitivefirewall.android.data.GrantStore
import com.cognitivefirewall.android.data.HistoryStore
import com.cognitivefirewall.android.data.NudgePreferencesPort
import com.cognitivefirewall.android.ui.CountingPipeline
import com.cognitivefirewall.android.ui.FakeCaptureFeatures
import com.cognitivefirewall.android.ui.FakeWakeApps
import com.cognitivefirewall.android.ui.GLOBAL_READY
import com.cognitivefirewall.android.ui.MemoryGrantPersistence
import com.cognitivefirewall.android.ui.MemoryHistoryPersistence
import com.cognitivefirewall.android.ui.RecordingProtectionPort
import com.cognitivefirewall.android.ui.bootedHarness
import com.cognitivefirewall.android.ui.model.DigestPort
import com.cognitivefirewall.android.ui.topics.TopicPreset
import com.cognitivefirewall.android.ui.topics.TopicSelection
import com.cognitivefirewall.android.ui.topics.topicsSummaryOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings: the topic editor (saved at once, local only), presets, the opinion-label switch. Mocks only. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsTopicsTest {
    private val now = IsoTime.parseMillis("2026-10-16T12:00:00.000Z")!!

    /** Like the DataStore store: the flow updates only after the (here optionally held) write completes. */
    private class FakeNudgePrefs : NudgePreferencesPort {
        private val flow = MutableStateFlow(DEFAULT_NUDGE_PREFERENCES)
        override val nudgePreferences: StateFlow<NudgePreferences> = flow
        val writes = mutableListOf<NudgePreferences>()
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun setNudgePreferences(value: NudgePreferences) {
            writes += value
            gate?.await()
            flow.value = value
        }
    }

    private class RecordingDigest : DigestPort {
        val asked = mutableListOf<List<Topic>>()

        override fun summary(start: String, end: String): DigestSummary? = null

        override fun summaryFor(start: String, end: String, preferences: NudgePreferences): DigestSummary? {
            asked += preferences.enabledTopics
            return null
        }

        override fun deleteAll() = Unit
    }

    private class Fixture(val vm: SettingsViewModel, val prefs: FakeNudgePrefs, val digest: RecordingDigest)

    private suspend fun TestScope.fixture(): Fixture {
        val h = bootedHarness(backgroundScope, GLOBAL_READY.copy(selectiveApps = true))
        val grants = GrantStore(MemoryGrantPersistence(), backgroundScope).also { it.load() }
        val history = HistoryStore(MemoryHistoryPersistence(emptyList()), backgroundScope).also { it.load() }
        val prefs = FakeNudgePrefs()
        val digest = RecordingDigest()
        val vm = SettingsViewModel(
            protection = RecordingProtectionPort(h.controller),
            grantStore = grants,
            wakeAppsPort = FakeWakeApps(),
            history = history,
            captureFeatures = FakeCaptureFeatures(),
            selectiveConfig = { DEFAULT_SELECTIVE_APPS_CONFIG },
            pipelineCounters = CountingPipeline()::counters,
            engineAvailable = { true },
            sdkInt = { 36 },
            nowMs = { now },
            scope = backgroundScope,
            nudgePreferences = prefs,
            digest = digest,
        )
        return Fixture(vm, prefs, digest)
    }

    @Test
    fun everyTopicIsOnByDefaultAndEachCheckboxIsSavedAtOnce() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        assertEquals(TOPIC_DISPLAY_ORDER, f.vm.state.value.nudgePreferences.enabledTopics)
        f.vm.setTopicEnabled(Topic.CULTURE_ENTERTAINMENT, false)
        assertEquals(TOPIC_DISPLAY_ORDER - Topic.CULTURE_ENTERTAINMENT, f.vm.state.value.nudgePreferences.enabledTopics)
        f.vm.setTopicEnabled(Topic.CULTURE_ENTERTAINMENT, false) // no change: nothing written
        assertEquals(1, f.prefs.writes.size)
        f.vm.setTopicEnabled(Topic.CULTURE_ENTERTAINMENT, true)
        assertEquals(TOPIC_DISPLAY_ORDER, f.prefs.writes.last().enabledTopics)
        // Only the topic list changes; every other choice is kept.
        assertTrue(f.prefs.writes.all { it.copy(enabledTopics = TOPIC_DISPLAY_ORDER) == DEFAULT_NUDGE_PREFERENCES })
        // The digest summary is re-read under the new choice.
        assertEquals(TOPIC_DISPLAY_ORDER - Topic.CULTURE_ENTERTAINMENT, f.digest.asked[f.digest.asked.size - 2])
    }

    @Test
    fun presetsApplyOnlyOnTapAndNoTopicIsAllowed() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.vm.applyTopicPreset(TopicPreset.SERIOUS_NEWS)
        assertEquals(SERIOUS_NEWS_TOPICS, f.vm.state.value.nudgePreferences.enabledTopics)
        assertEquals(TopicPreset.SERIOUS_NEWS, TopicSelection.presetOf(f.vm.state.value.nudgePreferences.enabledTopics))
        for (t in SERIOUS_NEWS_TOPICS) f.vm.setTopicEnabled(t, false)
        assertTrue(f.vm.state.value.nudgePreferences.enabledTopics.isEmpty())
        assertTrue(f.prefs.writes.last().validate().isEmpty())
        assertNull(TopicSelection.presetOf(emptyList()))
        f.vm.applyTopicPreset(TopicPreset.ALL)
        assertEquals(TOPIC_DISPLAY_ORDER, f.vm.state.value.nudgePreferences.enabledTopics)
    }

    @Test
    fun rapidTapsBuildOnEachOtherWhileAWriteIsPending() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        val gate = CompletableDeferred<Unit>()
        f.prefs.gate = gate
        f.vm.setTopicEnabled(Topic.SPORTS, false)
        f.vm.setTopicEnabled(Topic.CULTURE_ENTERTAINMENT, false) // before the first write landed
        f.prefs.gate = null
        gate.complete(Unit)
        runCurrent()
        val final = f.prefs.nudgePreferences.value.enabledTopics
        assertFalse(Topic.SPORTS in final)
        assertFalse(Topic.CULTURE_ENTERTAINMENT in final)
        assertEquals(TOPIC_DISPLAY_ORDER.size - 2, final.size)
    }

    /** Review fix: the other nudge switches also build on the pending request, so they cannot undo a topic tap. */
    @Test
    fun aSwitchRightAfterATopicTapKeepsTheTap() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        val gate = CompletableDeferred<Unit>()
        f.prefs.gate = gate
        f.vm.setTopicEnabled(Topic.CULTURE_ENTERTAINMENT, false)
        f.vm.setInstantNudges(false) // before the topic write landed
        f.vm.setReadingDigest(false)
        f.vm.onNudgeThresholdDrag(70f)
        f.vm.onNudgeThresholdCommit()
        f.prefs.gate = null
        gate.complete(Unit)
        runCurrent()
        val expected = DEFAULT_NUDGE_PREFERENCES.copy(
            enabledTopics = TOPIC_DISPLAY_ORDER - Topic.CULTURE_ENTERTAINMENT,
            instantNudges = false,
            readingDigest = false,
            nudgeThreshold = 70,
        )
        assertEquals(expected, f.prefs.nudgePreferences.value)
        assertEquals(expected, f.prefs.writes.last())
        // Once the store has it, a later switch builds on the stored value.
        f.vm.setInstantNudges(true)
        assertEquals(expected.copy(instantNudges = true), f.prefs.nudgePreferences.value)
    }

    @Test
    fun theOpinionLabelSwitchChangesOnlyOpinionLabels() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        assertTrue(f.vm.state.value.nudgePreferences.opinionLabels)
        f.vm.setOpinionLabels(false)
        assertEquals(DEFAULT_NUDGE_PREFERENCES.copy(opinionLabels = false), f.prefs.writes.single())
        f.vm.setOpinionLabels(false)
        assertEquals(1, f.prefs.writes.size)
    }

    @Test
    fun topicSelectionRulesAndTheSummary() {
        assertEquals(listOf(Topic.POLITICS_GOVERNMENT, Topic.SPORTS), TopicSelection.toggled(listOf(Topic.SPORTS), Topic.POLITICS_GOVERNMENT, true))
        assertEquals(listOf(Topic.SPORTS), TopicSelection.toggled(listOf(Topic.SPORTS, Topic.SPORTS), Topic.SPORTS, true))
        assertEquals(emptyList<Topic>(), TopicSelection.toggled(listOf(Topic.SPORTS), Topic.SPORTS, false))
        assertEquals(TopicPreset.ALL, TopicSelection.presetOf(TOPIC_DISPLAY_ORDER.reversed()))
        val s = topicsSummaryOf(SERIOUS_NEWS_TOPICS.reversed())
        assertEquals(5, s.enabledCount)
        assertEquals(SERIOUS_NEWS_TOPICS.take(3), s.named)
        assertFalse(s.all || s.none)
        assertTrue(topicsSummaryOf(TOPIC_DISPLAY_ORDER).all)
        assertTrue(topicsSummaryOf(emptyList()).none)
    }
}

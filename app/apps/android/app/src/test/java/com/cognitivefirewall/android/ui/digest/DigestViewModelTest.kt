package com.cognitivefirewall.android.ui.digest

import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.DigestSummary
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.digest.DigestRecorder
import com.cognitivefirewall.android.core.digest.DigestRiskCodes
import com.cognitivefirewall.android.ui.history.SourceLabelUi
import com.cognitivefirewall.android.ui.model.DigestPort
import com.cognitivefirewall.android.ui.model.InstalledApp
import java.time.DayOfWeek
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The digest screen over the REAL DigestRecorder (counts-only rows, in memory). */
@OptIn(ExperimentalCoroutinesApi::class)
class DigestViewModelTest {
    private val zone = ZoneId.of("America/Los_Angeles")

    // A Friday, 10:00 in Los Angeles.
    private val now = IsoTime.parseMillis("2026-10-16T17:00:00.000Z")!!

    private class Fixture(val vm: DigestViewModel, val recorder: DigestRecorder, val prefs: MutableStateFlow<com.cognitivefirewall.android.core.contracts.NudgePreferences>)

    private fun TestScope.fixture(): Fixture {
        val recorder = DigestRecorder(clock = { now })
        val port = object : DigestPort {
            override fun summary(start: String, end: String): DigestSummary = recorder.summarize(start, end)

            // As in production (CfViewModels.digestPort): the topic display rule under the current preferences.
            override fun summaryFor(start: String, end: String, preferences: com.cognitivefirewall.android.core.contracts.NudgePreferences): DigestSummary =
                recorder.summarize(start, end, preferences)

            override fun deleteAll() {
                recorder.deleteAll()
            }
        }
        val prefs = MutableStateFlow(DEFAULT_NUDGE_PREFERENCES)
        val apps = MutableStateFlow<List<InstalledApp>?>(listOf(InstalledApp("com.sina.weibo", "Weibo")))
        val vm = DigestViewModel(port, prefs, apps, nowMs = { now }, zone = { zone }, firstDayOfWeek = { DayOfWeek.MONDAY }, scope = backgroundScope)
        return Fixture(vm, recorder, prefs)
    }

    private fun DigestRecorder.nudge(atMs: Long, vararg signals: EpistemicSignal, topic: Topic = Topic.HEALTH_MEDICINE, app: String = "com.sina.weibo") {
        record(atMs, NudgeTier.EPISTEMIC_NUDGE, DigestRiskCodes(false, ContentKind.FACTUAL_CLAIM, signals.toList(), topic), "android:$app")
    }

    private fun DigestRecorder.opinion(atMs: Long) {
        record(atMs, NudgeTier.OPINION_LABEL, DigestRiskCodes(false, ContentKind.OPINION_OR_COMMENTARY, emptyList(), null), "android:com.sina.weibo")
    }

    @Test
    fun periodsAreLocalTodayAndTheLocaleWeek() {
        val (ts, te) = digestPeriodBounds(DigestPeriod.TODAY, now, zone, DayOfWeek.MONDAY)
        assertEquals(IsoTime.parseMillis("2026-10-16T07:00:00.000Z"), ts) // local midnight (PDT, UTC-7)
        assertEquals(IsoTime.parseMillis("2026-10-17T07:00:00.000Z"), te)
        val (ws, we) = digestPeriodBounds(DigestPeriod.THIS_WEEK, now, zone, DayOfWeek.MONDAY)
        assertEquals(IsoTime.parseMillis("2026-10-12T07:00:00.000Z"), ws)
        assertEquals(te, we)
        // US locales start the week on Sunday.
        val (sunday, _) = digestPeriodBounds(DigestPeriod.THIS_WEEK, now, zone, DayOfWeek.SUNDAY)
        assertEquals(IsoTime.parseMillis("2026-10-11T07:00:00.000Z"), sunday)
    }

    @Test
    fun todayAndThisWeekCountNudgesBySignalTopicAndApp() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        val twoDaysAgo = now - 2 * 24 * 3600_000L
        f.recorder.nudge(now - 3600_000L, EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.ABSOLUTE_CERTAINTY)
        f.recorder.nudge(now - 7200_000L, EpistemicSignal.UNSOURCED_CLAIM, topic = Topic.ECONOMY_FINANCE, app = "com.zhihu.android")
        f.recorder.nudge(twoDaysAgo, EpistemicSignal.CAUSAL_LEAP)
        f.recorder.opinion(now - 600_000L)
        f.vm.refresh()
        val today = f.vm.state.value
        assertEquals(DigestPeriod.TODAY, today.period)
        assertEquals(2L, today.summary!!.nudges)
        assertEquals(EpistemicSignal.UNSOURCED_CLAIM to 2L, today.bySignal.first())
        assertEquals(setOf(Topic.HEALTH_MEDICINE, Topic.ECONOMY_FINANCE), today.byTopic.map { it.first }.toSet())
        // App labels come from the OS label when installed, else the package id.
        assertEquals(setOf("Weibo", "com.zhihu.android"), today.byApp.map { it.appLabel }.toSet())
        assertTrue(today.byApp.all { it.source is SourceLabelUi.AndroidApp })
        // Opinion vs fact: 1 opinion item, 2 factual claims → 33 %.
        assertEquals(1L, today.opinionCount)
        assertEquals(2L, today.factCount)
        assertEquals(33, today.opinionPercent)

        f.vm.selectPeriod(DigestPeriod.THIS_WEEK)
        val week = f.vm.state.value
        assertEquals(3L, week.summary!!.nudges)
        assertEquals(25, week.opinionPercent)
    }

    @Test
    fun deleteNeedsConfirmationAndRemovesEverything() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.recorder.nudge(now - 1000L, EpistemicSignal.RUMOR_OR_HEARSAY)
        f.vm.refresh()
        assertFalse(f.vm.state.value.empty)
        f.vm.confirmDelete() // without the dialog: nothing happens
        assertEquals(1, f.recorder.size)
        f.vm.requestDelete()
        assertTrue(f.vm.state.value.confirmDelete)
        f.vm.dismissDelete()
        assertEquals(1, f.recorder.size)
        f.vm.requestDelete()
        f.vm.confirmDelete()
        assertEquals(0, f.recorder.size)
        assertTrue(f.vm.state.value.deleted)
        assertTrue(f.vm.state.value.empty)
    }

    @Test
    fun aDigestTurnedOffShowsNoNumbers() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.recorder.nudge(now - 1000L, EpistemicSignal.RUMOR_OR_HEARSAY)
        f.vm.refresh()
        f.prefs.value = f.prefs.value.copy(readingDigest = false)
        val s = f.vm.state.value
        assertFalse(s.enabled)
        assertNull(s.summary)
        assertTrue(s.bySignal.isEmpty())
        assertNull(s.opinionPercent)
    }

    /** Only topics that are on are counted; turning a topic off re-reads the summary; scam rows always count. */
    @Test
    fun theDigestCountsOnlyEnabledTopics() = runTest(UnconfinedTestDispatcher()) {
        val f = fixture()
        f.recorder.nudge(now - 3600_000L, EpistemicSignal.UNSOURCED_CLAIM, topic = Topic.POLITICS_GOVERNMENT)
        f.recorder.nudge(now - 7200_000L, EpistemicSignal.UNSOURCED_CLAIM, topic = Topic.CULTURE_ENTERTAINMENT)
        f.recorder.record(now - 600_000L, NudgeTier.SCAM_ALERT, DigestRiskCodes(false, ContentKind.MIXED, emptyList(), null), "android:com.sina.weibo")
        f.vm.refresh()
        assertEquals(2L, f.vm.state.value.summary!!.nudges)
        assertTrue(f.vm.state.value.topics.all)
        f.prefs.value = f.prefs.value.copy(enabledTopics = com.cognitivefirewall.android.core.contracts.SERIOUS_NEWS_TOPICS)
        val s = f.vm.state.value
        assertEquals("re-read under the new choice", 1L, s.summary!!.nudges)
        assertEquals(listOf(Topic.POLITICS_GOVERNMENT to 1L), s.byTopic)
        assertEquals(1L, s.summary!!.scamAlerts)
        assertEquals(2L, s.summary!!.itemsAnalyzed)
        assertEquals(5, s.topics.enabledCount)
        assertEquals(3, s.topics.named.size)
        assertEquals("rows are kept, not rewritten", 3, f.recorder.size)
        f.prefs.value = f.prefs.value.copy(enabledTopics = emptyList())
        assertTrue(f.vm.state.value.topics.none)
        assertEquals(0L, f.vm.state.value.summary!!.nudges)
        assertEquals(1L, f.vm.state.value.summary!!.scamAlerts)
    }

    @Test
    fun withoutADigestYetNothingIsInvented() = runTest(UnconfinedTestDispatcher()) {
        val vm = DigestViewModel(digest = null, scope = backgroundScope)
        vm.refresh()
        assertNull(vm.state.value.summary)
        assertTrue(vm.state.value.empty)
    }
}

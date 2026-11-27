package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_PREFERENCES
import com.cognitivefirewall.android.core.contracts.DEFAULT_NUDGE_THRESHOLD
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.policy.AlertDecisionReason
import com.cognitivefirewall.android.core.policy.NudgeDecisionReason
import com.cognitivefirewall.android.core.policy.OverlayDecisionReason
import com.cognitivefirewall.android.core.policy.OverlayLabel
import com.cognitivefirewall.android.core.policy.formatInstantNudge
import com.cognitivefirewall.android.core.scoring.formatNudge
import com.cognitivefirewall.android.core.scoring.localizeSelfQuestion
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of packages/risk-core/src/pipeline/nudge.test.ts: routing by tier (scam → notifier, nudge →
 * nudge sink, label → overlay sink, every accepted result → digest), user preferences, staleness races and rate
 * limits. Fakes only; the real reducer drives the gates.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanCoordinatorNudgeTest {
    private val allOn = NudgePreferences(instantNudges = true, readingDigest = true, overlayLabels = true, nudgeThreshold = 60)
    private val claim = "Studies show 80% of people recover in 3 days because of this tea."

    private fun pipeline(platform: Platform = Platform.ANDROID, prefs: NudgePreferences = allOn, selective: Boolean = false, allowedApps: List<String> = emptyList(), nudgeSinks: Boolean = true, useCurrentForeground: Boolean = false) =
        makePipeline(platform = platform, nudgePreferences = prefs, selective = selective, allowedApps = allowedApps, nudgeSinks = nudgeSinks, useCurrentForeground = useCurrentForeground)

    private suspend fun TestScope.once(p: TestPipeline, risk: com.cognitivefirewall.android.core.contracts.PreliminaryRisk = nudgeV2Risk(), itemKey: String = "fake-item-key-0001", rawText: String = claim): AutomaticOutcome {
        p.transport.autoRisk = risk
        return qualifyAndObserve(p) { p.text(itemKey = itemKey, rawText = rawText) }.second.await()
    }

    private fun AutomaticOutcome.c() = this as AutomaticOutcome.Completed

    @Test
    fun epistemicNudgeGoesToTheNudgeSinkWithTemplateCopyNeverTheNotifier() = runTest {
        val p = pipeline()
        val out = once(p).c()
        assertEquals(AlertDecisionReason.BELOW_THRESHOLD, out.reason)
        assertFalse(out.notified)
        assertEquals(NudgeOutcome(NudgeDecisionReason.NUDGE, true), out.nudge)
        assertEquals(OverlayOutcome(OverlayDecisionReason.LABEL, true), out.overlay)
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, out.shownTier)
        assertTrue(out.digestRecorded)
        assertTrue(p.notifier.alerts.isEmpty())
        val n = p.nudgeSink.nudges.single()
        val copy = formatInstantNudge(n.risk, UiLocale.EN_US)
        assertEquals(copy.title, n.title)
        assertEquals(copy.selfQuestion, n.selfQuestion)
        assertEquals(copy.body, n.body)
        assertEquals("Unverified · No source given · Not fact-checked", n.title)
        assertEquals(localizeSelfQuestion(EpistemicSignal.UNSOURCED_CLAIM, UiLocale.EN_US), n.selfQuestion)
        assertEquals("Numbers without context", n.body)
        assertEquals(listOf(EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.NUMBERS_WITHOUT_CONTEXT), n.signals)
        val everything = listOf(out.risk.selfQuestions, p.nudgeSink.nudges.map { it.title + it.selfQuestion + it.body }, p.overlaySink.shown.map { it.label.text }).toString()
        assertFalse(everything.contains(SERVER_QUESTION_CANARY))
        // History records the presented tier and the signal CODES, never the self-question text.
        val row = p.history.rows.single()
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, row.nudgeTier)
        assertEquals(listOf(EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.NUMBERS_WITHOUT_CONTEXT), row.signals)
    }

    @Test
    fun legacyMisleadingHeadlineOnAV2NudgeIsStillANudge() = runTest {
        val p = pipeline()
        val out = once(p, misleadingV2Risk()).c()
        assertEquals(AlertDecisionReason.NOT_ALERT_TIER, out.reason)
        assertFalse(out.notified)
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, out.shownTier)
        assertTrue(p.notifier.alerts.isEmpty())
        assertEquals(1, p.nudgeSink.nudges.size)
    }

    @Test
    fun scamSubclassOnlyNotifiesAndUnassessedKeepsTheLegacyPath() = runTest {
        val p = pipeline()
        val scam = once(p, scamV2Risk(92)).c()
        assertEquals(AlertDecisionReason.NOTIFY, scam.reason)
        assertEquals(NudgeTier.SCAM_ALERT, scam.shownTier)
        assertEquals(NudgeDecisionReason.NOT_NUDGE_TIER, scam.nudge.reason)
        assertTrue(p.nudgeSink.nudges.isEmpty())
        assertTrue(p.overlaySink.shown.isEmpty())
        val q = pipeline()
        val low = once(q, scamV2Risk(79)).c()
        assertEquals(AlertDecisionReason.BELOW_THRESHOLD, low.reason)
        assertEquals(NudgeTier.NONE, low.shownTier)

        val r = pipeline()
        r.harness.dispatch(ProtectionEvent.AlertThresholdSet(50))
        val legacy = once(r, lowRisk(60)).c()
        assertTrue(legacy.notified)
        assertEquals(NudgeTier.NONE, legacy.shownTier)
        assertEquals(NudgeDecisionReason.NOT_NUDGE_TIER, legacy.nudge.reason)
    }

    @Test
    fun opinionSatireQuotationGetAnOverlayLabelOnAndroidOnly() = runTest {
        for (kind in listOf(ContentKind.OPINION_OR_COMMENTARY, ContentKind.SATIRE_OR_PARODY, ContentKind.QUOTATION_OR_REPORTING)) {
            val p = pipeline()
            val out = once(p, labelV2Risk(kind)).c()
            assertFalse(out.notified)
            assertEquals(NudgeOutcome(NudgeDecisionReason.NOT_NUDGE_TIER, false), out.nudge)
            assertEquals(OverlayOutcome(OverlayDecisionReason.LABEL, true), out.overlay)
            assertEquals(NudgeTier.OPINION_LABEL, out.shownTier)
            val ev = p.overlaySink.shown.single()
            assertEquals("fake-item-key-0001", ev.anchorItemKey)
            assertEquals(OverlayLabel(NudgeTier.OPINION_LABEL, formatNudge(labelV2Risk(kind), UiLocale.EN_US).title, out.contentId), ev.label)
            assertTrue(p.nudgeSink.nudges.isEmpty())
            // A SHOWN label is recorded under the default 'alerts' policy (every shown item has a
            // row, so its 24-hour excerpt can be kept).
            assertEquals(NudgeTier.OPINION_LABEL, p.history.rows.single().nudgeTier)
        }
        val ios = pipeline(platform = Platform.IOS)
        ios.ocr.text = claim
        ios.transport.autoRisk = labelV2Risk()
        val out = qualifyAndObserve(ios) { ios.frame() }.second.await().c()
        assertEquals(OverlayOutcome(OverlayDecisionReason.OVERLAY_ANDROID_ONLY, false), out.overlay)
        assertTrue(ios.overlaySink.shown.isEmpty())
        val iosNudge = pipeline(platform = Platform.IOS)
        iosNudge.ocr.text = claim
        iosNudge.transport.autoRisk = nudgeV2Risk()
        assertTrue(qualifyAndObserve(iosNudge) { iosNudge.frame() }.second.await().c().nudge.delivered)
        assertEquals("ios_global_screen", iosNudge.coordinator.digest.rows()[0].sourceLabel)
    }

    @Test
    fun preferencesAreReadAtEveryDecision() = runTest {
        val off = pipeline(prefs = NudgePreferences(instantNudges = false, readingDigest = false, overlayLabels = false))
        val a = once(off, nudgeV2Risk(95)).c()
        assertEquals(NudgeDecisionReason.INSTANT_NUDGES_OFF, a.nudge.reason)
        assertEquals(OverlayDecisionReason.OVERLAY_LABELS_OFF, a.overlay.reason)
        assertFalse(a.digestRecorded)
        assertEquals(0, off.coordinator.digest.size)
        assertTrue(once(off, scamV2Risk(), "fake-item-c", SCAM_TEXT).c().notified)

        val defaults = makePipeline()
        assertEquals(DEFAULT_NUDGE_PREFERENCES, defaults.nudgePrefs)
        // The default threshold is 75; a claim at 75 is nudged, one at 72 is not (digest: none).
        val d = once(defaults, nudgeV2Risk(DEFAULT_NUDGE_THRESHOLD)).c()
        assertTrue(d.nudge.delivered)
        assertEquals(OverlayDecisionReason.OVERLAY_LABELS_OFF, d.overlay.reason)
        assertTrue(d.digestRecorded)
        val below = once(defaults, nudgeV2Risk(72), "fake-item-d", "Another claim: 31% of mock readers agree, sources say.").c()
        assertEquals(NudgeDecisionReason.BELOW_THRESHOLD, below.nudge.reason)
        assertEquals(NudgeTier.NONE, defaults.coordinator.digest.rows().last().tier)

        val high = pipeline(prefs = allOn.copy(nudgeThreshold = 90))
        val h = once(high, nudgeV2Risk(72)).c()
        assertEquals(NudgeDecisionReason.BELOW_THRESHOLD, h.nudge.reason)
        assertEquals(OverlayDecisionReason.BELOW_THRESHOLD, h.overlay.reason)
        assertEquals(NudgeTier.NONE, high.coordinator.digest.rows()[0].tier)
    }

    /**
     * A MIXED claim (opinion wrapped around a claim) at the default threshold 75 goes
     * through the whole coordinator like a factual one: silent nudge, no notification, digest and history keep codes
     * only (content kind MIXED, presented tier EPISTEMIC_NUDGE). One point below the default it is counted, not nudged.
     */
    @Test
    fun defaultNudgesAMixedClaimAt75EndToEnd() = runTest {
        val p = makePipeline()
        assertEquals(DEFAULT_NUDGE_PREFERENCES, p.nudgePrefs)
        assertEquals(75, DEFAULT_NUDGE_THRESHOLD)
        val mixed = nudgeV2Risk(DEFAULT_NUDGE_THRESHOLD).copy(contentKind = ContentKind.MIXED)
        val out = once(p, mixed).c()
        assertFalse(out.notified)
        assertTrue(p.notifier.alerts.isEmpty())
        assertEquals(NudgeOutcome(NudgeDecisionReason.NUDGE, true), out.nudge)
        assertEquals(OverlayDecisionReason.OVERLAY_LABELS_OFF, out.overlay.reason) // overlay labels are off by default
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, out.shownTier)
        val n = p.nudgeSink.nudges.single()
        assertEquals("Unverified · No source given · Not fact-checked", n.title)
        assertFalse(listOf(n.title, n.selfQuestion, n.body).toString().contains(SERVER_QUESTION_CANARY))
        val digestRow = p.coordinator.digest.rows().single()
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, digestRow.tier)
        assertEquals(ContentKind.MIXED, digestRow.contentKind)
        val historyRow = p.history.rows.single()
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, historyRow.nudgeTier)
        assertEquals(ContentKind.MIXED, historyRow.contentKind)

        p.clock.advance(3 * 60_000) // past the 2-minute nudge spacing
        val below = once(p, nudgeV2Risk(DEFAULT_NUDGE_THRESHOLD - 1).copy(contentKind = ContentKind.MIXED), "fake-item-m2", "Another claim: 31% of mock readers agree, sources say.").c()
        assertEquals(NudgeDecisionReason.BELOW_THRESHOLD, below.nudge.reason)
        assertEquals(1, p.nudgeSink.nudges.size)
        assertEquals(NudgeTier.NONE, p.coordinator.digest.rows().last().tier)
        assertEquals(ContentKind.MIXED, p.coordinator.digest.rows().last().contentKind)
    }

    @Test
    fun unreadablePreferencesFailClosedAndTurningTheDigestOffDeletesIt() = runTest {
        val p = pipeline()
        once(p)
        assertEquals(1, p.coordinator.digest.size)
        p.nudgePrefs = null
        p.clock.advance(3 * 60_000)
        val out = once(p, nudgeV2Risk(), "fake-item-b", "$claim Again 2.").c()
        assertEquals(NudgeDecisionReason.INVALID_PREFERENCES, out.nudge.reason)
        assertEquals(OverlayDecisionReason.INVALID_PREFERENCES, out.overlay.reason)
        assertFalse(out.digestRecorded)
        assertEquals(1, p.coordinator.digest.size)
        p.nudgePrefs = allOn.copy(nudgeThreshold = 101) // invalid range: also unreadable
        assertEquals(NudgeDecisionReason.INVALID_PREFERENCES, once(p, nudgeV2Risk(), "fake-item-c", "$claim Again 3.").c().nudge.reason)

        p.nudgePrefs = allOn.copy(readingDigest = false)
        once(p, nudgeV2Risk(), "fake-item-d", "$claim Again 4.")
        assertEquals(0, p.coordinator.digest.size)
        assertEquals(1L, p.telemetry.total("digest_deleted"))
    }

    @Test
    fun missingOrFailingSinks() = runTest {
        val p = pipeline(nudgeSinks = false)
        val out = once(p).c()
        assertEquals(NudgeOutcome(NudgeDecisionReason.INSTANT_NUDGES_OFF, false), out.nudge)
        assertEquals(OverlayDecisionReason.OVERLAY_LABELS_OFF, out.overlay.reason)
        val q = pipeline()
        q.nudgeSink.fail = true
        val f = once(q).c()
        assertEquals(NudgeOutcome(NudgeDecisionReason.NUDGE, false), f.nudge)
        assertEquals(1L, q.telemetry.total("nudge_dispatch_failed"))
        // Not charged to the throttle: a later item can still be nudged right away.
        q.nudgeSink.fail = false
        assertTrue(once(q, nudgeV2Risk(), "fake-item-b", "$claim B2.").c().nudge.delivered)
    }

    @Test
    fun stalenessRacesUseTheSameRulesAsAlerts() = runTest {
        // Pause mid-flight: aborted, nothing presented or recorded.
        val a = pipeline()
        val pa = qualifyAndObserve(a) { a.text(rawText = claim) }.second
        a.harness.dispatch(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        a.transport.resolveQuick(0, nudgeV2Risk())
        assertEquals(AutomaticOutcome.Aborted, pa.await())
        assertTrue(a.nudgeSink.nudges.isEmpty() && a.overlaySink.shown.isEmpty())
        assertEquals(0, a.coordinator.digest.size)

        // Instant nudges switched off mid-flight: the CURRENT preference wins.
        val b = pipeline()
        val pb = qualifyAndObserve(b) { b.text(rawText = claim) }.second
        b.nudgePrefs = allOn.copy(instantNudges = false)
        b.transport.resolveQuick(0, nudgeV2Risk())
        assertEquals(NudgeDecisionReason.INSTANT_NUDGES_OFF, pb.await().c().nudge.reason)

        // Content no longer observed when the answer lands.
        val c = pipeline()
        val pc = qualifyAndObserve(c) { c.text(rawText = claim) }.second
        c.clock.advance(5000)
        c.transport.resolveQuick(0, nudgeV2Risk())
        val oc = pc.await().c()
        assertEquals(NudgeDecisionReason.CONTENT_NOT_VISIBLE, oc.nudge.reason)
        assertEquals(OverlayDecisionReason.CONTENT_NOT_VISIBLE, oc.overlay.reason)
        assertTrue(c.nudgeSink.nudges.isEmpty())
    }

    @Test
    fun selectiveAppsASwitchToABankDropsTheNudgeAndAnAllowedAppIsLabeledInTheDigest() = runTest {
        val p = pipeline(selective = true, allowedApps = listOf(SOCIAL_APP), useCurrentForeground = true)
        p.currentForeground = windowFor(p.clock, SOCIAL_APP)
        val pending = qualifyAndObserve(p) { p.text(rawText = claim, windowInfo = windowFor(p.clock, SOCIAL_APP), appIdVerified = SOCIAL_APP) }.second
        assertEquals(1, p.transport.quick.size)
        p.currentForeground = windowFor(p.clock, BANK_APP)
        p.transport.resolveQuick(0, nudgeV2Risk())
        assertFalse(pending.await() is AutomaticOutcome.Completed)
        assertTrue(p.nudgeSink.nudges.isEmpty() && p.overlaySink.shown.isEmpty())

        val q = pipeline(selective = true, allowedApps = listOf(SOCIAL_APP))
        q.transport.autoRisk = nudgeV2Risk()
        val out = qualifyAndObserve(q) { q.text(rawText = claim, windowInfo = windowFor(q.clock, SOCIAL_APP), appIdVerified = SOCIAL_APP) }.second.await().c()
        assertTrue(out.nudge.delivered)
        assertEquals("android:$SOCIAL_APP", q.coordinator.digest.rows()[0].sourceLabel)
    }

    @Test
    fun overlayChipsAreClearedOnPauseStopAndAppChange() = runTest {
        val p = pipeline()
        once(p, labelV2Risk())
        assertEquals(1, p.overlaySink.shown.size)
        val before = p.overlaySink.clears
        p.harness.dispatch(ProtectionEvent.PauseRequested(ActionSource.USER_IN_APP))
        assertTrue(p.overlaySink.clears > before)
        val mid = p.overlaySink.clears
        p.harness.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
        assertTrue(p.overlaySink.clears > mid)
        val last = p.overlaySink.clears
        p.coordinator.onAppChanged()
        assertTrue(p.overlaySink.clears > last)
    }

    @Test
    fun nudgeRateLimitsAreSeparateFromScamAlerts() = runTest {
        val p = pipeline()
        assertTrue(once(p, nudgeV2Risk(), "fake-item-a", "$claim A1.").c().nudge.delivered)
        p.clock.advance(30_000)
        val second = once(p, nudgeV2Risk(), "fake-item-b", "$claim B2.").c()
        assertEquals(NudgeOutcome(NudgeDecisionReason.RATE_LIMITED, false), second.nudge)
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, second.shownTier) // the overlay chip still labels it
        assertEquals(2, p.overlaySink.shown.size)
        assertEquals(2, p.coordinator.digest.rows().count { it.tier == NudgeTier.EPISTEMIC_NUDGE })
        // A scam alert is not blocked by the nudge throttle.
        assertTrue(once(p, scamV2Risk(), "fake-item-c", SCAM_TEXT).c().notified)
        p.clock.advance(2 * 60_000)
        assertTrue(once(p, nudgeV2Risk(), "fake-item-d", "$claim D4.").c().nudge.delivered)
        assertNotEquals(p.nudgeSink.nudges[0].contentId, p.nudgeSink.nudges[1].contentId)
    }
}

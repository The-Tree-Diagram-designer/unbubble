package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.text.itemExcerptOf
import com.cognitivefirewall.android.data.HistoryRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Item excerpts in the scan path: a shown nudge / scam alert names its item (verified app id + the excerpt
 * of the REDACTED text that was sent); the history row of every shown item gets the same excerpt in the separate store,
 * keyed by its row id, while the row itself stays text-free; nothing is kept for an item that was not shown; the request
 * to the relay is unchanged (no extra field). Fakes only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanCoordinatorExcerptTest {
    private val prefs = NudgePreferences(instantNudges = true, readingDigest = true, overlayLabels = false, nudgeThreshold = 60)
    private val claim = "Call $FAKE_PHONE now: studies show 80% of people recover in 3 days because of this tea."

    private suspend fun TestScope.once(p: TestPipeline, risk: PreliminaryRisk, rawText: String = claim, app: String? = SOCIAL_APP): AutomaticOutcome.Completed {
        p.transport.autoRisk = risk
        val out = qualifyAndObserve(p) {
            if (app != null) p.text(rawText = rawText, windowInfo = windowFor(p.clock, app), appIdVerified = app) else p.text(rawText = rawText)
        }.second.await()
        return out as AutomaticOutcome.Completed
    }

    @Test
    fun aShownNudgeNamesItsItemAndItsRowKeepsTheSameExcerptOutsideTheRow() = runTest {
        val p = makePipeline(nudgePreferences = prefs, selective = true, allowedApps = listOf(SOCIAL_APP))
        val out = once(p, nudgeV2Risk(gap = 82))
        assertTrue(out.nudge.delivered)
        val sent = p.transport.quick.single().request.envelope.text
        val expected = itemExcerptOf(sent)!!
        val n = p.nudgeSink.nudges.single()
        assertEquals(SOCIAL_APP, n.appId)
        assertEquals(expected, n.excerpt)
        // Built from the redacted text: the phone number is a token, never digits.
        assertTrue(expected, expected.contains("[PHONE]"))
        assertFalse(expected, expected.contains("555") || expected.contains("0143"))
        assertFalse(n.toString().contains("tea") || n.toString().contains("PHONE"))

        // The same excerpt is kept for the row of the shown nudge, keyed by its id, with the coordinator's time.
        val row = p.history.rows.single()
        assertEquals(NudgeTier.EPISTEMIC_NUDGE, row.nudgeTier)
        assertEquals(82, row.evidenceGapScore)
        assertEquals(mapOf(row.id to (expected to p.clock.wall)), p.excerpts.saved)
        // The row itself stays text-free.
        val json = ContractJson.json.encodeToString(HistoryRow.serializer(), row)
        assertFalse(json, json.contains("[PHONE]") || json.contains("studies") || json.contains("Call"))
        // The relay request carries only the envelope it always carried (no excerpt field anywhere).
        assertFalse(ContractJson.json.encodeToString(com.cognitivefirewall.android.core.contracts.QuickScanRequest.serializer(), p.transport.quick.single().request).contains("excerpt"))
    }

    @Test
    fun aScamAlertNamesItsItemAndKeepsTheExcerptToo() = runTest {
        val p = makePipeline(nudgePreferences = prefs, selective = true, allowedApps = listOf(SOCIAL_APP))
        val out = once(p, scamRisk(), rawText = SCAM_TEXT)
        assertTrue(out.notified)
        val alert = p.notifier.alerts.single()
        val expected = itemExcerptOf(p.transport.quick.single().request.envelope.text)!!
        assertEquals(SOCIAL_APP, alert.appId)
        assertEquals(expected, alert.excerpt)
        // The canary at the end of the scam text is far past ~30 characters.
        assertFalse(expected.contains(CANARY))
        assertFalse(alert.toString().contains("parcel"))
        val row = p.history.rows.single()
        assertEquals(NudgeTier.SCAM_ALERT, row.nudgeTier)
        assertEquals(expected, p.excerpts.saved.getValue(row.id).first)
    }

    @Test
    fun nothingIsKeptForAnItemThatWasNotShown() = runTest {
        // SETTLED history records every accepted result; only shown ones get an excerpt.
        val p = makePipeline(
            nudgePreferences = prefs.copy(nudgeThreshold = 90),
            selective = true,
            allowedApps = listOf(SOCIAL_APP),
            config = ScanCoordinatorConfig(history = HistoryPolicyConfig(AutomaticHistoryPolicy.SETTLED, true)),
        )
        val out = once(p, nudgeV2Risk(gap = 72))
        assertFalse(out.nudge.delivered)
        assertEquals(NudgeTier.NONE, out.shownTier)
        assertEquals(1, p.history.rows.size)
        assertTrue(p.excerpts.saved.isEmpty())
        assertTrue(p.nudgeSink.nudges.isEmpty())
    }

    /**
     * Under the DEFAULT history policy (ALERTS) a shown overlay label gets a row, so its excerpt is
     * kept like a nudge's (every shown nudge, label and scam alert); a label that could not be shown gets neither.
     */
    @Test
    fun aShownLabelGetsARowAndItsExcerptUnderTheDefaultPolicy() = runTest {
        val labels = prefs.copy(overlayLabels = true)
        val p = makePipeline(nudgePreferences = labels, selective = true, allowedApps = listOf(SOCIAL_APP))
        assertEquals(AutomaticHistoryPolicy.ALERTS, HistoryPolicyConfig().recordAutomatic)
        val out = once(p, labelV2Risk())
        assertTrue(out.overlay.shown)
        assertEquals(NudgeTier.OPINION_LABEL, out.shownTier)
        val row = p.history.rows.single()
        assertEquals(NudgeTier.OPINION_LABEL, row.nudgeTier)
        assertEquals(row.id, out.historyRowId)
        assertEquals(itemExcerptOf(p.transport.quick.single().request.envelope.text), p.excerpts.saved.getValue(row.id).first)

        val q = makePipeline(nudgePreferences = labels, selective = true, allowedApps = listOf(SOCIAL_APP))
        q.overlaySink.fail = true
        val failed = once(q, labelV2Risk())
        assertFalse(failed.overlay.shown)
        assertEquals(NudgeTier.NONE, failed.shownTier)
        assertNull(failed.historyRowId)
        assertTrue(q.history.rows.isEmpty())
        assertTrue(q.excerpts.saved.isEmpty())
    }

    @Test
    fun withoutAnAppIdTheNudgeStillNamesTheExcerptAndAFailingStoreNeverBreaksTheScan() = runTest {
        // Screen recording mode (no verified app): no app id; the excerpt still identifies the item.
        val p = makePipeline(nudgePreferences = prefs)
        val out = once(p, nudgeV2Risk(gap = 80), app = null)
        assertTrue(out.nudge.delivered)
        assertNull(p.nudgeSink.nudges.single().appId)
        assertTrue(p.nudgeSink.nudges.single().excerpt!!.isNotEmpty())

        val q = makePipeline(nudgePreferences = prefs, selective = true, allowedApps = listOf(SOCIAL_APP))
        q.excerpts.accept = false
        val o = once(q, nudgeV2Risk(gap = 82))
        assertTrue(o.nudge.delivered)
        assertTrue(o.historyRowId != null)
        assertTrue(q.excerpts.saved.isEmpty())

        // A store that throws (even a checked IOException from the Keystore) never breaks the scan.
        val r = makePipeline(nudgePreferences = prefs, selective = true, allowedApps = listOf(SOCIAL_APP))
        r.excerpts.throwOnSave = java.io.IOException("fake keystore failure")
        val t = once(r, nudgeV2Risk(gap = 82))
        assertTrue(t.nudge.delivered)
        assertTrue(t.historyRowId != null)
    }
}

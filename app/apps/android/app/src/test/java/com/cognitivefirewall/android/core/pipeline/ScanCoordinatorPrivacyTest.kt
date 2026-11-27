package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.text.TextLanguage
import com.cognitivefirewall.android.data.HistoryRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ports of privacy.test.ts and prefilter.test.ts: history rows, telemetry, outcomes, metrics and notifications never
 * contain captured or submitted text; counters come from the closed vocabulary only; the claim prefilter can never
 * put text on the wire that did not come out of redaction. Fake data only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanCoordinatorPrivacyTest {
    private val forbidden = listOf(CANARY, "gift cards", "parcel", FAKE_PHONE, "555 0143", "[PHONE]", "12,345", "4111", "balance", "Wow so true")

    private fun assertClean(label: String, value: Any?) {
        val s = value.toString()
        for (f in forbidden) assertFalse("$label contains \"$f\"", s.contains(f))
    }

    private suspend fun TestScope.exercise(p: TestPipeline): List<AutomaticOutcome> {
        val outcomes = ArrayList<AutomaticOutcome>()
        p.transport.autoRisk = scamRisk()
        for ((text, key) in listOf(SCAM_TEXT to "fake-item-a", BANK_SCREEN_TEXT to "fake-item-b", "Wow so true" to "fake-item-c")) {
            val (first, second) = qualifyAndObserve(p) { p.text(rawText = text, itemKey = key) }
            outcomes += first
            outcomes += second.await()
        }
        p.clock.advance(31_000)
        val (f, s) = qualifyAndObserve(p) { p.text(rawText = "$SCAM_TEXT copy", itemKey = "fake-item-d") }
        outcomes += f
        outcomes += s.await()
        p.harness.dispatch(ProtectionEvent.StopRequested(ActionSource.USER_IN_APP))
        outcomes += p.coordinator.observeAutomatic(p.text())
        for (t in listOf(SCAM_TEXT, BANK_SCREEN_TEXT, "Wow so true")) p.coordinator.analyzeManual(ManualAnalysisInput(t, null, null, ContentSource.MANUAL_PASTE))
        p.transport.failAll = true
        p.coordinator.analyzeManual(ManualAnalysisInput("$SCAM_TEXT again", null, null, ContentSource.MANUAL_PASTE))
        return outcomes
    }

    @Test
    fun historyRowsHoldNoTextAndOnlyTheV2Fields() = runTest {
        val p = makePipeline(config = ScanCoordinatorConfig(history = HistoryPolicyConfig(AutomaticHistoryPolicy.SETTLED, true)))
        exercise(p)
        assertTrue(p.history.rows.size >= 5)
        for (row in p.history.rows) {
            assertTrue(row.validate().isEmpty())
            val keys = ContractJson.json.encodeToJsonElement(HistoryRow.serializer(), row).jsonObject.keys
            assertEquals(
                setOf("abstainReason", "alertKind", "at", "categories", "contentId", "contentKind", "evidenceGapScore", "id", "modelId", "nudgeTier", "origin", "rubricVersion", "signals", "sourceLabel", "suspicionScore", "topic", "userFeedback"),
                keys,
            )
        }
        assertClean("history", p.history.rows.map { ContractJson.json.encodeToString(HistoryRow.serializer(), it) })
    }

    @Test
    fun telemetryIsClosedVocabularyCountersAndStageDurationsOnly() = runTest {
        val p = makePipeline()
        val outcomes = exercise(p)
        val allowed = PIPELINE_COUNTERS.toSet()
        for ((name, inc) in p.telemetry.counters) {
            assertTrue(name, name in allowed)
            assertTrue(inc > 0)
        }
        assertClean("telemetry", p.telemetry.counters)
        assertClean("metrics", p.coordinator.metrics())
        assertClean("outcomes", outcomes.map { if (it is AutomaticOutcome.Completed) it.copy(risk = it.risk.copy(reasons = emptyList())) else it })
        assertTrue(p.notifier.alerts.isNotEmpty())
        assertClean("notifications", p.notifier.alerts.map { it.title + "|" + it.body + "|" + it.contentId })
        // Counter names cannot carry text: anything outside the vocabulary is refused.
        val t = PipelineTelemetry()
        t.count("dropped_$CANARY")
        assertTrue(t.counterSnapshot().isEmpty())
    }

    @Test
    fun serverEchoesInReasonsNeverReachOutcomesNotificationsOrManualCards() = runTest {
        val p = makePipeline()
        val echo = scamRisk().copy(reasons = listOf("pay with gift cards $CANARY"))
        val (_, second) = qualifyAndObserve(p) { p.text() }
        p.transport.resolveQuick(0, echo)
        val out = second.await() as AutomaticOutcome.Completed
        assertTrue(out.notified)
        assertClean("outcome", out)
        assertClean("notifier", p.notifier.alerts.map { it.title + it.body })
        p.transport.autoRisk = echo
        val manual = p.coordinator.analyzeManual(ManualAnalysisInput(SCAM_TEXT, null, null, ContentSource.MANUAL_PASTE))
        assertEquals(listOf("Asks for money or a transfer"), manual.risk.reasons)
        assertClean("manual", manual.display)
    }

    @Test
    fun theEnvelopeCarriesRedactedTextOnlyAndOutcomesNeverPrintText() = runTest {
        val p = makePipeline()
        p.transport.autoRisk = scamRisk()
        qualifyAndObserve(p) { p.text() }.second.await()
        val env = p.transport.quick[0].request.envelope
        assertFalse(env.text.contains(FAKE_PHONE))
        assertFalse(env.toString().contains("parcel"))
        assertFalse(AutomaticObservation(ObservationKind.ACCESSIBILITY_TEXT, ContentSource.ANDROID_ACCESSIBILITY, itemKey = "k", visibleFraction = 1.0, screen = VISIBLE_SCREEN, text = { SCAM_TEXT }, epoch = 0, at = 0).toString().contains("parcel"))
        assertFalse(ManualAnalysisInput(SCAM_TEXT, null, null, ContentSource.MANUAL_PASTE).toString().contains("parcel"))
        assertFalse(minimizeText(SCAM_TEXT).toString().contains("parcel"))
        assertFalse(OcrResult(SCAM_TEXT, 0.9).toString().contains("parcel"))
    }

    // -- claim prefilter (prefilter.test.ts) -------------------------------------------------------

    private class Stub(val likely: Boolean = true, val sentences: List<String> = emptyList(), val boom: Boolean = false) : ClaimPrefilter {
        var selectCalls = 0

        override fun claimLikeness(text: String, lang: TextLanguage): ClaimLikenessVerdict {
            if (boom) throw IllegalStateException("x")
            return ClaimLikenessVerdict(0.5, likely)
        }

        override fun selectClaimSentences(text: String, lang: TextLanguage, max: Int): List<String> {
            selectCalls++
            return sentences
        }
    }

    private val text = "Studies show 80% recover.\nThe tea works because of herbs.\nSee you!"

    private companion object {
        /**
         * Non-claims (tests/privacy/fixtures.ts): since the deny-list prefilter only clearly-not-a-claim
         * text stays local, so the chit-chat is thanks / laughter / a farewell with the canary as a handle
         * (handle_or_username); an invitation such as "See you at 7 for dinner" is now sent on purpose.
         */
        const val CHAT_CANARY = "CHATCANARY_4K2P"
        const val CHITCHAT_EN = "Thanks so much @$CHAT_CANARY, see you tomorrow! 😂"
        const val CHITCHAT_ZH = "哈哈哈，好的，谢谢@$CHAT_CANARY！明天见～"
        const val MIXED_CHAT_AND_CLAIM = "$CHITCHAT_EN\nEveryone knows this herbal tea cures diabetes in 3 days, doctors are hiding it, share before they delete it!"
    }

    @Test
    fun selectClaimsPassThroughNoClaimSelectionAndFailures() {
        assertEquals(text, (selectClaims(null, text, TextLanguage.EN, 3) as ClaimSelection.Passthrough).text)
        val none = Stub(likely = false, sentences = listOf("x"))
        assertEquals(ClaimSelection.NoClaim, selectClaims(none, text, TextLanguage.EN, 3))
        assertEquals(0, none.selectCalls)
        val all = listOf("Studies show 80% recover.", "The tea works because of herbs.", "See you!")
        assertEquals("${all[0]}\n${all[1]}", (selectClaims(Stub(sentences = all.take(2)), text, TextLanguage.EN, 3) as ClaimSelection.Selected).text)
        assertEquals(all[0], (selectClaims(Stub(sentences = all), text, TextLanguage.EN, 1) as ClaimSelection.Selected).text)
        assertEquals("Studies show 80%  recover. The tea", (selectClaims(Stub(sentences = listOf("Studies show 80%  recover. The tea")), text, TextLanguage.EN, 3) as ClaimSelection.Selected).text)
        assertEquals(ClaimSelection.NoClaim, selectClaims(Stub(sentences = listOf("Studies show 81% recover.")), text, TextLanguage.EN, 3))
        assertEquals(ClaimSelection.NoClaim, selectClaims(Stub(sentences = listOf("", "   ")), text, TextLanguage.EN, 3))
        assertEquals(ClaimSelection.Failed, selectClaims(Stub(boom = true), text, TextLanguage.EN, 3))
        val long = "A claim with 1 number. ".repeat(200)
        val r = selectClaims(Stub(sentences = List(3) { long.trim() }), long, TextLanguage.EN, 3)
        if (r is ClaimSelection.Selected) assertTrue(r.text.length <= MAX_ENVELOPE_TEXT_CHARS)
        assertEquals(ClaimSelection.NoClaim, selectClaims(TextClaimPrefilter, "Hi there! See you later.", TextLanguage.EN, 3))
        assertTrue(selectClaims(TextClaimPrefilter, "Hello friends! Studies show 80% of people recover in 3 days because of this tea.", TextLanguage.EN, 3) is ClaimSelection.Selected)
        // Deny-list: thanks / laughter / a farewell with a handle stays local; next to a claim only the
        // claim is selected, without the handle or any word of the chat line.
        assertEquals(ClaimSelection.NoClaim, selectClaims(TextClaimPrefilter, CHITCHAT_EN, TextLanguage.EN, 3))
        assertEquals(ClaimSelection.NoClaim, selectClaims(TextClaimPrefilter, CHITCHAT_ZH, TextLanguage.ZH, 3))
        val mixed = selectClaims(TextClaimPrefilter, MIXED_CHAT_AND_CLAIM, TextLanguage.EN, 3) as ClaimSelection.Selected
        assertTrue(mixed.text.contains("herbal tea"))
        for (chat in listOf(CHAT_CANARY, "Thanks", "tomorrow")) assertFalse(chat, mixed.text.contains(chat))
    }

    @Test
    fun theCoordinatorPrefiltersAutomaticTextOnly() = runTest {
        // Default (core/text) prefilter: chit-chat stays local with abstain no_claim; claims are selected.
        val p = makePipeline(claimPrefilter = TextClaimPrefilter)
        val chitChat = listOf("Hi there! See you later, have a lovely evening everyone.", CHITCHAT_EN, CHITCHAT_ZH)
        for ((i, chat) in chitChat.withIndex()) {
            assertEquals(chat, AutomaticOutcome.Skipped(AutomaticSkipReason.NO_CLAIM, AbstainReason.NO_CLAIM), qualifyAndObserve(p) { p.text(itemKey = "fake-chat-$i", rawText = chat) }.second.await())
            p.clock.advance(31_000)
        }
        assertTrue(p.transport.quick.isEmpty())
        assertEquals(chitChat.size.toLong(), p.telemetry.total("skipped_no_claim"))
        p.transport.autoRisk = nudgeV2Risk()
        qualifyAndObserve(p) { p.text(itemKey = "fake-item-b", rawText = "Hello friends! Studies show 80% of people recover in 3 days because of this tea.") }.second.await()
        assertEquals(1, p.transport.quick.size)
        assertTrue(p.transport.quick[0].request.envelope.text.contains("Studies show 80%"))
        // A chat line next to a claim: only the claim leaves the device (no handle, no word of the chat line).
        p.clock.advance(31_000)
        qualifyAndObserve(p) { p.text(itemKey = "fake-item-mixed", rawText = MIXED_CHAT_AND_CLAIM) }.second.await()
        assertEquals(2, p.transport.quick.size)
        val sent = p.transport.quick[1].request.envelope.text
        assertTrue(sent.contains("herbal tea"))
        for (chat in listOf(CHAT_CANARY, "Thanks", "tomorrow")) assertFalse(chat, sent.contains(chat))

        // A failing prefilter fails closed with no abstain reason (not a finding about the text).
        val stub = StubClaimPrefilter().apply { throwOnCall = true }
        val q = makePipeline(claimPrefilter = stub)
        assertEquals(AutomaticOutcome.Skipped(AutomaticSkipReason.NO_CLAIM), qualifyAndObserve(q) { q.text() }.second.await())
        assertEquals(1L, q.telemetry.total("claim_prefilter_failed"))

        // The stub sees only redacted text; pass-through is counted.
        val s = StubClaimPrefilter()
        val r = makePipeline(claimPrefilter = s)
        r.transport.autoRisk = scamRisk()
        qualifyAndObserve(r) { r.text() }.second.await()
        assertTrue(s.seen.isNotEmpty() && s.seen.none { it.contains(FAKE_PHONE) })
        val passthrough = makePipeline()
        passthrough.transport.autoRisk = scamRisk()
        qualifyAndObserve(passthrough) { passthrough.text() }.second.await()
        assertEquals(1L, passthrough.telemetry.total("claim_prefilter_unavailable"))

        // Manual text is never prefiltered.
        val m = makePipeline(state = PipelineState.PRIVATE, claimPrefilter = StubClaimPrefilter().apply { throwOnCall = true })
        m.transport.autoRisk = scamRisk()
        assertEquals(ManualStatus.COMPLETED, m.coordinator.analyzeManual(ManualAnalysisInput("Hi there, this is a long friendly message without claims at all.", null, null, ContentSource.MANUAL_PASTE)).status)
    }
}

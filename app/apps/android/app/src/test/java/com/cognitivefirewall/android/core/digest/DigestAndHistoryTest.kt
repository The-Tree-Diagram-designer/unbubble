package com.cognitivefirewall.android.core.digest

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.pipeline.historyRowFor
import com.cognitivefirewall.android.core.pipeline.nudgeV2Risk
import com.cognitivefirewall.android.core.pipeline.scamRisk
import com.cognitivefirewall.android.data.DigestRowsCodec
import com.cognitivefirewall.android.data.HISTORY_ROW_VERSION
import com.cognitivefirewall.android.data.HistoryOrigin
import com.cognitivefirewall.android.data.HistoryRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports of digest/digest.test.ts and history v2 rules: local-only, counts-only, deletable, no text. Fake data only. */
class DigestAndHistoryTest {
    private val t0 = IsoTime.parseMillis("2026-10-16T08:07:31.123Z")!!
    private val day = 24 * 60 * 60 * 1000L

    private fun nudge(kind: ContentKind? = ContentKind.FACTUAL_CLAIM, signals: List<EpistemicSignal> = listOf(EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.CAUSAL_LEAP), topic: Topic? = Topic.HEALTH_MEDICINE, abstained: Boolean = false) =
        DigestRiskCodes(abstained, kind, signals, topic)

    private fun row(tier: NudgeTier = NudgeTier.EPISTEMIC_NUDGE, risk: DigestRiskCodes = nudge(), label: String = "android:com.example.newsreader", at: Long = t0) = digestRowFor(at, tier, risk, label)

    @Test
    fun rowsAreMinimizedCountsOnly() {
        assertEquals(DigestRow("2026-10-16T08:00:00.000Z", NudgeTier.EPISTEMIC_NUDGE, ContentKind.FACTUAL_CLAIM, listOf(EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.CAUSAL_LEAP), Topic.HEALTH_MEDICINE, "android:com.example.newsreader"), row())
        for (tier in listOf(NudgeTier.NONE, NudgeTier.OPINION_LABEL, NudgeTier.SCAM_ALERT)) {
            val r = row(tier, nudge(kind = if (tier == NudgeTier.OPINION_LABEL) ContentKind.OPINION_OR_COMMENTARY else ContentKind.FACTUAL_CLAIM))!!
            assertTrue(r.signals.isEmpty())
            assertNull(r.topic)
            assertNull(r.sourceLabel)
        }
        assertEquals(DigestRow("2026-10-16T08:00:00.000Z", NudgeTier.NONE, null, emptyList(), null, null), row(risk = nudge(kind = null, signals = emptyList(), topic = null, abstained = true)))
        assertEquals(900_000L, DIGEST_TIME_GRANULARITY_MS)
        assertEquals("2026-10-16T08:00:00.000Z", digestTimestamp(IsoTime.parseMillis("2026-10-16T08:15:00.000Z")!! - 1))
        assertNull(row(label = "android:CANARY text"))
        assertNull(row(label = "Some App Title"))
        assertNull(row(risk = nudge(signals = emptyList())))
        assertFalse(DigestRow("2026-10-16T08:01:00.000Z", NudgeTier.NONE, null, emptyList(), null, null).isValid())
        assertFalse(DigestRow("2026-10-16T08:00:00.000Z", NudgeTier.NONE, null, listOf(EpistemicSignal.CAUSAL_LEAP), null, null).isValid())
        // Only these six keys exist: no text, score, content id or model id slot.
        val json = ContractJson.json.encodeToJsonElement(DigestRow.serializer(), row()!!).toString()
        assertEquals(setOf("at", "tier", "contentKind", "signals", "topic", "sourceLabel"), Regex("\"(\\w+)\":").findAll(json).map { it.groupValues[1] }.toSet())
    }

    @Test
    fun computeDigestCountsForTheHalfOpenPeriod() {
        val rows = listOfNotNull(
            row(),
            row(label = "ios_global_screen", risk = nudge(signals = listOf(EpistemicSignal.UNSOURCED_CLAIM), topic = null)),
            row(label = "share", risk = nudge(signals = listOf(EpistemicSignal.ONE_SIDED_FRAMING), topic = Topic.POLITICS_GOVERNMENT)),
            row(NudgeTier.SCAM_ALERT, nudge(kind = ContentKind.MIXED)),
            row(NudgeTier.OPINION_LABEL, nudge(kind = ContentKind.OPINION_OR_COMMENTARY)),
            row(NudgeTier.OPINION_LABEL, nudge(kind = ContentKind.SATIRE_OR_PARODY)),
            row(NudgeTier.NONE, nudge(kind = ContentKind.NO_CLAIM)),
            row(NudgeTier.NONE, nudge(kind = null, signals = emptyList(), topic = null, abstained = true)),
        )
        val d = computeDigest(rows, "2026-10-16T00:00:00.000Z", "2026-10-17T00:00:00.000Z")
        assertEquals(8L, d.itemsAnalyzed)
        assertEquals(3L, d.nudges)
        assertEquals(1L, d.scamAlerts)
        assertEquals(2L, d.opinionLabels)
        assertEquals(listOf(EpistemicSignal.UNSOURCED_CLAIM to 2L, EpistemicSignal.CAUSAL_LEAP to 1L, EpistemicSignal.ONE_SIDED_FRAMING to 1L), d.bySignal.toList())
        assertEquals(listOf(Topic.POLITICS_GOVERNMENT to 1L, Topic.HEALTH_MEDICINE to 1L), d.byTopic.toList())
        assertEquals(mapOf("android:com.example.newsreader" to 1L, "ios_global_screen" to 1L, "share" to 1L), d.bySourceLabel)
        assertEquals(listOf("android:com.example.newsreader", "ios_global_screen", "share"), d.bySourceLabel.keys.toList())
        assertEquals(
            listOf(ContentKind.FACTUAL_CLAIM to 3L, ContentKind.OPINION_OR_COMMENTARY to 1L, ContentKind.MIXED to 1L, ContentKind.NO_CLAIM to 1L, ContentKind.SATIRE_OR_PARODY to 1L),
            d.contentKindCounts.toList(),
        )
        assertTrue(d.validate().isEmpty())
        val later = row(at = IsoTime.parseMillis("2026-10-16T16:05:00.000Z")!!)!!
        val local = computeDigest(rows + later, "2026-10-16T00:00:00.000+08:00", "2026-10-17T00:00:00.000+08:00")
        assertEquals(8L, local.itemsAnalyzed)
        assertEquals("2026-10-16T00:00:00.000+08:00", local.periodStart)
        assertEquals(8L, computeDigest(rows, "2026-10-16T08:00:00.000Z", "2026-10-16T08:00:00.001Z").itemsAnalyzed)
        assertEquals(0L, computeDigest(rows, "2026-10-16T08:00:00.001Z", "2026-10-17T00:00:00.000Z").itemsAnalyzed)
        try {
            computeDigest(rows, "2026-10-17T00:00:00.000Z", "2026-10-16T00:00:00.000Z")
            error("an invalid period must throw")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun recorderIsBoundedPrunedDeletableAndPersistsCountsOnly() {
        var now = t0
        val saved = mutableListOf<List<DigestRow>>()
        val r = DigestRecorder(clock = { now }, maxRows = 3, persistence = object : DigestPersistence {
            override fun save(rows: List<DigestRow>) {
                saved += rows
            }
        })
        assertNotNull(r.record(t0, NudgeTier.EPISTEMIC_NUDGE, nudge(), "manual"))
        assertNull(r.record(t0, NudgeTier.EPISTEMIC_NUDGE, nudge(), "not a label"))
        repeat(3) { r.record(t0 + (it + 1) * 900_000L, NudgeTier.NONE, nudge(), "manual") }
        assertEquals(3, r.size)
        assertEquals(NudgeTier.NONE, r.rows()[0].tier) // oldest dropped
        now += DEFAULT_DIGEST_RETENTION_MS + day
        assertEquals(0, r.rows().size) // retention pruned on read
        r.record(now, NudgeTier.SCAM_ALERT, nudge(kind = ContentKind.MIXED), "manual")
        assertEquals(1, r.deleteAll())
        assertTrue(saved.last().isEmpty())
        r.record(now, NudgeTier.NONE, nudge(), "manual")
        assertEquals(1, r.deleteBefore(IsoTime.formatMillis(now + day)))
        assertEquals(0, r.deleteBefore("not a date"))
        // Restoring stored rows keeps only valid ones, older first.
        r.restore(listOf(DigestRow("2026-10-16T08:01:00.000Z", NudgeTier.NONE, null, emptyList(), null, null), row(at = now)!!))
        assertEquals(1, r.size)
        // The persistence codec round-trips and drops malformed rows.
        val text = DigestRowsCodec.encode(listOf(row()!!))
        assertEquals(listOf(row()!!), DigestRowsCodec.decode(text))
        assertTrue(DigestRowsCodec.decode("[{\"at\":\"x\"}]").isEmpty())
        assertTrue(DigestRowsCodec.decode("""[{"at":"2026-10-16T08:01:00.000Z","tier":"none","contentKind":null,"signals":[],"topic":null,"sourceLabel":null}]""").isEmpty())
    }

    @Test
    fun historyV2RowsHoldCodesOnlyAndV1RowsMigrate() {
        assertEquals(2, HISTORY_ROW_VERSION)
        val nudgeRow = historyRowFor("row-id-0001", "2026-10-16T08:00:00.000Z", HistoryOrigin.AUTOMATIC, "content-id-000000001", "android:com.example.a", nudgeV2Risk(), null, NudgeTier.EPISTEMIC_NUDGE)
        assertTrue(nudgeRow.validate().isEmpty())
        assertEquals(listOf(EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.NUMBERS_WITHOUT_CONTEXT), nudgeRow.signals)
        assertEquals(Topic.HEALTH_MEDICINE, nudgeRow.topic)
        // Abstained rows carry no epistemic fields; a scam tier needs the shown possible_scam headline.
        assertFalse(nudgeRow.copy(abstainReason = AbstainReason.MODEL_UNAVAILABLE, suspicionScore = null).validate().isEmpty())
        assertFalse(nudgeRow.copy(nudgeTier = NudgeTier.SCAM_ALERT).validate().isEmpty())
        assertFalse(nudgeRow.copy(signals = emptyList()).validate().isEmpty())
        assertFalse(nudgeRow.copy(nudgeTier = NudgeTier.OPINION_LABEL).validate().isEmpty())
        assertFalse(nudgeRow.copy(signals = listOf(EpistemicSignal.CAUSAL_LEAP, EpistemicSignal.CAUSAL_LEAP)).validate().isEmpty())
        val scam = historyRowFor("row-id-0002", "2026-10-16T08:00:00.000Z", HistoryOrigin.AUTOMATIC, "content-id-000000002", "android_global_screen", scamRisk(), AlertKind.POSSIBLE_SCAM, NudgeTier.SCAM_ALERT)
        assertTrue(scam.validate().isEmpty())
        val v1 = """{"id":"row-id-0003","at":"2026-10-16T08:00:00.000Z","origin":"manual","contentId":"content-id-000000003","sourceLabel":"manual","suspicionScore":40,"categories":[],"alertKind":null,"abstainReason":null,"modelId":"jev-1","rubricVersion":"r1","userFeedback":null}"""
        val migrated = ContractJson.json.decodeFromString(HistoryRow.serializer(), v1)
        assertEquals(NudgeTier.NONE, migrated.nudgeTier)
        assertTrue(migrated.signals.isEmpty())
        assertTrue(migrated.validate().isEmpty())
        // No free-text slot: an extra key is refused by the strict decoder.
        try {
            ContractJson.json.decodeFromString(HistoryRow.serializer(), v1.dropLast(1) + ",\"text\":\"CANARY\"}")
            error("strict decoding must refuse unknown keys")
        } catch (_: IllegalArgumentException) {
        }
    }
}

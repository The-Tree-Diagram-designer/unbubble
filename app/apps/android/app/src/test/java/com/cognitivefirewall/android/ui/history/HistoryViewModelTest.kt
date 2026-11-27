package com.cognitivefirewall.android.ui.history

import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.core.policy.ProblemCategory
import com.cognitivefirewall.android.data.ExcerptCipher
import com.cognitivefirewall.android.data.ExcerptPersistence
import com.cognitivefirewall.android.data.HISTORY_EXCERPT_TTL_MS
import com.cognitivefirewall.android.data.HistoryExcerptStore
import com.cognitivefirewall.android.data.HistoryOrigin
import com.cognitivefirewall.android.data.HistoryRow
import com.cognitivefirewall.android.data.HistoryStore
import com.cognitivefirewall.android.data.SealedExcerpt
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.ui.MemoryHistoryPersistence
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModelTest {
    private val at = "2026-10-15T10:00:00.000Z"

    private fun row(id: String, label: String, origin: HistoryOrigin, score: Int?) = HistoryRow(
        id = id,
        at = at,
        origin = origin,
        contentId = "cid_0123456789abcdef_$id",
        sourceLabel = label,
        suspicionScore = score,
        categories = if (score != null) listOf(RiskCategory.IMPERSONATION) else emptyList(),
        alertKind = if (score != null && score >= 80) AlertKind.POSSIBLE_SCAM else null,
        abstainReason = if (score == null) AbstainReason.INSUFFICIENT_TEXT else null,
        modelId = "jev-1.13.0",
        rubricVersion = "suspicion-rubric-2026-10-15.v1",
        userFeedback = null,
    )

    /** A shown nudge exactly as the coordinator records it from the device test: scam score 0, a legacy category. */
    private fun nudgeRow(id: String = "row_nudge_0001", gap: Int? = 82) = HistoryRow(
        id = id,
        at = at,
        origin = HistoryOrigin.AUTOMATIC,
        contentId = "cid_0123456789abcdef_$id",
        sourceLabel = "android:com.sina.weibo",
        suspicionScore = 0,
        categories = listOf(RiskCategory.MISSING_CONTEXT),
        alertKind = null,
        abstainReason = null,
        modelId = "jev-1.13.0",
        rubricVersion = "evidence-gap-rubric-2026-10-16.v3",
        userFeedback = null,
        contentKind = ContentKind.FACTUAL_CLAIM,
        signals = listOf(EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.UNVERIFIABLE_SOURCE, EpistemicSignal.CAUSAL_LEAP, EpistemicSignal.ABSOLUTE_CERTAINTY, EpistemicSignal.MISSING_CONTEXT),
        topic = null,
        nudgeTier = NudgeTier.EPISTEMIC_NUDGE,
        evidenceGapScore = gap,
    )

    private fun scamRow(id: String = "row_scam_00001") = nudgeRow(id, gap = null).copy(
        suspicionScore = 95,
        categories = listOf(RiskCategory.PAYMENT_OR_TRANSFER_REQUEST),
        alertKind = AlertKind.POSSIBLE_SCAM,
        contentKind = ContentKind.FACTUAL_CLAIM,
        signals = emptyList(),
        nudgeTier = NudgeTier.SCAM_ALERT,
        evidenceGapScore = 40,
    )

    @Test
    fun rowsCarryOnlyMinimalFieldsAndFeedbackToggles() = runTest(UnconfinedTestDispatcher()) {
        val store = HistoryStore(MemoryHistoryPersistence(), backgroundScope)
        store.load()
        assertTrue(store.record(row("row_auto_0001", "android:com.example.news", HistoryOrigin.AUTOMATIC, 86)))
        assertTrue(store.record(row("row_manual_01", "manual", HistoryOrigin.MANUAL, null)))
        val vm = HistoryViewModel(store, backgroundScope, work = UnconfinedTestDispatcher(testScheduler), expiryRecheckMs = null)

        val rows = vm.rows.value
        assertEquals(listOf("row_manual_01", "row_auto_0001"), rows.map { it.id }) // newest first
        val manual = rows[0]
        assertEquals(HistoryKind.NOT_RATED, manual.kind)
        assertNull(manual.suspicionScore)
        assertEquals(SourceLabelUi.Manual, manual.source)
        val auto = rows[1]
        // A v2.4-style alert (no epistemic assessment) keeps its suspicion score and categories.
        assertEquals(HistoryKind.ALERT, auto.kind)
        assertEquals(86, auto.suspicionScore)
        assertNull(auto.unverifiedScore)
        assertEquals(SourceLabelUi.AndroidApp("com.example.news"), auto.source)
        assertEquals(listOf(RiskCategory.IMPERSONATION), auto.categories)
        assertEquals("jev-1.13.0", auto.modelId)
        assertTrue(auto.atMs != null)

        // The UI row type's only text field is the item excerpt (from the encrypted 24-hour store, never the row).
        val fields = HistoryRowUi::class.java.declaredFields.filterNot { it.isSynthetic || java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(
            setOf(
                "id", "atMs", "origin", "kind", "suspicionScore", "unverifiedScore", "categories", "problems", "labelKind", "source", "appLabel",
                "modelId", "rubricVersion", "excerpt", "excerptExpired",
            ),
            fields,
        )
        assertFalse(HistoryRow::class.java.declaredFields.any { it.name.contains("excerpt", ignoreCase = true) })
        // The old "Was this useful?" chips (helpful / not helpful / wrong) are gone; "Not right" lives on the reminder.
    }

    /**
     * Regression: a nudge's card showed the scam score "0/100" and legacy risk categories. The card shows what the row
     * was and the score that belongs to it: a nudge → "存疑" evidence gap + problems found; a scam alert → its scam score.
     */
    @Test
    fun theScoreShownFollowsTheTierNeverTheScamScoreOnANudge() {
        val nudge = historyRowUiOf(nudgeRow(), appLabel = "微博")
        assertEquals(HistoryKind.NUDGE, nudge.kind)
        assertEquals(82, nudge.unverifiedScore)
        assertNull("a nudge never shows the scam score", nudge.suspicionScore)
        assertEquals("no legacy risk categories on a nudge", emptyList<RiskCategory>(), nudge.categories)
        assertEquals(listOf(ProblemCategory.SOURCE, ProblemCategory.REASONING, ProblemCategory.CERTAINTY), nudge.problems)
        assertEquals("微博", nudge.appLabel)
        // A nudge recorded before gap scores were stored has no stored gap score: shown as "not recorded", still not the scam score.
        val old = historyRowUiOf(nudgeRow(gap = null))
        assertNull(old.unverifiedScore)
        assertNull(old.suspicionScore)
        assertEquals("com.sina.weibo", old.appLabel)

        val scam = historyRowUiOf(scamRow())
        assertEquals(HistoryKind.SCAM_ALERT, scam.kind)
        assertEquals(95, scam.suspicionScore)
        assertNull("a scam alert never shows the evidence gap", scam.unverifiedScore)
        assertEquals(listOf(RiskCategory.PAYMENT_OR_TRANSFER_REQUEST), scam.categories)
        assertEquals(emptyList<ProblemCategory>(), scam.problems)

        val label = historyRowUiOf(
            nudgeRow(gap = null).copy(contentKind = ContentKind.OPINION_OR_COMMENTARY, signals = emptyList(), nudgeTier = NudgeTier.OPINION_LABEL, categories = emptyList()),
        )
        assertEquals(HistoryKind.LABEL, label.kind)
        assertEquals(ContentKind.OPINION_OR_COMMENTARY, label.labelKind)
        assertNull(label.suspicionScore)
        assertNull(label.unverifiedScore)

        // Analyzed but nothing shown (e.g. a scam score under its threshold): never the scam score; the gap if any.
        val analyzed = historyRowUiOf(nudgeRow(gap = 60).copy(nudgeTier = NudgeTier.NONE, suspicionScore = 70))
        assertEquals(HistoryKind.ANALYZED, analyzed.kind)
        assertNull(analyzed.suspicionScore)
        assertEquals(60, analyzed.unverifiedScore)
        assertEquals(emptyList<RiskCategory>(), analyzed.categories)

        val notRated = historyRowUiOf(row("row_abst_00001", "manual", HistoryOrigin.MANUAL, null))
        assertEquals(HistoryKind.NOT_RATED, notRated.kind)
        assertNull(notRated.unverifiedScore)
        assertNull(notRated.suspicionScore)
    }

    @Test
    fun theExcerptComesFromTheEncryptedStoreAndIsGoneAfterTwentyFourHours() = runTest(UnconfinedTestDispatcher()) {
        val created = IsoTime.parseMillis(at)!!
        var now = created + 60_000
        val excerpts = HistoryExcerptStore(MemoryPersistence(), PlainTestCipher(), { now }, backgroundScope)
        val store = HistoryStore(MemoryHistoryPersistence(), backgroundScope, excerpts = excerpts)
        store.load()
        assertTrue(store.record(nudgeRow()))
        assertTrue(store.record(scamRow()))
        assertTrue(excerpts.save("row_nudge_0001", "研究表明每天喝两杯咖啡的人平均多活十年…", created))
        assertTrue(excerpts.save("row_scam_00001", "您的包裹被扣留，请立即支付…", created))
        val vm = HistoryViewModel(store, backgroundScope, appLabel = { if (it == "com.sina.weibo") "微博" else null }, work = UnconfinedTestDispatcher(testScheduler), expiryRecheckMs = 60_000)

        val nudge = vm.rows.value.single { it.id == "row_nudge_0001" }
        assertEquals("研究表明每天喝两杯咖啡的人平均多活十年…", nudge.excerpt)
        assertEquals("微博", nudge.appLabel)
        assertFalse(nudge.excerptExpired)
        assertFalse(nudge.toString().contains("研究"))
        assertEquals("您的包裹被扣留，请立即支付…", vm.rows.value.single { it.id == "row_scam_00001" }.excerpt)

        // 24 hours after creation the open screen's re-check deletes them and the card says so.
        now = created + HISTORY_EXCERPT_TTL_MS
        testScheduler.advanceTimeBy(60_001)
        val after = vm.rows.value.single { it.id == "row_nudge_0001" }
        assertNull(after.excerpt)
        assertTrue(after.excerptExpired)
        assertEquals(0, excerpts.size)

        // "Delete local history": rows and excerpts go together.
        store.clear()
        assertTrue(vm.rows.value.isEmpty())
    }

    /** Review fix: the "no excerpt (24 hours only)" note never appears on a row that could never have had an excerpt. */
    @Test
    fun theNoExcerptNoteOnlyOnRowsFromAnExcerptKeepingBuild() {
        val later = IsoTime.parseMillis(at)!! + HISTORY_EXCERPT_TTL_MS + 1
        assertTrue(historyRowUiOf(nudgeRow(), nowMs = later).excerptExpired)
        assertTrue(historyRowUiOf(scamRow(), nowMs = later).excerptExpired)
        // A nudge row from before excerpts existed (no stored evidence-gap score): it never had an excerpt, so no note.
        assertFalse(historyRowUiOf(nudgeRow(gap = null), nowMs = later).excerptExpired)
        // Younger than 24 hours, or a manual row: no note either.
        assertFalse(historyRowUiOf(nudgeRow(), nowMs = later - 2).excerptExpired)
        assertFalse(historyRowUiOf(nudgeRow(), excerpt = "x", nowMs = later).excerptExpired)
        assertEquals("No excerpt: excerpts are kept for 24 hours only.", strings("values")["history_excerpt_deleted"])
        assertEquals("无摘录（摘录只保留 24 小时）。", strings("values-zh-rCN")["history_excerpt_deleted"])
    }

    private fun strings(dir: String): Map<String, String> {
        val res = sequenceOf(java.io.File("src/main/res"), java.io.File("app/src/main/res"), java.io.File("apps/android/app/src/main/res")).first { it.isDirectory }
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(java.io.File(res, "$dir/strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { i -> (nodes.item(i) as org.w3c.dom.Element).let { it.getAttribute("name") to it.textContent } }
    }

    @Test
    fun sourceLabelsAreClosedVocabulary() {
        assertEquals(SourceLabelUi.Shared, sourceLabelUiOf("share"))
        assertEquals(SourceLabelUi.AndroidGlobalScreen, sourceLabelUiOf("android_global_screen"))
        assertEquals(SourceLabelUi.IosGlobalScreen, sourceLabelUiOf("ios_global_screen"))
        assertEquals(SourceLabelUi.Unknown, sourceLabelUiOf("android:not a package"))
        assertEquals(SourceLabelUi.Unknown, sourceLabelUiOf("Some screen text"))
    }

    private class MemoryPersistence : ExcerptPersistence {
        var stored: List<SealedExcerpt> = emptyList()

        override suspend fun load(): List<SealedExcerpt> = stored

        override suspend fun save(entries: List<SealedExcerpt>) {
            stored = entries
        }
    }

    /** Test-only reversible transform bound to the associated data (the real cipher is tested in HistoryExcerptStoreTest). */
    private class PlainTestCipher : ExcerptCipher {
        override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray = aad + byteArrayOf(0) + plaintext.map { (it.toInt() xor 0x5A).toByte() }

        override fun decrypt(blob: ByteArray, aad: ByteArray): ByteArray? {
            if (blob.size <= aad.size || !blob.copyOfRange(0, aad.size).contentEquals(aad)) return null
            return blob.copyOfRange(aad.size + 1, blob.size).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        }

        override fun destroyKey() = Unit
    }
}

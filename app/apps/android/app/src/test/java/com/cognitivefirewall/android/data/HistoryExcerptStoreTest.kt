package com.cognitivefirewall.android.data

import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.ContentKind
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.RiskCategory
import com.cognitivefirewall.android.ui.MemoryHistoryPersistence
import java.io.File
import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The encrypted 24-hour excerpt store. The cipher here is the same AES-256-GCM with associated data as
 * [KeystoreExcerptCipher], with the key held in memory instead of the Android Keystore (JVM test). Fake texts only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryExcerptStoreTest {
    /** AES-GCM like the Keystore cipher; [destroyKey] really makes old blobs unreadable. */
    private class JvmAesGcm : ExcerptCipher {
        var key: SecretKey? = null
        var destroyed = 0
        var fail = false

        private fun key(): SecretKey = key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }

        override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray? {
            if (fail) return null
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            c.updateAAD(aad)
            return byteArrayOf(c.iv.size.toByte()) + c.iv + c.doFinal(plaintext)
        }

        override fun decrypt(blob: ByteArray, aad: ByteArray): ByteArray? = try {
            val k = key ?: throw GeneralSecurityException("no key")
            val n = blob[0].toInt()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, blob.copyOfRange(1, 1 + n)))
            c.updateAAD(aad)
            c.doFinal(blob.copyOfRange(1 + n, blob.size))
        } catch (_: GeneralSecurityException) {
            null
        }

        override fun destroyKey() {
            key = null
            destroyed++
        }
    }

    /** The same key, but this store cannot destroy it (stands in for "another process start of the same store"). */
    private class KeepKey(private val base: ExcerptCipher) : ExcerptCipher by base {
        override fun destroyKey() = Unit
    }

    /** Runs [duringEncrypt] inside encrypt (after the real encryption), to land a delete exactly there. */
    private class HookedCipher(private val base: ExcerptCipher) : ExcerptCipher by base {
        var duringEncrypt: (() -> Unit)? = null
        val made = mutableListOf<Pair<ByteArray, ByteArray>>()

        override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray? {
            val out = base.encrypt(plaintext, aad)
            if (out != null) made += out to aad
            duringEncrypt?.let { duringEncrypt = null; it() }
            return out
        }
    }

    private class MemoryExcerptPersistence(var stored: List<SealedExcerpt> = emptyList()) : ExcerptPersistence {
        var saves = 0
        var attempts = 0
        var failNext = 0

        override suspend fun load(): List<SealedExcerpt> = stored

        override suspend fun save(entries: List<SealedExcerpt>) {
            attempts++
            if (failNext > 0) {
                failNext--
                throw java.io.IOException("fake disk full")
            }
            stored = entries
            saves++
        }
    }

    private class RecordingAlarm : ExcerptExpiryAlarm {
        val scheduled = mutableListOf<Long>()
        var cancels = 0

        override fun schedule(delayMs: Long) {
            scheduled += delayMs
        }

        override fun cancel() {
            cancels++
        }
    }

    private class Clock(var now: Long = T0) {
        fun get(): Long = now
    }

    private val excerpt = "研究表明每天喝两杯咖啡的人平均多活十年，专家呼吁所有人立刻开…"
    private val enExcerpt = "Fake claim: drinking two cups of coffee…"

    @Test
    fun roundTripIsEncryptedAtRestAndBoundToItsRow() = runTest(UnconfinedTestDispatcher()) {
        val p = MemoryExcerptPersistence()
        val cipher = JvmAesGcm()
        val clock = Clock()
        val store = HistoryExcerptStore(p, cipher, clock::get, backgroundScope)
        store.load()
        assertTrue(store.save("row_0001_aaaa", excerpt, clock.now))
        assertTrue(store.save("row_0002_bbbb", enExcerpt, clock.now))
        assertEquals(excerpt, store.read("row_0001_aaaa"))
        assertEquals(mapOf("row_0001_aaaa" to excerpt, "row_0002_bbbb" to enExcerpt), store.readAll(listOf("row_0001_aaaa", "row_0002_bbbb", "row_missing_1")))

        // At rest: only row ids, creation times and ciphertext; the plaintext (in any common encoding) is nowhere.
        val json = ContractJson.json.encodeToString(ListSerializer(SealedExcerpt.serializer()), p.stored)
        for (needle in listOf(excerpt, "研究", enExcerpt, "coffee", Base64.getEncoder().encodeToString(excerpt.toByteArray()), Base64.getEncoder().encodeToString(enExcerpt.toByteArray()).take(16))) {
            assertFalse("plaintext at rest: $needle", json.contains(needle))
        }
        assertFalse(store.toString().contains("研究") || p.stored.toString().contains("研究"))

        // The row id is the associated data: a blob moved to another row does not open (and is deleted).
        val first = p.stored.single { it.rowId == "row_0001_aaaa" }
        val moved = MemoryExcerptPersistence(listOf(first.copy(rowId = "row_9999_zzzz")))
        val other = HistoryExcerptStore(moved, KeepKey(cipher), clock::get, backgroundScope)
        other.load()
        assertNull(other.read("row_9999_zzzz"))
        assertEquals(0, other.size)
        // A tampered creation time (to stretch the 24 hours) does not open either.
        val stretched = MemoryExcerptPersistence(listOf(first.copy(createdAtMs = first.createdAtMs + 3_600_000)))
        val third = HistoryExcerptStore(stretched, KeepKey(cipher), clock::get, backgroundScope)
        third.load()
        assertNull(third.read("row_0001_aaaa"))
        // A process restart with the same key reads it back.
        val restarted = HistoryExcerptStore(MemoryExcerptPersistence(p.stored), cipher, clock::get, backgroundScope)
        restarted.load()
        assertEquals(excerpt, restarted.read("row_0001_aaaa"))
    }

    @Test
    fun theTwentyFourHourRuleIsCheckedOnEveryReadAndPurgedOnLoadAndAfterEachWrite() = runTest(UnconfinedTestDispatcher()) {
        val p = MemoryExcerptPersistence()
        val clock = Clock()
        val store = HistoryExcerptStore(p, JvmAesGcm(), clock::get, backgroundScope)
        store.load()
        assertTrue(store.save("row_old_00001", excerpt, clock.now))
        clock.now += HISTORY_EXCERPT_TTL_MS - 1
        assertEquals(excerpt, store.read("row_old_00001"))
        assertTrue(store.contains("row_old_00001"))
        // Read exactly 24 hours after creation: gone, and deleted from storage too.
        clock.now += 1
        assertFalse(store.contains("row_old_00001"))
        assertNull(store.read("row_old_00001"))
        assertEquals(0, store.size)
        assertTrue(p.stored.isEmpty())

        // After each write: a new save purges the expired ones.
        clock.now = T0
        assertTrue(store.save("row_old_00002", excerpt, clock.now))
        clock.now += HISTORY_EXCERPT_TTL_MS + 5
        assertTrue(store.save("row_new_00003", enExcerpt, clock.now))
        assertEquals(listOf("row_new_00003"), p.stored.map { it.rowId })

        // On load (app start): expired entries in storage are purged before anything can read them.
        val stale = p.stored + SealedExcerpt("row_stale_0004", clock.now - HISTORY_EXCERPT_TTL_MS - 1, p.stored.single().blob)
        val boot = MemoryExcerptPersistence(stale)
        val restarted = HistoryExcerptStore(boot, JvmAesGcm(), clock::get, backgroundScope)
        restarted.load()
        assertEquals(listOf("row_new_00003"), boot.stored.map { it.rowId })

        // A creation time in the future (the clock was moved back) counts as expired; so does saving an old excerpt.
        assertFalse(store.save("row_future_005", excerpt, clock.now + HISTORY_EXCERPT_FUTURE_SKEW_MS + 1))
        assertFalse(store.save("row_past_00006", excerpt, clock.now - HISTORY_EXCERPT_TTL_MS))
        assertTrue(store.save("row_now_000007", excerpt, clock.now))
        clock.now -= HISTORY_EXCERPT_FUTURE_SKEW_MS + 1
        assertNull(store.read("row_now_000007"))

        // purgeExpired (the open History screen's periodic re-check) deletes and reports.
        clock.now = T0
        assertTrue(store.save("row_tick_00008", excerpt, clock.now))
        clock.now += HISTORY_EXCERPT_TTL_MS
        assertEquals(1, store.purgeExpired())
        assertEquals(0, store.size)
    }

    @Test
    fun deleteAllDataAndDeleteHistoryRemoveEveryExcerptAndTheKey() = runTest(UnconfinedTestDispatcher()) {
        val p = MemoryExcerptPersistence()
        val cipher = JvmAesGcm()
        val clock = Clock()
        val excerpts = HistoryExcerptStore(p, cipher, clock::get, backgroundScope)
        val history = HistoryStore(MemoryHistoryPersistence(), backgroundScope, excerpts = excerpts)
        history.load()
        assertTrue(history.record(row("row_nudge_0001", NudgeTier.EPISTEMIC_NUDGE)))
        assertTrue(excerpts.save("row_nudge_0001", excerpt, clock.now))
        val oldBlob = p.stored.single()
        val destroyedBefore = cipher.destroyed
        history.clear() // Settings: "Delete all local data" and "Delete local history" both call this
        assertEquals(0, excerpts.size)
        assertTrue(p.stored.isEmpty())
        assertEquals(destroyedBefore + 1, cipher.destroyed)
        // Even a copy of the old ciphertext can no longer be opened.
        val resurrected = HistoryExcerptStore(MemoryExcerptPersistence(listOf(oldBlob)), cipher, clock::get, backgroundScope)
        resurrected.load()
        assertNull(resurrected.read("row_nudge_0001"))
        // New excerpts work again afterwards (a new key).
        assertTrue(excerpts.save("row_nudge_0002", enExcerpt, clock.now))
        assertEquals(enExcerpt, excerpts.read("row_nudge_0002"))
    }

    @Test
    fun anEvictedOrMissingRowTakesItsExcerptWithIt() = runTest(UnconfinedTestDispatcher()) {
        val clock = Clock()
        val excerpts = HistoryExcerptStore(MemoryExcerptPersistence(), JvmAesGcm(), clock::get, backgroundScope)
        val history = HistoryStore(MemoryHistoryPersistence(), backgroundScope, maxRows = 2, excerpts = excerpts)
        history.load()
        for (i in 1..2) {
            assertTrue(history.record(row("row_evict_000$i", NudgeTier.EPISTEMIC_NUDGE)))
            assertTrue(excerpts.save("row_evict_000$i", "$enExcerpt $i", clock.now))
        }
        assertTrue(history.record(row("row_evict_0003", NudgeTier.EPISTEMIC_NUDGE)))
        assertNull(excerpts.read("row_evict_0001"))
        assertEquals("$enExcerpt 2", excerpts.read("row_evict_0002"))

        // At start, an excerpt whose row is not in the loaded history is deleted.
        val p = MemoryExcerptPersistence()
        val cipher = JvmAesGcm()
        val seed = HistoryExcerptStore(p, cipher, clock::get, backgroundScope)
        seed.load()
        assertTrue(seed.save("row_orphan_001", excerpt, clock.now))
        assertTrue(seed.save("row_kept_00001", excerpt, clock.now))
        val rows = MemoryHistoryPersistence().apply { rows = listOf(row("row_kept_00001", NudgeTier.EPISTEMIC_NUDGE)) }
        val restartedExcerpts = HistoryExcerptStore(MemoryExcerptPersistence(p.stored), cipher, clock::get, backgroundScope)
        HistoryStore(rows, backgroundScope, excerpts = restartedExcerpts).load()
        assertEquals(1, restartedExcerpts.size)
        assertEquals(excerpt, restartedExcerpts.read("row_kept_00001"))
    }

    @Test
    fun aDeleteDuringLoadWinsAndInvalidInputIsRefused() = runTest(UnconfinedTestDispatcher()) {
        val clock = Clock()
        val cipher = JvmAesGcm()
        val seed = MemoryExcerptPersistence()
        HistoryExcerptStore(seed, cipher, clock::get, backgroundScope).apply {
            load()
            assertTrue(save("row_seeded_001", excerpt, clock.now))
        }
        // The user deletes everything before the stored entries finished loading: they must not come back.
        val slow = object : ExcerptPersistence {
            lateinit var store: HistoryExcerptStore

            override suspend fun load(): List<SealedExcerpt> {
                store.clear()
                return seed.stored
            }

            override suspend fun save(entries: List<SealedExcerpt>) = Unit
        }
        val store = HistoryExcerptStore(slow, cipher, clock::get, backgroundScope)
        slow.store = store
        store.load()
        assertEquals(0, store.size)

        val ok = HistoryExcerptStore(MemoryExcerptPersistence(), JvmAesGcm(), clock::get, backgroundScope)
        ok.load()
        assertFalse(ok.save("bad id", excerpt, clock.now))
        assertFalse(ok.save("short", excerpt, clock.now))
        assertFalse(ok.save("row_blank_0001", "   ", clock.now))
        assertFalse(ok.save("row_long_00001", "x".repeat(241), clock.now))
        val failing = JvmAesGcm().apply { fail = true }
        val broken = HistoryExcerptStore(MemoryExcerptPersistence(), failing, clock::get, backgroundScope)
        assertFalse(broken.save("row_fail_00001", excerpt, clock.now))
        assertEquals(0, broken.size)
    }

    /** Production wiring: the History store owns the excerpt store, and neither the engine port nor the digest reads it. */
    @Test
    fun excerptsAreWiredToHistoryAndNeverToTheEngineOrTheDigest() {
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java"), File("apps/android/app/src/main/java"))
            .firstOrNull { it.isDirectory } ?: error("main sources not found")
        val base = File(root, "com/cognitivefirewall/android")
        val graph = File(base, "app/AppGraph.kt").readText()
        assertTrue(graph.contains("HistoryStore(DataStoreHistoryPersistence(app), appScope, excerpts = historyExcerpts)"))
        assertTrue(graph.contains("KeystoreExcerptCipher()") && graph.contains("clock = excerptClock(app)"))
        // Review fixes: the boot clock and the wake-up alarm are wired; the scan path saves through the history lock.
        assertTrue(graph.contains("bootClock = androidBootClock(app)") && graph.contains("alarm = AndroidExcerptExpiryAlarm(app)"))
        assertTrue(graph.contains("excerpts = HistoryExcerptRecorder(historyStore::saveExcerpt)"))
        assertFalse(graph.contains("excerpts = historyExcerpts,"))
        // The relay client (platform/net) is gone; the engine slot is app/NoAnalysisEngine.kt.
        assertFalse(File(base, "platform/net").exists())
        for (dir in listOf("app/NoAnalysisEngine.kt", "core/digest")) {
            File(base, dir).walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
                val t = f.readText()
                assertFalse("${f.name} touches excerpts", t.contains("HistoryExcerpt") || t.contains("itemExcerptOf") || t.contains(".excerpt"))
            }
        }
        // Debug-only clock offset (the emulator TTL check); release builds use the wall clock.
        val clock = File(base, "app/ExcerptClock.kt").readText()
        assertTrue(clock.contains("if (!BuildConfig.DEBUG) return System::currentTimeMillis"))
        assertTrue(clock.contains(".coerceIn(0L, MAX_FORWARD_MS)"))
    }

    /** No read, no History screen, no new item: the excerpt still goes when it turns 24 hours old. */
    @Test
    fun anExcerptIsDeletedWhenItTurnsTwentyFourHoursOldWithNoReadAndNoScreen() = runTest {
        val p = MemoryExcerptPersistence()
        val cipher = JvmAesGcm()
        val alarm = RecordingAlarm()
        val store = HistoryExcerptStore(p, cipher, { T0 + testScheduler.currentTime }, backgroundScope, alarm = alarm)
        store.load()
        runCurrent()
        assertTrue(store.save("row_timer_0001", excerpt, T0 + testScheduler.currentTime))
        runCurrent()
        assertEquals(1, p.stored.size)
        // The wake-up alarm (for a process that is not running) points at the expiry.
        assertEquals(listOf(HISTORY_EXCERPT_TTL_MS), alarm.scheduled)
        advanceTimeBy(HISTORY_EXCERPT_TTL_MS - 1_000)
        runCurrent()
        assertEquals(1, p.stored.size)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(0, store.size)
        assertTrue(p.stored.isEmpty())
        // Nothing left: no alarm, and the empty store's key is gone (a leftover ciphertext could never be opened).
        assertEquals(1, alarm.cancels)
        assertNull(cipher.key)
    }

    /** The timer re-arms on every change and handles several excerpts one after the other. */
    @Test
    fun theTimerFollowsTheEarliestExcerpt() = runTest {
        val p = MemoryExcerptPersistence()
        val store = HistoryExcerptStore(p, JvmAesGcm(), { T0 + testScheduler.currentTime }, backgroundScope)
        store.load()
        assertTrue(store.save("row_first_0001", excerpt, T0))
        advanceTimeBy(HOUR)
        assertTrue(store.save("row_second_002", enExcerpt, T0 + HOUR))
        runCurrent()
        advanceTimeBy(HISTORY_EXCERPT_TTL_MS - HOUR + 1)
        runCurrent()
        assertEquals(listOf("row_second_002"), p.stored.map { it.rowId })
        advanceTimeBy(HOUR)
        runCurrent()
        assertTrue(p.stored.isEmpty())
    }

    /** Setting the clock back does not extend the 24 hours (same boot: the boot clock decides). */
    @Test
    fun movingTheClockBackDoesNotExtendTheTwentyFourHours() = runTest(UnconfinedTestDispatcher()) {
        val clock = Clock()
        var boot = BootStamp(bootCount = 7, elapsedMs = 5_000)
        val p = MemoryExcerptPersistence()
        val cipher = JvmAesGcm()
        val store = HistoryExcerptStore(p, cipher, clock::get, backgroundScope, bootClock = { boot })
        store.load()
        assertTrue(store.save("row_back_00001", excerpt, clock.now))
        assertEquals(7, p.stored.single().bootCount)
        // 23 hours later the clock is set back 22 hours: the wall clock says 1 hour old, the boot clock 23 hours.
        boot = boot.copy(elapsedMs = boot.elapsedMs + 23 * HOUR)
        clock.now += HOUR
        assertEquals(excerpt, store.read("row_back_00001"))
        boot = boot.copy(elapsedMs = boot.elapsedMs + HOUR)
        assertFalse(store.contains("row_back_00001"))
        assertNull(store.read("row_back_00001"))
        assertEquals(0, store.size)

        // A stored boot stamp that was edited (to make a 10-hour-old excerpt look 1 hour old) does not open: it is
        // authenticated inside the ciphertext.
        clock.now = T0
        boot = BootStamp(7, 5_000)
        assertTrue(store.save("row_stamp_0001", excerpt, clock.now))
        boot = BootStamp(7, 10 * HOUR)
        val edited = MemoryExcerptPersistence(listOf(p.stored.single().copy(elapsedAtMs = 9 * HOUR)))
        val other = HistoryExcerptStore(edited, KeepKey(cipher), clock::get, backgroundScope, bootClock = { boot })
        other.load()
        assertEquals(1, other.size) // not expired by its (edited) stamps…
        assertNull(other.read("row_stamp_0001")) // …but it does not open

        // After a reboot (another boot count) the boot clock cannot compare: the wall clock alone decides.
        boot = BootStamp(8, 1_000)
        assertEquals(excerpt, store.read("row_stamp_0001"))
        clock.now += HISTORY_EXCERPT_TTL_MS
        assertNull(store.read("row_stamp_0001"))
        // A time since boot that went backwards within one boot cannot happen: treated as expired.
        clock.now = T0
        boot = BootStamp(9, 10 * HOUR)
        assertTrue(store.save("row_odd_000001", excerpt, clock.now))
        boot = BootStamp(9, HOUR)
        assertNull(store.read("row_odd_000001"))
    }

    /** A failed write is retried with backoff until it lands (save, purge and delete alike). */
    @Test
    fun aFailedWriteIsRetriedUntilItLands() = runTest {
        val p = MemoryExcerptPersistence()
        val store = HistoryExcerptStore(p, JvmAesGcm(), { T0 + testScheduler.currentTime }, backgroundScope)
        store.load()
        runCurrent()
        p.failNext = 2
        assertTrue(store.save("row_retry_0001", excerpt, T0))
        val flushed = async { store.flush() }
        runCurrent()
        assertTrue(p.stored.isEmpty())
        assertFalse(flushed.isCompleted)
        advanceTimeBy(WRITE_RETRY_FIRST_MS + 1)
        runCurrent()
        assertTrue(p.stored.isEmpty())
        advanceTimeBy(WRITE_RETRY_FIRST_MS * 4 + 1)
        runCurrent()
        assertEquals(listOf("row_retry_0001"), p.stored.map { it.rowId })
        assertTrue(flushed.isCompleted)

        // A delete whose write fails is retried too (the newest state wins over the failed one).
        p.failNext = 1
        store.clear()
        runCurrent()
        assertEquals(1, p.stored.size)
        advanceTimeBy(WRITE_RETRY_FIRST_MS + 1)
        runCurrent()
        assertTrue(p.stored.isEmpty())
        // The backoff is bounded.
        assertEquals(60_000L, WRITE_RETRY_MAX_MS)
    }

    /** A delete that lands while an excerpt is being encrypted wins; nothing readable is left. */
    @Test
    fun aDeleteDuringTheEncryptionWinsAndLeavesNoReadableOrphan() = runTest(UnconfinedTestDispatcher()) {
        val clock = Clock()
        val cipher = HookedCipher(JvmAesGcm())
        val p = MemoryExcerptPersistence()
        val store = HistoryExcerptStore(p, cipher, clock::get, backgroundScope)
        store.load()
        cipher.duringEncrypt = { store.clear() }
        assertFalse(store.save("row_race_00001", excerpt, clock.now))
        assertEquals(0, store.size)
        assertTrue(p.stored.isEmpty())

        // The store emptied (and lost its key) while this was encrypted: it is encrypted again with the new key.
        assertTrue(store.save("row_old_000001", enExcerpt, clock.now))
        cipher.duringEncrypt = { store.remove(listOf("row_old_000001")) }
        assertTrue(store.save("row_new_000002", excerpt, clock.now))
        assertEquals(excerpt, store.read("row_new_000002"))
        assertEquals(1, store.size)
    }

    /** Through the history store, row and excerpt are saved under one lock: a delete waits, then removes both. */
    @Test
    fun theHistoryLockSerializesTheExcerptSaveWithTheDelete() = runTest {
        val clock = Clock()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val base = JvmAesGcm()
        val blobs = mutableListOf<Pair<ByteArray, ByteArray>>()
        val slow = object : ExcerptCipher by base {
            override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray? {
                val out = base.encrypt(plaintext, aad)
                if (out != null) synchronized(blobs) { blobs += out to aad }
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                return out
            }
        }
        val excerpts = HistoryExcerptStore(MemoryExcerptPersistence(), slow, clock::get, backgroundScope)
        val history = HistoryStore(MemoryHistoryPersistence(), backgroundScope, excerpts = excerpts)
        history.load()
        assertTrue(history.record(row("row_lock_00001", NudgeTier.EPISTEMIC_NUDGE)))
        var saved: Boolean? = null
        val saver = Thread { saved = history.saveExcerpt("row_lock_00001", excerpt, clock.now) }.apply { start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val deleter = Thread { history.clear() }.apply { start() }
        Thread.sleep(50) // the delete is now waiting for the history lock
        assertTrue(deleter.isAlive)
        release.countDown()
        saver.join(5_000)
        deleter.join(5_000)
        assertEquals(true, saved)
        assertEquals(0, excerpts.size)
        assertTrue(history.rows.value.isEmpty())
        // The key that sealed the blob is gone: no copy of it can ever be opened.
        synchronized(blobs) { for ((blob, aad) in blobs) assertNull(base.decrypt(blob, aad)) }
        // A row that is gone gets no excerpt at all.
        assertFalse(history.saveExcerpt("row_lock_00001", excerpt, clock.now))
        assertFalse(HistoryStore(MemoryHistoryPersistence(), backgroundScope).saveExcerpt("row_lock_00001", excerpt, clock.now))
    }

    /** The expiry receiver's sequence: it waits for the load, purges, and waits for the write. */
    @Test
    fun awaitLoadedAndFlushComplete() = runTest {
        val p = MemoryExcerptPersistence()
        val store = HistoryExcerptStore(p, JvmAesGcm(), { T0 + testScheduler.currentTime }, backgroundScope)
        val waiting = async { store.awaitLoaded() }
        runCurrent()
        assertFalse(waiting.isCompleted)
        store.load()
        runCurrent()
        assertTrue(waiting.isCompleted)
        assertTrue(store.save("row_flush_0001", excerpt, T0))
        store.flush()
        assertEquals(1, p.stored.size)
    }

    private fun row(id: String, tier: NudgeTier) = HistoryRow(
        id = id,
        at = "2026-10-17T08:00:00.000Z",
        origin = HistoryOrigin.AUTOMATIC,
        contentId = "cid_0123456789abcdef_$id",
        sourceLabel = "android:com.example.news",
        suspicionScore = 12,
        categories = if (tier == NudgeTier.SCAM_ALERT) listOf(RiskCategory.IMPERSONATION) else emptyList(),
        alertKind = if (tier == NudgeTier.SCAM_ALERT) AlertKind.POSSIBLE_SCAM else null,
        abstainReason = null,
        modelId = "mock-jev-test",
        rubricVersion = "evidence-gap-rubric-2026-10-16.v3",
        userFeedback = null,
        contentKind = ContentKind.FACTUAL_CLAIM,
        signals = listOf(EpistemicSignal.UNSOURCED_CLAIM),
        nudgeTier = tier,
        evidenceGapScore = 82,
    )

    private companion object {
        const val T0 = 1_792_000_000_000L
        const val HOUR = 3_600_000L
    }
}

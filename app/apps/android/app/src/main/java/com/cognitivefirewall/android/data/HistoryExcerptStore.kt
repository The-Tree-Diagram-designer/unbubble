package com.cognitivefirewall.android.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.text.ITEM_EXCERPT_MAX_CHARS
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/*
 * The history row of every SHOWN nudge, label and scam alert (release builds too)
 * keeps the short excerpt the notification showed (core/text itemExcerptOf: the first ~30 characters of the REDACTED text),
 * so the user can tell which item a row is about. Rules, all enforced here:
 *
 * - Stored ONLY in this separate store, keyed by the history row id; the HistoryRow schema stays text-free.
 * - Encrypted at rest: AES-256-GCM with a non-exportable Android Keystore key ([KeystoreExcerptCipher]); the row id is the
 *   GCM associated data, so a blob cannot be moved to another row, and the creation time (wall clock, plus the boot count
 *   and the time since boot) is inside the ciphertext.
 * - Deleted 24 hours after it was created ([HISTORY_EXCERPT_TTL_MS]) WITHOUT any read or app activity: an in-process timer
 *   ([version] collector, re-reading the clock at least every [EXPIRY_RECHECK_CAP_MS] because a coroutine delay stops
 *   during deep sleep) and, for a process that is not running, an inexact wake-up alarm ([ExcerptExpiryAlarm], production
 *   platform/history) whose receiver starts the process, which purges on load. Also checked on EVERY read and purged when
 *   the store loads (app start) and after every write. Expired = 24 hours by the wall clock, OR (same boot) 24 hours of
 *   SystemClock.elapsedRealtime (moving the clock back does not extend it), OR a creation time in the future.
 *   Not covered (no RECEIVE_BOOT_COMPLETED, ManifestPolicyTest): alarms do not survive a reboot or a force-stop; the
 *   excerpt is then deleted at the next start of the app (with the reading companion on, the system starts it after boot).
 * - Deleted immediately by "Delete all local data" and "Delete local history" ([HistoryStore.clear] calls [clear] under the
 *   history lock, which also destroys the Keystore key so an old blob can never be decrypted again; a save racing the
 *   delete is refused), and with its row when the row is evicted. Whenever the store becomes empty the key is destroyed
 *   too, so a ciphertext left on disk by a failed write can never be opened.
 * - A failed write is retried with backoff (the newest state wins), never dropped.
 * - Never uploaded (the app has no network permission), never in the digest, never logged ([toString] prints counts
 *   only), never in backups or device-to-device transfer (android:allowBackup="false", android:fullBackupContent="false"
 *   and data_extraction_rules.xml excluding every domain; Keystore keys are never backed up; ManifestPolicyTest).
 */

/** An excerpt lives at most 24 hours after it was created. */
const val HISTORY_EXCERPT_TTL_MS: Long = 24L * 60 * 60 * 1000

/** A creation time this far in the future means the clock moved: the excerpt is treated as expired. */
const val HISTORY_EXCERPT_FUTURE_SKEW_MS: Long = 5L * 60 * 1000

/** The in-process expiry timer re-reads the clock at least this often (a delay does not advance in deep sleep). */
const val EXPIRY_RECHECK_CAP_MS: Long = 15L * 60 * 1000

/** First retry of a failed write; it grows 4x per failure up to [WRITE_RETRY_MAX_MS]. */
const val WRITE_RETRY_FIRST_MS: Long = 1_000L
const val WRITE_RETRY_MAX_MS: Long = 60_000L

private val ROW_ID = Regex("[A-Za-z0-9_-]{8,64}")

/** AES-GCM with associated data, plus key destruction. Null on any failure (nothing is stored or shown then). */
interface ExcerptCipher {
    fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray?

    fun decrypt(blob: ByteArray, aad: ByteArray): ByteArray?

    /** Destroys the key: every blob encrypted so far becomes unreadable. A new key is made on the next [encrypt]. */
    fun destroyKey()
}

/**
 * The boot an instant belongs to and the time since that boot (SystemClock.elapsedRealtime: includes deep sleep and cannot
 * be set by the user). Null from the provider when the boot count is not available (then only the wall clock decides).
 */
data class BootStamp(val bootCount: Int, val elapsedMs: Long)

/**
 * Wakes the app at the next expiry when its process is not running (production: an inexact AlarmManager wake-up alarm to a
 * not-exported receiver, platform/history). [schedule] replaces the previous alarm; both are best effort and never throw.
 */
interface ExcerptExpiryAlarm {
    /** The next excerpt expires in [delayMs] (from now). */
    fun schedule(delayMs: Long)

    /** Nothing is stored: no alarm. */
    fun cancel()
}

/**
 * AES-256-GCM with a non-exportable Android Keystore key of its own. Blob = IV length (1 byte),
 * IV, ciphertext + tag. Keystore behaviour on specific OEM builds is UNVERIFIED.
 */
class KeystoreExcerptCipher(private val alias: String = "cf_history_excerpt_v1") : ExcerptCipher {
    @Synchronized
    private fun key(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        cipher.updateAAD(aad)
        val iv = cipher.iv
        byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plaintext)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IOException) {
        null // KeyStore.load declares it (AndroidKeyStore does not throw it in practice)
    } catch (_: RuntimeException) {
        null
    }

    override fun decrypt(blob: ByteArray, aad: ByteArray): ByteArray? = try {
        val ivLen = blob[0].toInt()
        require(ivLen in 12..16 && blob.size > 1 + ivLen)
        val key = key(create = false) ?: throw GeneralSecurityException("no key")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.copyOfRange(1, 1 + ivLen)))
        cipher.updateAAD(aad)
        cipher.doFinal(blob.copyOfRange(1 + ivLen, blob.size))
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    @Synchronized
    override fun destroyKey() {
        try {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(alias)
        } catch (_: GeneralSecurityException) {
        } catch (_: RuntimeException) {
        } catch (_: IOException) {
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/**
 * One stored excerpt: its creation time (wall clock; plus the boot count and the time since boot when known) for purging
 * without decrypting, and the ciphertext (base64). No text.
 */
@Serializable
data class SealedExcerpt(
    val rowId: String,
    val createdAtMs: Long,
    val blob: String,
    val bootCount: Int? = null,
    val elapsedAtMs: Long? = null,
) {
    override fun toString(): String = "SealedExcerpt(rowId=$rowId)"
}

interface ExcerptPersistence {
    suspend fun load(): List<SealedExcerpt>

    suspend fun save(entries: List<SealedExcerpt>)
}

/** Its own app-private DataStore file (cf_history_excerpts), so the history file never holds even a ciphertext. */
class DataStoreExcerptPersistence(private val context: Context) : ExcerptPersistence {
    private val key = stringPreferencesKey("history_excerpts_v1")
    private val serializer = ListSerializer(SealedExcerpt.serializer())

    override suspend fun load(): List<SealedExcerpt> {
        val text = context.excerptPrefs.current()[key] ?: return emptyList()
        return try {
            ContractJson.json.decodeFromString(serializer, text)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    override suspend fun save(entries: List<SealedExcerpt>) {
        context.excerptPrefs.edit { if (entries.isEmpty()) it.remove(key) else it[key] = ContractJson.json.encodeToString(serializer, entries) }
    }
}

/** The authenticated plaintext: version, creation time (wall; boot count and time since boot when known) and the excerpt. */
@Serializable
private data class ExcerptPlain(val v: Int, val at: Long, val t: String, val b: Int? = null, val e: Long? = null)

/** One committed state of the store, numbered, for the writer and [HistoryExcerptStore.flush]. */
private class Commit(val seq: Long, val entries: List<SealedExcerpt>)

/**
 * The encrypted 24-hour excerpt store (see the file note). Thread-safe. [clock] is the wall clock in production (a debug
 * build may add a forward test offset, AppGraph); [bootClock] gives the boot count and SystemClock.elapsedRealtime (null:
 * unknown, only the wall clock decides). [scope] runs the writer and the expiry timer.
 */
class HistoryExcerptStore(
    private val persistence: ExcerptPersistence,
    private val cipher: ExcerptCipher,
    private val clock: () -> Long,
    private val scope: CoroutineScope,
    private val ttlMs: Long = HISTORY_EXCERPT_TTL_MS,
    private val maxEntries: Int = HistoryStore.DEFAULT_MAX_HISTORY_ROWS,
    private val bootClock: () -> BootStamp? = { null },
    private val alarm: ExcerptExpiryAlarm? = null,
) {
    private val lock = Any()
    private var entries: LinkedHashMap<String, SealedExcerpt> = LinkedHashMap()
    private val writes = MutableStateFlow<Commit?>(null)
    private val persisted = MutableStateFlow(0L)
    private var commitSeq = 0L
    private val _version = MutableStateFlow(0L)
    private var clearGeneration = 0L

    /** Bumped whenever the key is destroyed: a blob encrypted before that is unreadable and must not be stored. */
    private var keyGeneration = 0L
    private var alarmDue: Long? = null
    private val loaded = CompletableDeferred<Unit>()

    /** Bumped on every change (save, purge, delete): the History screen re-reads then, and the expiry timer re-arms. */
    val version: StateFlow<Long> = _version.asStateFlow()

    init {
        require(ttlMs > 0 && maxEntries in 1..10_000)
        // The writer: the newest committed state wins; a failed write is retried with backoff (never dropped).
        scope.launch {
            writes.filterNotNull().collectLatest { commit ->
                var backoff = WRITE_RETRY_FIRST_MS
                while (true) {
                    try {
                        persistence.save(commit.entries)
                        persisted.value = maxOf(persisted.value, commit.seq)
                        break
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        delay(backoff)
                        backoff = (backoff * 4).coerceAtMost(WRITE_RETRY_MAX_MS)
                    }
                }
            }
        }
        // The expiry timer: deletes each excerpt when it turns 24 hours old, with no read and no screen involved.
        scope.launch {
            version.collectLatest {
                while (true) {
                    val due = synchronized(lock) { nextDueLocked(clock(), bootClock()) } ?: break
                    val wait = due - clock()
                    if (wait > 0) delay(wait.coerceAtMost(EXPIRY_RECHECK_CAP_MS))
                    // A purge bumps the version, which restarts this block with the next due time.
                    if (purgeExpired() > 0) break
                    if (wait <= 0) delay(1) // nothing was due after all (clock jitter): never spin
                }
            }
        }
    }

    /** The store's current time (the History screen uses the same clock to say an excerpt was deleted). */
    fun now(): Long = clock()

    /**
     * Process start: restores the stored entries (ones saved since start win) and purges the expired ones at once. With
     * nothing live left, the key is destroyed (a leftover ciphertext can never be opened). A delete that happened while
     * loading wins over the loaded entries.
     */
    suspend fun load() {
        val generation = synchronized(lock) { clearGeneration }
        val stored = try {
            persistence.load()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
        synchronized(lock) {
            if (generation == clearGeneration) {
                val merged = LinkedHashMap<String, SealedExcerpt>()
                for (e in stored) if (ROW_ID.matches(e.rowId)) merged[e.rowId] = e
                merged.putAll(entries)
                entries = merged
            }
            purgeLocked(clock(), bootClock())
            if (entries.isEmpty()) destroyKeyLocked()
            commitLocked()
        }
        loaded.complete(Unit)
    }

    /** Suspends until [load] has run (the expiry receiver waits for it when it started the process). */
    suspend fun awaitLoaded() = loaded.await()

    /** Suspends until every change committed so far is on disk. */
    suspend fun flush() {
        val target = synchronized(lock) { commitSeq }
        persisted.first { it >= target }
    }

    /**
     * Encrypts and keeps [excerpt] for row [rowId]; false (nothing kept) for an invalid input, a cipher failure, or when
     * a delete ran while it was being encrypted (the delete wins).
     */
    fun save(rowId: String, excerpt: String, createdAtMs: Long): Boolean {
        if (!ROW_ID.matches(rowId) || excerpt.isBlank() || excerpt.length > ITEM_EXCERPT_MAX_CHARS) return false
        repeat(2) {
            val now = clock()
            val boot = bootClock()
            if (expired(createdAtMs, null, null, now, boot)) return false
            val (generation, keyGen) = synchronized(lock) { clearGeneration to keyGeneration }
            val plain = ContractJson.json.encodeToString(
                ExcerptPlain.serializer(),
                ExcerptPlain(PLAIN_VERSION, createdAtMs, excerpt, boot?.bootCount, boot?.elapsedMs),
            )
            val blob = cipher.encrypt(plain.toByteArray(Charsets.UTF_8), aad(rowId)) ?: return false
            val sealed = SealedExcerpt(rowId, createdAtMs, Base64.getEncoder().encodeToString(blob), boot?.bootCount, boot?.elapsedMs)
            synchronized(lock) {
                if (generation != clearGeneration) return false
                if (keyGen == keyGeneration) {
                    entries.remove(rowId)
                    entries[rowId] = sealed
                    while (entries.size > maxEntries) entries.remove(entries.keys.first())
                    purgeLocked(now, boot)
                    commitLocked()
                    return true
                }
            }
            // The store emptied and its key was destroyed while this was encrypted: once more with the new key.
        }
        return false
    }

    /** The excerpt of [rowId], or null when there is none, it expired (deleted now) or it cannot be decrypted (deleted). */
    fun read(rowId: String): String? = readAll(listOf(rowId))[rowId]

    /** [read] for several rows with one clock reading. */
    fun readAll(rowIds: Collection<String>): Map<String, String> {
        val now = clock()
        val boot = bootClock()
        val wanted = synchronized(lock) {
            if (purgeLocked(now, boot) > 0) shrankLocked()
            rowIds.mapNotNull { entries[it] }
        }
        if (wanted.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val broken = ArrayList<String>()
        for (e in wanted) {
            val text = open(e, now, boot)
            if (text != null) out[e.rowId] = text else broken += e.rowId
        }
        if (broken.isNotEmpty()) remove(broken)
        return out
    }

    /** Whether [rowId] has a live (not expired) excerpt; never decrypts. */
    fun contains(rowId: String): Boolean = synchronized(lock) {
        entries[rowId]?.let { !expired(it.createdAtMs, it.bootCount, it.elapsedAtMs, clock(), bootClock()) } == true
    }

    /** Deletes every expired excerpt now; returns how many were deleted. */
    fun purgeExpired(): Int = synchronized(lock) {
        val n = purgeLocked(clock(), bootClock())
        if (n > 0) shrankLocked()
        n
    }

    /** Deletes the excerpts of these rows (evicted or deleted history rows). */
    fun remove(rowIds: Collection<String>) {
        synchronized(lock) {
            var changed = false
            for (id in rowIds) if (entries.remove(id) != null) changed = true
            if (changed) shrankLocked()
        }
    }

    /** Keeps only the excerpts of these rows. */
    fun retainOnly(rowIds: Set<String>) {
        synchronized(lock) {
            val before = entries.size
            entries.keys.retainAll(rowIds)
            if (entries.size != before) shrankLocked()
        }
    }

    /** "Delete all local data" / "Delete local history": every excerpt now, and the key with them. */
    fun clear() {
        synchronized(lock) {
            clearGeneration++
            entries = LinkedHashMap()
            destroyKeyLocked()
            commitLocked()
        }
    }

    val size: Int get() = synchronized(lock) { entries.size }

    override fun toString(): String = "HistoryExcerptStore(size=$size)"

    private fun open(e: SealedExcerpt, now: Long, boot: BootStamp?): String? {
        val bytes = try {
            Base64.getDecoder().decode(e.blob)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val plain = cipher.decrypt(bytes, aad(e.rowId)) ?: return null
        val parsed = try {
            ContractJson.json.decodeFromString(ExcerptPlain.serializer(), String(plain, Charsets.UTF_8))
        } catch (_: IllegalArgumentException) {
            return null
        }
        // The authenticated creation stamps decide: a stored stamp that differs from them is not trusted.
        if (parsed.v != PLAIN_VERSION || parsed.at != e.createdAtMs || parsed.b != e.bootCount || parsed.e != e.elapsedAtMs) return null
        if (expired(parsed.at, parsed.b, parsed.e, now, boot)) return null
        return parsed.t.takeIf { it.isNotBlank() && it.length <= ITEM_EXCERPT_MAX_CHARS }
    }

    /**
     * 24 hours by the wall clock; or, within the same boot, 24 hours since boot time (so moving the clock back does not
     * extend it; a time since boot that went backwards within one boot cannot happen and counts as expired); or a creation
     * time in the future.
     */
    private fun expired(createdAtMs: Long, bootCount: Int?, elapsedAtMs: Long?, now: Long, boot: BootStamp?): Boolean {
        if (now - createdAtMs >= ttlMs || createdAtMs > now + HISTORY_EXCERPT_FUTURE_SKEW_MS) return true
        if (boot != null && bootCount != null && elapsedAtMs != null && boot.bootCount == bootCount) {
            val age = boot.elapsedMs - elapsedAtMs
            if (age >= ttlMs || age < 0) return true
        }
        return false
    }

    /** Wall-clock time at which the next excerpt expires (the earlier of its two clocks); null when nothing is stored. */
    private fun nextDueLocked(now: Long, boot: BootStamp?): Long? = entries.values.minOfOrNull { e ->
        val wall = e.createdAtMs + ttlMs
        val sinceBoot = if (boot != null && e.bootCount == boot.bootCount && e.elapsedAtMs != null) now + (e.elapsedAtMs + ttlMs - boot.elapsedMs) else Long.MAX_VALUE
        minOf(wall, sinceBoot)
    }

    private fun purgeLocked(now: Long, boot: BootStamp?): Int {
        val dead = entries.values.filter { expired(it.createdAtMs, it.bootCount, it.elapsedAtMs, now, boot) }.map { it.rowId }
        for (id in dead) entries.remove(id)
        return dead.size
    }

    /** After a deletion: an empty store also loses its key (a leftover ciphertext can never be opened). */
    private fun shrankLocked() {
        if (entries.isEmpty()) destroyKeyLocked()
        commitLocked()
    }

    private fun destroyKeyLocked() {
        keyGeneration++
        cipher.destroyKey()
    }

    private fun commitLocked() {
        commitSeq++
        writes.value = Commit(commitSeq, entries.values.toList())
        _version.value = _version.value + 1
        armAlarmLocked()
    }

    /** Keeps the wake-up alarm on the next expiry (best effort; the in-process timer covers a running process). */
    private fun armAlarmLocked() {
        val a = alarm ?: return
        val now = clock()
        val due = nextDueLocked(now, bootClock())
        if (due == alarmDue) return
        alarmDue = due
        try {
            if (due == null) a.cancel() else a.schedule((due - now).coerceAtLeast(0L))
        } catch (_: RuntimeException) {
            alarmDue = null
        }
    }

    private fun aad(rowId: String): ByteArray = (AAD_PREFIX + rowId).toByteArray(Charsets.UTF_8)

    private companion object {
        const val PLAIN_VERSION = 1
        const val AAD_PREFIX = "cf-history-excerpt-v1:"
    }
}

package com.cognitivefirewall.android.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.cognitivefirewall.android.core.pipeline.ReadingMemory
import com.cognitivefirewall.android.core.pipeline.ReadingMemorySnapshot
import com.cognitivefirewall.android.core.reading.SeenTextMemory
import com.cognitivefirewall.android.platform.notifications.HeldReminder
import com.cognitivefirewall.android.platform.notifications.HeldReminderStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/*
 * The reading flow's on-device state, its own DataStore file cf_reading_state in app-private storage:
 *  - seen-before memory: salted HMAC keys, 64-bit SimHashes, first / last seen times (SeenTextMemory.entries);
 *  - de-duplication keys: salted sentence digests ("one sentence once across posts and apps"), session-scoped keys excluded;
 *  - held reminder notifications: record post ids and due times;
 *  - "not right" marks ([WrongMarks]): salted sentence keys the user marked, never reminded again on this phone.
 * NO TEXT: nothing here can be turned back into what was read (the salt is the install salt, never exported). Never backed up
 * or transferred (android:allowBackup="false", fullBackupContent="false", data_extraction_rules.xml excludes every domain;
 * ReadingStatePrivacyTest). Deleted by "Delete all local data" and on consent withdrawal (ReadingFlowHost.clear), held entries
 * also by "Delete local history" (AppGraph.clearReminderRecord). The "not right" marks go with the first two (not with "Delete
 * local history": the record's copy of the sentence goes, the text-free key stays, so the sentence stays quiet).
 */

private val Context.readingStatePrefs: DataStore<Preferences> by preferencesDataStore(name = READING_STATE_FILE)

/** The DataStore file name (the privacy test lists it). */
const val READING_STATE_FILE: String = "cf_reading_state"

/** Raw access (production: DataStore; tests: memory). */
interface ReadingStatePersistence {
    suspend fun read(): Map<String, String>

    suspend fun write(key: String, value: String?)

    suspend fun clear(keys: Set<String>)
}

class DataStoreReadingStatePersistence(private val context: Context) : ReadingStatePersistence {
    override suspend fun read(): Map<String, String> = context.readingStatePrefs.current().asMap().entries
        .mapNotNull { (k, v) -> (v as? String)?.let { k.name to it } }.toMap()

    override suspend fun write(key: String, value: String?) {
        context.readingStatePrefs.edit { if (value == null) it.remove(stringPreferencesKey(key)) else it[stringPreferencesKey(key)] = value }
    }

    override suspend fun clear(keys: Set<String>) {
        context.readingStatePrefs.edit { prefs -> keys.forEach { prefs.remove(stringPreferencesKey(it)) } }
    }
}

/** What [ReadingStateStore.load] found. */
class ReadingState(val memory: ReadingMemorySnapshot?, val held: List<HeldReminder>) {
    override fun toString(): String = "ReadingState(memory=$memory, held=${held.size})"
}

/** JSON of the three keys; anything malformed is dropped entry by entry (never the whole file). */
object ReadingStateCodec {
    private val json = Json

    fun encodeSeen(entries: List<SeenTextMemory.Entry<*>>): String = JsonArray(entries.map {
        JsonArray(listOf(JsonPrimitive(it.key), JsonPrimitive(it.simHash), JsonPrimitive(it.firstSeenAt), JsonPrimitive(it.lastSeenAt)))
    }).toString()

    fun decodeSeen(text: String?): List<SeenTextMemory.Entry<Nothing>> = arrayOf(text).flatMap { row ->
        try {
            val a = row.jsonArray
            listOf(SeenTextMemory.Entry<Nothing>(a[0].jsonPrimitive.content, a[1].jsonPrimitive.long, a[2].jsonPrimitive.long, a[3].jsonPrimitive.long, null))
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun encodeKeys(keys: List<String>): String = JsonArray(keys.map { JsonPrimitive(it) }).toString()

    fun decodeKeys(text: String?): List<String> = arrayOf(text).mapNotNull { try { it.jsonPrimitive.content } catch (_: Exception) { null } }

    fun encodeHeld(held: List<HeldReminder>): String = JsonArray(held.map { JsonArray(listOf(JsonPrimitive(it.postId), JsonPrimitive(it.dueAtMs))) }).toString()

    fun decodeHeld(text: String?): List<HeldReminder> = arrayOf(text).flatMap { row ->
        try {
            val a = row.jsonArray
            listOf(HeldReminder(a[0].jsonPrimitive.content, a[1].jsonPrimitive.long))
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun arrayOf(text: String?): List<kotlinx.serialization.json.JsonElement> {
        if (text.isNullOrBlank()) return emptyList()
        return try { (json.parseToJsonElement(text) as? JsonArray)?.toList().orEmpty() } catch (_: Exception) { emptyList() }
    }
}

/**
 * Writes go through one queue in call order (a fair mutex); memory snapshots are coalesced ([saveDelayMs]) since the flow
 * saves after every analysis. A clear cancels a pending snapshot and wins over any write queued before it.
 */
class ReadingStateStore(
    private val persistence: ReadingStatePersistence,
    private val scope: CoroutineScope,
    private val saveDelayMs: Long = 2_000L,
) {
    private val mutex = Mutex()
    private val lock = Any()
    private var pending: ReadingMemorySnapshot? = null
    private var pendingJob: Job? = null
    private var generation = 0L
    @Volatile private var wrongLoaded = false

    /** The "not right" sentence keys (in memory; [loadWrong] / [load] read them back, [saveWrong] writes them). */
    val wrong = WrongMarks()

    suspend fun load(): ReadingState {
        val all = try { mutex.withLock { persistence.read() } } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyMap()
        }
        restoreWrong(all[KEY_WRONG])
        val seen = ReadingStateCodec.decodeSeen(all[KEY_SEEN])
        val delivered = ReadingStateCodec.decodeKeys(all[KEY_DELIVERED])
        val memory = if (seen.isEmpty() && delivered.isEmpty()) null else ReadingMemorySnapshot(seen, delivered)
        return ReadingState(memory, ReadingStateCodec.decodeHeld(all[KEY_HELD]))
    }

    /** Reads the "not right" keys once (before the first mark, so a save never drops stored keys). Idempotent. */
    suspend fun loadWrong() {
        if (wrongLoaded) return
        val all = try { mutex.withLock { persistence.read() } } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyMap()
        }
        restoreWrong(all[KEY_WRONG])
    }

    private fun restoreWrong(text: String?) {
        synchronized(lock) {
            if (wrongLoaded) return
            wrong.restore(ReadingStateCodec.decodeKeys(text))
            wrongLoaded = true
        }
    }

    /** Writes the "not right" keys now (a user action: not coalesced); a clear asked for after it wins. */
    fun saveWrong() {
        val gen = synchronized(lock) { generation }
        val text = ReadingStateCodec.encodeKeys(wrong.snapshot())
        scope.launch { write(gen) { persistence.write(KEY_WRONG, text) } }
    }

    /** The reading flow's side (ReadingFlowHost.memory). */
    val memory: ReadingMemory = object : ReadingMemory {
        override fun save(snapshot: ReadingMemorySnapshot) {
            synchronized(lock) {
                pending = snapshot
                if (pendingJob?.isActive == true) return
                val gen = generation
                pendingJob = scope.launch {
                    delay(saveDelayMs)
                    val s = synchronized(lock) { pending.also { pending = null } } ?: return@launch
                    write(gen) {
                        persistence.write(KEY_SEEN, ReadingStateCodec.encodeSeen(s.seen))
                        persistence.write(KEY_DELIVERED, ReadingStateCodec.encodeKeys(s.delivered))
                    }
                }
            }
        }

        override fun clear() {
            synchronized(lock) {
                pending = null
                pendingJob?.cancel()
                pendingJob = null
                ++generation
                clearWrongLocked()
            }
            scope.launch { erase(setOf(KEY_SEEN, KEY_DELIVERED, KEY_WRONG)) }
        }
    }

    /** The held-notification queue's side (HeldReminders.store). */
    val holds: HeldReminderStore = object : HeldReminderStore {
        override fun save(held: List<HeldReminder>) {
            val gen = synchronized(lock) { generation }
            val text = ReadingStateCodec.encodeHeld(held)
            scope.launch { write(gen) { persistence.write(KEY_HELD, text) } }
        }

        override fun clear() {
            scope.launch { erase(setOf(KEY_HELD)) }
        }
    }

    /** Everything at once ("Delete all local data" when no pipeline runs). */
    fun clearAll() {
        synchronized(lock) {
            pending = null
            pendingJob?.cancel()
            pendingJob = null
            ++generation
            clearWrongLocked()
        }
        scope.launch { erase(setOf(KEY_SEEN, KEY_DELIVERED, KEY_HELD, KEY_WRONG)) }
    }

    /** Under [lock]: the marks are empty now and that is the truth (nothing stored is read back over it). */
    private fun clearWrongLocked() {
        wrong.clear()
        wrongLoaded = true
    }

    /** A clear always runs (in queue order; idempotent). */
    private suspend fun erase(keys: Set<String>) {
        mutex.withLock {
            try { persistence.clear(keys) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
    }

    /** Runs a save under the queue unless a clear came after the save was asked for. */
    private suspend fun write(gen: Long, block: suspend () -> Unit) {
        mutex.withLock {
            if (synchronized(lock) { generation } != gen) return@withLock
            try { block() } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
    }

    override fun toString(): String = "ReadingStateStore"

    companion object {
        const val KEY_SEEN = "seen_v1"
        const val KEY_DELIVERED = "delivered_v1"
        const val KEY_HELD = "held_v1"
        const val KEY_WRONG = "wrong_v1"
    }
}

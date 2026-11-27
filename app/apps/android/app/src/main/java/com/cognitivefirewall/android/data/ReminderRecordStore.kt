package com.cognitivefirewall.android.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.cognitivefirewall.android.ui.reminder.ReminderPostUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

/*
 * The reminder record ("提醒记录"): for each post that got a nudge or a to-check item, the marked sentence(s), the app it
 * was read in, the time and the reason keys. Rules:
 * - kept ONLY here, in this app's private storage (its own DataStore file cf_reminder_records under the app's files dir);
 * - never in Android backup or device-to-device transfer (android:allowBackup="false", fullBackupContent="false",
 *   data_extraction_rules.xml excludes every domain; ManifestPolicyTest);
 * - the user can see every entry, delete one, or delete all; uninstalling deletes it; "Delete all local data" clears it;
 * - only the marked sentences, never the rest of what was read; never logged ([toString] prints counts), never uploaded
 *   (the app has no network permission), never in a notification beyond what the lock-screen rules allow.
 * Retention (as stated in the privacy text): an entry is kept [RETENTION_DAYS] days (stored unencrypted) and at most the
 * newest [maxPosts] posts; older entries are dropped when the record loads, on every add and by [prune] (the daily digest
 * alarm calls it). Stored as plain JSON in app-private storage (not encrypted with an Android Keystore key).
 */

/** The record's storage (production: [DataStoreReminderRecordPersistence]). */
interface ReminderRecordPersistence {
    suspend fun load(): String?

    suspend fun save(json: String)

    suspend fun clear()
}

private val Context.reminderRecordPrefs: DataStore<Preferences> by preferencesDataStore(name = "cf_reminder_records")

class DataStoreReminderRecordPersistence(private val context: Context) : ReminderRecordPersistence {
    private val key = stringPreferencesKey("reminder_records_v1")

    override suspend fun load(): String? = context.reminderRecordPrefs.current()[key]

    override suspend fun save(json: String) {
        context.reminderRecordPrefs.edit { it[key] = json }
    }

    override suspend fun clear() {
        context.reminderRecordPrefs.edit { it.clear() }
    }
}

/** The UI's view of the record. */
interface ReminderRecordPort {
    /** Newest first. */
    val posts: StateFlow<List<ReminderPostUi>>

    val loaded: StateFlow<Boolean>

    /** Adds (or replaces, by id) one post. */
    suspend fun add(post: ReminderPostUi)

    /** B6: deletes one entry (one item of a post); the post goes when its last item goes. */
    suspend fun deleteItem(postId: String, itemId: String)

    /** B7: deletes everything. */
    suspend fun clear()

    /** Flags one item "not right" ([wrong] = true) or takes the flag back (undo). The sentence is not touched. */
    suspend fun setMarkedWrong(postId: String, itemId: String, wrong: Boolean)
}

/** JSON codec: unknown fields are ignored, and an entry that no longer validates is dropped on its own (never the whole file). */
object ReminderRecordCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun encode(posts: List<ReminderPostUi>): String = json.encodeToString(ListSerializer(ReminderPostUi.serializer()), posts)

    fun decode(text: String?): List<ReminderPostUi> {
        if (text.isNullOrBlank()) return emptyList()
        val array = try {
            json.parseToJsonElement(text) as? JsonArray
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        return array.mapNotNull { element: JsonElement ->
            try {
                json.decodeFromJsonElement(ReminderPostUi.serializer(), element)
            } catch (_: Exception) {
                null
            }
        }
    }
}

class ReminderRecordStore(
    private val persistence: ReminderRecordPersistence,
    private val maxPosts: Int = DEFAULT_MAX_POSTS,
    private val retentionMs: Long = RETENTION_DAYS * DAY_MS,
    private val wallClock: () -> Long = System::currentTimeMillis,
) : ReminderRecordPort {
    private val mutex = Mutex()
    private val _posts = MutableStateFlow<List<ReminderPostUi>>(emptyList())
    private val _loaded = MutableStateFlow(false)

    override val posts: StateFlow<List<ReminderPostUi>> = _posts.asStateFlow()
    override val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    /** Reads the stored record once (an unreadable file reads as empty). */
    suspend fun load() = mutex.withLock {
        if (_loaded.value) return@withLock
        val stored = try {
            ReminderRecordCodec.decode(persistence.load())
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        }
        // Anything added before the load finished stays on top.
        val merged = sorted((_posts.value + stored).distinctBy { it.id })
        val kept = retained(merged)
        _posts.value = kept
        _loaded.value = true
        if (kept.size != merged.size) commit(kept)
    }

    /**
     * Drops entries older than the retention period (or dated more than a day in the future: a clock change) and returns their
     * ids, so the caller can remove their notifications too.
     */
    suspend fun prune(): List<String> = mutex.withLock {
        val before = _posts.value
        val kept = retained(before)
        if (kept.size == before.size) return@withLock emptyList()
        commit(kept)
        val keptIds = kept.mapTo(HashSet()) { it.id }
        before.map { it.id }.filter { it !in keptIds }
    }

    private fun retained(list: List<ReminderPostUi>): List<ReminderPostUi> {
        val now = wallClock()
        return list.filter { it.seenAtMs >= now - retentionMs && it.seenAtMs <= now + DAY_MS }
    }

    override suspend fun add(post: ReminderPostUi) = mutex.withLock {
        commit(retained(sorted(listOf(post) + _posts.value.filter { it.id != post.id })))
    }

    override suspend fun deleteItem(postId: String, itemId: String) = mutex.withLock {
        val next = _posts.value.mapNotNull { p ->
            if (p.id != postId) p else p.claims.filter { it.id != itemId }.takeIf { it.isNotEmpty() }?.let { p.copy(claims = it) }
        }
        commit(next)
    }

    override suspend fun setMarkedWrong(postId: String, itemId: String, wrong: Boolean) = mutex.withLock {
        val before = _posts.value
        val next = before.map { p ->
            if (p.id != postId || p.claims.none { it.id == itemId && it.markedWrong != wrong }) p
            else p.copy(claims = p.claims.map { if (it.id == itemId) it.copy(markedWrong = wrong) else it })
        }
        if (next != before) commit(next)
    }

    override suspend fun clear() = mutex.withLock {
        _posts.value = emptyList()
        try {
            persistence.clear()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // The in-memory record is already empty; the next save overwrites the file.
        }
    }

    private suspend fun commit(next: List<ReminderPostUi>) {
        val capped = next.take(maxPosts)
        _posts.value = capped
        try {
            if (capped.isEmpty()) persistence.clear() else persistence.save(ReminderRecordCodec.encode(capped))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Not persisted: the in-memory record stays authoritative for this process.
        }
    }

    private fun sorted(list: List<ReminderPostUi>) = list.sortedByDescending { it.seenAtMs }

    override fun toString(): String = "ReminderRecordStore(posts=${_posts.value.size})"

    companion object {
        /** Count bound kept together with the retention period. */
        const val DEFAULT_MAX_POSTS = 500

        /** Retention: 90 days. */
        const val RETENTION_DAYS: Long = 90L

        const val DAY_MS: Long = 24L * 60 * 60 * 1000
    }
}

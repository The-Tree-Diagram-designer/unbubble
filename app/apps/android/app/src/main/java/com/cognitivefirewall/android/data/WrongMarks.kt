package com.cognitivefirewall.android.data

import com.cognitivefirewall.android.core.reading.ReadingFingerprint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/*
 * "这条不对" ("not right", local only): the user says a reminder is not right. The item is hidden, and the SAME
 * sentence is never reminded again on this phone. What is kept for that is the sentence's salted fingerprint only — the key the
 * reminder de-duplication already uses (core/reading ReadingFingerprint.sentenceKey: HMAC-SHA256 under the per-install salt over
 * the normal form, 128 bits) — never the sentence. The reminder record keeps its own copy of the sentence as before and
 * only gets a flag on that item ("标为不对"); nothing new is stored as text.
 *
 * Where it lives: the reading flow's text-free file cf_reading_state (key wrong_v1, ReadingStateStore), app-private, never backed
 * up, never uploaded (the app has no network permission), never logged ([toString] prints a count). Deleted by "Delete all
 * local data" and on consent withdrawal, with the rest of the reading memory (ReadingStateStore.clearAll / memory.clear).
 * The Settings counter ("你标了 N 条不对") is the number of keys kept.
 */

/** The in-memory set of "not right" sentence keys. Thread-safe: the reading thread asks [contains], the UI adds and removes. */
class WrongMarks(val maxEntries: Int = DEFAULT_MAX) {
    init { require(maxEntries > 0) }

    private val keys = LinkedHashSet<String>()
    private val _count = MutableStateFlow(0)

    /** How many sentences the user marked "not right" (the Settings counter). */
    val count: StateFlow<Int> = _count.asStateFlow()

    @Synchronized
    fun contains(key: String): Boolean = key in keys

    /** Adds [key]; false when it was already there or is not a well-formed digest. Over the bound, the oldest key goes. */
    @Synchronized
    fun add(key: String): Boolean {
        if (!wellFormed(key) || !keys.add(key)) return false
        while (keys.size > maxEntries) keys.remove(keys.first())
        _count.value = keys.size
        return true
    }

    /** Removes [key] (undo); false when it was not there. */
    @Synchronized
    fun remove(key: String): Boolean {
        if (!keys.remove(key)) return false
        _count.value = keys.size
        return true
    }

    /** Oldest first, for the store. */
    @Synchronized
    fun snapshot(): List<String> = keys.toList()

    /** Merges keys read back from the store (stored ones first, so keys added meanwhile stay the newest). */
    @Synchronized
    fun restore(saved: List<String>) {
        val added = keys.toList()
        keys.clear()
        for (k in saved) if (wellFormed(k)) keys.add(k)
        keys.addAll(added)
        while (keys.size > maxEntries) keys.remove(keys.first())
        _count.value = keys.size
    }

    @Synchronized
    fun clear() {
        keys.clear()
        _count.value = 0
    }

    override fun toString(): String = "WrongMarks(${count.value})"

    companion object {
        const val DEFAULT_MAX: Int = 2_000

        /** A sentence key is base64url of 16 bytes (22 characters); accept only digest-shaped strings, never text. */
        fun wellFormed(key: String): Boolean = key.length in 16..64 && key.all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' }
    }
}

/** The screens' view of the "not right" marks (production: AppGraph over [WrongMarks] and the install salt). */
interface WrongMarkPort {
    val count: StateFlow<Int>

    /**
     * Marks [sentence] (as kept in the reminder record or shown on the manual card) as not right: its salted key is kept. Returns
     * the key when it was newly added (so an undo can take it back), null when it was already marked or could not be kept.
     */
    suspend fun mark(sentence: String): String?

    /** Undo of [mark]. */
    suspend fun unmark(key: String)
}

/**
 * Production [WrongMarkPort]: the key is [ReadingFingerprint.sentenceKey] under the install salt (the very key the reading flow
 * computes for a verdict's sentence, so the reading flow's check matches it), kept in [ReadingStateStore.wrong] and written to
 * cf_reading_state. The sentence itself is only hashed, never kept.
 */
class SaltedWrongMarks(private val state: ReadingStateStore, private val salt: suspend () -> String) : WrongMarkPort {
    override val count: StateFlow<Int> = state.wrong.count

    override suspend fun mark(sentence: String): String? {
        if (sentence.isBlank()) return null
        state.loadWrong() // never save over keys not read back yet
        val key = ReadingFingerprint.sentenceKey(sentence, salt())
        if (!state.wrong.add(key)) return null
        state.saveWrong()
        return key
    }

    override suspend fun unmark(key: String) {
        if (state.wrong.remove(key)) state.saveWrong()
    }

    override fun toString(): String = "SaltedWrongMarks(${count.value})"
}

/** No marks (tests, previews). */
object NoWrongMarks : WrongMarkPort {
    override val count: StateFlow<Int> = MutableStateFlow(0).asStateFlow()

    override suspend fun mark(sentence: String): String? = null

    override suspend fun unmark(key: String) = Unit
}

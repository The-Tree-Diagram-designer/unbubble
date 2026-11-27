package com.cognitivefirewall.android.platform.notifications

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A held notification: the record's post id and when it must go out at the latest (wall ms). No text. */
data class HeldReminder(val postId: String, val dueAtMs: Long)

/** The held queue's store (production: data/ReadingStateStore, cf_reading_state; never backed up, deleted with local data). */
interface HeldReminderStore {
    fun save(held: List<HeldReminder>)

    fun clear()
}

/**
 * Held reminder notifications on the read path: a reminder is notified as soon as it is decided, held back while the user
 * scrolls fast, and released when they stop or leave the app (at most about 30 seconds). The reading flow decides the hold
 * (core/pipeline ReadingFlowHost); the post is in the reminder record before it is held, so a hold never loses a reminder,
 * only delays its notification. A held notification goes out on [release] / [releaseAll] or when its hold runs out
 * ([maxHoldMs] at most), exactly once; [clear] (local data deleted, consent withdrawn) drops them all without a notification.
 *
 * Only (post id, due time) is kept, in memory and in [store]; [notify] looks the post up in the record, so a post deleted from
 * the record meanwhile is never notified. After a process restart [restore] re-arms what is still due within the hold window
 * and drops the rest (a notification minutes late would be about a screen the user left long ago). Thread-safe.
 */
class HeldReminders(
    private val scope: CoroutineScope,
    private val store: HeldReminderStore? = null,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val maxHoldMs: Long = MAX_HOLD_MS,
    private val notify: suspend (postId: String) -> Unit,
) {
    private val lock = Any()
    private val held = LinkedHashMap<String, Pair<HeldReminder, Job>>()

    /** Holds the notification of [postId] for [holdMs] (capped at [maxHoldMs]); 0 or less notifies at once. */
    fun hold(postId: String, holdMs: Long) {
        val wait = holdMs.coerceAtMost(maxHoldMs)
        if (wait <= 0) {
            scope.launch { notify(postId) }
            return
        }
        arm(HeldReminder(postId, wallClock() + wait))
    }

    private fun arm(entry: HeldReminder) {
        val wait = (entry.dueAtMs - wallClock()).coerceIn(0, maxHoldMs)
        val job = scope.launch {
            delay(wait)
            release(entry.postId)
        }
        val replaced = synchronized(lock) { held.put(entry.postId, entry to job).also { persistLocked() } }
        replaced?.second?.cancel()
    }

    /** The user stopped scrolling (or left the app): send this one now. */
    fun release(postId: String) {
        val entry = synchronized(lock) { held.remove(postId)?.also { persistLocked() } } ?: return
        entry.second.cancel()
        scope.launch { notify(postId) }
    }

    fun releaseAll() {
        val ids = synchronized(lock) { held.keys.toList() }
        ids.forEach(::release)
    }

    /** Drops every held notification without posting it (local data deleted, consent withdrawn), memory and store. */
    fun clear() {
        val jobs = synchronized(lock) {
            val all = held.values.map { it.second }
            held.clear()
            all
        }
        jobs.forEach { it.cancel() }
        try { store?.clear() } catch (_: RuntimeException) { }
    }

    /** After a restart: re-arms the entries still due within the hold window, drops the others (and rewrites the store). */
    fun restore(saved: List<HeldReminder>) {
        val now = wallClock()
        val live = saved.filter { it.dueAtMs in now..(now + maxHoldMs) }.distinctBy { it.postId }
        if (live.isEmpty()) {
            synchronized(lock) { if (held.isEmpty()) try { store?.clear() } catch (_: RuntimeException) { } }
            return
        }
        live.forEach(::arm)
    }

    val heldCount: Int get() = synchronized(lock) { held.size }

    private fun persistLocked() {
        val s = store ?: return
        try {
            if (held.isEmpty()) s.clear() else s.save(held.values.map { it.first })
        } catch (_: RuntimeException) {
        }
    }

    override fun toString(): String = "HeldReminders(held=$heldCount)"

    companion object {
        /** The longest a notification may be held back (ReminderDeliveryPolicy.MAX_HOLD_MS). */
        const val MAX_HOLD_MS: Long = 30_000L
    }
}

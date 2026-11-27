package com.cognitivefirewall.android.ui.reminder

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cognitivefirewall.android.data.ReminderRecordPort
import com.cognitivefirewall.android.data.ReminderSettingsPort
import com.cognitivefirewall.android.data.NoWrongMarks
import com.cognitivefirewall.android.data.WrongMarkPort
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A delete waiting for the user's confirmation (B6c / B7c). */
sealed interface PendingDelete {
    data class Item(val postId: String, val itemId: String) : PendingDelete

    data object All : PendingDelete
}

/** One-shot messages (snackbars). */
sealed interface ReminderMessage {
    /** B8 "已删除。" */
    data object Deleted : ReminderMessage

    /** "已收起，这句话以后不再提醒。" with "撤销". */
    data object MarkedWrong : ReminderMessage
}

/** What an undo of "Not right" takes back (memory only; [key] = the salted sentence key when this mark added it). */
data class WrongUndo(val postId: String, val itemId: String, val key: String?) {
    override fun toString(): String = "WrongUndo(postId=$postId, itemId=$itemId, key=${if (key == null) "none" else "set"})"
}

data class ReminderUiState(
    /** Newest first. */
    val posts: List<ReminderPostUi> = emptyList(),
    val loaded: Boolean = false,
    val settings: ReminderSettings = ReminderSettings(),
    val pendingDelete: PendingDelete? = null,
    val message: ReminderMessage? = null,
    /** The terms waiting while the user picks a search engine the first time (memory only, never saved state). */
    val enginePickerTerms: String? = null,
    /** How many sentences the user marked "not right" on this phone (Settings counter). */
    val wrongMarks: Int = 0,
    /**
     * Which [message] this is (a new number for every message, even an equal one): the snackbar is keyed on it and reports it
     * back with [ReminderViewModel.messageGone], so a message is shown once, right after its action.
     */
    val messageSeq: Long = 0,
) {
    fun post(id: String?): ReminderPostUi? = if (id == null) null else posts.firstOrNull { it.id == id }
}

/** One record entry as the history list shows it (B4a pages: nudges / to check). */
data class ReminderEntry(val post: ReminderPostUi, val item: ReminderClaimUi)

/**
 * One page of the record (B4a): the nudges ([toCheck] = false) or the to-check items, newest post first, each post's items in
 * display order. Deleted items are gone from the record; items marked "not right" stay, labelled by the row.
 */
fun reminderEntries(posts: List<ReminderPostUi>, toCheck: Boolean): List<ReminderEntry> =
    posts.flatMap { p -> p.claims.filter { it.isToCheck == toCheck }.map { ReminderEntry(p, it) } }

/**
 * Home "Latest nudges": the first [max] rows of the history's nudges page, so Home follows exactly the same record and the
 * same delete / "not right" rules as the History tab.
 */
fun latestNudgeEntries(posts: List<ReminderPostUi>, max: Int): List<ReminderEntry> = reminderEntries(posts, toCheck = false).take(max)

/**
 * The reminder screens' state: the record, the reminder settings and deletes with confirmation (B6 / B7). Today = the local
 * calendar day of [zone] (daily digest, DG3). No "stop reading" here; that is in Choose apps.
 */
class ReminderViewModel(
    private val records: ReminderRecordPort,
    private val settings: ReminderSettingsPort,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    scope: CoroutineScope,
    /** Removes the notifications of deleted posts, so no copy of a deleted entry stays in the shade. */
    private val cancelNotifications: (postIds: List<String>) -> Unit = {},
    /**
     * One item of a post was deleted and the post is still there: its notifications that are still in the shade
     * are re-posted (silently) without the deleted sentence, or removed when nothing of theirs is left.
     */
    private val refreshNotifications: (post: ReminderPostUi) -> Unit = {},
    /** The "not right" marks (salted sentence keys on this phone; nothing leaves it). */
    private val wrongMarks: WrongMarkPort = NoWrongMarks,
) : ViewModel(scope) {
    private data class Local(
        val pendingDelete: PendingDelete? = null,
        val message: ReminderMessage? = null,
        val enginePickerTerms: String? = null,
        val wrongUndo: WrongUndo? = null,
        val messageSeq: Long = 0,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<ReminderUiState> = combine(records.posts, records.loaded, settings.settings, local, wrongMarks.count) { posts, loaded, s, l, wrong ->
        ReminderUiState(posts, loaded, s, l.pendingDelete, l.message, l.enginePickerTerms, wrong, l.messageSeq)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ReminderUiState())

    /** Today's posts (newest first) without the items marked "not right", for the daily digest page. */
    fun today(posts: List<ReminderPostUi> = state.value.posts): List<ReminderPostUi> =
        ReminderDeliveryPolicy.todayPosts(posts, nowMs(), zone()).mapNotNull { it.withoutWrong() }

    /** The record split into the B4a pages: nudges, then to-check items; each newest first. */
    fun entries(posts: List<ReminderPostUi> = state.value.posts, toCheck: Boolean): List<ReminderEntry> = reminderEntries(posts, toCheck)

    fun requestDeleteItem(postId: String, itemId: String) = local.update { it.copy(pendingDelete = PendingDelete.Item(postId, itemId)) }

    fun requestDeleteAll() = local.update { it.copy(pendingDelete = PendingDelete.All) }

    fun dismissDelete() = local.update { it.copy(pendingDelete = null) }

    fun confirmDelete() {
        val target = local.value.pendingDelete ?: return
        local.update { it.copy(pendingDelete = null) }
        viewModelScope.launch {
            when (target) {
                is PendingDelete.Item -> {
                    records.deleteItem(target.postId, target.itemId)
                    syncNotifications(target.postId)
                }
                PendingDelete.All -> {
                    val ids = records.posts.value.map { it.id }
                    records.clear()
                    cancelNotifications(ids)
                }
            }
            local.update { it.copy(message = ReminderMessage.Deleted, wrongUndo = null, messageSeq = it.messageSeq + 1) }
        }
    }

    fun dismissMessage() = local.update { it.copy(message = null, wrongUndo = null) }

    /**
     * The snackbar of message [seq] is gone: timed out, swiped, or its page left the screen (the snackbar's coroutine was
     * cancelled). The message is cleared so it never shows again when the user comes back to the history or detail page;
     * a newer message (another [seq]) is left alone.
     */
    fun messageGone(seq: Long) = local.update { if (it.message != null && it.messageSeq == seq) it.copy(message = null, wrongUndo = null) else it }

    /**
     * "Not right" on one item: the item is flagged in the record (hidden from the detail page, the shade and today's
     * digest; the history keeps the row as "标为不对"), its sentence's salted key is kept so the same sentence is never reminded
     * again on this phone, and the post's notifications still in the shade are updated like a single-item delete. "Undo" is
     * offered ([undoWrong]). Nothing leaves the phone.
     */
    fun markWrong(postId: String, itemId: String) {
        val item = records.posts.value.firstOrNull { it.id == postId }?.claims?.firstOrNull { it.id == itemId } ?: return
        // A second tap while the first is being kept does nothing (one mark, one undo).
        if (item.markedWrong || !marking.add("$postId/$itemId")) return
        viewModelScope.launch {
            val key = try {
                wrongMarks.mark(item.sentence)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
            records.setMarkedWrong(postId, itemId, true)
            syncNotifications(postId)
            local.update { it.copy(message = ReminderMessage.MarkedWrong, wrongUndo = WrongUndo(postId, itemId, key), messageSeq = it.messageSeq + 1) }
        }.invokeOnCompletion { marking.remove("$postId/$itemId") }
    }

    private val marking = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Takes the last "Not right" back: the item shows again and its key goes (only if that mark added it). */
    fun undoWrong() {
        val undo = local.value.wrongUndo ?: return
        local.update { it.copy(message = null, wrongUndo = null) }
        viewModelScope.launch {
            undo.key?.let {
                try {
                    wrongMarks.unmark(it)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }
            records.setMarkedWrong(undo.postId, undo.itemId, false)
            syncNotifications(undo.postId)
        }
    }

    /**
     * The post's notifications follow what is left of it: re-posted silently without the deleted or hidden items, or removed
     * when nothing is left (never brings back a swiped or never-posted one: ReminderNotifier.refreshPost).
     */
    private fun syncNotifications(postId: String) {
        val left = records.posts.value.firstOrNull { it.id == postId }?.withoutWrong()
        if (left == null) cancelNotifications(listOf(postId)) else refreshNotifications(left)
    }

    /** The first "Look it up" without an engine asks once; the terms wait in memory. */
    fun askEngine(terms: String) = local.update { it.copy(enginePickerTerms = terms) }

    fun dismissEnginePicker() = local.update { it.copy(enginePickerTerms = null) }

    /** Saves the picked engine (used from now on; changeable in Settings) and returns the waiting terms, if any. */
    fun chooseEngine(engine: SearchEngine): String? {
        val terms = local.value.enginePickerTerms
        local.update { it.copy(enginePickerTerms = null) }
        updateSettings { it.copy(searchEngine = engine) }
        return terms
    }

    fun updateSettings(transform: (ReminderSettings) -> ReminderSettings) {
        viewModelScope.launch { settings.update(transform) }
    }
}

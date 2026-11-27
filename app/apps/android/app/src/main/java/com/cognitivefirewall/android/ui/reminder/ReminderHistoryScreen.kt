package com.cognitivefirewall.android.ui.reminder

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.TabPlace
import com.cognitivefirewall.android.ui.components.ConfirmDialog
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.EmptyState

/**
 * The reminder record ("提醒记录", B4–B10): every marked sentence with its app, time and reason, kept only
 * in this app's private storage (never backed up, never uploaded). Two pages (B4a: nudges / to check); each entry shows the
 * sentence and opens its detail page; "Delete" removes one entry (B6, confirmed with B6c), "Delete all" everything (B7 /
 * B7c), then "Deleted." (B8). Empty: B5 / B5a.
 */
@Composable
fun ReminderHistoryScreen(
    vm: ReminderViewModel,
    state: ReminderUiState,
    onOpen: (postId: String) -> Unit,
    onOpenToday: () -> Unit,
    /** Where the page was when a page opened from it covered it (NavViewModel, memory only); the default is the top. */
    place: TabPlace = TabPlace(),
    /** Called when the page leaves the screen with its current place (sub-tab, first visible row and offset). */
    onKeepPlace: (TabPlace) -> Unit = {},
) {
    // The flagged sentences stay out of screenshots and the Recents thumbnail (FLAG_SECURE while this page is shown).
    com.cognitivefirewall.android.ui.components.SecureScreen()
    // The page index and the list position live in memory only (nothing is put in saved state); both come back
    // from [place] after a detail page -> Back instead of resetting to the top of the first page.
    var page by remember { mutableIntStateOf(place.subTab.coerceIn(0, 1)) }
    val list = remember { LazyListState(place.index, place.offset) }
    DisposableEffect(Unit) { onDispose { onKeepPlace(TabPlace(page, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)) } }
    val snackbar = remember { SnackbarHostState() }
    ReminderSnackbar(vm, state.message, state.messageSeq, snackbar)
    val entries = vm.entries(state.posts, toCheck = page == 1)
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScreenTitle(stringResource(R.string.history_record_title))
                    NoteText(stringResource(R.string.history_record_note))
                    SecondaryButton(onClick = onOpenToday, modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch)) {
                        Text(stringResource(R.string.digest_notif_title))
                    }
                    TabRow(selectedTabIndex = page) {
                        Tab(selected = page == 0, onClick = { page = 0 }, text = { Text(stringResource(R.string.history_tab_nudges)) }, modifier = Modifier.heightIn(min = MinTouch))
                        Tab(selected = page == 1, onClick = { page = 1 }, text = { Text(stringResource(R.string.history_tab_to_check)) }, modifier = Modifier.heightIn(min = MinTouch))
                    }
                }
            }
            if (entries.isEmpty()) {
                // The empty state with the 9A bubble.
                item { EmptyState(stringResource(R.string.today_digest_empty), stringResource(R.string.today_digest_empty_note)) }
            }
            items(entries, key = { it.post.id + "/" + it.item.id }) { entry ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    EntryRow(entry, onOpen, showSentence = true)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.requestDeleteItem(entry.post.id, entry.item.id) }, modifier = Modifier.heightIn(min = MinTouch)) {
                            Text(stringResource(R.string.history_delete_one))
                        }
                    }
                }
            }
            if (state.posts.isNotEmpty()) {
                item {
                    SecondaryButton(onClick = vm::requestDeleteAll, modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch)) {
                        Text(stringResource(R.string.history_delete_all))
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    when (state.pendingDelete) {
        is PendingDelete.Item -> ConfirmDialog(
            title = stringResource(R.string.history_delete_one),
            body = stringResource(R.string.history_delete_one_confirm),
            confirmLabel = stringResource(R.string.history_delete_button),
            onConfirm = vm::confirmDelete,
            onDismiss = vm::dismissDelete,
        )
        PendingDelete.All -> ConfirmDialog(
            title = stringResource(R.string.history_delete_all),
            body = stringResource(R.string.history_delete_all_confirm),
            confirmLabel = stringResource(R.string.history_delete_button),
            onConfirm = vm::confirmDelete,
            onDismiss = vm::dismissDelete,
        )
        null -> Unit
    }
}

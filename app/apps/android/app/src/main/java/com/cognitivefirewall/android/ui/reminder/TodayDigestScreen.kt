package com.cognitivefirewall.android.ui.reminder

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.theme.LocalUnbubbleColors
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.BigCount
import com.cognitivefirewall.android.ui.components.EmptyState
import com.cognitivefirewall.android.ui.components.HairRule
import com.cognitivefirewall.android.ui.components.Kicker
import androidx.compose.ui.res.pluralStringResource

/**
 * Today's digest (DG3): today's nudges first (each opens its detail page), then "To check" (look-up items and checks
 * before paying, which never pop up). It is not the full record. Rows show only the app, the
 * time and what it relates to (N3a), or the to-check title (T0a / S1): the sentence itself is on the detail page.
 */
@Composable
fun TodayDigestScreen(vm: ReminderViewModel, state: ReminderUiState, onOpen: (postId: String) -> Unit, onBack: () -> Unit) {
    // The flagged sentences stay out of screenshots and the Recents thumbnail (FLAG_SECURE while this page is shown).
    com.cognitivefirewall.android.ui.components.SecureScreen()
    BackHandler(onBack = onBack)
    val today = vm.today(state.posts)
    val nudges = vm.entries(today, toCheck = false)
    val toCheck = vm.entries(today, toCheck = true)
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { ScreenTitle(stringResource(R.string.digest_notif_title)) }
        if (nudges.isEmpty()) {
            // The empty state with the 9A bubble.
            item { EmptyState(stringResource(R.string.today_digest_empty), stringResource(R.string.today_digest_empty_note)) }
        } else {
            // The count as a big number ("2 条提醒" from the digest notification's own plural).
            item { BigCount(nudges.size, pluralStringResource(R.plurals.digest_notif_nudges, nudges.size, nudges.size)) }
        }
        items(nudges, key = { "n_" + it.item.id }) { EntryRow(it, onOpen) }
        if (toCheck.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.to_check_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp).semantics { heading() },
                )
            }
            items(toCheck, key = { "c_" + it.item.id }) { EntryRow(it, onOpen) }
        }
        item {
            SecondaryButton(onClick = onBack, modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch)) { Text(stringResource(R.string.action_back)) }
        }
    }
}

/** One row: what it is (N3a "{App} · Relates to …", T0a or S1) and when. Tapping opens the detail page. */
@Composable
internal fun EntryRow(entry: ReminderEntry, onOpen: (postId: String) -> Unit, showSentence: Boolean = false) {
    val post = entry.post
    val item = entry.item
    val app = post.appLabel ?: post.appPackage ?: ""
    val title = when (item.kind) {
        ReminderKind.NUDGE -> item.consequence?.let { stringResource(R.string.digest_row, app, stringResource(ReminderText.shortConsequence(it))) } ?: app
        // Short row titles ("可以去查一下" / "付款前核对" instead of the longer T0a / S1).
        ReminderKind.LOOK_UP -> stringResource(R.string.look_up_title)
        ReminderKind.PAY_CHECK -> stringResource(R.string.pay_check_short)
    }
    // A Swiss list row: a thin rule above, bold title, the meta line; no card.
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouch)
            .clickable(role = Role.Button) { onOpen(post.id) },
    ) {
        HairRule()
        Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            // The record keeps an item the user marked "Not right", labelled (nothing else is stored for it).
            if (item.markedWrong) Kicker(stringResource(R.string.feedback_marked_label), color = LocalUnbubbleColors.current.text2)
            if (showSentence) {
                Kicker(stringResource(R.string.reminder_original_label))
                Text(displaySentence(item.sentence, stringResource(R.string.reminder_number_hidden)), style = MaterialTheme.typography.bodyMedium)
            }
            NoteText(seenLine(post))
        }
    }
}

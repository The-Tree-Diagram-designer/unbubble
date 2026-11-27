package com.cognitivefirewall.android.ui.reminder

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.theme.LocalUnbubbleColors
import androidx.compose.ui.unit.sp
import com.cognitivefirewall.android.ui.components.PrimaryButton
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.NoticeCard
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.components.Section
import com.cognitivefirewall.android.ui.components.BrutalCard
import com.cognitivefirewall.android.ui.components.BrushRule
import com.cognitivefirewall.android.ui.components.Kicker
import com.cognitivefirewall.android.ui.components.Logo9A
import com.cognitivefirewall.android.ui.components.MarkerText
import androidx.compose.foundation.layout.Row
import java.time.ZoneId

/** "Look it up" seam: opens [terms] on [engine] (platform/search LookUpOpener); the page knows nothing about browsers. */
fun interface LookUpLauncher {
    fun open(engine: SearchEngine, terms: String, ephemeral: Boolean)
}

private val FullWidth = Modifier.fillMaxWidth().heightIn(min = MinTouch)

/** A sentence longer than this is collapsed to a few lines with "Show full sentence" (B10). */
private const val LONG_SENTENCE = 120

/**
 * The reminder detail page (the sentence is kept and highlighted, the consequence is text only, every item marks its
 * sentence), in the W2 style. Order: page head with the circle motif (D1 / T0b /
 * S1) and where and when (D2), SP1, one block per item (nudges in post order: sentence, D4, the facts block = consequence
 * + one plain fact line; then "Also, you could look this one up"; then the pay check), the main button "Got it" (pops,
 * then closes), "Nudge settings" (B3), then D8 / D9 / D10. No question, no score, no level, no probability.
 * No "stop reading" button and no overflow menu: stopping an app is done in Choose apps.
 */
@Composable
fun ReminderDetailScreen(
    vm: ReminderViewModel,
    state: ReminderUiState,
    postId: String?,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    lookUp: LookUpLauncher,
    /** Opens the plain-language guide; null hides the link. */
    onHowItDecides: (() -> Unit)? = null,
    /** The page's scroll state; CfApp keeps it while the guide is open on top, so Back returns to the same place. */
    scroll: ScrollState = rememberScrollState(),
) {
    // The flagged sentences stay out of screenshots and the Recents thumbnail (FLAG_SECURE while this page is shown).
    com.cognitivefirewall.android.ui.components.SecureScreen()
    BackHandler(onBack = onBack)
    // Items marked "Not right" are hidden here (the record keeps them, labelled, in the history).
    val post = state.post(postId)?.withoutWrong()
    val search = lookUpSearch(vm, state, lookUp)
    val snackbar = remember { SnackbarHostState() }
    ReminderSnackbar(vm, state.message, state.messageSeq, snackbar)
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            if (post == null) {
                // Deleted meanwhile (or never there), or every item marked "Not right": nothing to show.
                PageHead(stringResource(R.string.reminder_detail_title), null)
                Column(Modifier.padding(horizontal = 24.dp)) {
                    SecondaryButton(onClick = onBack, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
                }
                return@Column
            }
            PageHead(stringResource(headerFor(post)), seenLine(post))
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                // A gentle opener at the top (zh keeps "读到" here).
                Text(stringResource(R.string.reminder_opener), style = MaterialTheme.typography.bodyLarge, color = LocalUnbubbleColors.current.text2)
                if (post.sample) NoticeCard(stringResource(R.string.reminder_sample_banner))
                ReminderItems(post, search, onWrong = { vm.markWrong(post.id, it.id) })
                PopButton(stringResource(R.string.reminder_ok), onDone = onBack)
                SecondaryButton(onClick = onOpenSettings, modifier = FullWidth) { Text(stringResource(R.string.reminder_settings_button)) }
                NoteText(stringResource(R.string.reminder_preliminary))
                // "How it decides" next to the preliminary note.
                onHowItDecides?.let { com.cognitivefirewall.android.ui.guide.HowItDecidesLink(it) }
                NoteText(stringResource(R.string.reminder_no_nudge_note))
                NoteText(stringResource(R.string.reminder_kept_note))
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * The items of a post as the detail page shows them (SP1: nudges in post order with SP2's "Also this", then "Also, you could
 * look this one up", then the pay check). Emitted into the caller's Column. Also used by the manual result card,
 * so a manual verdict and a reminder read the same. [search] = "Look it up" ([lookUpSearch]); null hides the button.
 */
@Composable
fun ReminderItems(post: ReminderPostUi, search: ((String) -> Unit)?, onWrong: ((ReminderClaimUi) -> Unit)? = null) {
    val nudges = post.nudges.size
    if (nudges >= 2) Text(pluralStringResource(R.plurals.reminder_post_count, nudges, nudges), style = MaterialTheme.typography.bodyLarge)
    var nudgesSeen = 0
    for (item in post.claims) {
        when (item.kind) {
            ReminderKind.NUDGE -> {
                NudgeBlock(item, lead = if (item.incidental && nudgesSeen > 0) stringResource(R.string.reminder_also_this) else null)
                nudgesSeen++
            }
            ReminderKind.LOOK_UP -> LookUpCard(item, lead = if (nudges > 0) stringResource(R.string.reminder_also_look_up) else null, search = search)
            ReminderKind.PAY_CHECK -> PayCheckCard(item, showTitle = post.claims.size > 1)
        }
        // "Not right" on nudges and look-up items (not on the check-before-you-pay notice: a money-safety prompt).
        if (onWrong != null && item.kind != ReminderKind.PAY_CHECK) NotRightButton { onWrong(item) }
    }
}

/** The secondary "Not right" action under an item: hides it and keeps this sentence quiet on this phone (with Undo). */
@Composable
private fun NotRightButton(onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        SecondaryButton(onClick = onClick) { Text(stringResource(R.string.feedback_not_right)) }
    }
}

/**
 * Manual result card only (case B): judged items whose sentence could not be located, shown like
 * [ReminderItems] shows them (same consequence phrase and fact line; for a look-up item the same look-up line) but without
 * the sentence block, each followed by the note "but it can't be pinned to a single sentence". "Look it up" appears only when
 * the item has search terms without a sentence ([LawReminderMapper.unlocatedItem]). [nudgesBefore] = the card already showed
 * located nudges (for the "Also, you could look this one up" lead, as in [ReminderItems]). Automatic reminders never get
 * here.
 */
@Composable
fun UnlocatedReminderItems(items: List<UnlocatedItemUi>, nudgesBefore: Boolean, search: ((String) -> Unit)?) {
    if (items.isEmpty()) return
    // One lead line before the items; a claim may span several sentences, so the lines say "this claim".
    Text(stringResource(R.string.manual_unlocated_lead), style = MaterialTheme.typography.bodyMedium)
    val nudges = nudgesBefore || items.any { it.kind == ReminderKind.NUDGE }
    for (item in items) {
        when (item.kind) {
            ReminderKind.NUDGE -> UnlocatedNudgeBlock(item)
            ReminderKind.LOOK_UP -> UnlocatedLookUpCard(item, lead = if (nudges) stringResource(R.string.reminder_also_look_up_claim) else null, search = search)
            ReminderKind.PAY_CHECK -> Unit
        }
    }
}

/** [NudgeBlock] without the "Original sentence" label, the sentence and "about this sentence only"; the fact line says "this claim". */
@Composable
private fun UnlocatedNudgeBlock(item: UnlocatedItemUi) {
    BrutalCard {
        Logo9A(22.dp)
        BrushRule(height = 6.dp)
        FactsBlock(
            consequence = item.consequence?.let { stringResource(ReminderText.consequence(it)) },
            fact = item.reason?.let { stringResource(ReminderText.factClaim(it)) },
        )
    }
}

/** [LookUpCard] without the sentence, worded for "this claim"; "Look it up" only with sentence-free search terms. */
@Composable
private fun UnlocatedLookUpCard(item: UnlocatedItemUi, lead: String?, search: ((String) -> Unit)?) {
    Section(lead) {
        Text(stringResource(R.string.look_up_not_a_nudge_claim), style = MaterialTheme.typography.bodyMedium)
        Text(lookUpLineClaim(item.lookUp, item.clue), style = MaterialTheme.typography.bodyLarge)
        if (item.lookUp == LookUpKey.T3 && item.recordBody != null && item.recordDate != null) {
            Text(stringResource(R.string.look_up_t3c, item.recordBody, item.recordDate), style = MaterialTheme.typography.bodyLarge)
        }
        item.consequence?.let { Text(stringResource(ReminderText.consequence(it)), style = MaterialTheme.typography.titleMedium) }
        val initial = item.searchTerms ?: return@Section
        if (search != null) SearchBox(item.id, initial, search)
    }
}

@Composable
private fun lookUpLineClaim(lookUp: LookUpKey?, clue: String?): String = when (lookUp) {
    LookUpKey.T1 -> stringResource(R.string.look_up_claim_t1, clue ?: "")
    LookUpKey.T2 -> stringResource(R.string.look_up_claim_t2, clue ?: "")
    LookUpKey.T3 -> stringResource(R.string.look_up_claim_t3)
    LookUpKey.T4 -> stringResource(R.string.look_up_claim_t4)
    LookUpKey.T5 -> stringResource(R.string.look_up_t5)
    LookUpKey.T6 -> stringResource(R.string.look_up_t6)
    LookUpKey.T1N, null -> stringResource(R.string.look_up_claim_t1n)
}

/**
 * "Look it up": one tap searches; the first time, the engine is picked once (then changeable in Settings). Shows the
 * engine picker while [ReminderUiState.enginePickerTerms] is set and returns the search action. Shared by the detail page and
 * the manual result card.
 */
@Composable
fun lookUpSearch(vm: ReminderViewModel, state: ReminderUiState, lookUp: LookUpLauncher): (String) -> Unit {
    val settings = state.settings
    state.enginePickerTerms?.let {
        EnginePickerDialog(
            onPick = { engine -> vm.chooseEngine(engine)?.let { terms -> lookUp.open(engine, terms, settings.ephemeralSearch) } },
            onDismiss = vm::dismissEnginePicker,
        )
    }
    val offerBaidu = booleanResource(R.bool.look_up_offers_baidu)
    return { terms ->
        val engine = usableEngine(settings.searchEngine, offerBaidu)
        if (engine == null) vm.askEngine(terms) else lookUp.open(engine, terms, settings.ephemeralSearch)
    }
}

/**
 * The snackbar: B8 "Deleted."; "Hidden…" with "Undo". Shown once, right after the action: when it times out, is
 * swiped, or its page leaves the screen while it is up (the effect is cancelled), [ReminderViewModel.messageGone] clears the
 * message, so coming back to the history or detail page does not show it again.
 */
@Composable
internal fun ReminderSnackbar(vm: ReminderViewModel, message: ReminderMessage?, seq: Long, host: SnackbarHostState) {
    val deleted = stringResource(R.string.reminder_deleted)
    val markedWrong = stringResource(R.string.feedback_marked_wrong)
    val undo = stringResource(R.string.reminder_undo)
    LaunchedEffect(message, seq) {
        if (message == null) return@LaunchedEffect
        try {
            when (message) {
                ReminderMessage.Deleted -> host.showSnackbar(deleted, duration = SnackbarDuration.Short)
                ReminderMessage.MarkedWrong -> {
                    val result = host.showSnackbar(markedWrong, actionLabel = undo, duration = SnackbarDuration.Long)
                    if (result == SnackbarResult.ActionPerformed) vm.undoWrong()
                }
            }
        } finally {
            vm.messageGone(seq)
        }
    }
}

private fun headerFor(post: ReminderPostUi): Int = when {
    post.nudges.isNotEmpty() -> R.string.reminder_detail_title
    post.claims.all { it.kind == ReminderKind.LOOK_UP } -> R.string.look_up_title
    // The page head is short; S1 stays as the card heading in a mixed post.
    post.claims.all { it.kind == ReminderKind.PAY_CHECK } -> R.string.pay_check_short
    else -> R.string.to_check_title
}

/** D2 / D2a: "在 {App} 里读到 · 今天 21:05". */
@Composable
internal fun seenLine(post: ReminderPostUi): String = stringResource(R.string.reminder_seen_in, post.appLabel ?: post.appPackage ?: "", timeText(post.seenAtMs))

@Composable
internal fun timeText(atMs: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return ReminderText.time(
        atMs, System.currentTimeMillis(), ZoneId.systemDefault(), locale,
        stringResource(R.string.reminder_time_today), stringResource(R.string.reminder_time_pattern), stringResource(R.string.reminder_clock_pattern),
    )
}

/**
 * The kept sentence with its highlight (the whole sentence by default); numbers shown as "〔号码已隐去〕".
 * The highlight is one hand-drawn red marker stroke under the words, drawn line by line ([MarkerText]).
 */
@Composable
internal fun HighlightedSentence(item: ReminderClaimUi, showLabel: Boolean = true) {
    val hidden = stringResource(R.string.reminder_number_hidden)
    val marked: Triple<AnnotatedString, Int, Int> = remember(item.sentence, item.highlight, hidden) {
        val h = item.highlight
        if (h != null && !HIDDEN_VALUE_TOKEN.containsMatchIn(item.sentence)) {
            Triple(AnnotatedString(item.sentence), h.start, h.end)
        } else {
            val shown = displaySentence(item.sentence, hidden)
            Triple(AnnotatedString(shown), 0, shown.length)
        }
    }
    var expanded by remember(item.id) { mutableStateOf(false) }
    val long = item.sentence.length > LONG_SENTENCE
    if (showLabel) Kicker(stringResource(R.string.reminder_original_label))
    MarkerText(
        marked.first,
        markStart = marked.second,
        markEnd = marked.third,
        style = androidx.compose.ui.text.TextStyle(fontSize = 19.sp, lineHeight = 33.sp, fontWeight = FontWeight.Medium),
        maxLines = if (long && !expanded) 4 else Int.MAX_VALUE,
    )
    if (long) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = MinTouch)) {
            Text(stringResource(if (expanded) R.string.reminder_collapse else R.string.reminder_expand))
        }
    }
}

@Composable
private fun NudgeBlock(item: ReminderClaimUi, lead: String?) {
    // Order: sentence → D4 (+ SP3 / SP4) → facts block (consequence, one plain fact line). No question, no advice.
    // This is the reminder card, the one card with the brutalist mark; its header has the brush stroke.
    if (lead != null) Text(lead, style = MaterialTheme.typography.titleMedium)
    BrutalCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Logo9A(22.dp)
            Kicker(stringResource(R.string.reminder_original_label))
        }
        BrushRule(height = 6.dp)
        HighlightedSentence(item, showLabel = false)
        Text(stringResource(R.string.reminder_only_this), style = MaterialTheme.typography.bodySmall, color = LocalUnbubbleColors.current.text3)
        if (item.authorOwnSide) Text(stringResource(R.string.reminder_own_side), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        if (item.compilationItem) Text(stringResource(R.string.reminder_compilation_item), style = MaterialTheme.typography.bodyMedium)
        FactsBlock(
            consequence = item.consequence?.let { stringResource(ReminderText.consequence(it)) },
            fact = item.reason?.let { stringResource(ReminderText.fact(it)) },
        )
    }
}

@Composable
private fun lookUpLine(item: ReminderClaimUi): String = lookUpLine(item.lookUp, item.clue)

@Composable
private fun lookUpLine(lookUp: LookUpKey?, clue: String?): String = when (lookUp) {
    LookUpKey.T1 -> stringResource(R.string.look_up_t1, clue ?: "")
    LookUpKey.T2 -> stringResource(R.string.look_up_t2, clue ?: "")
    LookUpKey.T3 -> stringResource(R.string.look_up_t3)
    LookUpKey.T4 -> stringResource(R.string.look_up_t4)
    LookUpKey.T5 -> stringResource(R.string.look_up_t5)
    LookUpKey.T6 -> stringResource(R.string.look_up_t6)
    LookUpKey.T1N, null -> stringResource(R.string.look_up_t1n)
}

@Composable
private fun LookUpCard(item: ReminderClaimUi, lead: String?, search: ((String) -> Unit)?) {
    Section(lead) {
        Text(stringResource(R.string.look_up_not_a_nudge), style = MaterialTheme.typography.bodyMedium)
        HighlightedSentence(item)
        Text(lookUpLine(item), style = MaterialTheme.typography.bodyLarge)
        if (item.lookUp == LookUpKey.T3 && item.recordBody != null && item.recordDate != null) {
            Text(stringResource(R.string.look_up_t3c, item.recordBody, item.recordDate), style = MaterialTheme.typography.bodyLarge)
        }
        item.consequence?.let { Text(stringResource(ReminderText.consequence(it)), style = MaterialTheme.typography.titleMedium) }
        val initial = item.searchTerms ?: return@Section
        if (search != null) SearchBox(item.id, initial, search)
    }
}

/**
 * No confirm step; the search terms sit right above the button and can be edited (T7: "Search terms: {terms} (you
 * can edit them first)", split around {terms} so the terms themselves are the editable field). B1 opens the search; T8 below.
 */
@Composable
private fun SearchBox(itemId: String, initial: String, search: (String) -> Unit) {
    var terms by remember(itemId) { mutableStateOf(initial) }
    val template = stringResource(R.string.look_up_terms, SPLIT)
    val before = template.substringBefore(SPLIT)
    val after = template.substringAfter(SPLIT, "")
    OutlinedTextField(
        value = terms,
        onValueChange = { terms = it.take(MAX_TERMS_CHARS) },
        singleLine = true,
        // The keyboard opens only on the user's tap: after a language switch the recreated Activity can give default focus
        // to its first focusable item while the window is not in touch mode, and the keyboard would cover the reminder.
        // Focus alone does not open it; a tap (or a second TalkBack double-tap) does.
        keyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
        prefix = { Text(before) },
        supportingText = { Text(after.trim()) },
        modifier = Modifier.fillMaxWidth(),
    )
    PrimaryButton(onClick = { terms.trim().takeIf { it.isNotEmpty() }?.let(search) }, enabled = terms.isNotBlank(), modifier = FullWidth) {
        Text(stringResource(R.string.look_up_button))
    }
    NoteText(stringResource(R.string.look_up_note))
}

private const val SPLIT = "\u0000"
private const val MAX_TERMS_CHARS = 120

/** No consequence, no "scam", no search button; numbers hidden. */
@Composable
private fun PayCheckCard(item: ReminderClaimUi, showTitle: Boolean) {
    Section(if (showTitle) stringResource(R.string.pay_check_title) else null) {
        HighlightedSentence(item)
        Text(
            when (item.payCheck) {
                PayCheckKey.S2 -> stringResource(R.string.pay_check_s2, item.payName ?: "")
                else -> stringResource(R.string.pay_check_s4)
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(stringResource(R.string.pay_check_s3), style = MaterialTheme.typography.bodyMedium)
    }
}

/** The engine is picked once, by a tap on its row (nothing pre-selected); Settings can change it later. */
@Composable
private fun EnginePickerDialog(onPick: (SearchEngine) -> Unit, onDismiss: () -> Unit) {
    val engines = offeredEngines(booleanResource(R.bool.look_up_offers_baidu))
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.look_up_engine_picker_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.look_up_engine_picker_body), style = MaterialTheme.typography.bodyMedium)
                for (engine in engines) {
                    TextButton(onClick = { onPick(engine) }, modifier = FullWidth) { Text(stringResource(engineName(engine))) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MinTouch)) { Text(stringResource(R.string.action_cancel)) } },
    )
}

internal fun engineName(engine: SearchEngine): Int = when (engine) {
    SearchEngine.GOOGLE -> R.string.look_up_engine_google
    SearchEngine.BING -> R.string.look_up_engine_bing
    SearchEngine.BAIDU -> R.string.look_up_engine_baidu
    SearchEngine.DUCKDUCKGO -> R.string.look_up_engine_duckduckgo
}

package com.cognitivefirewall.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.TextButton
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.apps.AppPickerScreen
import com.cognitivefirewall.android.ui.apps.AppPickerViewModel
import com.cognitivefirewall.android.ui.apps.PickerContext
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.spokenAs
import com.cognitivefirewall.android.ui.digest.DigestScreen
import com.cognitivefirewall.android.ui.digest.DigestViewModel
import com.cognitivefirewall.android.ui.history.HistoryScreen
import com.cognitivefirewall.android.ui.history.HistoryViewModel
import com.cognitivefirewall.android.ui.home.CompanionStatus
import com.cognitivefirewall.android.ui.home.HomeActions
import com.cognitivefirewall.android.ui.home.HomeScreen
import com.cognitivefirewall.android.ui.home.HomeViewModel
import com.cognitivefirewall.android.ui.home.companionLabel
import com.cognitivefirewall.android.ui.manual.ManualAnalysisScreen
import com.cognitivefirewall.android.ui.manual.ManualAnalysisViewModel
import com.cognitivefirewall.android.ui.model.PlatformStatus
import com.cognitivefirewall.android.ui.onboarding.OnboardingFlow
import com.cognitivefirewall.android.ui.onboarding.OnboardingViewModel
import com.cognitivefirewall.android.ui.settings.GuideActions
import com.cognitivefirewall.android.ui.settings.SettingsScreen
import com.cognitivefirewall.android.ui.settings.TopicsPage
import com.cognitivefirewall.android.ui.settings.SettingsViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppTab { HOME, ANALYZE, HISTORY, SETTINGS }

/**
 * Full-screen pages opened on top of the tabs (Back returns to the page below, then to the tab). REMINDER is the reminder
 * detail page of [NavViewModel.reminderPostId]; TODAY is today's digest; GUIDE is the plain-language
 * guide "How Unbubble decides".
 */
enum class AppPage { DIGEST, APPS, TOPICS, REMINDER, TODAY, GUIDE }

/**
 * Where a tab was when a page covered it: [subTab] = the selected sub-tab (History: 0 = nudges, 1 = to check); [index] /
 * [offset] = the first visible list item and its pixel offset (a plain scrolling tab such as Home keeps its scroll pixels in
 * [offset]). Numbers only, never content.
 */
data class TabPlace(val subTab: Int = 0, val index: Int = 0, val offset: Int = 0)

/**
 * Selected tab and open pages, surviving configuration changes. Holds no content (a post id is an opaque id; a scroll position
 * is a number of pixels). Memory only: nothing here goes into saved state.
 */
class NavViewModel : ViewModel() {
    private val _tab = MutableStateFlow(AppTab.HOME)
    val tab: StateFlow<AppTab> = _tab.asStateFlow()

    /** One open page; [id] is new for every opening (reopening the same post is a new entry that starts at the top). */
    private data class Entry(val page: AppPage, val postId: String?, val id: Long)

    private val stack = ArrayList<Entry>()
    private var nextId = 1L
    private val _page = MutableStateFlow<AppPage?>(null)
    val page: StateFlow<AppPage?> = _page.asStateFlow()

    private val _reminderPostId = MutableStateFlow<String?>(null)

    /** The post the REMINDER page shows. */
    val reminderPostId: StateFlow<String?> = _reminderPostId.asStateFlow()

    private val _pageEntry = MutableStateFlow<Long?>(null)

    /** The id of the open page's stack entry (null = a tab is shown): the key of [scrollOf] / [keepScroll]. */
    val pageEntry: StateFlow<Long?> = _pageEntry.asStateFlow()

    /** Scroll positions of pages under the top one, by entry id; dropped when their entry is closed. */
    private val scrolls = HashMap<Long, Int>()

    /** Where each tab was when a page was opened on top of it (memory only); dropped by [select]. */
    private val places = HashMap<AppTab, TabPlace>()

    /**
     * Shows [tab] with no page on top (the bottom bar, Back to Home, a notification, "Nudge history"). Every kept page and tab
     * position is dropped: a tab chosen this way starts at the top with its first sub-tab, even the tab that was shown.
     */
    fun select(tab: AppTab) {
        stack.clear()
        scrolls.clear()
        places.clear()
        publish()
        _tab.value = tab
    }

    fun open(page: AppPage) {
        stack.add(Entry(page, null, nextId++))
        publish()
    }

    /** Opens the reminder detail page of [postId] on top of whatever is open. */
    fun openReminder(postId: String) {
        stack.add(Entry(AppPage.REMINDER, postId, nextId++))
        publish()
    }

    fun closePage() {
        if (stack.isNotEmpty()) scrolls.remove(stack.removeAt(stack.size - 1).id)
        publish()
    }

    /**
     * Where the page of [entry] was scrolled when a page was opened on top of it (0 = the top). Needed because a covered page
     * leaves the composition and its scroll state goes with it (e.g. reminder detail -> "How it decides" -> Back).
     */
    fun scrollOf(entry: Long): Int = scrolls[entry] ?: 0

    /** Keeps [entry]'s scroll position while a page is on top of it; ignored once the entry is closed. */
    fun keepScroll(entry: Long, position: Int) {
        if (stack.any { it.id == entry }) scrolls[entry] = position
    }

    /**
     * Where [tab] was when it last left the screen under a page (a fresh [TabPlace] = the top, first sub-tab). Needed because
     * a tab leaves the composition while a page is open on top of it, and its list state and sub-tab go with it.
     */
    fun placeOf(tab: AppTab): TabPlace = places[tab] ?: TabPlace()

    /**
     * Keeps [tab]'s place when it leaves the screen (CfApp calls this from the tab's dispose). Kept only while [tab] is still
     * the selected tab: a page opened on top of it, or the Activity being recreated (rotation, dark mode). When the user left
     * the tab with [select], the tab is already another one and the late dispose is ignored.
     */
    fun keepPlace(tab: AppTab, place: TabPlace) {
        if (_tab.value == tab) places[tab] = place
    }

    private fun publish() {
        val top = stack.lastOrNull()
        _page.value = top?.page
        _reminderPostId.value = top?.postId
        _pageEntry.value = top?.id
    }
}

class AppViewModels(
    val nav: NavViewModel,
    val onboarding: OnboardingViewModel,
    val home: HomeViewModel,
    val settings: SettingsViewModel,
    val manual: ManualAnalysisViewModel,
    val history: HistoryViewModel,
    val picker: AppPickerViewModel,
    val digest: DigestViewModel,
    val reminder: com.cognitivefirewall.android.ui.reminder.ReminderViewModel,
)

/**
 * Root: onboarding until setup is done, then four tabs. While a session is live, a slim, calm strip on the other tabs
 * keeps Stop one tap away (Home has the full status card); there is no status-bar element.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CfApp(
    vms: AppViewModels,
    platform: StateFlow<PlatformStatus>,
    home: HomeActions,
    guide: GuideActions,
    onChooseImage: () -> Unit,
    lookUp: com.cognitivefirewall.android.ui.reminder.LookUpLauncher = com.cognitivefirewall.android.ui.reminder.LookUpLauncher { _, _, _ -> },
    /** Whether the user's browser supports ephemeral Custom Tabs (read by the Activity on resume). */
    ephemeralSupported: StateFlow<Boolean> = MutableStateFlow(false),
    /** Posts the first-run test nudge; false when nothing was posted. */
    onSendSample: () -> Boolean = { false },
    /** CH1 turned off in system settings (read by the Activity on resume): Home says so and links to it. */
    nudgeChannelOff: StateFlow<Boolean> = MutableStateFlow(false),
) {
    val onboarding by vms.onboarding.state.collectAsStateWithLifecycle()
    val homeState by vms.home.state.collectAsStateWithLifecycle()
    val settingsState by vms.settings.state.collectAsStateWithLifecycle()
    val manualState by vms.manual.state.collectAsStateWithLifecycle()
    val historyRows by vms.history.rows.collectAsStateWithLifecycle()
    val pickerState by vms.picker.state.collectAsStateWithLifecycle()
    val digestState by vms.digest.state.collectAsStateWithLifecycle()
    val platformState by platform.collectAsStateWithLifecycle()
    val tab by vms.nav.tab.collectAsStateWithLifecycle()
    val page by vms.nav.page.collectAsStateWithLifecycle()
    val reminderState by vms.reminder.state.collectAsStateWithLifecycle()
    val reminderPostId by vms.nav.reminderPostId.collectAsStateWithLifecycle()
    val pageEntry by vms.nav.pageEntry.collectAsStateWithLifecycle()
    val ephemeral by ephemeralSupported.collectAsStateWithLifecycle()
    val channelOff by nudgeChannelOff.collectAsStateWithLifecycle()

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            if (!homeState.booted) {
                Box(Modifier.fillMaxSize().padding(16.dp)) { Text(stringResource(R.string.loading)) }
                return@Column
            }
            if (onboarding.visible) {
                Box(Modifier.weight(1f)) {
                    OnboardingFlow(
                        vm = vms.onboarding,
                        state = onboarding,
                        picker = vms.picker,
                        pickerState = pickerState,
                        guide = guide,
                        reminderSettings = reminderState.settings,
                        onReminderSettings = vms.reminder::updateSettings,
                        onSendSample = onSendSample,
                    )
                }
                return@Column
            }
            when (page) {
                AppPage.DIGEST -> {
                    Box(Modifier.weight(1f)) { DigestScreen(vms.digest, digestState, onBack = vms.nav::closePage) }
                    return@Column
                }
                AppPage.APPS -> {
                    BackHandler { vms.nav.closePage() }
                    Box(Modifier.weight(1f)) {
                        AppPickerScreen(
                            vm = vms.picker,
                            state = pickerState,
                            context = PickerContext.SETTINGS,
                            onConfirmed = vms.nav::closePage,
                            onBack = vms.nav::closePage,
                            scopeNote = if (settingsState.selectiveApps) null else stringResource(R.string.picker_all_apps_note),
                        )
                    }
                    return@Column
                }
                // Home "Choose topics": the Settings topic editor, full screen.
                AppPage.TOPICS -> {
                    Box(Modifier.weight(1f)) { TopicsPage(vms.settings, settingsState, onBack = vms.nav::closePage) }
                    return@Column
                }
                AppPage.REMINDER -> {
                    // The detail page keeps its scroll position under a page opened on top of it ("How it decides" -> Back).
                    val entry = pageEntry
                    val scroll = remember(entry) { ScrollState(entry?.let(vms.nav::scrollOf) ?: 0) }
                    DisposableEffect(entry) { onDispose { if (entry != null) vms.nav.keepScroll(entry, scroll.value) } }
                    Box(Modifier.weight(1f)) {
                        com.cognitivefirewall.android.ui.reminder.ReminderDetailScreen(
                            vm = vms.reminder,
                            state = reminderState,
                            postId = reminderPostId,
                            onBack = vms.nav::closePage,
                            onOpenSettings = { vms.nav.select(AppTab.SETTINGS) },
                            lookUp = lookUp,
                            onHowItDecides = { vms.nav.open(AppPage.GUIDE) },
                            scroll = scroll,
                        )
                    }
                    return@Column
                }
                AppPage.TODAY -> {
                    Box(Modifier.weight(1f)) {
                        com.cognitivefirewall.android.ui.reminder.TodayDigestScreen(vms.reminder, reminderState, onOpen = vms.nav::openReminder, onBack = vms.nav::closePage)
                    }
                    return@Column
                }
                AppPage.GUIDE -> {
                    Box(Modifier.weight(1f)) { com.cognitivefirewall.android.ui.guide.GuideScreen(onBack = vms.nav::closePage) }
                    return@Column
                }
                null -> Unit
            }
            if (homeState.canStop && tab != AppTab.HOME) LiveStrip(homeState.companion, onStop = home.onStop)
            if (tab != AppTab.HOME) BackHandler { vms.nav.select(AppTab.HOME) }
            Box(Modifier.weight(1f)) {
                when (tab) {
                    AppTab.HOME -> Column {
                        if (channelOff) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                com.cognitivefirewall.android.ui.components.NoticeCard(stringResource(R.string.home_nudges_off))
                                com.cognitivefirewall.android.ui.components.SecondaryButton(onClick = guide.openNudgeChannelSettings, modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch)) {
                                    Text(stringResource(R.string.home_nudges_off_open))
                                }
                            }
                        }
                        // Home keeps its scroll position under a reminder opened from "Latest nudges" (memory only).
                        val homeScroll = remember { ScrollState(vms.nav.placeOf(AppTab.HOME).offset) }
                        DisposableEffect(Unit) { onDispose { vms.nav.keepPlace(AppTab.HOME, TabPlace(offset = homeScroll.value)) } }
                        HomeScreen(
                            homeState,
                            home,
                            onOpenReminder = vms.nav::openReminder,
                            onOpenHistory = { vms.nav.select(AppTab.HISTORY) },
                            scroll = homeScroll,
                        )
                    }
                    // The manual verdict's needs-trace items get the same "Look it up" as a reminder.
                    AppTab.ANALYZE -> ManualAnalysisScreen(
                        vms.manual, manualState, onChooseImage,
                        search = com.cognitivefirewall.android.ui.reminder.lookUpSearch(vms.reminder, reminderState, lookUp),
                        onHowItDecides = { vms.nav.open(AppPage.GUIDE) },
                    )
                    // The reminder record (score-based history rows are still kept by the core and cleared by
                    // "Delete local history" / "Delete all local data").
                    // The list position and the sub-tab come back after a page opened from here -> Back.
                    AppTab.HISTORY -> com.cognitivefirewall.android.ui.reminder.ReminderHistoryScreen(
                        vms.reminder,
                        reminderState,
                        onOpen = vms.nav::openReminder,
                        onOpenToday = { vms.nav.open(AppPage.TODAY) },
                        place = remember { vms.nav.placeOf(AppTab.HISTORY) },
                        onKeepPlace = { vms.nav.keepPlace(AppTab.HISTORY, it) },
                    )
                    AppTab.SETTINGS -> SettingsScreen(
                        vms.settings,
                        settingsState,
                        platformState,
                        homeState.experimental,
                        guide,
                        onChooseApps = { vms.nav.open(AppPage.APPS) },
                        reminderSettings = reminderState.settings,
                        onReminderSettings = vms.reminder::updateSettings,
                        wrongMarks = reminderState.wrongMarks,
                        lookUpSettings = {
                            com.cognitivefirewall.android.ui.reminder.LookUpSettingsSection(reminderState.settings, ephemeral, vms.reminder::updateSettings)
                        },
                    )
                }
            }
            // The tab bar is hidden while the keyboard is visible, so it does not cover the button under a text field.
            if (!WindowInsets.isImeVisible) {
                HorizontalDivider()
                TabBar(tab, vms.nav::select)
            }
        }
    }
}

/** A quiet status strip with Stop (neutral colors; screen recording mode keeps the stronger error color). */
@Composable
private fun LiveStrip(companion: CompanionStatus, onStop: () -> Unit) {
    val recording = companion == CompanionStatus.RECORDING_MODE
    val container = if (recording) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (recording) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(color = container) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.strip_status, stringResource(companionLabel(companion))),
                modifier = Modifier.weight(1f),
                color = content,
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(
                onClick = onStop,
                modifier = Modifier
                    .heightIn(min = MinTouch)
                    .spokenAs(stringResource(R.string.cd_stop_session)),
            ) { Text(stringResource(R.string.action_stop)) }
        }
    }
}

/** Text-only tab bar: grows with font scale (no fixed-height navigation bar), each tab ≥ 48dp. */
@Composable
private fun TabBar(selected: AppTab, onSelect: (AppTab) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectableGroup(),
    ) {
        AppTab.entries.forEach { t ->
            val isSelected = t == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(t) })
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                // One line: at large font scales a label shrinks (down to 10 sp before scaling) instead of breaking inside a word
                // ("历史记 / 录", "Setting / s").
                val label = MaterialTheme.typography.labelLarge
                BasicText(
                    stringResource(
                        when (t) {
                            AppTab.HOME -> R.string.nav_home
                            AppTab.ANALYZE -> R.string.nav_analyze
                            AppTab.HISTORY -> R.string.nav_history
                            AppTab.SETTINGS -> R.string.nav_settings
                        },
                    ),
                    style = label.copy(
                        textAlign = TextAlign.Center,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = label.fontSize),
                )
            }
        }
    }
}

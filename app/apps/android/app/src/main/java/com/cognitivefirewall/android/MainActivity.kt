package com.cognitivefirewall.android

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.cognitivefirewall.android.app.AppGraph
import com.cognitivefirewall.android.app.ConsentUi
import com.cognitivefirewall.android.platform.accessibility.AccessibilityStatusReader
import com.cognitivefirewall.android.platform.capture.IntentProjectionGrant
import com.cognitivefirewall.android.platform.manual.UriImageRef
import com.cognitivefirewall.android.platform.notifications.NotificationPermission
import com.cognitivefirewall.android.ui.AppPage
import com.cognitivefirewall.android.ui.AppTab
import com.cognitivefirewall.android.ui.apps.AppPickerViewModel
import com.cognitivefirewall.android.ui.digest.DigestViewModel
import com.cognitivefirewall.android.ui.setup.deviceBrandOf
import com.cognitivefirewall.android.ui.AppViewModels
import com.cognitivefirewall.android.ui.CfApp
import com.cognitivefirewall.android.ui.CfViewModels
import com.cognitivefirewall.android.ui.NavViewModel
import com.cognitivefirewall.android.ui.history.HistoryViewModel
import com.cognitivefirewall.android.ui.home.HomeActions
import com.cognitivefirewall.android.ui.home.HomeViewModel
import com.cognitivefirewall.android.ui.manual.ManualAnalysisViewModel
import com.cognitivefirewall.android.ui.onboarding.OnboardingViewModel
import com.cognitivefirewall.android.ui.settings.GuideActions
import com.cognitivefirewall.android.ui.settings.SettingsViewModel
import com.cognitivefirewall.android.ui.theme.CfTheme
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The only place OS consent UI is ever launched from (REQUEST_OS_CONSENT): this
 * visible Activity, inside the click handler of the user's tap (Start, or Continue on the prominent
 * disclosure that precedes the system dialog). A notification CTA only opens this screen; the user
 * then taps Start. The ActivityResult callback hands the one-time grant straight to the controller,
 * which starts the capture service for the pending request or drops a stale result.
 */
class MainActivity : ComponentActivity() {
    private val graph: AppGraph get() = (application as CfApplication).graph

    /** True only while a user-tap handler runs: consent may be launched only then. */
    private var inUserTap = false

    private val provider: ViewModelProvider by lazy { ViewModelProvider(this, CfViewModels.factory(graph)) }
    private val nav: NavViewModel by lazy { provider[NavViewModel::class.java] }
    private val onboardingVm: OnboardingViewModel by lazy { provider[OnboardingViewModel::class.java] }
    private val homeVm: HomeViewModel by lazy { provider[HomeViewModel::class.java] }
    private val settingsVm: SettingsViewModel by lazy { provider[SettingsViewModel::class.java] }
    private val manualVm: ManualAnalysisViewModel by lazy { provider[ManualAnalysisViewModel::class.java] }
    private val historyVm: HistoryViewModel by lazy { provider[HistoryViewModel::class.java] }
    private val pickerVm: AppPickerViewModel by lazy { provider[AppPickerViewModel::class.java] }
    private val digestVm: DigestViewModel by lazy { provider[DigestViewModel::class.java] }
    private val lookUpOpener by lazy { com.cognitivefirewall.android.platform.search.LookUpOpener(this) }
    private val ephemeralSupported = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val nudgeChannelOff = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val reminderVm: com.cognitivefirewall.android.ui.reminder.ReminderViewModel by lazy {
        provider[com.cognitivefirewall.android.ui.reminder.ReminderViewModel::class.java]
    }

    private val projectionConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val grant = if (result.resultCode == RESULT_OK && data != null) IntentProjectionGrant(result.resultCode, data) else null
        graph.controller.onMediaProjectionConsentResult(grant != null, grant)
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshPlatformState() }

    /** System photo picker: no storage permission; the app receives only the one image the user picks. */
    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) manualVm.onImageChosen(UriImageRef(uri), shared = false)
    }

    private val consentUi = object : ConsentUi {
        override fun launchMediaProjectionConsent(): Boolean {
            if (!inUserTap) return false
            val mpm = getSystemService(MediaProjectionManager::class.java) ?: return false
            return try {
                projectionConsent.launch(mpm.createScreenCaptureIntent())
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }

        override fun openAccessibilitySettings(): Boolean {
            if (!inUserTap) return false
            return tryStart(AccessibilityStatusReader.accessibilitySettingsIntent())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        val vms = AppViewModels(nav, onboardingVm, homeVm, settingsVm, manualVm, historyVm, pickerVm, digestVm, reminderVm)
        val homeActions = HomeActions(
            onStartTap = { userTap { homeVm.onStartTapped() } },
            onPreConsentContinue = { userTap { homeVm.onPreConsentContinue() } },
            onPreConsentCancel = homeVm::onPreConsentCancel,
            onPause = homeVm::onPauseTapped,
            onResume = homeVm::onResumeTapped,
            onStop = homeVm::onStopTapped,
            onUsePrivateInstead = homeVm::onUsePrivateModeInstead,
            onDismissOutcome = homeVm::dismissStartOutcome,
            onRequestNotifications = ::requestNotificationPermission,
            onOpenAnalyze = { nav.select(AppTab.ANALYZE) },
            // The digest is the daily list only (no weekly counts page).
            onOpenDigest = { nav.open(AppPage.TODAY) },
            onChooseApps = { nav.open(AppPage.APPS) },
            onChooseTopics = { nav.open(AppPage.TOPICS) },
            onReviewDisclosure = ::openDisclosureReview,
        )
        val guideActions = GuideActions(
            requestNotificationPermission = ::requestNotificationPermission,
            openNotificationSettings = {
                tryStart(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            },
            // Opened from the guide's own button, after its prominent disclosure (not a consent flow).
            openAccessibilitySettings = { tryStart(AccessibilityStatusReader.accessibilitySettingsIntent()) },
            openAppInfo = { tryStart(AccessibilityStatusReader.appDetailsIntent(this)) },
            // The system battery-optimization list (no permission is requested to open it).
            openBatterySettings = {
                if (!tryStart(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) tryStart(AccessibilityStatusReader.appDetailsIntent(this))
            },
            // The nudge channel's own settings (banners), and "Pause app activity if unused".
            openNudgeChannelSettings = {
                val channel = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, com.cognitivefirewall.android.platform.notifications.NudgeChannels.POP_UP)
                if (!tryStart(channel)) tryStart(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            },
            openUnusedAppSettings = {
                val unused = androidx.core.content.IntentCompat.createManageUnusedAppRestrictionsIntent(this, packageName)
                if (!tryStart(unused)) tryStart(AccessibilityStatusReader.appDetailsIntent(this))
            },
        )
        // "Look it up": a Custom Tab drawn by the user's own browser, opened only from the user's tap on the button.
        val lookUp = com.cognitivefirewall.android.ui.reminder.LookUpLauncher { engine, terms, ephemeral -> lookUpOpener.open(this, engine, terms, ephemeral) }
        setContent {
            CfTheme {
                CfApp(
                    vms, graph.platformStatus, homeActions, guideActions, onChooseImage = ::chooseImage, lookUp = lookUp,
                    ephemeralSupported = ephemeralSupported, onSendSample = graph.reminderNotifier::notifySample,
                    nudgeChannelOff = nudgeChannelOff,
                )
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.accessibilityState.connected.collect { connected ->
                    graph.platformStatus.update { it.copy(accessibilityConnected = connected) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        graph.controller.attachConsentUi(consentUi)
        refreshPlatformState()
        settingsVm.refreshUsage()
        // The ephemeral option shows only where the browser supports it (a package-manager query, nothing started).
        ephemeralSupported.value = lookUpOpener.ephemeralSupported()
        nudgeChannelOff.value = graph.reminderNotifier.nudgeChannelBlocked()
        // App labels for Home ("Reads: ...") and the picker; ids and names only, off the main thread.
        graph.installedApps.refresh()
    }

    override fun onPause() {
        graph.controller.detachConsentUi(consentUi)
        super.onPause()
    }

    /** Notification extras only ever change what is SHOWN; they never start anything. */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val token = intent.getStringExtra(EXTRA_CONFIRM_TOKEN)
        graph.confirmTokens.consume(token, System.currentTimeMillis())?.let { appId ->
            nav.select(AppTab.SETTINGS)
            settingsVm.requestSensitiveConfirm(appId)
        }
        when (intent.getStringExtra(EXTRA_OPEN_REASON)) {
            OPEN_START_PROTECTION -> {
                nav.select(AppTab.HOME)
                homeVm.markOpenedFromStartCta()
            }
            // Quick Settings tile: show the screen-recording disclosure. The user's "Agree and Continue"
            // tap there (inside userTap) is what opens the system dialog; opening the app starts nothing.
            OPEN_START_RECORDING -> {
                nav.select(AppTab.HOME)
                homeVm.openRecordingStartFromTile()
            }
            // The re-consent notification (SHOW_RECONSENT_PROMPT): show the current disclosure; agreeing starts nothing.
            OPEN_REVIEW_DISCLOSURE -> openDisclosureReview()
            // A reminder notification: show that post's detail page (only what is SHOWN changes).
            OPEN_REMINDER -> intent.getStringExtra(EXTRA_REMINDER_POST)?.takeIf { REMINDER_POST_ID.matches(it) }?.let(nav::openReminder)
            // The daily digest notification (DG3): today's digest page.
            OPEN_TODAY -> nav.open(AppPage.TODAY)
            // "N earlier nudges": the record keeps every entry.
            OPEN_RECORD -> nav.select(AppTab.HISTORY)
        }
        // A tap on a FULL scam alert reports its serial (with the process's nonce), so a locked re-render
        // that raced the tap is never restored. Changes only what the notifications show.
        if (intent.hasExtra(EXTRA_ALERT_OPENED_SERIAL)) {
            graph.notifications.onAlertOpened(intent.getLongExtra(EXTRA_ALERT_OPENED_SERIAL, 0L), intent.getStringExtra(EXTRA_ALERT_OPENED_NONCE))
        }
        intent.removeExtra(EXTRA_CONFIRM_TOKEN)
        intent.removeExtra(EXTRA_OPEN_REASON)
        intent.removeExtra(EXTRA_REMINDER_POST)
        intent.removeExtra(EXTRA_ALERT_OPENED_SERIAL)
        intent.removeExtra(EXTRA_ALERT_OPENED_NONCE)
    }

    /** Settings shows the current Global Protection disclosure when the accepted one is outdated (re-consent). */
    private fun openDisclosureReview() {
        nav.select(AppTab.SETTINGS)
        settingsVm.requestReviewDisclosure()
    }

    private fun refreshPlatformState() {
        val status = AccessibilityStatusReader.read(this, graph.accessibilityState.isServiceConnected())
        graph.platformStatus.update {
            it.copy(
                notificationsGranted = NotificationPermission.isGranted(this),
                accessibilityEnabledInSettings = status.enabledInSettings,
                accessibilityConnected = status.connected,
                showRestrictedSettingsHelp = status.showRestrictedSettingsHelp,
                sdkInt = Build.VERSION.SDK_INT,
                brand = deviceBrandOf(Build.MANUFACTURER, Build.BRAND),
                model = graph.readingModelStatus().let { m ->
                    when {
                        !m.ready -> com.cognitivefirewall.android.ui.model.ModelState.NOT_READY
                        m.layers >= 2 -> com.cognitivefirewall.android.ui.model.ModelState.TWO_LAYERS
                        else -> com.cognitivefirewall.android.ui.model.ModelState.LAYER1_ONLY
                    }
                },
            )
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            refreshPlatformState()
        }
    }

    private fun chooseImage() {
        try {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            // No picker on this device: the paste box and the Share sheet remain available.
        }
    }

    private fun tryStart(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    private fun userTap(block: () -> Unit) {
        inUserTap = true
        try {
            block()
        } finally {
            inUserTap = false
        }
    }

    companion object {
        const val EXTRA_OPEN_REASON = "com.cognitivefirewall.android.extra.OPEN_REASON"
        const val OPEN_START_PROTECTION = "start_protection"
        const val OPEN_START_RECORDING = "start_recording"
        const val OPEN_REVIEW_DISCLOSURE = "review_disclosure"
        const val OPEN_REMINDER = "reminder"
        const val OPEN_TODAY = "today_digest"
        const val OPEN_RECORD = "reminder_record"

        /** Just opens the app (the first-run test nudge). */
        const val OPEN_APP = "open_app"
        const val EXTRA_REMINDER_POST = "com.cognitivefirewall.android.extra.REMINDER_POST"
        private val REMINDER_POST_ID = Regex("[A-Za-z0-9_-]{1,64}")
        const val EXTRA_CONFIRM_TOKEN = "com.cognitivefirewall.android.extra.CONFIRM_TOKEN"

        /** A scam alert's content intent: its serial and the reporting process's nonce. */
        const val EXTRA_ALERT_OPENED_SERIAL = "com.cognitivefirewall.android.extra.ALERT_OPENED_SERIAL"
        const val EXTRA_ALERT_OPENED_NONCE = "com.cognitivefirewall.android.extra.ALERT_OPENED_NONCE"
    }
}

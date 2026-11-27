package com.cognitivefirewall.android.ui

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.cognitivefirewall.android.app.AppGraph
import com.cognitivefirewall.android.ui.apps.AppPickerViewModel
import com.cognitivefirewall.android.ui.digest.DigestViewModel
import com.cognitivefirewall.android.ui.model.DigestPort
import java.time.temporal.WeekFields
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.ui.history.HistoryViewModel
import com.cognitivefirewall.android.ui.home.HomeViewModel
import com.cognitivefirewall.android.ui.manual.ManualAnalysisViewModel
import com.cognitivefirewall.android.ui.onboarding.OnboardingViewModel
import com.cognitivefirewall.android.ui.settings.SettingsViewModel
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Locale sent with manual analyses: Simplified Chinese UI → zh-CN templates, everything else en-US. */
fun uiLocaleOf(locale: Locale): UiLocale {
    if (locale.language != "zh") return UiLocale.EN_US
    val script = locale.script
    return when {
        script == "Hans" -> UiLocale.ZH_CN
        script == "Hant" -> UiLocale.EN_US // no zh-TW templates; never mislabel Traditional as zh-CN
        locale.country in setOf("CN", "SG", "") -> UiLocale.ZH_CN
        else -> UiLocale.EN_US
    }
}

/** ViewModel wiring for the Activities. Each ViewModel gets its own main-thread scope, cancelled on clear. */
object CfViewModels {
    private fun mainScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** The on-device reading digest (summary + delete); local only. */
    private fun digestPort(graph: AppGraph): DigestPort = object : DigestPort {
        override fun summary(start: String, end: String) = graph.readingDigest?.summarize(start, end)

        override fun summaryFor(start: String, end: String, preferences: NudgePreferences) = graph.readingDigest?.summarize(start, end, preferences)

        override fun deleteAll() = graph.deleteDigest()
    }

    fun factory(graph: AppGraph): ViewModelProvider.Factory = viewModelFactory {
        initializer { NavViewModel() }
        initializer {
            OnboardingViewModel(
                graph.protectionPort,
                mainScope(),
                setup = graph.settingsStore,
                nudgePreferences = graph.settingsStore,
                platform = graph.platformStatus,
                captureFeatures = graph.captureFeaturesPort,
            )
        }
        initializer {
            HomeViewModel(
                graph.protectionPort,
                graph.platformStatus,
                graph.captureFeatures,
                engineAvailable = { graph.pipeline.automaticAnalysisAvailable },
                scope = mainScope(),
                grants = graph.grantStore.grants,
                reminders = graph.reminderRecords.posts,
                installedApps = graph.installedApps.apps,
                nudgePreferences = graph.settingsStore.nudgePreferences,
                selectiveConfig = graph::selectiveConfig,
            )
        }
        initializer {
            AppPickerViewModel(
                installedApps = graph.installedApps,
                grantStore = graph.grantStore,
                selectiveConfig = graph::selectiveConfig,
                nowMs = System::currentTimeMillis,
                scope = mainScope(),
                // Re-resolve the default launcher and keyboards (never selectable) each time the picker opens.
                onOpen = graph::refreshSelectiveConfig,
            )
        }
        initializer {
            DigestViewModel(
                digest = digestPort(graph),
                nudgePreferences = graph.settingsStore.nudgePreferences,
                installedApps = graph.installedApps.apps,
                firstDayOfWeek = { WeekFields.of(Locale.getDefault()).firstDayOfWeek },
                scope = mainScope(),
            )
        }
        initializer {
            SettingsViewModel(
                protection = graph.protectionPort,
                grantStore = graph.grantStore,
                wakeAppsPort = graph.wakeAppsPort,
                history = graph.historyStore,
                captureFeatures = graph.captureFeaturesPort,
                selectiveConfig = graph::selectiveConfig,
                pipelineCounters = graph.pipeline::counters,
                engineAvailable = { graph.pipeline.automaticAnalysisAvailable },
                sdkInt = { android.os.Build.VERSION.SDK_INT },
                nowMs = System::currentTimeMillis,
                scope = mainScope(),
                nudgePreferences = graph.settingsStore,
                digest = digestPort(graph),
                accessibilityOn = { graph.platformStatus.value.let { it.accessibilityEnabledInSettings || it.accessibilityConnected } },
                nudgeDelivery = graph.settingsStore,
                cancelReadingNotifications = graph.notifications::cancelReadingNotifications,
                clearReminderRecord = graph::clearReminderRecord,
                deleteAllLocalData = { graph.deleteAllLocalData() },
                reminderRecordCount = { graph.reminderRecords.posts.value.sumOf { it.claims.size } },
            )
        }
        initializer {
            ManualAnalysisViewModel(graph.pipeline, graph.imageTextExtractor, locale = { uiLocaleOf(Locale.getDefault()) }, scope = mainScope(), verdicts = graph.manualVerdicts, wrongMarks = graph.wrongMarks)
        }
        initializer { HistoryViewModel(graph.historyStore, mainScope(), appLabel = graph.appLabels::label) }
        initializer { com.cognitivefirewall.android.ui.reminder.ReminderViewModel(
                graph.reminderRecords, graph.reminderSettings, scope = mainScope(),
                cancelNotifications = { ids -> ids.forEach(graph.reminderNotifier::cancelPost) },
                refreshNotifications = graph::refreshReminderNotifications,
                wrongMarks = graph.wrongMarks,
            )
        }
    }
}

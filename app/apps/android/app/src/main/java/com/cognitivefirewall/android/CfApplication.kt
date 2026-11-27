package com.cognitivefirewall.android

import android.app.Application
import com.cognitivefirewall.android.app.AppGraph
import com.cognitivefirewall.android.core.contracts.LaunchReason
import com.cognitivefirewall.android.data.LegacyRelayCredential
import com.cognitivefirewall.android.platform.notifications.NudgeChannels
import kotlinx.coroutines.launch

/**
 * Process start. Boots the protection controller from persisted settings with APP_LAUNCHED, which never
 * restores a session and never requests consent. The only exception is the always-on reading
 * companion: when the OS already bound our accessibility service, APP_LAUNCHED carries that report and the
 * reducer alone decides whether the accessibility session resumes (never over a user Pause/Stop).
 */
class CfApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        val g = AppGraph(this)
        graph = g
        // Read the old (now quiet) nudge channel BEFORE the channels are (re)created; a user who had blocked
        // it keeps quiet delivery (NudgeChannels.quietBlocked, ProtectionSettingsStore.migrateNudgeDelivery).
        val quietNudgeImportance = g.notifications.quietNudgeImportance()
        g.notifications.createChannels()
        g.screenReceiver.register(this)
        // A full or unmarked nudge left by an earlier process or an older build is removed while locked.
        g.notifications.onProcessStart()
        g.appScope.launch {
            // Every start, before boot (which loads the settings): decided once by a stored marker, retried after a failed
            // write; never throws.
            g.settingsStore.migrateNudgeDelivery(NudgeChannels.quietBlocked(quietNudgeImportance))
            val previous = g.settingsStore.swapLastVersionCode(BuildConfig.VERSION_CODE)
            val reason = if (previous != null && previous != BuildConfig.VERSION_CODE) LaunchReason.APP_UPDATE else LaunchReason.COLD_START
            g.controller.boot(reason)
        }
        // No relay any more: a device that once enrolled keeps no dead relay credential.
        g.appScope.launch { LegacyRelayCredential.purge(this@CfApplication) }
        g.appScope.launch { g.grantStore.load() }
        g.appScope.launch { g.historyStore.load() }
        // Reminder screens (record and settings): app-private, loaded once.
        g.appScope.launch { g.reminderRecords.load() }
        // The "Not right" marks (text-free keys) for the Settings counter, also when the pipeline cannot start.
        g.appScope.launch { g.readingState.loadWrong() }
        g.appScope.launch {
            g.reminderSettings.load()
            // The evening digest alarm follows the digest-notification switch (scheduled again at every process start).
            g.reminderSettings.settings.collect {
                g.reminderNotifier.syncChannels(it)
                g.scheduleDailyDigest()
            }
        }
        // The ScanCoordinator needs the install salt; until it is installed the pipeline is fail-closed.
        g.appScope.launch {
            try {
                g.startPipeline()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Fail closed: without the install salt the pipeline stays the holder (nothing analyzed).
            }
        }
    }
}

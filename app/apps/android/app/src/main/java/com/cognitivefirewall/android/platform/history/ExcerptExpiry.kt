package com.cognitivefirewall.android.platform.history

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import com.cognitivefirewall.android.CfApplication
import com.cognitivefirewall.android.data.BootStamp
import com.cognitivefirewall.android.data.ExcerptExpiryAlarm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/*
 * The 24-hour excerpt is deleted when it turns 24 hours old even when the app's process is not running.
 * data.HistoryExcerptStore keeps ONE inexact wake-up alarm on its next expiry (ELAPSED_REALTIME_WAKEUP: moving the wall
 * clock does not move it; setAndAllowWhileIdle: it may fire in Doze, a few minutes late at most, no exact-alarm
 * permission). The alarm's explicit, immutable PendingIntent targets [ExcerptExpiryReceiver], which is NOT exported (only
 * this app's own PendingIntent and the system can reach it). Starting the process already purges (CfApplication loads the
 * history, HistoryExcerptStore.load); the receiver also purges, waits for the write, then lets the process go.
 * Limits (documented in apps/android/README.md): alarms do not survive a reboot or a
 * force-stop and this app does not ask for RECEIVE_BOOT_COMPLETED (ManifestPolicyTest), so then the excerpt is deleted at
 * the next start of the app. Behaviour on OEM builds that defer or drop alarms is UNVERIFIED.
 */

/** The production [ExcerptExpiryAlarm]. Every call is best effort and never throws. */
class AndroidExcerptExpiryAlarm(context: Context) : ExcerptExpiryAlarm {
    private val app = context.applicationContext

    private fun pending(): PendingIntent = PendingIntent.getBroadcast(
        app,
        REQUEST_EXPIRY,
        Intent(app, ExcerptExpiryReceiver::class.java).setAction(ACTION_EXCERPT_EXPIRY),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    override fun schedule(delayMs: Long) {
        try {
            val am = app.getSystemService(AlarmManager::class.java) ?: return
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(0L) + SLACK_MS, pending())
        } catch (_: RuntimeException) {
            // SecurityException (alarm limit) or a dead system service: the in-process timer and the next start still purge.
        }
    }

    override fun cancel() {
        try {
            app.getSystemService(AlarmManager::class.java)?.cancel(pending())
        } catch (_: RuntimeException) {
        }
    }

    companion object {
        const val ACTION_EXCERPT_EXPIRY = "com.cognitivefirewall.android.action.EXCERPT_EXPIRY"
        private const val REQUEST_EXPIRY = 40

        /** Fire just after the due time, so the excerpt is already expired when the receiver checks. */
        private const val SLACK_MS = 1_000L
    }
}

/** Not exported: purges the expired excerpts (the process start itself already loads and purges them). */
class ExcerptExpiryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidExcerptExpiryAlarm.ACTION_EXCERPT_EXPIRY) return
        val graph = (context.applicationContext as? CfApplication)?.graph ?: return
        val store = graph.historyExcerpts
        val result = goAsync()
        graph.appScope.launch {
            try {
                withTimeoutOrNull(RECEIVER_BUDGET_MS) {
                    store.awaitLoaded()
                    store.purgeExpired()
                    store.flush()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                result.finish()
            }
        }
    }

    private companion object {
        /** goAsync allows about 10 s. */
        const val RECEIVER_BUDGET_MS = 8_000L
    }
}

/**
 * The boot count (Settings.Global.BOOT_COUNT, read once: it cannot change while this process lives) and
 * SystemClock.elapsedRealtime, for the excerpt store's "24 hours since boot time" check. Null when the boot count cannot
 * be read (the wall clock alone decides then).
 */
fun androidBootClock(context: Context): () -> BootStamp? {
    val resolver = context.applicationContext.contentResolver
    val bootCount: Int? by lazy {
        try {
            Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT)
        } catch (_: Settings.SettingNotFoundException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }
    return { bootCount?.let { BootStamp(it, SystemClock.elapsedRealtime()) } }
}

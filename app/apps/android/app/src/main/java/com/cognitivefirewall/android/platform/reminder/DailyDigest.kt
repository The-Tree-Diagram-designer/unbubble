package com.cognitivefirewall.android.platform.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.cognitivefirewall.android.CfApplication
import com.cognitivefirewall.android.ui.reminder.ReminderDeliveryPolicy
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/*
 * The daily digest notification: at most one a day, in the evening (ReminderDeliveryPolicy
 * .DIGEST_HOUR local time), counting only what did not pop up, and not sent on a day with nothing. One inexact alarm
 * (RTC, setAndAllowWhileIdle: may come a few minutes late, no exact-alarm permission, does not wake the phone for it) to a
 * NOT exported receiver through an explicit, immutable PendingIntent. Like the excerpt expiry alarm, it does not survive a
 * reboot or a force stop and the app asks for no boot permission: it is scheduled again at the next process start.
 */

/** The next digest time after [nowMs] in [zone]. Pure. */
fun nextDigestAtMs(nowMs: Long, zone: ZoneId, hour: Int = ReminderDeliveryPolicy.DIGEST_HOUR): Long {
    val now = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMs), zone)
    var at = now.toLocalDate().atTime(hour, 0).atZone(zone)
    if (!at.isAfter(now)) at = now.toLocalDate().plusDays(1).atTime(hour, 0).atZone(zone)
    return at.toInstant().toEpochMilli()
}

class DailyDigestAlarm(context: Context) {
    private val app = context.applicationContext

    private fun pending(): PendingIntent = PendingIntent.getBroadcast(
        app,
        REQUEST_DIGEST,
        Intent(app, DailyDigestReceiver::class.java).setAction(ACTION_DAILY_DIGEST),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Schedules the next digest (replacing the previous alarm), or cancels it when the notification is off. Never throws. */
    fun update(enabled: Boolean, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()) {
        try {
            val am = app.getSystemService(AlarmManager::class.java) ?: return
            if (!enabled) {
                am.cancel(pending())
                return
            }
            am.setAndAllowWhileIdle(AlarmManager.RTC, nextDigestAtMs(nowMs, zone), pending())
        } catch (_: RuntimeException) {
            // Alarm limit or a dead system service: the next process start schedules again.
        }
    }

    companion object {
        const val ACTION_DAILY_DIGEST = "com.cognitivefirewall.android.action.DAILY_DIGEST"
        private const val REQUEST_DIGEST = 41
    }
}

/** Not exported: posts today's digest when there is anything to count, then schedules tomorrow's. */
class DailyDigestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DailyDigestAlarm.ACTION_DAILY_DIGEST) return
        val graph = (context.applicationContext as? CfApplication)?.graph ?: return
        val result = goAsync()
        graph.appScope.launch {
            try {
                withTimeoutOrNull(BUDGET_MS) { graph.postDailyDigestNow() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                graph.scheduleDailyDigest()
                result.finish()
            }
        }
    }

    private companion object {
        const val BUDGET_MS = 8_000L
    }
}

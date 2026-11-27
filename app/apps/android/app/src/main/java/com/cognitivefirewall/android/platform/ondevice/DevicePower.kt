package com.cognitivefirewall.android.platform.ondevice

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import com.cognitivefirewall.android.core.reading.PowerHint

/**
 * The reading flow's power state, read when a judgment is due: Battery Saver, battery level and charging (the sticky
 * ACTION_BATTERY_CHANGED broadcast; no receiver is kept) and heat (PowerManager thermal status at or above
 * [HOT_THERMAL_STATUS]). There is no separate in-app saver switch: the automatic pauses above cover it and the home screen's
 * Pause stops by hand; [userSaver] stays false. Null when nothing could be read (no throttling).
 */
object DevicePower {
    /** THERMAL_STATUS_MODERATE: the phone already throttles; pausing the model helps it cool (tunable after measurement). */
    const val HOT_THERMAL_STATUS: Int = PowerManager.THERMAL_STATUS_MODERATE

    fun hint(context: Context, userSaver: Boolean = false): PowerHint? = try {
        val pm = context.getSystemService(PowerManager::class.java)
        val b = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        PowerHint(
            batterySaver = pm?.isPowerSaveMode == true,
            levelPct = if (level >= 0 && scale > 0) level * 100 / scale else -1,
            charging = plugged,
            hot = (pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE) >= HOT_THERMAL_STATUS,
            userSaver = userSaver,
        )
    } catch (_: RuntimeException) {
        null
    }
}

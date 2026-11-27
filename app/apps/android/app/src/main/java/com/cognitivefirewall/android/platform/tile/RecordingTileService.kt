package com.cognitivefirewall.android.platform.tile

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.cognitivefirewall.android.MainActivity
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.platform.locale.AppLanguageContext

/**
 * Quick Settings tile "Start screen recording mode". A tap on it is a user gesture,
 * but it still only OPENS the app: MainActivity shows the screen-recording disclosure, and the system
 * MediaProjection dialog opens only from the user's "Agree and Continue" tap there. The tile never touches
 * the controller, never requests consent and never starts capture. Exported only to the system
 * (BIND_QUICK_SETTINGS_TILE). Device behaviour (tile placement, collapse, lock screen) is UNVERIFIED.
 */
class RecordingTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            // The app's language, also when System UI started this process for the tile (AppLanguage.kt).
            label = AppLanguageContext(applicationContext).getString(R.string.tile_recording_label)
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        // On a locked device Android first asks the user to unlock; nothing opens before that.
        if (isLocked) unlockAndRun { openApp() } else openApp()
    }

    private fun openApp() {
        val intent = TileIntents.openRecordingStart(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // API 34+: startActivityAndCollapse(Intent) is deprecated (throws for targetSdk 34+).
            startActivityAndCollapse(PendingIntent.getActivity(this, REQUEST_TILE, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }

    private companion object {
        const val REQUEST_TILE = 30
    }
}

object TileIntents {
    /** Explicit intent to our own Activity; the extra only changes what is SHOWN (the disclosure sheet). */
    fun openRecordingStart(context: android.content.Context): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_REASON, MainActivity.OPEN_START_RECORDING)
}

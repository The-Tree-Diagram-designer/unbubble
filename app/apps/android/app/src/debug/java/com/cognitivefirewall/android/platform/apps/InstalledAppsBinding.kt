package com.cognitivefirewall.android.platform.apps

import com.cognitivefirewall.android.debug.reminder.DemoInstalledApps
import com.cognitivefirewall.android.ui.model.InstalledAppsPort
import kotlinx.coroutines.CoroutineScope

/**
 * Debug builds only (src/debug; release has its own file that returns the port unchanged): the real launcher apps plus, while
 * a shell command turns them on, three invented demo rows that show the reading-app block in the app picker (DemoInstalledApps).
 */
internal object InstalledAppsBinding {
    fun wrap(port: InstalledAppsPort, scope: CoroutineScope): InstalledAppsPort = DemoInstalledApps.wrap(port, scope)
}

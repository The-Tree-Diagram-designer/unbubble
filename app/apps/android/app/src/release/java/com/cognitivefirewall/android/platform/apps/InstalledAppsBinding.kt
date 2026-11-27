package com.cognitivefirewall.android.platform.apps

import com.cognitivefirewall.android.ui.model.InstalledAppsPort
import kotlinx.coroutines.CoroutineScope

/**
 * Release builds: the real launcher apps, nothing added. The debug build type has its own file with the same name (src/debug:
 * shell-only demo rows for the app picker); release variants compile only src/main + src/release (ReleaseFakeDataAuditTest).
 */
internal object InstalledAppsBinding {
    @Suppress("UNUSED_PARAMETER")
    fun wrap(port: InstalledAppsPort, scope: CoroutineScope): InstalledAppsPort = port
}

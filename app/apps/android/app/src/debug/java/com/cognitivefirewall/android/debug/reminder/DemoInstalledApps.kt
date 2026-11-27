package com.cognitivefirewall.android.debug.reminder

import com.cognitivefirewall.android.core.gating.FictionBlocklist
import com.cognitivefirewall.android.ui.model.InstalledApp
import com.cognitivefirewall.android.ui.model.InstalledAppsPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/*
 * DEMO ROWS, DEBUG BUILDS ONLY (src/debug: never in a release build). An emulator has no reading app installed, so a shell
 * command (ReminderSampleReceiver `cmd picker_demo`) adds three INVENTED rows to the app picker's list: one with a listed
 * reading-app package id (shown blocked), one whose name looks like a novel reader and one whose name looks like a poetry app
 * (both shown with the "not recommended" hint). Every label says 调试示例. Off by default and after every process start.
 */
object DemoInstalledApps {
    private val enabled = MutableStateFlow(false)

    fun set(on: Boolean) {
        enabled.value = on
    }

    fun rows(): List<InstalledApp> = listOf(
        InstalledApp(FictionBlocklist.bundled.blockedPackages.first(), "阅读 App（调试示例）"),
        InstalledApp("org.example.cfdemo.novelreader", "小说阅读器（调试示例）"),
        InstalledApp("org.example.cfdemo.poems", "诗词（调试示例）"),
    )

    fun wrap(port: InstalledAppsPort, scope: CoroutineScope): InstalledAppsPort = object : InstalledAppsPort {
        override val apps: StateFlow<List<InstalledApp>?> = combine(port.apps, enabled) { list, on ->
            if (list == null || !on) list else list + rows().filter { r -> list.none { it.packageName == r.packageName } }
        }.stateIn(scope, SharingStarted.Eagerly, port.apps.value)

        override fun refresh() = port.refresh()
    }
}

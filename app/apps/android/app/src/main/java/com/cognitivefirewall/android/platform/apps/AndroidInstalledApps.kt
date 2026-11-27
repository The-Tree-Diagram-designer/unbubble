package com.cognitivefirewall.android.platform.apps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName
import com.cognitivefirewall.android.ui.model.InstalledApp
import com.cognitivefirewall.android.ui.model.InstalledAppsPort
import java.text.Collator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Installed launcher apps for the app picker. Package visibility comes ONLY from the manifest's
 * `<queries>` MAIN/LAUNCHER intent: no QUERY_ALL_PACKAGES. Reads package ids and OS labels (app names), never any app
 * content; nothing is logged, stored or uploaded. Our own package is left out. UNVERIFIED on a device (compiled only).
 */
class AndroidInstalledApps(context: Context, private val scope: CoroutineScope) : InstalledAppsPort {
    private val app = context.applicationContext
    private val _apps = MutableStateFlow<List<InstalledApp>?>(null)
    override val apps: StateFlow<List<InstalledApp>?> = _apps.asStateFlow()

    override fun refresh() {
        scope.launch(Dispatchers.IO) {
            _apps.value = try {
                list()
            } catch (_: RuntimeException) {
                emptyList() // PackageManager died / binder failure: show an empty list, never guess
            }
        }
    }

    private fun list(): List<InstalledApp> {
        val pm = app.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launcher, 0)
        }
        val byPackage = LinkedHashMap<String, String>()
        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == app.packageName || !isWellFormedPackageName(pkg) || pkg in byPackage) continue
            val label = try {
                ri.activityInfo.applicationInfo.loadLabel(pm).toString()
            } catch (_: RuntimeException) {
                pkg
            }
            byPackage[pkg] = label.trim().take(MAX_LABEL).ifEmpty { pkg }
        }
        val collator = Collator.getInstance()
        return byPackage.map { (pkg, label) -> InstalledApp(pkg, label) }.sortedWith { a, b -> collator.compare(a.label, b.label) }
    }

    private companion object {
        const val MAX_LABEL = 80
    }
}

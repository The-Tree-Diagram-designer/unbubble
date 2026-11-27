package com.cognitivefirewall.android.platform.apps

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName

/**
 * The app name a reading notification and its History row show ("微博 · …"). Only the OS label of an OS-verified
 * package the scan path already named; package visibility is the manifest's `<queries>` (launcher apps), never
 * QUERY_ALL_PACKAGES. Falls back to the package id when the label cannot be read. Nothing is stored or logged.
 */
class AppLabels(context: Context) {
    private val pm: PackageManager = context.applicationContext.packageManager
    private val cache = LinkedHashMap<String, String>()

    fun label(packageName: String?): String? {
        if (packageName == null || !isWellFormedPackageName(packageName)) return null
        synchronized(cache) { cache[packageName] }?.let { return it }
        val label = try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            pm.getApplicationLabel(info).toString().replace(Regex("\\s+"), " ").trim().take(MAX_LABEL)
        } catch (_: PackageManager.NameNotFoundException) {
            ""
        } catch (_: RuntimeException) {
            ""
        }.ifEmpty { packageName }
        synchronized(cache) {
            if (cache.size >= MAX_CACHE) cache.remove(cache.keys.first())
            cache[packageName] = label
        }
        return label
    }

    private companion object {
        const val MAX_LABEL = 40
        const val MAX_CACHE = 64
    }
}

package com.cognitivefirewall.android.platform.accessibility

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.cognitivefirewall.android.app.AccessibilityConnection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Live connection flag set by CfAccessibilityService (onServiceConnected / onUnbind / onDestroy). */
class AccessibilityServiceState : AccessibilityConnection {
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    fun setConnected(value: Boolean) {
        _connected.value = value
    }

    override fun isServiceConnected(): Boolean = _connected.value
}

/** UI-facing accessibility state, including the sideload "restricted settings" explanation. */
data class AccessibilityStatus(
    val enabledInSettings: Boolean,
    val connected: Boolean,
    val installerPackage: String?,
    val likelySideloaded: Boolean,
    /** Show the "Allow restricted settings" help (Settings › Apps › Unbubble › ⋮). */
    val showRestrictedSettingsHelp: Boolean,
)

object RestrictedSettings {
    /** Store installers whose installs are not subject to restricted settings (best-effort list). */
    val STORE_INSTALLERS: Set<String> = setOf("com.android.vending", "com.google.android.packageinstaller.store")

    /**
     * Android 13+ blocks enabling Accessibility (and Usage access, etc.) for apps installed from a local
     * file or a non-store installer until the user allows restricted settings in App info (Android CDD,
     * section 9.8). Whether `adb install` builds are covered is UNVERIFIED, so a null installer is
     * treated as sideloaded (show the help rather than hide it).
     */
    fun likelySideloaded(installer: String?): Boolean = installer == null || installer !in STORE_INSTALLERS

    fun showHelp(sdkInt: Int, installer: String?, enabled: Boolean): Boolean =
        sdkInt >= Build.VERSION_CODES.TIRAMISU && !enabled && likelySideloaded(installer)

    const val HELP_TEXT: String =
        "If Android shows \"Restricted setting\" when you try to enable Unbubble in Accessibility, " +
            "open App info for Unbubble, tap ⋮ (top right) › Allow restricted settings, confirm, then " +
            "enable the service again. This appears for apps installed outside an app store. " +
            "With Chosen apps only, it reads visible text only in apps you allow; nothing is read until you allow an app."
}

object AccessibilityStatusReader {
    fun read(context: Context, connected: Boolean): AccessibilityStatus {
        val enabled = isEnabledInSettings(context)
        val installer = installerOf(context)
        return AccessibilityStatus(
            enabledInSettings = enabled,
            connected = connected,
            installerPackage = installer,
            likelySideloaded = RestrictedSettings.likelySideloaded(installer),
            showRestrictedSettingsHelp = RestrictedSettings.showHelp(Build.VERSION.SDK_INT, installer, enabled),
        )
    }

    private fun isEnabledInSettings(context: Context): Boolean {
        val am = context.getSystemService(AccessibilityManager::class.java) ?: return false
        val ours = CfAccessibilityService::class.java.name
        return try {
            am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
                val si = it.resolveInfo?.serviceInfo
                si != null && si.packageName == context.packageName && si.name == ours
            }
        } catch (_: RuntimeException) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun installerOf(context: Context): String? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            context.packageManager.getInstallerPackageName(context.packageName)
        }
    } catch (_: Exception) {
        null
    }

    fun accessibilitySettingsIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
}

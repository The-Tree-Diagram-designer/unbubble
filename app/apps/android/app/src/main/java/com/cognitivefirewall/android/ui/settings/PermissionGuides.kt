package com.cognitivefirewall.android.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.components.PrimaryButton
import com.cognitivefirewall.android.ui.components.BodyText
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.NoticeCard
import com.cognitivefirewall.android.ui.components.RejectObscuredTouches
import com.cognitivefirewall.android.ui.components.ScreenTitle
import com.cognitivefirewall.android.ui.model.PlatformStatus
import com.cognitivefirewall.android.ui.setup.AccessibilitySteps
import com.cognitivefirewall.android.ui.setup.BatteryGuide
import com.cognitivefirewall.android.ui.setup.PixelNotes

/** Which permission guide is open. Each shows its prominent disclosure BEFORE any system screen. */
enum class PermissionGuide { NOTIFICATIONS, ACCESSIBILITY, USAGE_ACCESS }

/** System screens the guides can open. Called only from the guide's own button (a user tap). */
class GuideActions(
    val requestNotificationPermission: () -> Unit,
    val openNotificationSettings: () -> Unit,
    val openAccessibilitySettings: () -> Unit,
    val openAppInfo: () -> Unit,
    /** Android's battery optimization list (no permission needed to open it). */
    val openBatterySettings: () -> Unit = openAppInfo,
    /** The nudge (pop-up) channel's own system settings, for turning on banners. */
    val openNudgeChannelSettings: () -> Unit = openNotificationSettings,
    /** Android's "Pause app activity if unused" switch for this app (App info when it cannot be opened directly). */
    val openUnusedAppSettings: () -> Unit = openAppInfo,
)

private val FullWidth = Modifier
    .fillMaxWidth()
    .heightIn(min = MinTouch)

@Composable
fun PermissionGuideScreen(guide: PermissionGuide, platform: PlatformStatus, actions: GuideActions, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (guide) {
            PermissionGuide.NOTIFICATIONS -> {
                ScreenTitle(stringResource(R.string.guide_notifications_title))
                BodyText(stringResource(R.string.guide_notifications_body))
                NoteText(stringResource(if (platform.notificationsGranted) R.string.perm_status_granted else R.string.perm_status_not_granted))
                if (!platform.notificationsGranted) {
                    NoteText(stringResource(R.string.guide_disclosure_before))
                    PrimaryButton(onClick = actions.requestNotificationPermission, modifier = FullWidth) {
                        Text(stringResource(R.string.guide_notifications_request))
                    }
                }
                SecondaryButton(onClick = actions.openNotificationSettings, modifier = FullWidth) {
                    Text(stringResource(R.string.guide_notifications_settings))
                }
            }
            PermissionGuide.ACCESSIBILITY -> {
                // The button below is the affirmative consent to this disclosure: ignore obscured taps.
                RejectObscuredTouches()
                ScreenTitle(stringResource(R.string.guide_a11y_title))
                BodyText(stringResource(R.string.guide_a11y_body))
                NoteText(stringResource(accessibilityStatusLabel(platform)))
                NoteText(stringResource(R.string.guide_disclosure_before))
                AccessibilitySteps()
                PrimaryButton(onClick = actions.openAccessibilitySettings, modifier = FullWidth) { Text(stringResource(R.string.guide_a11y_open)) }
                // Sideloaded builds on Android 13+: "Restricted setting" must be allowed in App info first (Pixel notes).
                PixelNotes(showRestricted = platform.showRestrictedSettingsHelp, onOpenAppInfo = actions.openAppInfo)
                BatteryGuide(platform.brand, onOpenAppInfo = actions.openAppInfo, onOpenBatterySettings = actions.openBatterySettings)
            }
            PermissionGuide.USAGE_ACCESS -> {
                ScreenTitle(stringResource(R.string.guide_usage_title))
                BodyText(stringResource(R.string.guide_usage_body))
                // Not declared in the manifest (least privilege): there is no settings button on purpose.
                NoticeCard(stringResource(R.string.perm_status_not_used))
            }
        }
        SecondaryButton(onClick = onBack, modifier = FullWidth) { Text(stringResource(R.string.action_back)) }
    }
}

fun accessibilityStatusLabel(p: PlatformStatus): Int = when {
    p.accessibilityConnected -> R.string.perm_status_connected
    p.accessibilityEnabledInSettings -> R.string.perm_status_enabled_not_connected
    else -> R.string.perm_status_off
}

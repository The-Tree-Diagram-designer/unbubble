package com.cognitivefirewall.android.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import com.cognitivefirewall.android.ui.components.SecondaryButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.ui.components.BodyText
import com.cognitivefirewall.android.ui.components.MinTouch
import com.cognitivefirewall.android.ui.components.NoteText
import com.cognitivefirewall.android.ui.components.NumberedStep
import com.cognitivefirewall.android.ui.components.Section

/*
 * Shared setup guidance (onboarding step 6 and Settings › Permissions › Accessibility): how to turn the service on,
 * Pixel / stock Android notes (restricted settings, Advanced Protection, Play Protect, the OS reminder) and the
 * per-brand autostart / battery guide. Text only; every system screen opens from the caller's own button.
 */

private val FullWidth = Modifier
    .fillMaxWidth()
    .heightIn(min = MinTouch)

@Composable
private fun SubHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
}

/** Step-by-step: from the button to the switch in Android Accessibility settings. */
@Composable
fun AccessibilitySteps() {
    Section(stringResource(R.string.a11y_steps_title)) {
        NumberedStep(1, stringResource(R.string.a11y_step_1))
        NumberedStep(2, stringResource(R.string.a11y_step_2))
        NumberedStep(3, stringResource(R.string.a11y_step_3))
        NumberedStep(4, stringResource(R.string.a11y_step_4))
    }
}

/** Pixel (stock Android 16/17) notes. [showRestricted] = the sideload "Restricted setting" help is likely needed. */
@Composable
fun PixelNotes(showRestricted: Boolean, onOpenAppInfo: () -> Unit) {
    Section(stringResource(R.string.pixel_notes_title)) {
        SubHeading(stringResource(R.string.guide_restricted_title))
        BodyText(stringResource(R.string.guide_restricted_body))
        if (showRestricted) NoteText(stringResource(R.string.pixel_note_restricted_likely))
        SecondaryButton(onClick = onOpenAppInfo, modifier = FullWidth) { Text(stringResource(R.string.guide_open_app_info)) }
        SubHeading(stringResource(R.string.pixel_note_advanced_title))
        BodyText(stringResource(R.string.pixel_note_advanced))
        SubHeading(stringResource(R.string.pixel_note_play_title))
        BodyText(stringResource(R.string.pixel_note_play))
        SubHeading(stringResource(R.string.pixel_note_reminder_title))
        BodyText(stringResource(R.string.pixel_note_reminder))
    }
}

/** Keeps the reading companion alive on OEM builds that stop background services. The detected brand comes first. */
@Composable
fun BatteryGuide(detected: DeviceBrand, onOpenAppInfo: () -> Unit, onOpenBatterySettings: () -> Unit) {
    var showOthers by remember { mutableStateOf(false) }
    Section(stringResource(R.string.battery_guide_title)) {
        NoteText(stringResource(R.string.battery_guide_intro))
        val order = brandGuideOrder(detected)
        BrandEntry(order.first())
        if (showOthers) order.drop(1).forEach { BrandEntry(it) }
        TextButton(onClick = { showOthers = !showOthers }, modifier = Modifier.heightIn(min = MinTouch)) {
            Text(stringResource(if (showOthers) R.string.battery_guide_hide_others else R.string.battery_guide_show_others))
        }
        if (detected != DeviceBrand.PIXEL) {
            SecondaryButton(onClick = onOpenAppInfo, modifier = FullWidth) { Text(stringResource(R.string.guide_open_app_info)) }
            SecondaryButton(onClick = onOpenBatterySettings, modifier = FullWidth) { Text(stringResource(R.string.battery_open_settings)) }
        }
        NoteText(stringResource(R.string.battery_guide_unverified))
    }
}

@Composable
private fun BrandEntry(brand: DeviceBrand) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SubHeading(stringResource(brandName(brand)))
        BodyText(stringResource(brandSteps(brand)))
    }
}

fun brandName(b: DeviceBrand): Int = when (b) {
    DeviceBrand.PIXEL -> R.string.brand_pixel
    DeviceBrand.SAMSUNG -> R.string.brand_samsung
    DeviceBrand.XIAOMI -> R.string.brand_xiaomi
    DeviceBrand.OPPO_ONEPLUS -> R.string.brand_oppo
    DeviceBrand.VIVO -> R.string.brand_vivo
    DeviceBrand.HUAWEI_HONOR -> R.string.brand_huawei
    DeviceBrand.OTHER -> R.string.brand_other
}

fun brandSteps(b: DeviceBrand): Int = when (b) {
    DeviceBrand.PIXEL -> R.string.brand_pixel_steps
    DeviceBrand.SAMSUNG -> R.string.brand_samsung_steps
    DeviceBrand.XIAOMI -> R.string.brand_xiaomi_steps
    DeviceBrand.OPPO_ONEPLUS -> R.string.brand_oppo_steps
    DeviceBrand.VIVO -> R.string.brand_vivo_steps
    DeviceBrand.HUAWEI_HONOR -> R.string.brand_huawei_steps
    DeviceBrand.OTHER -> R.string.brand_other_steps
}

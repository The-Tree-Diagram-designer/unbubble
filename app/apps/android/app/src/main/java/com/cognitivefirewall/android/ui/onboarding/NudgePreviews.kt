package com.cognitivefirewall.android.ui.onboarding

import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.scoring.NudgeUiString
import com.cognitivefirewall.android.core.scoring.RiskUiString
import com.cognitivefirewall.android.core.scoring.localizeNudgeUiString
import com.cognitivefirewall.android.core.scoring.localizeRiskUiString
import com.cognitivefirewall.android.core.scoring.localizeSelfQuestion
import com.cognitivefirewall.android.core.scoring.separatorsFor
import com.cognitivefirewall.android.platform.notifications.NotificationCopy
import com.cognitivefirewall.android.platform.notifications.ReadingNotificationContent
import com.cognitivefirewall.android.platform.notifications.nudgeNotificationContent

/*
 * Previews for the nudge delivery step, built from the SAME core templates the real nudges use, so the example looks
 * exactly like what will appear. They are examples: no content was read to make them.
 */

/** The example's evidence-gap score and signals (an example: no content was read). */
const val NUDGE_PREVIEW_SCORE: Int = 82
val NUDGE_PREVIEW_SIGNALS: List<EpistemicSignal> = listOf(EpistemicSignal.UNSOURCED_CLAIM, EpistemicSignal.NUMBERS_WITHOUT_CONTEXT)

/**
 * What an instant nudge notification shows (which item, the problems found, "存疑" / "Unverified" + score, the
 * self-question), built by the SAME function as the real notification ([nudgeNotificationContent]). [appName] and
 * [excerpt] are the example item from the resources.
 */
fun instantNudgePreview(copy: NotificationCopy, locale: UiLocale, appName: String, excerpt: String): ReadingNotificationContent =
    checkNotNull(
        nudgeNotificationContent(copy, locale, NUDGE_PREVIEW_SCORE, NUDGE_PREVIEW_SIGNALS, localizeSelfQuestion(NUDGE_PREVIEW_SIGNALS.first(), locale), appName, excerpt),
    )

/** The overlay chip text: "<app name> · This is an opinion · Not fact-checked" (what AccessibilityOverlayChip draws). */
fun overlayLabelPreview(appName: String, locale: UiLocale): String {
    val sep = separatorsFor(locale).field
    return listOf(appName, localizeNudgeUiString(NudgeUiString.OPINION_LABEL, locale), localizeRiskUiString(RiskUiString.NOT_FACT_CHECKED, locale)).joinToString(sep)
}

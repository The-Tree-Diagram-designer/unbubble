package com.cognitivefirewall.android.platform.notifications

import com.cognitivefirewall.android.core.contracts.AlertKind
import com.cognitivefirewall.android.core.contracts.EpistemicSignal
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.policy.formatAlert
import com.cognitivefirewall.android.core.policy.formatInstantNudge
import com.cognitivefirewall.android.core.policy.ProblemCategory
import com.cognitivefirewall.android.core.policy.shownProblemCategories
import com.cognitivefirewall.android.core.scoring.nudgeQuestionSeparator
import com.cognitivefirewall.android.core.scoring.separatorsFor
import com.cognitivefirewall.android.core.text.ITEM_EXCERPT_MAX_CHARS

/*
 * What a reading nudge or a scam alert notification says, as plain strings (pure, JVM-tested in
 * ReadingNotificationContentTest against the real en + zh-CN resources). ProtectionNotifications puts these strings into
 * the custom layouts (RemoteViews + DecoratedCustomViewStyle) and into the standard title / text fallback.
 *
 * A nudge says (1) which item: the app name and the device-built excerpt of the REDACTED text; (2) up to 3 problem
 * categories in plain words (core/policy ProblemCategories, from the signal codes); (3) a small "存疑" / "Unverified"
 * label and the evidence-gap score as a large number, marked as a preliminary estimate (also in the system header, so
 * the collapsed and pop-up forms carry it too); (4) the self-question. A scam alert says which item, a small "疑似诈骗" /
 * "Possible scam" label with ITS scam score, and the template reasons. While the phone is locked a nudge shows only
 * "1 条阅读提醒" / "1 reading nudge", whatever the system lock-screen setting (LockScreenNudgeGuard); a
 * scam alert shows its public version (the app name) only when that setting hides sensitive content.
 * Copy comes only from finite templates and codes; the excerpt is the only content-derived string, and it is never logged.
 */

/** The string resources this content uses (names in values/strings.xml and values-zh-rCN/strings.xml). */
enum class NotificationCopyKey(val resName: String) {
    UNVERIFIED_LABEL("notif_unverified_label"),
    SCAM_LABEL("notif_scam_label"),
    ALERT_LABEL("notif_alert_label"),
    /** "%1$s %2$d out of 100" / "%1$s %2$d 分，满分 100" (label, score): the accessibility description of the score. */
    SCORE_DESCRIPTION("notif_score_description"),
    /** "%1$s %2$d · %3$s" (label, score, app): the standard title for surfaces that ignore custom views. */
    FALLBACK_TITLE("notif_fallback_title"),
    /** "%1$s %2$d" (label, score) when no app can be named. */
    FALLBACK_TITLE_NO_APP("notif_fallback_title_no_app"),
    /** "%1$s · %2$s" (app, excerpt). */
    ITEM_LINE("notif_item_line"),
    /** "Problems found: %1$s" / "发现的问题：%1$s". */
    PROBLEMS_FOUND("notif_problems_found"),
    /** "Preliminary estimate · Not fact-checked". */
    PRELIMINARY("notif_preliminary"),
    /** "Preliminary estimate" / "初步估计": the short qualifier in the system header (sub text) of every form. */
    PRELIMINARY_SHORT("notif_preliminary_short"),
    /** "1 reading nudge" / "1 条阅读提醒": all a nudge shows while the phone is locked (its locked form). */
    NUDGE_PUBLIC_TITLE("nudge_public_title"),
    PROBLEM_SOURCE("problem_source"),
    PROBLEM_NUMBERS("problem_numbers"),
    PROBLEM_REASONING("problem_reasoning"),
    PROBLEM_EMOTION("problem_emotion"),
    PROBLEM_CERTAINTY("problem_certainty"),
    PROBLEM_EXTRAORDINARY("problem_extraordinary"),
    PROBLEM_CONTEXT("problem_context"),
}

/** Localized copy lookup: Context.getString in the app, the parsed resource files in JVM tests. */
interface NotificationCopy {
    fun text(key: NotificationCopyKey): String

    fun format(key: NotificationCopyKey, vararg args: Any): String
}

/** The resource key of each problem category's plain-words name (one place, next to the mapping it names). */
fun problemCopyKey(category: ProblemCategory): NotificationCopyKey = when (category) {
    ProblemCategory.SOURCE -> NotificationCopyKey.PROBLEM_SOURCE
    ProblemCategory.NUMBERS -> NotificationCopyKey.PROBLEM_NUMBERS
    ProblemCategory.REASONING -> NotificationCopyKey.PROBLEM_REASONING
    ProblemCategory.EMOTION -> NotificationCopyKey.PROBLEM_EMOTION
    ProblemCategory.CERTAINTY -> NotificationCopyKey.PROBLEM_CERTAINTY
    ProblemCategory.EXTRAORDINARY -> NotificationCopyKey.PROBLEM_EXTRAORDINARY
    ProblemCategory.CONTEXT -> NotificationCopyKey.PROBLEM_CONTEXT
}

/** Everything one nudge / alert notification shows. No field is ever logged ([toString] prints none). */
class ReadingNotificationContent(
    /** "微博 · 研究表明每天喝两杯…" (app · excerpt); the app or the excerpt alone when only one is known; null when neither. */
    val itemLine: String?,
    /** Small label: "存疑" / "Unverified" (nudge) or "疑似诈骗" / "Possible scam" (scam alert). */
    val scoreLabel: String,
    /** The large number: the evidence-gap score (nudge) or the scam score (scam alert), 0..100. */
    val score: Int,
    /** Accessibility description of the score: "存疑 82 分，满分 100". */
    val scoreDescription: String,
    /** Collapsed second line: the problem categories (nudge) or the template reasons (alert). */
    val summary: String?,
    /** Expanded: "发现的问题：来源不明 · 推理跳跃" (nudge) or the reasons (alert). */
    val details: String?,
    /** The self-question (nudges only). */
    val question: String?,
    /** "初步估计 · 未经事实核查" / "Preliminary estimate · Not fact-checked". */
    val note: String,
    /**
     * "初步估计" / "Preliminary estimate": the system header's sub text, so the collapsed, pop-up, expanded and standard
     * forms all say that the score is a preliminary estimate.
     */
    val subText: String,
    /** Standard title for surfaces that ignore custom views: "存疑 82 · 微博". */
    val fallbackTitle: String,
    /** Standard text: the excerpt and the self-question (or the reasons). */
    val fallbackText: String,
) {
    override fun toString(): String = "ReadingNotificationContent(score=$score)"
}

private fun cleanAppLabel(label: String?): String? = label?.replace(Regex("\\s+"), " ")?.trim()?.take(MAX_APP_LABEL)?.takeIf { it.isNotEmpty() }

private fun cleanExcerpt(excerpt: String?): String? = excerpt?.trim()?.takeIf { it.isNotEmpty() && it.length <= ITEM_EXCERPT_MAX_CHARS }

private const val MAX_APP_LABEL = 40

/**
 * No mixed languages: the self-question, re-rendered from the risk's CODES with the same template the
 * coordinator used (policy formatInstantNudge), in [locale] = the language of the rest of the notification. The
 * coordinator's locale is fixed at process start; after a language change the notification follows the new language
 * entirely. [fallback] (the coordinator's own question) only when no template exists.
 */
fun nudgeQuestionIn(risk: PreliminaryRisk, locale: UiLocale, fallback: String): String = formatInstantNudge(risk, locale).selfQuestion ?: fallback

/** The scam alert's template reasons (policy formatAlert body, from reason CODES only) in [locale]; see [nudgeQuestionIn]. */
fun alertReasonsIn(risk: PreliminaryRisk, locale: UiLocale): String = formatAlert(risk, locale).body

/** "App · excerpt", or whichever of the two is known. */
fun itemLineOf(copy: NotificationCopy, appLabel: String?, excerpt: String?): String? {
    val app = cleanAppLabel(appLabel)
    val text = cleanExcerpt(excerpt)
    return when {
        app != null && text != null -> copy.format(NotificationCopyKey.ITEM_LINE, app, text)
        else -> text ?: app
    }
}

/** Up to 3 category names, strongest first, joined like the other notification fields (" · "). */
fun problemSummaryOf(copy: NotificationCopy, signals: List<EpistemicSignal>, locale: UiLocale): String? =
    shownProblemCategories(signals).map { copy.text(problemCopyKey(it)) }.takeIf { it.isNotEmpty() }?.joinToString(separatorsFor(locale).field)

private fun fallbackTitle(copy: NotificationCopy, label: String, score: Int, appLabel: String?): String {
    val app = cleanAppLabel(appLabel)
    return if (app != null) copy.format(NotificationCopyKey.FALLBACK_TITLE, label, score, app) else copy.format(NotificationCopyKey.FALLBACK_TITLE_NO_APP, label, score)
}

/**
 * A reading nudge. Null when there is nothing to show (no valid score or no self-question): the caller then posts
 * nothing, exactly like a nudge without a template.
 */
fun nudgeNotificationContent(
    copy: NotificationCopy,
    locale: UiLocale,
    evidenceGapScore: Int?,
    signals: List<EpistemicSignal>,
    selfQuestion: String?,
    appLabel: String?,
    excerpt: String?,
): ReadingNotificationContent? {
    val score = evidenceGapScore?.takeIf { it in 0..100 } ?: return null
    val question = selfQuestion?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val label = copy.text(NotificationCopyKey.UNVERIFIED_LABEL)
    val problems = problemSummaryOf(copy, signals, locale)
    val description = copy.format(NotificationCopyKey.SCORE_DESCRIPTION, label, score)
    val text = cleanExcerpt(excerpt)
    return ReadingNotificationContent(
        itemLine = itemLineOf(copy, appLabel, excerpt),
        scoreLabel = label,
        score = score,
        scoreDescription = description,
        summary = problems,
        details = problems?.let { copy.format(NotificationCopyKey.PROBLEMS_FOUND, it) },
        question = question,
        note = copy.text(NotificationCopyKey.PRELIMINARY),
        subText = copy.text(NotificationCopyKey.PRELIMINARY_SHORT),
        fallbackTitle = fallbackTitle(copy, label, score, appLabel),
        fallbackText = if (text != null) text + nudgeQuestionSeparator(locale) + question else question,
    )
}

/**
 * A scam alert (or an alert of an unassessed result): its OWN score (the scam / suspicion score), never the
 * evidence-gap score. [reasons] is policy formatAlert's template body. Null without a valid score.
 */
fun alertNotificationContent(
    copy: NotificationCopy,
    locale: UiLocale,
    alertKind: AlertKind?,
    suspicionScore: Int?,
    reasons: String,
    appLabel: String?,
    excerpt: String?,
): ReadingNotificationContent? {
    val score = suspicionScore?.takeIf { it in 0..100 } ?: return null
    val label = copy.text(if (alertKind == AlertKind.POSSIBLE_SCAM) NotificationCopyKey.SCAM_LABEL else NotificationCopyKey.ALERT_LABEL)
    val description = copy.format(NotificationCopyKey.SCORE_DESCRIPTION, label, score)
    val body = reasons.trim().takeIf { it.isNotEmpty() }
    val text = cleanExcerpt(excerpt)
    return ReadingNotificationContent(
        itemLine = itemLineOf(copy, appLabel, excerpt),
        scoreLabel = label,
        score = score,
        scoreDescription = description,
        summary = body,
        details = body,
        question = null,
        note = copy.text(NotificationCopyKey.PRELIMINARY),
        subText = copy.text(NotificationCopyKey.PRELIMINARY_SHORT),
        fallbackTitle = fallbackTitle(copy, label, score, appLabel),
        fallbackText = listOfNotNull(text, body).joinToString(nudgeQuestionSeparator(locale)).ifEmpty { copy.text(NotificationCopyKey.PRELIMINARY) },
    )
}

package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.UiLocale

/*
 * Port of the TypeScript reference gating prompt rules.
 *
 * New-app invitations. A prompt is metadata-only UX: showing it
 * never implies reading content, and its rate limits keep the app discreet; they are not a privacy
 * boundary (the foreground gate is).
 */

const val APP_LABEL_PLACEHOLDER: String = "{AppLabel}"

val PROMPT_TEXT_TEMPLATES: Map<UiLocale, PromptText> = mapOf(
    UiLocale.EN_US to PromptText(
        title = "Allow Unbubble to scan visible content in {AppLabel}?",
        allow = "Allow",
        notNow = "Not Now",
        neverAsk = "Never Ask Again",
    ),
    UiLocale.ZH_CN to PromptText(
        title = "允许戳泡泡扫描“{AppLabel}”中的可见内容吗？",
        allow = "允许",
        notNow = "暂不",
        neverAsk = "不再询问",
    ),
)

/**
 * Default Selective Apps copy (picker), identical to the TS SELECTIVE_APPS_TEXTS.
 * `sensitiveConfirm*` is the strong warning for a WARN-tier app (messenger, SMS, email, user-listed);
 * `notSelectable*` explains a BLOCKED-tier app, which the picker shows disabled (no confirmation can enable
 * it); `presetNote` explains the pre-checked preset.
 */
data class SelectiveAppsTexts(
    val onboardingTitle: String,
    val onboardingBody: String,
    val presetNote: String,
    val appNotApproved: String,
    val sensitiveConfirmTitle: String,
    val sensitiveConfirmBody: String,
    val sensitiveConfirmAllow: String,
    val sensitiveConfirmCancel: String,
    val notSelectableTitle: String,
    val notSelectableBody: String,
)

val SELECTIVE_APPS_TEXTS: Map<UiLocale, SelectiveAppsTexts> = mapOf(
    UiLocale.EN_US to SelectiveAppsTexts(
        onboardingTitle = "Choose Apps to Monitor",
        onboardingBody = "No apps are monitored until you allow them.",
        presetNote = "Recommended news, social, video and browser apps are pre-checked. Nothing is read until you confirm.",
        appNotApproved = "Monitoring is off for this app.",
        sensitiveConfirmTitle = "This app shows private conversations",
        sensitiveConfirmBody = "Your private messages, SMS or email in this app will be read on this device. " +
            "Unbubble tries to remove sensitive details before checking the text on this device, but filtering is not guaranteed.",
        sensitiveConfirmAllow = "Allow Anyway",
        sensitiveConfirmCancel = "Cancel",
        notSelectableTitle = "This app cannot be monitored",
        notSelectableBody = "Banking, payment, investment, password, security and system apps are never read.",
    ),
    UiLocale.ZH_CN to SelectiveAppsTexts(
        onboardingTitle = "选择要监测的应用",
        onboardingBody = "在你允许之前，不会监测任何应用。",
        presetNote = "已预先勾选推荐的新闻、社交、视频和浏览器应用。在你确认之前不会读取任何内容。",
        appNotApproved = "此应用的监测已关闭。",
        sensitiveConfirmTitle = "此应用会显示私人对话",
        sensitiveConfirmBody = "此应用中的私信、短信或邮件会在本设备上被读取。戳泡泡会尽量在本设备上检查文字之前移除敏感信息，但无法保证过滤完全。",
        sensitiveConfirmAllow = "仍然允许",
        sensitiveConfirmCancel = "取消",
        notSelectableTitle = "无法监测此应用",
        notSelectableBody = "银行、支付、投资、密码、安全和系统类应用永远不会被读取。",
    ),
)

const val MAX_APP_LABEL_CODE_POINTS: Int = 40

/** Consecutive combining marks kept per run: enough for Vietnamese/Thai/Indic, not for a glyph tower. */
const val MAX_COMBINING_MARK_RUN: Int = 3

/** Format characters and lone surrogates (JS `/[\p{Cf}\p{Cs}]/gu`; Java regex is code-point based too). */
private val FORMAT_OR_LONE_SURROGATE = Regex("[\\p{Cf}\\p{Cs}]")

/** Letters that render blank (Hangul fillers, Braille blank) and are used to hide or pad a name. */
private val INVISIBLE_FILLERS = Regex("[\\u115F\\u1160\\u3164\\uFFA0\\u2800]")
private val CONTROL_OR_LINE_SEPARATORS = Regex("[\\p{Cc}\\p{Zl}\\p{Zp}]")
private val COMBINING_TOWER = Regex("(\\p{M}{$MAX_COMBINING_MARK_RUN})\\p{M}+")
private val VISIBLE = Regex("[\\p{L}\\p{N}\\p{P}\\p{S}]")

/**
 * JS `/\s+/gu` equivalent: exactly the ECMAScript WhiteSpace + LineTerminator set
 * ([isJsWhitespace]). Not `Regex("(?U)\\s+")`: the JVM accepts it but Android's ICU-backed java.util.regex
 * rejects it ("Syntax error … near index 3"), and a PatternSyntaxException in this file's static initializer would
 * crash the app (the system then unbinds the accessibility service as "crashed")
 * the first time an unselected ordinary app comes to the foreground in Selective Apps. An explicit class compiles
 * identically on both runtimes (IcuRegexCompatTest).
 */
private val WHITESPACE_RUN = Regex("[\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+")

/** ECMAScript WhiteSpace + LineTerminator code points (what `String.prototype.trim*` removes). */
private fun isJsWhitespace(c: Char): Boolean = when (c) {
    '\u0009', '\u000A', '\u000B', '\u000C', '\u000D', '\u0020', '\u00A0', '\u1680', '\u2028', '\u2029',
    '\u202F', '\u205F', '\u3000', '\uFEFF',
    -> true
    else -> c in '\u2000'..'\u200A'
}

/**
 * App labels are chosen by (possibly hostile) app authors. Delete format characters (bidi
 * overrides, zero-width), lone surrogates and blank-rendering fillers, turn control/line-separator
 * characters into spaces, collapse whitespace, cap combining-mark runs and length so a label cannot
 * rewrite, hide or overflow our own prompt. Falls back to the package name if nothing visible
 * (letter, number, punctuation or symbol) remains. Lengths are counted in code points, like
 * `Array.from` in JS.
 *
 * Unicode category tables come from the runtime (JDK / ART ICU) and may differ from V8's for
 * characters assigned in very recent Unicode versions.
 */
fun sanitizeAppLabel(label: String?, fallback: String): String {
    val cleaned = (label ?: "")
        .replace(FORMAT_OR_LONE_SURROGATE, "")
        .replace(INVISIBLE_FILLERS, "")
        .replace(CONTROL_OR_LINE_SEPARATORS, " ")
        .replace(WHITESPACE_RUN, " ")
        .trim(::isJsWhitespace)
        .replace(COMBINING_TOWER, "$1")
    val source = if (VISIBLE.containsMatchIn(cleaned)) cleaned else fallback
    val codePoints = source.codePoints().toArray()
    if (codePoints.size <= MAX_APP_LABEL_CODE_POINTS) return source
    val head = String(codePoints, 0, MAX_APP_LABEL_CODE_POINTS)
    return head.trimEnd(::isJsWhitespace) + "…"
}

/** Fills the locale template; the label is inserted literally (no pattern expansion). */
fun buildPromptText(locale: UiLocale, appLabel: String): PromptText {
    val t = PROMPT_TEXT_TEMPLATES.getValue(locale)
    return t.copy(title = t.title.replace(APP_LABEL_PLACEHOLDER, appLabel))
}

enum class PromptBudget { OK, DISABLED, APP_COOLDOWN, GLOBAL_CAP }

/**
 * Rate limit: one prompt per package per `promptCooldownMs`, and at most `globalPromptLimit`
 * prompts per `globalPromptWindowMs`. Records dated in the future count as recent (fewer prompts).
 * Records with unparsable `at` are ignored.
 */
fun checkPromptBudget(
    appId: String,
    history: List<PromptRecord>,
    nowMs: Long,
    config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG,
): PromptBudget {
    if (!config.promptsEnabled) return PromptBudget.DISABLED
    var recentGlobal = 0
    for (r in history) {
        val at = IsoTime.parseMillis(r.at) ?: continue
        val elapsed = nowMs - at
        if (r.appId == appId && elapsed < config.promptCooldownMs) return PromptBudget.APP_COOLDOWN
        if (elapsed < config.globalPromptWindowMs) recentGlobal++
    }
    return if (recentGlobal >= config.globalPromptLimit) PromptBudget.GLOBAL_CAP else PromptBudget.OK
}

/** Max retained prompt records; history is local app-usage metadata, so keep it minimal. */
const val MAX_PROMPT_HISTORY: Int = 64

/** Appends a shown prompt and drops records that no longer affect any rate limit. Returns a new list. */
fun recordPromptShown(
    history: List<PromptRecord>,
    appId: String,
    now: String,
    config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG,
): List<PromptRecord> {
    val nowMs = IsoTime.parseMillis(now) ?: return history.toList()
    val horizon = maxOf(config.promptCooldownMs, config.globalPromptWindowMs)
    val kept = history.filter { r ->
        val at = IsoTime.parseMillis(r.at)
        at != null && nowMs - at < horizon
    }
    return (kept + PromptRecord(appId, now)).takeLast(MAX_PROMPT_HISTORY)
}

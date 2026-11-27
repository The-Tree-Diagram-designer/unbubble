package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference detect-util.ts: shared pieces of the redaction detectors.
 * Detectors run on the detection view (RedactView.kt), so they never see line breaks.
 */

internal interface Detector {
    val kind: RedactionKind
    val name: String

    fun find(text: Subject): List<TextRange>
}

internal class FnDetector(
    override val kind: RedactionKind,
    override val name: String,
    private val fn: (Subject) -> List<TextRange>,
) : Detector {
    override fun find(text: Subject): List<TextRange> = fn(text)
}

private const val TRAILING_PUNCT = ".,;:!?)]}'\""

/** TS `value.replace(/[.,;:!?)\]}'"]+$/, '')`: drops the trailing run of sentence punctuation. */
internal fun stripTrailingPunct(s: String): String {
    var e = s.length
    while (e > 0 && TRAILING_PUNCT.indexOf(s[e - 1]) >= 0) e--
    return if (e == s.length) s else s.substring(0, e)
}

private val TOKENS: List<String> = RedactionKind.entries.map { it.token }

/** A value that starts with a redaction token (keeps redaction idempotent). */
internal fun isToken(s: String): Boolean = TOKENS.any { s.startsWith(it) }

internal fun digitsOf(s: String): String = buildString { for (c in s) if (c in '0'..'9') append(c) }

internal fun bounded(m: JsMatch, text: String): TextRange? =
    if (boundedLeft(text, m.index) && boundedRight(text, m.end)) TextRange(m.index, m.end) else null

/** Shrinks a value range so trailing sentence punctuation stays visible ("...?token=abc." keeps the "."). */
internal fun trimTrailingPunct(range: TextRange, value: String): TextRange =
    TextRange(range.start, range.start + stripTrailingPunct(value).length)

/**
 * Free-form values (passwords, URL parameter values) are matched with a bounded quantifier
 * `{1,MAX_VALUE_SCAN}`; accepted values are then extended to the end of their run.
 */
internal const val MAX_VALUE_SCAN: Int = 256

internal class ExtendedValue(val value: String, val range: TextRange)

/** TS `extendValue`; [more] is the character class of the sticky "one or more value characters" regex. */
internal inline fun extendValue(text: String, start: Int, value: String, more: (Char) -> Boolean): ExtendedValue {
    var end = start + value.length
    if (value.length >= MAX_VALUE_SCAN) {
        while (end < text.length && more(text[end])) end++
    }
    return ExtendedValue(text.jsSlice(start, end), TextRange(start, end))
}

/** A currency right before a number makes it an amount (scam signal), never a code or account. */
internal val CURRENCY_BEFORE_RE = JsRegex("""(?=[$¥€£₹₩₽uUrRcCeEgGhHjJaA人美港])(?:[$¥€£₹₩₽]|usd|rmb|cny|eur|gbp|hkd|jpy|aud|cad|usdt|人民币|美元|港币) ?\z""",
    ignoreCase = true,
    start = startsWithOneOf("${'$'}¥€£₹₩₽uUrRcCeEgGhHjJaA人美港"),
)

/** Units after a number make it an amount or a quantity ("5000元", "300 points"), not an identifier. */
internal val AMOUNT_UNIT_AFTER_RE = JsRegex(
    """^ ?(?:元|块|万|千|百|美元|港币|dollars?(?![A-Za-z])|bucks(?![A-Za-z])|usdt?(?![A-Za-z])|rmb|cny|btc|eth|%|points?(?![A-Za-z])|pts|miles|units?(?![A-Za-z])|items?(?![A-Za-z])|积分|件|个|张|次|人)""",
    ignoreCase = true,
)

/** Number of switches between ASCII letters and digits, ignoring every other character. */
internal fun letterDigitSwitches(s: String): Int {
    var n = 0
    var prev = 0 // 0 none, 1 letter, 2 digit
    for (ch in s) {
        val c = ch.code
        val cls = if (isAsciiDigitCode(c)) 2 else if (isAsciiLetterCode(c)) 1 else 0
        if (cls == 0) continue
        if (prev != 0 && cls != prev) n++
        prev = cls
    }
    return n
}

/** TS `/^(?:19|20)[0-9]{2}$/`. */
internal fun isYear(s: String): Boolean =
    s.length == 4 && (s.startsWith("19") || s.startsWith("20")) && s[2] in '0'..'9' && s[3] in '0'..'9'

internal fun isAllAsciiLetters(s: String): Boolean = s.isNotEmpty() && s.all { isAsciiLetterCode(it.code) }

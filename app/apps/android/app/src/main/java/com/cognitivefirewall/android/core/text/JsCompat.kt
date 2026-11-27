package com.cognitivefirewall.android.core.text

import java.util.regex.Matcher
import java.util.regex.Pattern

/*
 * JavaScript-compatibility layer for the port of the TypeScript reference
 * text module. The reference relies on a few JS semantics that java.util.regex / kotlin.String do
 * not share; everything that differs is pinned down here so the detectors can be ported line by
 * line:
 *
 * - JS regexes without the `u` flag match UTF-16 CODE UNITS, java.util.regex matches code points
 *   (a negated class consumes a whole surrogate pair, `{0,8}` counts code points). [Subject] masks
 *   every surrogate code unit with a BMP private-use placeholder of the same length before
 *   matching, and groups are cut from the unmasked text by index, so offsets, counts and captured
 *   values are exactly the JS ones. No ported pattern names a surrogate or private-use range.
 * - JS `$` (no `m` flag) is "end of input"; Java `$` also matches before a final line terminator.
 *   Ported patterns use `\z`.
 * - JS case-insensitive matching without `u` never folds a non-ASCII character to ASCII; Java
 *   CASE_INSENSITIVE without UNICODE_CASE is ASCII-only on the JVM. Every ported `i` pattern has
 *   only ASCII cased letters, so both agree there. Android's ICU-backed java.util.regex ignores
 *   UNICODE_CASE and folds Unicode case fully under CASE_INSENSITIVE (sharp s matches "ss"), so the
 *   claim prefilter never uses the flag: it lowercases an `i` source and matches it on an
 *   ASCII-lowered subject ([JsRegex] `asciiLowerSubject`, javaRegexSource in ClaimLikenessDenyList.kt).
 * - JS `String.prototype.trim`, `slice`, `charCodeAt` (NaN out of range) are mirrored by
 *   [jsTrim], [jsSlice] and [codeAt] (-1 out of range).
 *
 * Java's backtracking engine recurses once per iteration of a variable-length group repetition,
 * so unbounded `(?:…)*` groups were either rewritten as exact code (email domains, digit runs) or
 * made possessive where nothing follows them (no observable difference).
 *
 * Performance-only devices, each argued exact where it is used and checked by the vectors and the
 * differential corpus: [StartFilter] (anchored attempts only where a match can start),
 * `scanLeftBounded` (skip retries that the boundary check must reject), `scanTailValue` (measure a
 * trailing value class in code) and implied first-character lookaheads.
 */

/** UTF-16 code unit at [i], or -1 when out of range (JS `charCodeAt` -> NaN, `charAt` -> ''). */
internal fun String.codeAt(i: Int): Int = if (i in 0 until length) this[i].code else -1

/** JS `String.prototype.slice`: negative indices count from the end; everything is clamped. */
internal fun String.jsSlice(start: Int, end: Int = length): String {
    val len = length
    val from = if (start < 0) maxOf(len + start, 0) else minOf(start, len)
    val to = if (end < 0) maxOf(len + end, 0) else minOf(end, len)
    return if (from >= to) "" else substring(from, to)
}

/** JS WhiteSpace + LineTerminator, i.e. what `String.prototype.trim` removes. */
internal fun isJsWhitespace(c: Int): Boolean = when (c) {
    0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0xA0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF -> true
    else -> c in 0x2000..0x200A
}

/** JS `String.prototype.trim` (Kotlin `trim()` uses a different whitespace set). */
internal fun String.jsTrim(): String {
    var s = 0
    var e = length
    while (s < e && isJsWhitespace(this[s].code)) s++
    while (e > s && isJsWhitespace(this[e - 1].code)) e--
    return if (s == 0 && e == length) this else substring(s, e)
}

internal fun isAsciiDigitCode(c: Int): Boolean = c in 0x30..0x39

internal fun isAsciiLetterCode(c: Int): Boolean = c in 0x41..0x5A || c in 0x61..0x7A

private const val HIGH_PLACEHOLDER = '\uE000'
private const val LOW_PLACEHOLDER = '\uE001'

/** Same-length copy of [s] with surrogate code units replaced by BMP placeholders (see file header). */
internal fun maskSurrogates(s: String): String {
    var i = 0
    while (i < s.length && !s[i].isSurrogate()) i++
    if (i == s.length) return s
    val chars = s.toCharArray()
    for (k in i until chars.size) {
        val c = chars[k]
        if (c.isHighSurrogate()) chars[k] = HIGH_PLACEHOLDER else if (c.isLowSurrogate()) chars[k] = LOW_PLACEHOLDER
    }
    return String(chars)
}

/** [s] with ASCII `A-Z` lowered and nothing else changed (same length and indices). */
internal fun asciiLower(s: String): String {
    var i = 0
    while (i < s.length && s[i] !in 'A'..'Z') i++
    if (i == s.length) return s
    val chars = s.toCharArray()
    for (k in i until chars.size) if (chars[k] in 'A'..'Z') chars[k] = chars[k] + 0x20
    return String(chars)
}

/** Text prepared once for code-unit regex matching (masked copy + the original for captures). */
internal class Subject(val raw: String) {
    val masked: String = maskSurrogates(raw)
    val length: Int get() = raw.length
    private var lowered: String? = null

    /** [masked] with ASCII letters lowered: what a [JsRegex] with `asciiLowerSubject` matches (computed once). */
    val maskedAsciiLower: String get() = lowered ?: asciiLower(masked).also { lowered = it }
}

/**
 * A NECESSARY condition for a match of one regex to start at `p` of the (masked) text. With a
 * filter, "find the leftmost match at or after `from`" becomes "anchored attempt at every
 * position the filter admits, left to right": the same leftmost match, without java.util.regex's
 * per-position overhead on positions that cannot start one. A filter must never reject a
 * position where the pattern can match (each one documents why it is implied).
 */
internal fun interface StartFilter {
    fun canStart(s: String, p: Int): Boolean
}

/** BMP character set with an ASCII fast path. */
internal class CharSet(chars: CharSequence) {
    private val ascii = BooleanArray(128)
    private val other: CharArray

    init {
        val rest = StringBuilder()
        for (c in chars) if (c.code < 128) ascii[c.code] = true else rest.append(c)
        other = rest.toString().toCharArray().also { it.sort() }
    }

    operator fun contains(code: Int): Boolean =
        if (code in 0..127) ascii[code] else code >= 0 && other.binarySearch(code.toChar()) >= 0
}

internal const val DIGITS = "0123456789"
internal const val ASCII_LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

/** Filter for patterns whose first character is one of [chars]. */
internal fun startsWithOneOf(chars: String): StartFilter {
    val set = CharSet(chars)
    return StartFilter { s, p -> p < s.length && s[p].code in set }
}

/**
 * A compiled reference regex. Patterns are immutable and thread-safe; matchers are per call.
 *
 * [asciiLowerSubject]: the pattern is matched against the subject with ASCII `A-Z` lowered (same length and indices;
 * captures still come from the original text). With a source whose ASCII letters are lowered too (javaRegexSource
 * `foldAsciiCase`), that is exactly ASCII-only case-insensitive matching, the JS `i` semantics without `u`, without the
 * engine's CASE_INSENSITIVE flag (which Android's ICU applies with full Unicode case folding).
 */
internal class JsRegex(
    source: String,
    ignoreCase: Boolean = false,
    private val start: StartFilter? = null,
    private val asciiLowerSubject: Boolean = false,
) {
    val pattern: Pattern = Pattern.compile(source, if (ignoreCase) Pattern.CASE_INSENSITIVE else 0)

    /** JS `re.test(s)` on a non-global regex. */
    fun test(s: String): Boolean = testMasked(maskSurrogates(s).let { if (asciiLowerSubject) asciiLower(it) else it })

    fun test(s: Subject): Boolean = testMasked(s.matchForm())

    private fun Subject.matchForm(): String = if (asciiLowerSubject) maskedAsciiLower else masked

    private fun testMasked(masked: String): Boolean {
        val filter = start ?: return pattern.matcher(masked).find()
        var m: Matcher? = null
        for (p in 0..masked.length) {
            if (!filter.canStart(masked, p)) continue
            val mm = m ?: anchoredMatcher(masked).also { m = it }
            mm.region(p, masked.length)
            if (mm.lookingAt()) return true
        }
        return false
    }

    private fun anchoredMatcher(masked: String): Matcher =
        pattern.matcher(masked).useTransparentBounds(true).useAnchoringBounds(false)

    fun matcher(s: Subject): JsMatcher {
        val form = s.matchForm()
        return if (start == null) JsMatcher(pattern.matcher(form), s.raw, form, null) else JsMatcher(anchoredMatcher(form), s.raw, form, start)
    }
}

/** Snapshot of one match; values are cut from the unmasked text. */
internal class JsMatch(private val raw: String, private val bounds: IntArray) {
    val index: Int get() = bounds[0]
    val end: Int get() = bounds[1]
    val value: String get() = raw.substring(bounds[0], bounds[1])

    /** JS `m[i]` (null when the group did not participate). */
    fun group(i: Int): String? {
        val s = bounds[2 * i]
        return if (s < 0) null else raw.substring(s, bounds[2 * i + 1])
    }
}

internal class JsMatcher(
    private val m: Matcher,
    private val raw: String,
    private val masked: String,
    private val start: StartFilter?,
) {
    /** JS `exec` of a global regex with `lastIndex = from` (null past the end, like JS). */
    fun find(from: Int): JsMatch? {
        if (from < 0 || from > raw.length) return null
        val filter = start
        if (filter == null) {
            if (!m.find(from)) return null
            return snapshot()
        }
        for (p in from..raw.length) {
            if (!filter.canStart(masked, p)) continue
            m.region(p, raw.length)
            if (m.lookingAt()) return snapshot()
        }
        return null
    }

    private fun snapshot(): JsMatch {
        val n = m.groupCount()
        val b = IntArray(2 * (n + 1))
        for (g in 0..n) {
            b[2 * g] = m.start(g)
            b[2 * g + 1] = m.end(g)
        }
        return JsMatch(raw, b)
    }
}

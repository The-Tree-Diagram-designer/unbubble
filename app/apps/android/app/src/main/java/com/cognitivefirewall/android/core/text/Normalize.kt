package com.cognitivefirewall.android.core.text

import java.text.Normalizer

/*
 * Port of the TypeScript reference normalize.ts. Text normalization shared by caption
 * assembly, redaction, segmentation and hashing. The TS reference uses regexes over explicit
 * code-point ranges; they are implemented here as single-pass scans with the same tables and the
 * same order of steps (each step sees the output of the previous one).
 */

/** Languages the claim pipeline distinguishes; anything else is UND (undetermined). */
enum class TextLanguage(val wire: String) {
    ZH("zh"),
    EN("en"),
    UND("und"),
    ;

    companion object {
        /** Wire value -> language; unknown or null -> [UND]. */
        fun fromWire(value: String?): TextLanguage = entries.firstOrNull { it.wire == value } ?: UND
    }
}

/** BMP invisible format characters (TS `INVISIBLE_RE`, BMP part). */
private fun isInvisibleBmp(c: Int): Boolean = when (c) {
    0x00AD, 0x034F, 0x061C, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x3164, 0xFEFF, 0xFFA0 -> true
    else -> c in 0x180B..0x180F || c in 0x200B..0x200F || c in 0x202A..0x202E || c in 0x2060..0x206F ||
        c in 0xFE00..0xFE0F || c in 0xFFF9..0xFFFB
}

/**
 * Length (0, 1 or 2 code units) of an invisible character starting at [i]: the BMP set, or the
 * astral ones as surrogate pairs (U+E0000-E007F tags, U+E0100-E01EF variation selectors,
 * U+1D173-1D17A, U+1BCA0-1BCA3), exactly like the JS code-unit regex.
 */
private fun invisibleLength(s: String, i: Int): Int {
    val c = s[i].code
    if (isInvisibleBmp(c)) return 1
    val n = s.codeAt(i + 1)
    return when {
        c == 0xDB40 && (n in 0xDC00..0xDC7F || n in 0xDD00..0xDDEF) -> 2
        c == 0xD834 && n in 0xDD73..0xDD7A -> 2
        c == 0xD82F && n in 0xDCA0..0xDCA3 -> 2
        else -> 0
    }
}

private fun stripInvisible(s: String): String {
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val n = invisibleLength(s, i)
        if (n > 0) {
            i += n
        } else {
            sb.append(s[i])
            i++
        }
    }
    return sb.toString()
}

/** `\r\n|[\r\u0085\u2028\u2029]` -> `\n`. */
private fun unifyLineBreaks(s: String): String {
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            c == '\r' && s.codeAt(i + 1) == 0x0A -> {
                sb.append('\n')
                i += 2
                continue
            }
            c == '\r' || c == '\u0085' || c == '\u2028' || c == '\u2029' -> sb.append('\n')
            else -> sb.append(c)
        }
        i++
    }
    return sb.toString()
}

private inline fun mapChars(s: String, f: (Char) -> Char?): String {
    val sb = StringBuilder(s.length)
    for (c in s) {
        val r = f(c)
        if (r != null) sb.append(r)
    }
    return sb.toString()
}

/** C0/C1 controls other than tab-likes and `\n` (TS `CONTROL_RE`), plus DEL. */
private fun isRemovedControl(c: Int): Boolean = c in 0x00..0x08 || c in 0x0E..0x1F || c in 0x7F..0x9F

/** Every Unicode White_Space code point except line breaks (TS `HSPACE_RUN_RE` class). */
internal fun isHSpace(c: Int): Boolean = c == 0x20 || c == 0xA0 || c == 0x1680 || c in 0x2000..0x200A || c == 0x202F || c == 0x205F || c == 0x3000

/** Hyphen look-alikes (TS `DASH_RE`); the em dash U+2014 is kept (Chinese punctuation). */
private fun isDashLike(c: Int): Boolean = c in 0x2010..0x2013 || c == 0x2212 || c == 0xFE63 || c == 0xFF0D

/** Collapses each run of horizontal whitespace to one ASCII space. */
internal fun collapseHSpace(s: String): String {
    val sb = StringBuilder(s.length)
    var inRun = false
    for (c in s) {
        if (isHSpace(c.code)) {
            if (!inRun) sb.append(' ')
            inRun = true
        } else {
            sb.append(c)
            inRun = false
        }
    }
    return sb.toString()
}

/**
 * NFKC (full-width ASCII -> ASCII, `…` -> `...`, `①` -> `1`), strips invisible/bidi controls,
 * unifies dashes, collapses whitespace and trims. Idempotent. With [keepLineBreaks] single line
 * breaks survive and blank lines are dropped.
 */
fun normalizeText(input: String, keepLineBreaks: Boolean = false): String {
    var s = unifyLineBreaks(input)
    s = mapChars(s) { c -> if (c == '\t' || c == '\u000B' || c == '\u000C') ' ' else c }
    s = stripInvisible(s)
    s = mapChars(s) { c -> if (isRemovedControl(c.code)) null else c }
    s = Normalizer.normalize(s, Normalizer.Form.NFKC)
    s = stripInvisible(s)
    s = mapChars(s) { c -> if (isDashLike(c.code)) '-' else c }
    if (!keepLineBreaks) return collapseHSpace(s.replace('\n', ' ')).jsTrim()
    return collapseHSpace(s)
        .split('\n')
        .map { it.jsTrim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")
}

/** `\p{P}` or `\p{S}` (by code point, like the TS `u` regex). Unicode data = the runtime's. */
internal fun isPunctOrSymbol(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
    Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
    Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
    Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL,
    -> true
    else -> false
}

/**
 * A sorted set of code point ranges decoded from a generated table (UnicodeLetterNumber.kt: base-36 `start` or
 * `start-(end-start)`, comma-separated). Immutable; lookups are a binary search.
 */
internal class CodePointRanges(encoded: String) {
    private val starts: IntArray
    private val ends: IntArray

    init {
        val parts = encoded.split(',')
        starts = IntArray(parts.size)
        ends = IntArray(parts.size)
        for ((k, p) in parts.withIndex()) {
            val dash = p.indexOf('-')
            val start = (if (dash < 0) p else p.substring(0, dash)).toInt(36)
            starts[k] = start
            ends[k] = if (dash < 0) start else start + p.substring(dash + 1).toInt(36)
            require(ends[k] >= start && (k == 0 || start > ends[k - 1] + 1)) { "code point ranges must be sorted, disjoint and maximal" }
        }
    }

    val size: Int get() = starts.size

    fun start(k: Int): Int = starts[k]

    fun end(k: Int): Int = ends[k]

    operator fun contains(cp: Int): Boolean {
        var lo = 0
        var hi = starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                cp < starts[mid] -> hi = mid - 1
                cp > ends[mid] -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }
}

/** The reference's `\p{L}` and `\p{N}` ([LETTER_NUMBER_UNICODE_VERSION]), independent of the platform's Unicode tables. */
internal val UNICODE_LETTERS: CodePointRanges = CodePointRanges(LETTER_RANGES)
internal val UNICODE_NUMBERS: CodePointRanges = CodePointRanges(NUMBER_RANGES)

/** TS `/\p{L}/u` for one code point (ASCII fast path; the table otherwise, see UnicodeLetterNumber.kt). */
internal fun isLetterCp(cp: Int): Boolean = if (cp < 0x80) isAsciiLetterCode(cp) else cp in UNICODE_LETTERS

/** TS `/\p{N}/u` for one code point. */
internal fun isNumberCp(cp: Int): Boolean = if (cp < 0x80) isAsciiDigitCode(cp) else cp in UNICODE_NUMBERS

/**
 * `\p{L}` or `\p{N}` (by code point), as the reference's runtime classifies it: from the generated table, not
 * java.lang.Character, whose Unicode version is the JDK's on the JVM and the device ICU's on Android (both lag the
 * reference, so e.g. CJK ext H/I/J and U+9FFD-9FFF would be "no letter" and flip claim-prefilter and segmentation results).
 */
internal fun isLetterOrNumber(cp: Int): Boolean = isLetterCp(cp) || isNumberCp(cp)

/** TS `/[\p{L}\p{N}]/u.test(s)`. */
internal fun hasLetterOrNumber(s: String): Boolean {
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        if (isLetterOrNumber(cp)) return true
        i += Character.charCount(cp)
    }
    return false
}

/** TS `s.replace(/[\p{P}\p{S}]+/gu, ' ')`. */
private fun punctSymbolRunsToSpace(s: String): String {
    val sb = StringBuilder(s.length)
    var inRun = false
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        val n = Character.charCount(cp)
        if (isPunctOrSymbol(cp)) {
            if (!inRun) sb.append(' ')
            inRun = true
        } else {
            sb.append(s, i, i + n)
            inRun = false
        }
        i += n
    }
    return sb.toString()
}

/** Unicode Case_Ignorable (approximation by category + the Word_Break MidLetter/MidNumLet/Single_Quote set). */
private fun isCaseIgnorable(cp: Int): Boolean {
    when (cp) {
        0x27, 0x2E, 0x3A, 0x5E, 0x60, 0xA8, 0xAD, 0xAF, 0xB4, 0xB7, 0xB8, 0x387, 0x55F, 0x5F4, 0x2018, 0x2019, 0x2024, 0x2027,
        0xFE13, 0xFE52, 0xFE55, 0xFF07, 0xFF0E, 0xFF1A,
        -> return true
    }
    return when (Character.getType(cp).toByte()) {
        Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT, Character.MODIFIER_LETTER, Character.MODIFIER_SYMBOL -> true
        else -> false
    }
}

private fun isCased(cp: Int): Boolean = Character.isLowerCase(cp) || Character.isUpperCase(cp) || Character.isTitleCase(cp)

/**
 * Unicode Final_Sigma: a cased letter before (skipping case-ignorables) and none after. JS (ICU)
 * implements it this way; java.lang.String.toLowerCase instead looks for any cased letter in the
 * same word, so "…678Σ" would lowercase to "ς" on the JVM but "σ" in the reference.
 */
private fun isFinalSigma(s: String, at: Int): Boolean {
    var i = at
    var before = false
    while (i > 0) {
        val cp = s.codePointBefore(i)
        i -= Character.charCount(cp)
        if (isCaseIgnorable(cp)) continue
        before = isCased(cp)
        break
    }
    if (!before) return false
    var j = at + 1
    while (j < s.length) {
        val cp = s.codePointAt(j)
        j += Character.charCount(cp)
        if (isCaseIgnorable(cp)) continue
        return !isCased(cp)
    }
    return true
}

/**
 * Root-locale full lowercase like JS `String.prototype.toLowerCase`: per-code-point simple
 * mappings plus the only unconditional/context special cases (U+0130 -> "i\u0307", Final_Sigma).
 */
internal fun jsLowerCase(s: String): String {
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        when (cp) {
            0x0130 -> sb.append("i\u0307")
            0x03A3 -> sb.append(if (isFinalSigma(s, i)) 'ς' else 'σ')
            else -> sb.appendCodePoint(Character.toLowerCase(cp))
        }
        i += Character.charCount(cp)
    }
    return sb.toString()
}

/**
 * Key form for hashing and de-duplication: [normalizeText] + root-locale lowercase, punctuation
 * and symbols (incl. emoji, currency signs) become spaces, and spaces next to CJK characters are
 * dropped so OCR spacing jitter ("你 好" vs "你好") yields the same key. Idempotent.
 */
fun normalizeForKey(input: String): String {
    val lowered = Normalizer.normalize(jsLowerCase(normalizeText(input)), Normalizer.Form.NFKC)
    val spaced = collapseHSpace(punctSymbolRunsToSpace(lowered)).jsTrim()
    val sb = StringBuilder(spaced.length)
    for (i in spaced.indices) {
        val ch = spaced[i].code
        if (ch == 0x20 && (isCjkCodeUnit(spaced.codeAt(i - 1)) || isCjkCodeUnit(spaced.codeAt(i + 1)))) continue
        sb.append(spaced[i])
    }
    return sb.toString()
}

/** Han ideographs (BMP blocks), CJK punctuation, kana, Hangul and full-width forms. -1 (absent) is not CJK. */
fun isCjkCodeUnit(code: Int): Boolean =
    code in 0x2E80..0x9FFF || // radicals, CJK punctuation, kana, Han
        code in 0xAC00..0xD7AF || // Hangul syllables
        code in 0xF900..0xFAFF || // compatibility ideographs
        code in 0xFF00..0xFFEF || // half/full-width forms
        code in 0xD800..0xDBFF // high surrogate: treat astral Han (ext B+) as CJK

private fun isHan(cp: Int): Boolean = cp in 0x3400..0x4DBF || cp in 0x4E00..0x9FFF || cp in 0xF900..0xFAFF || cp in 0x20000..0x323AF

/**
 * Script-ratio heuristic, not a language model: Han share >= 25% of letters => ZH; otherwise
 * >= 2 Latin letters => EN; kana- or Hangul-dominated text and text without letters => UND.
 */
fun detectLanguage(input: String): TextLanguage {
    var han = 0
    var latin = 0
    var kana = 0
    var hangul = 0
    var i = 0
    while (i < input.length) {
        val cp = input.codePointAt(i)
        i += Character.charCount(cp)
        if (isHan(cp)) {
            han++
        } else if (cp in 0x41..0x5A || cp in 0x61..0x7A || (cp in 0xC0..0x24F && cp != 0xD7 && cp != 0xF7)) {
            latin++
        } else if (cp in 0x3040..0x30FF || cp in 0x31F0..0x31FF || cp in 0xFF66..0xFF9D) {
            kana++
        } else if (cp in 0xAC00..0xD7AF || cp in 0x1100..0x11FF || cp in 0x3130..0x318F) {
            hangul++
        }
    }
    val letters = han + latin + kana + hangul
    if (letters == 0) return TextLanguage.UND
    if (kana >= 2 && kana * 10 >= han + kana) return TextLanguage.UND
    if (hangul >= 2 && hangul * 10 >= letters * 3) return TextLanguage.UND
    if (han > 0 && han * 4 >= han + latin) return TextLanguage.ZH
    if (latin >= 2) return TextLanguage.EN
    return TextLanguage.UND
}

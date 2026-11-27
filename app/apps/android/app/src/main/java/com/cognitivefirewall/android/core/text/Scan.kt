package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference scan helpers: regex scanning helpers that avoid lookbehind and
 * `\b`. Token boundaries are checked in code: a value is bounded when the neighbouring code unit
 * is not an ASCII letter/digit, so CJK characters count as boundaries ("验证码482913").
 */

/** Half-open range of UTF-16 code units. */
data class TextRange(val start: Int, val end: Int)

fun isAsciiAlnumCode(code: Int): Boolean = code in 0x30..0x39 || code in 0x41..0x5A || code in 0x61..0x7A

/** True when the code unit before [start] is absent or not an ASCII letter/digit. */
internal fun boundedLeft(text: String, start: Int): Boolean = start <= 0 || !isAsciiAlnumCode(text.codeAt(start - 1))

/** True when the code unit at [end] is absent or not an ASCII letter/digit. */
internal fun boundedRight(text: String, end: Int): Boolean = end >= text.length || !isAsciiAlnumCode(text.codeAt(end))

/**
 * Runs a global regex; [accept] maps a match to the range to redact or null. A rejected match is
 * retried one code unit later, which is how boundary checks replace lookbehind.
 */
internal inline fun scan(re: JsRegex, text: Subject, accept: (JsMatch) -> TextRange?): List<TextRange> {
    val out = ArrayList<TextRange>()
    val matcher = re.matcher(text)
    var from = 0
    while (true) {
        val m = matcher.find(from) ?: break
        val r = accept(m)
        if (r != null && r.end > r.start) {
            out += r
            from = maxOf(m.end, r.end)
        } else {
            from = m.index + 1
        }
    }
    return out
}

/**
 * [scan] for detectors whose [accept] rejects EVERY match that is not [boundedLeft] (it checks
 * `boundedLeft`/`bounded` unconditionally). After a rejection at `i` the reference retries at
 * `i + 1, i + 2, …`; every retry that starts after an ASCII letter/digit is rejected again, so
 * the scan resumes at the first position whose predecessor is not one. Same output, but a long
 * alphanumeric run costs one regex attempt instead of one per code unit.
 */
internal inline fun scanLeftBounded(re: JsRegex, text: Subject, accept: (JsMatch) -> TextRange?): List<TextRange> {
    val out = ArrayList<TextRange>()
    val matcher = re.matcher(text)
    val raw = text.raw
    var from = 0
    while (true) {
        val m = matcher.find(from) ?: break
        val r = accept(m)
        if (r != null && r.end > r.start) {
            out += r
            from = maxOf(m.end, r.end)
        } else {
            var p = m.index + 1
            while (p <= raw.length && isAsciiAlnumCode(raw[p - 1].code)) p++
            from = p
        }
    }
    return out
}

/**
 * [scan] for a reference regex `P([V]{1,max})` whose value class ends the pattern, compiled here as
 * `P(?=[V])`. The engine reaches the same first successful path (the value needs one V character
 * either way), and greedy `{1,max}` with nothing after it then takes exactly the run of V
 * characters capped at [max], which is measured in code ([isValueChar] must equal V on UTF-16
 * code units). [accept] receives the value bounds; retry/advance use the full reference match end.
 */
internal inline fun scanTailValue(
    re: JsRegex,
    text: Subject,
    max: Int,
    isValueChar: (Char) -> Boolean,
    accept: (m: JsMatch, valueStart: Int, valueEnd: Int) -> TextRange?,
): List<TextRange> {
    val out = ArrayList<TextRange>()
    val matcher = re.matcher(text)
    val raw = text.raw
    var from = 0
    while (true) {
        val m = matcher.find(from) ?: break
        val valueStart = m.end
        var valueEnd = valueStart
        while (valueEnd < raw.length && valueEnd - valueStart < max && isValueChar(raw[valueEnd])) valueEnd++
        val r = accept(m, valueStart, valueEnd)
        if (r != null && r.end > r.start) {
            out += r
            from = maxOf(valueEnd, r.end)
        } else {
            from = m.index + 1
        }
    }
    return out
}

/** Range of a capture that ends exactly where the whole match ends (the usual "value last" layout). */
internal fun tailRange(m: JsMatch, value: String): TextRange {
    val end = m.end
    return TextRange(end - value.length, end)
}

/** Replaces non-overlapping ranges with [token] (overlapping later ranges are skipped). */
internal fun applyRanges(text: String, ranges: List<TextRange>, token: String): String {
    val sorted = ranges.sortedBy { it.start }
    val sb = StringBuilder(text.length)
    var pos = 0
    for (r in sorted) {
        if (r.start < pos) continue
        sb.append(text, pos, r.start).append(token)
        pos = r.end
    }
    sb.append(text, pos, text.length)
    return sb.toString()
}

private const val REGEX_SPECIALS = ".*+?^\${}()|[]\\/"

/** TS `w.replace(/[.*+?^${}()|[\]\\/]/g, '\\$&')`. */
internal fun escapeRegex(word: String): String = buildString {
    for (c in word) {
        if (REGEX_SPECIALS.indexOf(c) >= 0) append('\\')
        append(c)
    }
}

/**
 * `(?:w1|w2|…)` with the words sorted longest first (stable, like the TS `sort`). It is preceded
 * by a lookahead on the possible first characters (both ASCII cases): every alternative starts
 * with one of them, so the lookahead is implied and changes no match; it only lets
 * java.util.regex reject most positions with one class test instead of trying every word.
 */
internal fun alternation(words: List<String>): String {
    val sorted = words.sortedByDescending { it.length }
    return firstCharLookahead(sorted) + "(?:" + sorted.joinToString("|") { escapeRegex(it) } + ")"
}

/**
 * `(?=[c1c2…])` over the first characters of [alternatives] (both ASCII cases). Placed right
 * before an alternation whose every branch starts with one of them, it is implied by that
 * alternation and changes no match (performance only).
 */
internal fun firstCharLookahead(alternatives: List<String>): String {
    val first = LinkedHashSet<Char>()
    for (w in alternatives) {
        val c = w[0]
        first += c
        if (c in 'a'..'z') first += c.uppercaseChar()
        if (c in 'A'..'Z') first += c.lowercaseChar()
    }
    val cls = buildString {
        for (c in first) {
            if (c == '\\' || c == '^' || c == '-' || c == '[' || c == ']' || c == '&') append('\\')
            append(c)
        }
    }
    return "(?=[$cls])"
}

/** Keyword alternation: Latin keywords need non-letter neighbours, CJK keywords do not (TS `keywordSource`). */
internal fun keywordSource(latin: List<String>, cjk: List<String>): String {
    val parts = ArrayList<String>()
    if (latin.isNotEmpty()) parts += "(?:^|[^A-Za-z])" + alternation(latin) + "(?![A-Za-z])"
    if (cjk.isNotEmpty()) parts += alternation(cjk)
    return "(?:" + parts.joinToString("|") + ")"
}

private fun firstChars(words: List<String>, bothCases: Boolean): String = buildString {
    for (w in words) {
        val c = w[0]
        append(c)
        if (bothCases && c in 'a'..'z') append(c.uppercaseChar())
        if (bothCases && c in 'A'..'Z') append(c.lowercaseChar())
    }
}

/**
 * [StartFilter] for a pattern that begins with `(?:(?:^|B)L…|C…)`: a Latin word (first character
 * in [latinFirst]) at the start of the text or after one boundary character (a character that is
 * not [isWordChar]), or a CJK word (first character in [cjkFirst]) anywhere. Every match of such a
 * pattern starts at a position this admits.
 */
internal class KeywordStart private constructor(
    private val latin: WordStarts,
    private val cjk: WordStarts,
    private val isWordChar: (Int) -> Boolean,
) : StartFilter {
    constructor(latinFirst: String, cjkFirst: String, isWordChar: (Int) -> Boolean = ::isAsciiLetterCode) :
        this(WordStarts.firstChars(latinFirst), WordStarts.firstChars(cjkFirst), isWordChar)

    override fun canStart(s: String, p: Int): Boolean {
        if (p >= s.length) return false
        if (cjk.startsAt(s, p)) return true
        if (latin.isEmpty) return false
        if (p == 0 && latin.startsAt(s, 0)) return true
        return !isWordChar(s[p].code) && latin.startsAt(s, p + 1)
    }

    companion object {
        /** For case-insensitive [keywordSource] patterns: a word can only start with one of the words' (ASCII-folded) two-character prefixes. */
        fun of(latin: List<String>, cjk: List<String>): KeywordStart =
            KeywordStart(WordStarts.ofWords(latin), WordStarts.ofWords(cjk), ::isAsciiLetterCode)
    }
}

/** ASCII case fold (java.util.regex CASE_INSENSITIVE without UNICODE_CASE folds ASCII only). */
private fun foldAscii(c: Int): Int = if (c in 0x41..0x5A) c + 32 else c

/**
 * Where a word of a case-insensitive alternation can start: its first character (both ASCII
 * cases) and, when every word has at least two characters, its first two characters.
 */
internal class WordStarts private constructor(private val firsts: CharSet, private val pairs: Set<Int>?, val isEmpty: Boolean) {
    fun startsAt(s: String, q: Int): Boolean {
        if (q >= s.length) return false
        val c0 = s[q].code
        if (c0 !in firsts) return false
        val p = pairs ?: return true
        return q + 1 < s.length && (foldAscii(c0) shl 16 or foldAscii(s[q + 1].code)) in p
    }

    companion object {
        fun firstChars(chars: String) = WordStarts(CharSet(chars), null, chars.isEmpty())

        fun ofWords(words: List<String>): WordStarts {
            val pairs = if (words.all { it.length >= 2 }) words.map { foldAscii(it[0].code) shl 16 or foldAscii(it[1].code) }.toHashSet() else null
            return WordStarts(CharSet(firstChars(words, bothCases = true)), pairs, words.isEmpty())
        }
    }
}

/** `keywordSource(latin, cjk) + suffix`, case-insensitive like every TS keyword regex, with its start filter. */
internal fun keywordRegex(latin: List<String>, cjk: List<String>, suffix: String): JsRegex =
    JsRegex(keywordSource(latin, cjk) + suffix, ignoreCase = true, start = KeywordStart.of(latin, cjk))

private fun isHardStop(slice: String, i: Int, dotNeedsSpace: Boolean): Boolean {
    val ch = slice[i]
    if (ch == '\n' || ch == '。' || ch == '!' || ch == '?') return true
    if (ch != '.') return false
    return if (dotNeedsSpace) slice.codeAt(i + 1) == 0x20 else i + 1 >= slice.length || slice.codeAt(i + 1) == 0x20
}

/** Text before [index] back to the previous hard stop (line break or sentence end), at most [max] units. */
internal fun clauseBefore(text: String, index: Int, max: Int): String {
    val slice = text.jsSlice(maxOf(0, index - max), index)
    var cut = -1
    for (i in slice.length - 1 downTo 0) {
        if (isHardStop(slice, i, dotNeedsSpace = true)) {
            cut = i
            break
        }
    }
    return slice.substring(cut + 1)
}

/** Text after [index] up to the next hard stop, at most [max] units (a '.' ending the slice also stops). */
internal fun clauseAfter(text: String, index: Int, max: Int): String {
    val slice = text.jsSlice(index, index + max)
    for (i in slice.indices) {
        if (isHardStop(slice, i, dotNeedsSpace = false)) return slice.substring(0, i)
    }
    return slice
}

package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference sentence.ts. Sentence-boundary rules shared by caption
 * assembly and claim segmentation, as a character scan (no lookbehind). Expects normalized text
 * (NFKC already mapped `！？` to `!?` and `…` to `...`).
 */

/** Words that end with '.' without ending a sentence (compared lowercase, without the final dot). */
private val ABBREVIATIONS = setOf(
    "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc", "e.g", "i.e", "u.s", "u.k", "u.n", "a.m", "p.m",
    "no", "inc", "ltd", "co", "corp", "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov",
    "dec", "fig", "approx", "dept", "est", "mt", "ft", "vol", "ch", "pp",
)

private const val HARD_TERMINATORS = "。!?！？…‼⁇⁈⁉"
private const val CLOSERS = "\"'”’)]}」』）】》〉"

private fun isHardTerminator(c: Int) = c >= 0 && HARD_TERMINATORS.indexOf(c.toChar()) >= 0

private fun isCloser(c: Int) = c >= 0 && CLOSERS.indexOf(c.toChar()) >= 0

private fun isAsciiLower(code: Int) = code in 0x61..0x7A

private fun skipClosers(text: String, start: Int): Int {
    var j = start
    while (j < text.length && isCloser(text[j].code)) j++
    return j
}

/** True when what follows a '.' run looks like the start of a new sentence (or nothing). */
private fun startsNewSentence(text: String, j: Int): Boolean {
    if (j >= text.length) return true
    val next = text[j].code
    if (next == 0x20 || next == 0x0A) {
        val after = text.codeAt(j + 1)
        return after < 0 || !isAsciiLower(after)
    }
    return isCjkCodeUnit(next)
}

private fun wordBeforeDot(text: String, dot: Int): String {
    var k = dot
    // Bounded look-back keeps "a.a.a.a..." linear; no abbreviation is longer than this.
    while (k > 0 && dot - k < 12) {
        val code = text[k - 1].code
        if (!isAsciiLetterCode(code) && code != 0x2E) break
        k--
    }
    return text.substring(k, dot).trimStart('.').lowercase()
}

/** If a sentence ends at index i, returns the cut index just after its terminators/closers; else -1. */
private fun sentenceEndAt(text: String, i: Int, tentativeDigitDot: Boolean): Int {
    val ch = text[i]
    if (isHardTerminator(ch.code)) {
        var j = i + 1
        while (j < text.length && (isHardTerminator(text[j].code) || text[j] == '.')) j++
        val end = skipClosers(text, j)
        if (ch != '!' && ch != '?') return end
        // ASCII ! and ? continue before a lowercase word ('"Really?" she asked.') or glued text ("Yahoo!Mail").
        val next = text.codeAt(end)
        if (next == 0x20 && isAsciiLower(text.codeAt(end + 1))) return -1
        return if (isAsciiLetterCode(next) || isAsciiDigitCode(next)) -1 else end
    }
    if (ch != '.') return -1
    var j = i
    while (j < text.length && text[j] == '.') j++
    val dots = j - i
    val end = skipClosers(text, j)
    if (!startsNewSentence(text, end)) return -1
    if (dots == 1) {
        val prev = text.codeAt(i - 1)
        if (tentativeDigitDot && end >= text.length && isAsciiDigitCode(prev)) return -1
        val word = wordBeforeDot(text, i)
        if (word in ABBREVIATIONS && end < text.length) return -1
        // Single capital initial ("J. Smith").
        if (word.length == 1 && prev in 0x41..0x5A && end < text.length) return -1
    }
    return end
}

/** Cut positions (exclusive end index of each complete sentence), ascending. */
internal fun sentenceEnds(text: String, tentativeDigitDot: Boolean = false): List<Int> {
    val ends = ArrayList<Int>()
    var i = 0
    while (i < text.length) {
        val end = sentenceEndAt(text, i, tentativeDigitDot)
        if (end > i) {
            ends += end
            i = end
        } else {
            i++
        }
    }
    return ends
}

/** Index just after the last complete sentence, or -1 when the text has no sentence end. */
internal fun lastSentenceEnd(text: String, tentativeDigitDot: Boolean = false): Int = sentenceEnds(text, tentativeDigitDot).lastOrNull() ?: -1

/** Splits normalized text into trimmed sentences; trailing text without a terminator is the last item. */
fun splitSentences(text: String): List<String> {
    val out = ArrayList<String>()
    var start = 0
    for (end in sentenceEnds(text)) {
        val s = text.substring(start, end).jsTrim()
        if (s.isNotEmpty()) out += s
        start = end
    }
    val rest = text.substring(start).jsTrim()
    if (rest.isNotEmpty()) out += rest
    return out
}

/** Joins two fragments: no space between CJK characters, one space otherwise. */
internal fun joinFragments(a: String, b: String): String {
    if (a.isEmpty()) return b
    if (b.isEmpty()) return a
    return if (isCjkCodeUnit(a[a.length - 1].code) && isCjkCodeUnit(b[0].code)) a + b else "$a $b"
}

/**
 * Best place to cut [text] so the head is at most [max] UTF-16 code units: the last space, else
 * the last comma-like punctuation, else a hard cut that never splits a surrogate pair.
 */
internal fun boundaryCut(text: String, max: Int): Int {
    if (text.length <= max) return text.length
    val window = text.jsSlice(0, max + 1)
    val space = window.lastIndexOf(' ')
    if (space * 2 >= max) return space // space >= max / 2
    var best = -1
    for (p in charArrayOf(',', '、', ';', ':', '，', '；', '：')) best = maxOf(best, window.lastIndexOf(p, max - 1))
    if (best * 2 >= max) return best + 1
    val code = text[max - 1].code
    return if (code in 0xD800..0xDBFF) max - 1 else max
}

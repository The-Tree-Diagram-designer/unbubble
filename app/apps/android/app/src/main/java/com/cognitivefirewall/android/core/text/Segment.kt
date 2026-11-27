package com.cognitivefirewall.android.core.text

import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS

/*
 * Port of the TypeScript reference segment.ts: claim segmentation.
 */

/** Below this many "words" (Han characters count as words) a sentence is merged into a neighbour. */
private fun minWeight(lang: TextLanguage): Int = if (lang == TextLanguage.ZH) 5 else 3

/** Segmentation weight: Han characters + ASCII letter/digit runs (shared with ClaimLikeness.kt; TS `textWeight`). */
internal fun textWeight(s: String): Int {
    var han = 0
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        i += Character.charCount(cp)
        if (cp in 0x3400..0x9FFF || cp in 0xF900..0xFAFF || cp >= 0x20000) han++
    }
    // s.match(/[A-Za-z0-9]+/g).length
    var words = 0
    var inWord = false
    for (c in s) {
        val w = isAsciiAlnumCode(c.code)
        if (w && !inWord) words++
        inWord = w
    }
    return han + words
}

/**
 * Splits (normalized or raw) text into candidate claims: line breaks are soft (OCR wraps long
 * sentences) but whole lines of UI chrome are dropped first; then en/zh sentence split, tiny
 * fragments are merged into a neighbour, and every claim is capped at [maxChars] UTF-16 units
 * (never above MAX_ENVELOPE_TEXT_CHARS). Run on already-redacted text; tokens pass through.
 */
fun splitClaims(text: String, lang: TextLanguage = TextLanguage.UND, maxChars: Int? = null): List<String> {
    val max = maxOf(20, minOf(maxChars ?: MAX_ENVELOPE_TEXT_CHARS, MAX_ENVELOPE_TEXT_CHARS))
    val lines = normalizeText(text, keepLineBreaks = true)
        .split('\n')
        .filter { it.isNotEmpty() && !isUiChrome(it) }
    val joined = lines.fold("") { acc, line -> joinFragments(acc, line) }
    val effective = if (lang == TextLanguage.UND) detectLanguage(joined) else lang
    val sentences = splitSentences(joined).filter { hasLetterOrNumber(it) && !isUiChrome(it) }
    return mergeTiny(sentences, minWeight(effective), max).flatMap { capLength(it, max) }
}

private fun mergeTiny(sentences: List<String>, minWeight: Int, max: Int): List<String> {
    val out = ArrayList<String>()
    var carry = ""
    for (sentence in sentences) {
        var s = sentence
        if (carry.isNotEmpty()) {
            val combined = joinFragments(carry, s)
            if (combined.length <= max) s = combined else out += carry
            carry = ""
        }
        if (textWeight(s) < minWeight) carry = s else out += s
    }
    if (carry.isNotEmpty()) {
        if (out.isEmpty()) {
            out += carry
        } else {
            val last = out.removeAt(out.size - 1)
            val joined = joinFragments(last, carry)
            if (joined.length <= max) {
                out += joined
            } else {
                out += last
                out += carry
            }
        }
    }
    return out
}

private fun capLength(s: String, max: Int): List<String> {
    val out = ArrayList<String>()
    var rest = s
    while (rest.length > max) {
        val c = boundaryCut(rest, max)
        val head = rest.substring(0, c).jsTrim()
        if (head.isNotEmpty()) out += head
        rest = rest.substring(c).jsTrim()
    }
    if (rest.isNotEmpty()) out += rest
    return out
}

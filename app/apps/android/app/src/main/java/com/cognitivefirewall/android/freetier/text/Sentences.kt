package com.cognitivefirewall.android.freetier.text

import com.cognitivefirewall.android.core.text.hasLetterOrNumber
import com.cognitivefirewall.android.core.text.isJsWhitespace
import com.cognitivefirewall.android.core.text.jsTrim

/*
 * Exact port of block A of the training-side sentences.mjs ([Sentences.SOURCE_SHA256]): the sentence list the student was trained
 * on (sentence 0 = the headline or the
 * "(no headline)" placeholder). JS semantics kept: `\b` is ASCII ([A-Za-z0-9_]), `i` without `u` folds ASCII only (the
 * abbreviation patterns spell both cases out instead of using an engine flag, which on Android's ICU would fold Unicode, e.g.
 * the Kelvin sign), `\s` and `trim()` use the JS whitespace set ([isJsWhitespace]), `[\p{L}\p{N}]/u` uses the reference's
 * Unicode 17 tables ([hasLetterOrNumber]), and `String.prototype.split` with the zero-width CJK alternative follows the spec's
 * @@split loop (an empty match right after the previous cut does not cut). `String(text)` of a missing text is "null".
 */
object Sentences {
    /** sha256 of the vendored JS source this file ports (sentences.mjs). */
    const val SOURCE_SHA256: String = "93fc946077a4b5bfa76085461dfe36b5e8c0f53f1fd34f72c25e6d9c3a26cba7"

    const val NO_HEADLINE: String = "(no headline)"

    private const val ASCII_WORD = "A-Za-z0-9_"
    private val ABBREV = Regex(
        "(?<![$ASCII_WORD])(Dr|Prof|Mr|Mrs|Ms|St|vs|al|etc|Fig|No|approx|Jan|Feb|Mar|Apr|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec|Inc|Ltd|Co|Univ|Dept|Assoc|ca)\\.",
    )

    // /\b(e\.g|i\.e|U\.S|U\.K|Ph\.D|a\.m|p\.m)\./gi with the ASCII-only folding spelled out
    private val DOTTED = Regex("(?<![$ASCII_WORD])([eE]\\.[gG]|[iI]\\.[eE]|[uU]\\.[sS]|[uU]\\.[kK]|[pP][hH]\\.[dD]|[aA]\\.[mM]|[pP]\\.[mM])\\.")

    /** JS `splitSentences(text)`. */
    fun splitSentences(text: String?): List<String> {
        val out = ArrayList<String>()
        for (line in jsString(text).split('\n')) { // split(/\n+/): empty strings between runs are skipped below anyway
            var s = line.jsTrim()
            if (s.isEmpty()) continue
            s = ABBREV.replace(s) { m -> m.groupValues[1] + "\u0000" }
            s = DOTTED.replace(s) { m -> m.value.replace('.', '\u0000') }
            for (p in splitParts(s)) {
                val t = p.replace('\u0000', '.').jsTrim()
                if (t.isNotEmpty() && hasLetterOrNumber(t)) out.add(t)
            }
        }
        return out
    }

    /** JS `sentencesOf({headline, text})`: `[headline || '(no headline)', ...splitSentences(text)]`. */
    fun sentencesOf(headline: String?, text: String?): List<String> {
        val out = ArrayList<String>()
        out.add(if (headline.isNullOrEmpty()) NO_HEADLINE else headline)
        out.addAll(splitSentences(text))
        return out
    }

    fun sentencesOf(post: Post): List<String> = sentencesOf(post.headline, post.text)

    private fun jsString(text: String?): String = text ?: "null"

    private fun isTerm(c: Char) = c == '.' || c == '!' || c == '?'
    private fun isCloseQ(c: Char) = c == '"' || c == '\'' || c == '\u201d' || c == '\u2019' || c == ')' || c == ']'
    private fun isOpenQ(c: Char) = c == '"' || c == '\'' || c == '\u201c' || c == '\u2018' || c == '(' || c == '['
    private fun isUpperOrDigit(c: Char) = c in 'A'..'Z' || c in '0'..'9'
    private fun isCjkTerm(c: Char) = c == '\u3002' || c == '\uff01' || c == '\uff1f'
    private fun isCjkClose(c: Char) = c == '\u201d' || c == '\u2019' || c == '"' || c == '\''

    /**
     * End of a sticky match at [q] of
     * `(?<=[.!?]["'”’)\]]?)\s+(?=["'“‘(\[]?[A-Z0-9])|(?<=[。！？][”’"']?)`, or -1.
     */
    private fun matchAt(s: String, q: Int): Int {
        // alternative 1
        val lb1 = (q >= 1 && isTerm(s[q - 1])) || (q >= 2 && isCloseQ(s[q - 1]) && isTerm(s[q - 2]))
        if (lb1) {
            var e = q
            while (e < s.length && isJsWhitespace(s[e].code)) e++
            if (e > q) {
                // greedy \s+ then the lookahead; fewer spaces would leave a space as the next char, which fails it
                val ok = (e < s.length && isUpperOrDigit(s[e])) || (e + 1 < s.length && isOpenQ(s[e]) && isUpperOrDigit(s[e + 1]))
                if (ok) return e
            }
        }
        // alternative 2 (zero width)
        val lb2 = (q >= 1 && isCjkTerm(s[q - 1])) || (q >= 2 && isCjkClose(s[q - 1]) && isCjkTerm(s[q - 2]))
        return if (lb2) q else -1
    }

    /** ES `RegExp.prototype[@@split]` with the pattern above (no captures, no limit, non-unicode). */
    private fun splitParts(s: String): List<String> {
        val size = s.length
        if (size == 0) return if (matchAt(s, 0) >= 0) emptyList() else listOf(s)
        val out = ArrayList<String>()
        var p = 0
        var q = 0
        while (q < size) {
            val e = matchAt(s, q)
            if (e < 0) { q++; continue }
            val end = minOf(e, size)
            if (end == p) { q++; continue }
            out.add(s.substring(p, q))
            p = end
            q = p
        }
        out.add(s.substring(p, size))
        return out
    }
}

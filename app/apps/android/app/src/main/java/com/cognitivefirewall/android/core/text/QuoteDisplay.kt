package com.cognitivefirewall.android.core.text

/**
 * The sentence a reminder quotes is the model's sentence, and the model's
 * splitter cuts at every line break (training parity, freetier/text/Sentences.kt). Screen text often breaks lines inside a
 * sentence (forwarded image transcripts, inline links and spans in browsers), so the model sentence alone can be half a sentence:
 * "不會紅腫疼痛,卻是病毒進入" (the rest, "呼吸道的早期警報。", was on the next line), "…combines curcumin (turmeric".
 * The reading text is also NFKC-normalised, so a Chinese "，" shows as ",".
 *
 * [of] widens the located span to the whole sentence it sits in (back to the previous sentence end, forward to the next,
 * across line breaks, within bounded lengths) and, for display only, gives ASCII punctuation next to CJK characters its
 * full-width form. Nothing here changes what the model reads, the sentence positions or any decision. Pure Kotlin.
 */
object QuoteDisplay {
    /** Longest quote this widens to; a longer result falls back to the located span (still punctuation-fixed). */
    const val MAX_CHARS = 220
    private const val MAX_BACK = 120
    private const val MAX_FORWARD = 160

    private const val ENDS = "。！？!?；;…"
    private const val CLOSERS = "\"'”’)]}」』）】》"
    private const val CONTINUES = ",，、(（[「『“\"'-—–"
    private const val LEADING_JUNK = ",，、;；:：)）]】」』 \t"

    /** The quote for [start, end) of [full] (screen text); falls back to that span when it cannot widen sensibly. */
    fun of(full: String, start: Int, end: Int): String {
        if (start < 0 || end > full.length || start >= end) return fixPunctuation(full.substring(start.coerceIn(0, full.length), end.coerceIn(0, full.length)).trim())
        // Back: to the previous sentence end; across a line break only when the line before ends mid-sentence (，, 、 : ( ...).
        var s = start
        while (s > 0 && start - s < MAX_BACK) {
            val c = full[s - 1]
            if (ENDS.indexOf(c) >= 0 || (c == '.' && s < full.length && (full[s] == ' ' || full[s] == '\n'))) break
            if (c == '\n') {
                var k = s - 2
                while (k >= 0 && full[k] == ' ') k--
                if (k < 0 || CONTINUES.indexOf(full[k]) < 0) break
            }
            s--
        }
        if (start - s >= MAX_BACK) s = start
        // Forward: to the next sentence end, across at most two line breaks; no end found = the located part as it is.
        var e = end
        var breaks = 0
        var found = endsAt(full, e)
        while (!found && e < full.length && e - end < MAX_FORWARD) {
            if (full[e] == '\n') { breaks++; if (breaks > 2 || full.getOrNull(e + 1) == '\n') break }
            e++
            found = endsAt(full, e)
        }
        if (!found) e = end
        while (e < full.length && CLOSERS.indexOf(full[e]) >= 0) e++
        var widened = joinLines(full.substring(s, e)).trim().trimStart { LEADING_JUNK.indexOf(it) >= 0 }.trim()
        if (widened.length > MAX_CHARS || widened.isEmpty()) widened = joinLines(full.substring(start, end)).trim().trimStart { LEADING_JUNK.indexOf(it) >= 0 }.trim()
        return fixPunctuation(widened)
    }

    /** True when the text up to [i] ends a sentence: a terminator (after optional closers) just before [i]. */
    private fun endsAt(t: String, i: Int): Boolean {
        if (i <= 0 || i > t.length) return false
        var k = i - 1
        while (k > 0 && CLOSERS.indexOf(t[k]) >= 0) k--
        val c = t[k]
        if (ENDS.indexOf(c) >= 0) return true
        return c == '.' && (i == t.length || t[i] == ' ' || t[i] == '\n') && !(k > 0 && t[k - 1].isDigit() && i < t.length && t[i].isDigit())
    }

    /** Line breaks inside a sentence: nothing between two CJK characters, one space otherwise. */
    private fun joinLines(x: String): String {
        if ('\n' !in x) return x
        val sb = StringBuilder(x.length)
        var i = 0
        while (i < x.length) {
            val c = x[i]
            if (c == '\n') {
                var j = i
                while (j < x.length && (x[j] == '\n' || x[j] == ' ')) j++
                val prev = sb.lastOrNull()
                val next = x.getOrNull(j)
                if (prev != null && next != null && !(isCjk(prev) || isCjk(next)) && prev != ' ') sb.append(' ')
                i = j
                continue
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private val FULL_WIDTH = mapOf(',' to '，', ':' to '：', ';' to '；', '!' to '！', '?' to '？', '(' to '（', ')' to '）')

    /** ASCII , : ; ! ? ( ) next to a CJK character get their full-width form (display only; the reading text is NFKC). */
    fun fixPunctuation(x: String): String {
        if (x.none { it in FULL_WIDTH }) return x
        val sb = StringBuilder(x.length)
        for (i in x.indices) {
            val c = x[i]
            val fw = FULL_WIDTH[c]
            if (fw != null) {
                val prev = x.getOrNull(i - 1)
                val next = x.getOrNull(i + 1)
                val cjkSide = (prev != null && isCjk(prev)) || (next != null && isCjk(next))
                sb.append(if (cjkSide) fw else c)
            } else sb.append(c)
        }
        return sb.toString()
    }

    private fun isCjk(c: Char): Boolean = c in '㐀'..'鿿' || c in '豈'..'﫿' || c in '぀'..'ヿ' || c in '가'..'힯'
}

package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.core.text.editDistance
import com.cognitivefirewall.android.core.text.isCjkCodeUnit
import com.cognitivefirewall.android.core.text.normalizeText
import com.cognitivefirewall.android.platform.capture.IntRect

/*
 * Shared subtitle OCR text helpers. Pure, JVM-tested.
 */

/** One recognized OCR line: engine outputs use INPUT pixels; tracker inputs use SCREEN pixels after mapping.
 * Memory only; callers control text lifetime and privacy gating.
 */
data class OcrLine(val box: IntRect, val text: String, val confidence: Float, val lineCount: Int = 1, val contrast: Int? = null) {
    val cx: Int get() = (box.left + box.right) / 2
    val cy: Int get() = (box.top + box.bottom) / 2

    override fun toString(): String = "OcrLine(${box.width}x${box.height}@${box.left},${box.top}, chars=${text.length}, conf=$confidence)"
}

object SubtitleText {
    private val englishSpacing = Regex("(?<![\\p{L}\\p{N}_'’-])(?:isnot|fi[ \\t]+rst)(?![\\p{L}\\p{N}_'’-])", RegexOption.IGNORE_CASE)

    /** Closed, audited spacing repairs, not a spell checker. Split only to common words (is / not);
     * join only invalid fragments of a common word (first). Never join valid words such as "in to",
     * split arbitrary unknown words / names, change letters, or infer a correction from context.
     * Shared test vectors: tools/subtitle-arm/spacing-vectors.tsv.
     */
    fun repairEnglishSpacing(text: String): String = englishSpacing.replace(text) { m ->
        val fixed = if (m.value.equals("isnot", ignoreCase = true)) "is not" else "first"
        when {
            m.value == m.value.uppercase() -> fixed.uppercase()
            m.value.first().isUpperCase() && m.value.drop(1) == m.value.drop(1).lowercase() -> fixed.replaceFirstChar { it.uppercase() }
            m.value == m.value.lowercase() -> fixed
            else -> m.value // mixed case may be an identifier
        }
    }

    /**
     * Comparison key: NFKC (full-width → half-width), lower case, no whitespace, no punctuation or symbols. "前方高能！"
     * and "前方高能" share a key; "Hello, World" and "helloworld" too.
     */
    fun key(text: String): String {
        val s = normalizeText(text).lowercase()
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isLetterOrDigit(cp)) out.appendCodePoint(cp)
        }
        return out.toString()
    }

    /** 1 - Levenshtein / max length over keys; 1.0 for two empty keys. */
    fun similarity(a: String, b: String): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        val max = maxOf(a.length, b.length)
        if (max == 0) return 1.0
        return 1.0 - editDistance(a, b).toDouble() / max
    }

    fun similarText(a: String, b: String): Double = similarity(key(a), key(b))

    /** Joins the lines of one subtitle event top to bottom: no space between CJK ends, one space otherwise. */
    fun joinLines(lines: List<String>): String {
        val parts = lines.map { normalizeText(it) }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ""
        val sb = StringBuilder(parts[0])
        for (p in parts.drop(1)) {
            val endCjk = sb.isNotEmpty() && isCjkCodeUnit(sb[sb.length - 1].code)
            val startCjk = isCjkCodeUnit(p[0].code)
            if (!(endCjk && startCjk)) sb.append(' ')
            sb.append(p)
        }
        return sb.toString()
    }

    /** Letters, digits and Han characters ("meaningful" for the garble gate); whitespace excluded from the total. */
    fun meaningfulShare(text: String): Double {
        var total = 0
        var meaningful = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isWhitespace(cp)) continue
            total++
            if (Character.isLetterOrDigit(cp)) meaningful++
        }
        return if (total == 0) 0.0 else meaningful.toDouble() / total
    }
}

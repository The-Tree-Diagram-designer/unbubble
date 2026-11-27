package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference redaction view. Detection view: what redaction detectors
 * match against. A projection of the normalized text that undoes formatting an OCR engine (or a
 * sender) adds inside values, plus a map back to source offsets so replacements land on the
 * normalized text. Rules per UTF-16 code unit, left to right, with exactly these tables:
 *
 * 1. `\n` -> space.
 * 2. A space or `\n` between two CJK code units (surrogates excluded) is dropped ("密 码").
 * 3. Non-ASCII BMP decimal digits ([DIGIT_ZEROS]) -> ASCII. The table is used instead of the
 *    runtime's `Nd` data so every platform folds the same digits.
 * 4. Combining marks right after an ASCII letter/digit (or after a mark dropped by this rule) are
 *    dropped (underline/strike/keycap styling).
 * 5. Cyrillic/Greek look-alikes ([CONFUSABLES]) are folded to ASCII inside words that also have an
 *    ASCII letter.
 */

class DetectionView(
    val text: String,
    /** `map[i]` = source index of view code unit `i`; `map[text.length]` = source length. */
    val map: IntArray,
)

/** Digit zero of every BMP `\p{Nd}` block (Unicode 17), ascending. */
val DIGIT_ZEROS: IntArray = intArrayOf(
    0x0030, 0x0660, 0x06F0, 0x07C0, 0x0966, 0x09E6, 0x0A66, 0x0AE6, 0x0B66, 0x0BE6, 0x0C66, 0x0CE6, 0x0D66, 0x0DE6,
    0x0E50, 0x0ED0, 0x0F20, 0x1040, 0x1090, 0x17E0, 0x1810, 0x1946, 0x19D0, 0x1A80, 0x1A90, 0x1B50, 0x1BB0, 0x1C40,
    0x1C50, 0xA620, 0xA8D0, 0xA900, 0xA9D0, 0xA9F0, 0xAA50, 0xABF0, 0xFF10,
)

/** ASCII digit value (0-9) of a BMP decimal digit, else -1. */
fun decimalDigitValue(code: Int): Int {
    for (zero in DIGIT_ZEROS) {
        if (code < zero) return -1
        if (code <= zero + 9) return code - zero
    }
    return -1
}

/** Combining Diacritical Marks (+Extended, +Supplement), Combining Marks for Symbols (keycap U+20E3), Half Marks. */
fun isCombiningMark(code: Int): Boolean =
    code in 0x0300..0x036F || code in 0x1AB0..0x1AFF || code in 0x1DC0..0x1DFF || code in 0x20D0..0x20FF || code in 0xFE20..0xFE2F

private val CONFUSABLE_PAIRS = listOf(
    'а' to 'a', 'е' to 'e', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'у' to 'y', 'х' to 'x', 'і' to 'i', 'ј' to 'j', 'ѕ' to 's',
    'һ' to 'h', 'ԁ' to 'd', 'ԛ' to 'q', 'ԝ' to 'w', 'ӏ' to 'l', 'А' to 'A', 'В' to 'B', 'Е' to 'E', 'К' to 'K', 'М' to 'M',
    'Н' to 'H', 'О' to 'O', 'Р' to 'P', 'С' to 'C', 'Т' to 'T', 'Х' to 'X', 'І' to 'I', 'Ј' to 'J', 'Ѕ' to 'S', 'Α' to 'A',
    'Β' to 'B', 'Ε' to 'E', 'Ζ' to 'Z', 'Η' to 'H', 'Ι' to 'I', 'Κ' to 'K', 'Μ' to 'M', 'Ν' to 'N', 'Ο' to 'O', 'Ρ' to 'P',
    'Τ' to 'T', 'Υ' to 'Y', 'Χ' to 'X', 'ο' to 'o', 'ν' to 'v', 'ι' to 'i', 'ρ' to 'p',
)

/** Cyrillic and Greek letters that render like ASCII letters (rule 5), as code units. */
val CONFUSABLES: Map<Int, Int> = CONFUSABLE_PAIRS.associate { (from, to) -> from.code to to.code }

/** Source indices of confusables inside mixed-script words (rule 5). */
private fun confusableFolds(src: String): BooleanArray {
    val out = BooleanArray(src.length)
    var i = 0
    while (i < src.length) {
        val c = src[i].code
        if (!isAsciiLetterCode(c) && !CONFUSABLES.containsKey(c)) {
            i++
            continue
        }
        var j = i
        var ascii = false
        val hits = ArrayList<Int>()
        while (j < src.length) {
            val d = src[j].code
            if (isAsciiLetterCode(d)) ascii = true else if (CONFUSABLES.containsKey(d)) hits += j else break
            j++
        }
        if (ascii) for (h in hits) out[h] = true
        i = j
    }
    return out
}

private fun isCjkJoinable(code: Int): Boolean = isCjkCodeUnit(code) && code !in 0xD800..0xDFFF

fun detectionView(src: String): DetectionView {
    val codes = StringBuilder(src.length)
    val map = IntArray(src.length + 1)
    var n = 0
    val folds = confusableFolds(src)
    var markHost = false
    for (i in src.indices) {
        var code = src[i].code
        if (folds[i]) code = CONFUSABLES[code] ?: code
        if (markHost && isCombiningMark(code)) continue
        if ((code == 0x20 || code == 0x0A) && i > 0 && isCjkJoinable(src[i - 1].code) && isCjkJoinable(src.codeAt(i + 1))) {
            markHost = false
            continue
        }
        if (code == 0x0A) {
            code = 0x20
        } else if (code > 0x7F) {
            val d = decimalDigitValue(code)
            if (d >= 0) code = 0x30 + d
        }
        codes.append(code.toChar())
        map[n++] = i
        markHost = isAsciiAlnumCode(code)
    }
    map[n] = src.length
    return DetectionView(codes.toString(), if (n + 1 == map.size) map else map.copyOf(n + 1))
}

/** Maps a non-empty view range to the source; trailing dropped combining marks belong to the value. */
fun toSourceRange(view: DetectionView, src: String, r: TextRange): TextRange {
    val start = if (r.start in view.map.indices) view.map[r.start] else src.length
    var end = (if (r.end - 1 in view.map.indices) view.map[r.end - 1] else src.length - 1) + 1
    while (end < src.length && isCombiningMark(src[end].code)) end++
    return TextRange(start, end)
}

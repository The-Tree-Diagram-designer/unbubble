package com.cognitivefirewall.android.core.text

/*
 * The short excerpt that tells the user WHICH item a nudge, label or scam alert is about — the first
 * ~30 characters of the title or first sentence, built on the device from the REDACTED text (the same text that was
 * sent for analysis, so redaction tokens such as [PHONE] stay tokens and no value comes back). The excerpt is never
 * logged, never leaves the phone and is never put into a history row or the digest; the only copy that outlives the
 * notification is the encrypted 24-hour history excerpt (data.HistoryExcerptStore).
 *
 * Pure and deterministic (JVM-tested, ExcerptTest): the same input gives the same excerpt on every Android version, so
 * the cut is made on our own grapheme-cluster approximation (code points never split, combining marks, variation
 * selectors, emoji modifiers, ZWJ sequences, keycaps and flag pairs kept together), not on the platform BreakIterator,
 * whose rules differ between the JDK and Android's ICU.
 */

/** "~30 characters": grapheme clusters, so 30 Chinese characters or about five English words. */
const val ITEM_EXCERPT_MAX_CLUSTERS: Int = 30

/** A first line shorter than this ("Breaking:", "突发：") is joined with the next line. */
private const val MIN_FIRST_LINE_CLUSTERS: Int = 12

/** An English cut inside a word backs off to the previous space when that keeps at least this many clusters. */
private const val WORD_BACKOFF_CLUSTERS: Int = 10

const val ITEM_EXCERPT_ELLIPSIS: String = "…"

/** Upper bound of a stored / shown excerpt in UTF-16 units (30 clusters of long emoji sequences included). */
const val ITEM_EXCERPT_MAX_CHARS: Int = 240

private val REDACTION_TOKENS: List<String> = RedactionKind.entries.map { it.token }

/**
 * The excerpt of [redactedText] (already normalized and redacted by the scan path), or null when nothing readable is
 * left. At most [maxClusters] clusters plus "…" when it was cut; redaction tokens are never cut in half.
 */
fun itemExcerptOf(redactedText: String, maxClusters: Int = ITEM_EXCERPT_MAX_CLUSTERS): String? {
    require(maxClusters in 1..200)
    val lines = redactedText.split('\n', '\r', ' ', ' ').map(::cleanLine).filter { it.isNotEmpty() }
    if (lines.isEmpty()) return null
    // The title or first sentence; a very short first line takes the following ones along.
    val units = ArrayList<String>()
    var clusters = 0
    for (line in lines) {
        if (units.isNotEmpty()) {
            if (clusters >= MIN_FIRST_LINE_CLUSTERS) break
            units += " "
            clusters += 1
        }
        for (u in excerptUnits(line)) {
            units += u
            clusters += unitWidth(u)
        }
    }
    if (clusters <= maxClusters) return units.joinToString("").trim().takeIf { it.isNotEmpty() }

    // Cut: whole units only (a redaction token is one unit, worth its own length).
    var end = 0
    var used = 0
    while (end < units.size && used + unitWidth(units[end]) <= maxClusters) {
        used += unitWidth(units[end])
        end++
    }
    // Inside a Latin word: back off to the last space if that keeps enough of the text.
    if (end in 1 until units.size && isWordUnit(units[end - 1]) && isWordUnit(units[end])) {
        var i = end - 1
        var width = used
        while (i > 0 && units[i] != " ") {
            width -= unitWidth(units[i])
            i--
        }
        if (units[i] == " " && width - 1 >= WORD_BACKOFF_CLUSTERS) end = i
    }
    var cut = units.subList(0, end).joinToString("")
    cut = cut.trimEnd { it.isWhitespace() || it in TRAILING_PUNCTUATION }
    return if (cut.isEmpty()) null else cut + ITEM_EXCERPT_ELLIPSIS
}

private const val TRAILING_PUNCTUATION = ",;:、，；：-–—(（[【\"“'‘"

/**
 * One line, displayable: control and format characters dropped (bidi overrides, zero-width spaces, BOM, lone
 * surrogates) except the zero-width joiner of emoji sequences; every whitespace run is one space.
 */
private fun cleanLine(line: String): String {
    val sb = StringBuilder(line.length)
    var i = 0
    var space = false
    while (i < line.length) {
        val cp = line.codePointAt(i)
        i += Character.charCount(cp)
        val type = Character.getType(cp)
        when {
            Character.isWhitespace(cp) || Character.isSpaceChar(cp) || type == Character.CONTROL.toInt() -> space = sb.isNotEmpty()
            cp == ZWJ -> sb.appendCodePoint(cp)
            type == Character.FORMAT.toInt() || type == Character.SURROGATE.toInt() || type == Character.UNASSIGNED.toInt() -> Unit
            else -> {
                if (space) sb.append(' ')
                space = false
                sb.appendCodePoint(cp)
            }
        }
    }
    return sb.toString()
}

/** Grapheme clusters of [s], with every redaction token as ONE unit. */
internal fun excerptUnits(s: String): List<String> {
    val out = ArrayList<String>()
    var i = 0
    while (i < s.length) {
        if (s[i] == '[') {
            val token = REDACTION_TOKENS.firstOrNull { s.startsWith(it, i) }
            if (token != null) {
                out += token
                i += token.length
                continue
            }
        }
        val end = clusterEnd(s, i)
        out += s.substring(i, end)
        i = end
    }
    return out
}

/** Grapheme clusters of [s] (redaction tokens are ordinary characters here). */
internal fun graphemeClusters(s: String): List<String> {
    val out = ArrayList<String>()
    var i = 0
    while (i < s.length) {
        val end = clusterEnd(s, i)
        out += s.substring(i, end)
        i = end
    }
    return out
}

private const val ZWJ = 0x200D

/** End (exclusive) of the cluster that starts at [start]. Never inside a surrogate pair. */
private fun clusterEnd(s: String, start: Int): Int {
    var i = start
    val first = s.codePointAt(i)
    i += Character.charCount(first)
    // A flag is a PAIR of regional indicators.
    if (isRegionalIndicator(first) && i < s.length && isRegionalIndicator(s.codePointAt(i))) i += Character.charCount(s.codePointAt(i))
    while (i < s.length) {
        val next = s.codePointAt(i)
        when {
            isExtend(next) -> i += Character.charCount(next)
            next == ZWJ -> {
                i += Character.charCount(next)
                if (i < s.length) i += Character.charCount(s.codePointAt(i))
            }
            else -> return i
        }
    }
    return i
}

private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

private fun isExtend(cp: Int): Boolean {
    val type = Character.getType(cp)
    return type == Character.NON_SPACING_MARK.toInt() ||
        type == Character.ENCLOSING_MARK.toInt() ||
        type == Character.COMBINING_SPACING_MARK.toInt() ||
        cp in 0xFE00..0xFE0F || // variation selectors (emoji / text presentation)
        cp in 0xE0100..0xE01EF ||
        cp in 0x1F3FB..0x1F3FF || // emoji skin-tone modifiers
        cp in 0xE0020..0xE007F // tag characters (subdivision flags)
}

private fun unitWidth(u: String): Int = if (u.length > 1 && u.startsWith("[") && u in REDACTION_TOKENS) u.length else 1

/** A Latin-script letter or digit (where a cut mid-word reads badly); CJK has no spaces to back off to. */
private fun isWordUnit(u: String): Boolean {
    if (u.isEmpty() || u == " ") return false
    val cp = u.codePointAt(0)
    if (!Character.isLetterOrDigit(cp)) return false
    val script = Character.UnicodeScript.of(cp)
    return script == Character.UnicodeScript.LATIN || script == Character.UnicodeScript.CYRILLIC ||
        script == Character.UnicodeScript.GREEK || script == Character.UnicodeScript.COMMON
}

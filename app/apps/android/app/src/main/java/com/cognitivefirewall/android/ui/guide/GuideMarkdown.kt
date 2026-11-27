package com.cognitivefirewall.android.ui.guide

/**
 * The small Markdown subset the bundled plain-language guide (res/raw/how_it_works.md) uses, parsed into blocks the guide
 * page draws with Compose (no WebView, no links, no HTML, no network).
 *
 * Supported: `#` / `##` / `###` headings, paragraphs, `**bold**`, `- ` / `* ` bullets, `1. ` numbered items, `> ` quotes, a
 * pipe table with a `|---|` separator row (drawn as [GuideTableFit] decides), and a `---` rule. Anything else stays plain
 * text, character for character.
 * Pure Kotlin: no Android types, so it is unit-tested on the JVM.
 */
object GuideMarkdown {
    /** A run of inline text; [bold] = it was inside `**…**`. */
    data class Span(val text: String, val bold: Boolean = false)

    sealed interface Block {
        data class Heading(val level: Int, val spans: List<Span>) : Block
        data class Paragraph(val spans: List<Span>) : Block
        data class Bullets(val items: List<List<Span>>) : Block
        /** [items]: (the number as written, the item's text). */
        data class Numbered(val items: List<Pair<Int, List<Span>>>) : Block
        data class Quote(val spans: List<Span>) : Block
        /** [header]: the header cells; [rows]: body rows, each padded or cut to the header's width. */
        data class Table(val header: List<List<Span>>, val rows: List<List<List<Span>>>) : Block
        data object Rule : Block
    }

    private val heading = Regex("""^(#{1,3})\s+(.*?)(?:\s+#+)?\s*$""")
    private val bullet = Regex("""^\s{0,3}[-*+]\s+(.*)$""")
    private val numbered = Regex("""^\s{0,3}(\d{1,3})[.)]\s+(.*)$""")
    private val quote = Regex("""^\s{0,3}>\s?(.*)$""")
    private val rule = Regex("""^\s{0,3}([-*_])(\s*\1){2,}\s*$""")
    private val tableSeparator = Regex("""^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)*\|?\s*$""")
    private val continuation = Regex("""^\s{2,}\S.*$""")

    fun parse(source: String): List<Block> {
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = ArrayList<Block>()
        var i = 0
        fun startsBlock(line: String, next: String?): Boolean =
            line.isBlank() || heading.matches(line) || rule.matches(line) || bullet.matches(line) || numbered.matches(line) ||
                quote.matches(line) || isTableStart(line, next)
        while (i < lines.size) {
            val line = lines[i]
            val next = lines.getOrNull(i + 1)
            when {
                line.isBlank() -> i++
                heading.matches(line) -> {
                    val m = heading.find(line)!!
                    out += Block.Heading(m.groupValues[1].length, inline(m.groupValues[2]))
                    i++
                }
                rule.matches(line) -> { out += Block.Rule; i++ }
                isTableStart(line, next) -> {
                    val header = cells(line)
                    i += 2
                    val rows = ArrayList<List<List<Span>>>()
                    while (i < lines.size && lines[i].trimStart().startsWith("|")) {
                        val c = cells(lines[i])
                        rows += List(header.size) { k -> c.getOrElse(k) { "" } }.map(::inline)
                        i++
                    }
                    out += Block.Table(header.map(::inline), rows)
                }
                bullet.matches(line) -> {
                    val items = ArrayList<List<Span>>()
                    while (i < lines.size && bullet.matches(lines[i])) {
                        val text = StringBuilder(bullet.find(lines[i])!!.groupValues[1])
                        i++
                        while (i < lines.size && continuation.matches(lines[i]) && !bullet.matches(lines[i]) && !numbered.matches(lines[i])) {
                            text.append(' ').append(lines[i].trim()); i++
                        }
                        items += inline(text.toString())
                    }
                    out += Block.Bullets(items)
                }
                numbered.matches(line) -> {
                    val items = ArrayList<Pair<Int, List<Span>>>()
                    while (i < lines.size && numbered.matches(lines[i])) {
                        val m = numbered.find(lines[i])!!
                        val text = StringBuilder(m.groupValues[2])
                        i++
                        while (i < lines.size && continuation.matches(lines[i]) && !bullet.matches(lines[i]) && !numbered.matches(lines[i])) {
                            text.append(' ').append(lines[i].trim()); i++
                        }
                        items += m.groupValues[1].toInt() to inline(text.toString())
                    }
                    out += Block.Numbered(items)
                }
                quote.matches(line) -> {
                    val parts = ArrayList<String>()
                    while (i < lines.size && quote.matches(lines[i])) { parts += quote.find(lines[i])!!.groupValues[1].trim(); i++ }
                    out += Block.Quote(inline(join(parts.filter { it.isNotEmpty() })))
                }
                else -> {
                    val parts = arrayListOf(line.trim())
                    i++
                    while (i < lines.size && !startsBlock(lines[i], lines.getOrNull(i + 1))) { parts += lines[i].trim(); i++ }
                    out += Block.Paragraph(inline(join(parts)))
                }
            }
        }
        return out
    }

    /** The text of the first `#` heading (the guide's title), or null. */
    fun title(blocks: List<Block>): String? =
        blocks.firstOrNull { it is Block.Heading && it.level == 1 }?.let { (it as Block.Heading).spans.joinToString("") { s -> s.text } }

    /** `**bold**` runs; an unmatched `**` stays as written. Adjacent runs of the same weight are merged. */
    fun inline(text: String): List<Span> {
        val out = ArrayList<Span>()
        var pos = 0
        while (pos < text.length) {
            val open = text.indexOf("**", pos)
            val close = if (open < 0) -1 else text.indexOf("**", open + 2)
            if (open < 0 || close < 0 || close == open + 2) {
                add(out, Span(text.substring(pos)))
                break
            }
            if (open > pos) add(out, Span(text.substring(pos, open)))
            add(out, Span(text.substring(open + 2, close), bold = true))
            pos = close + 2
        }
        return out
    }

    private fun add(out: MutableList<Span>, span: Span) {
        if (span.text.isEmpty()) return
        val last = out.lastOrNull()
        if (last != null && last.bold == span.bold) out[out.size - 1] = Span(last.text + span.text, span.bold) else out += span
    }

    private fun isTableStart(line: String, next: String?): Boolean =
        line.trimStart().startsWith("|") && next != null && next.contains('-') && tableSeparator.matches(next)

    private fun cells(line: String): List<String> {
        var t = line.trim()
        if (t.startsWith("|")) t = t.substring(1)
        if (t.endsWith("|")) t = t.dropLast(1)
        return t.split('|').map { it.trim() }
    }

    /** Soft line breaks: a space between Latin text, nothing between CJK characters. */
    private fun join(parts: List<String>): String = parts.fold("") { acc, p ->
        when {
            acc.isEmpty() -> p
            isCjk(acc.last()) && p.isNotEmpty() && isCjk(p.first()) -> acc + p
            else -> "$acc $p"
        }
    }

    internal fun isCjk(c: Char): Boolean = c.code in 0x2E80..0x9FFF || c.code in 0xF900..0xFAFF || c.code in 0xFF00..0xFFEF
}

/**
 * How the guide page draws a [GuideMarkdown.Block.Table]:
 * - a real grid (header row, column rules) when every text column gets at least [MIN_COLUMN_EMS] ems of the cell font; a
 *   short first column (e.g. "Level" / "级别" and a digit) takes only its own width, the other columns share the rest;
 * - otherwise (large fonts, narrow phones) one line per row ([rowLine]): the first cell in bold, then the other cells after
 *   " · ", from the third column on with their column name ("Made-up example: …" / "编的例子：…").
 * Pure Kotlin (pixels in, decision out), unit-tested on the JVM.
 */
object GuideTableFit {
    /** About 7 CJK characters or 12 Latin letters a line: narrower columns break every second word. */
    const val MIN_COLUMN_EMS = 7f

    /** A first column at most this share of the width counts as narrow (it is sized to its text). */
    const val NARROW_FIRST_MAX_SHARE = 0.25f

    /** A grid fits; [firstColumnPx] = the narrow first column's width, null = all columns share the width equally. */
    data class Grid(val firstColumnPx: Float?)

    /**
     * [widthPx]: the table's width; [emPx]: the cell font size; [cellPaddingPx]: a cell's left + right padding;
     * [firstColumnPx]: the widest first-column cell on one line, padding included. Null = draw one line per row.
     */
    fun choose(columns: Int, widthPx: Float, emPx: Float, cellPaddingPx: Float, firstColumnPx: Float): Grid? {
        if (columns <= 1) return Grid(null)
        val narrowFirst = firstColumnPx <= widthPx * NARROW_FIRST_MAX_SHARE
        val textColumns = if (narrowFirst) columns - 1 else columns
        val left = widthPx - (if (narrowFirst) firstColumnPx else 0f)
        val perColumn = left / textColumns - cellPaddingPx
        return if (perColumn >= MIN_COLUMN_EMS * emPx) Grid(if (narrowFirst) firstColumnPx else null) else null
    }

    /** One table row as one line of text (the narrow-screen form; see the class comment). */
    fun rowLine(header: List<List<GuideMarkdown.Span>>, row: List<List<GuideMarkdown.Span>>): List<GuideMarkdown.Span> {
        fun text(spans: List<GuideMarkdown.Span>?) = spans.orEmpty().joinToString("") { it.text }
        val out = ArrayList<GuideMarkdown.Span>()
        val first = text(row.firstOrNull())
        // A short first cell (a number, a code) reads better with its column name: "Level 0" / "级别 0".
        val lead = if (first.length <= 3 && text(header.firstOrNull()).isNotEmpty()) text(header.firstOrNull()) + " " + first else first
        if (lead.isNotEmpty()) out += GuideMarkdown.Span(lead, bold = true)
        for (k in 1 until row.size) {
            if (text(row[k]).isEmpty()) continue
            if (out.isNotEmpty()) out += GuideMarkdown.Span(" · ")
            val label = text(header.getOrNull(k))
            if (k >= 2 && label.isNotEmpty()) out += GuideMarkdown.Span(label + if (GuideMarkdown.isCjk(label.last())) "：" else ": ")
            out += row[k]
        }
        // Merge neighbours of the same weight (the guide draws spans as one text).
        return out.fold(ArrayList()) { acc, s ->
            val last = acc.lastOrNull()
            if (last != null && last.bold == s.bold) acc[acc.size - 1] = GuideMarkdown.Span(last.text + s.text, s.bold) else acc += s
            acc
        }
    }
}

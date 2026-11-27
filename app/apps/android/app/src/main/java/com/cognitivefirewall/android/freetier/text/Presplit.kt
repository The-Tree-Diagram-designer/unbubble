package com.cognitivefirewall.android.freetier.text

import com.cognitivefirewall.android.core.text.JsRegex
import com.cognitivefirewall.android.core.text.Subject
import com.cognitivefirewall.android.core.text.isJsWhitespace
import com.cognitivefirewall.android.core.text.jsTrim

/** A post (or one piece of a split post): the fields `presplit` and `sentencesOf` read. */
data class Post(
    val id: String,
    /** "zh" selects the Chinese thresholds; anything else (incl. null) the English ones. */
    val lang: String?,
    val headline: String?,
    val text: String?,
    /** Set on the pieces of a split post; null on a whole post. */
    val piece: PieceInfo? = null,
)

/** JS `piece: {k, n, of, kind, intro_as_headline, source_line_appended}`. */
data class PieceInfo(
    val k: Int,
    val n: Int,
    val of: String,
    val kind: String,
    val introAsHeadline: Boolean,
    val sourceLineAppended: Boolean,
)

/** JS `{split, why, pieces}`; when split is false, pieces = [the post unchanged]. */
data class PresplitResult(val split: Boolean, val why: String, val pieces: List<Post>)

/**
 * Exact port of `presplit` of the training-side presplit-md60.mjs ([Presplit.VERSION], source sha256
 * [Presplit.SOURCE_SHA256]): the MD6.0 multi-message pre-split. Every regex is the JS one rewritten for
 * java.util.regex with the JS meaning made explicit (no engine flags, which Android's ICU interprets differently):
 * `\s` / `\S` -> the JS whitespace class ([WS] / [NWS]), `.` -> [DOT] (JS excludes only \n \r U+2028 U+2029; Java also
 * U+0085), `\d` -> [0-9], `$` -> `\z`, `\b` -> ASCII lookarounds, `i` (no `u`) -> ASCII-lowered subject + lower-case source
 * ([JsRegex] asciiLowerSubject); subjects are matched with surrogates masked so `{m,n}` counts UTF-16 units as JS does.
 * `len()` counts code points after removing JS whitespace.
 */
object Presplit {
    const val VERSION: String = "presplit-md60 v2"
    const val SOURCE_SHA256: String = "1201144f52279fadef78a42fc133380f0d8a93c4e939fc020db9780640a9d091"

    private const val WSC = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"
    private const val WS = "[$WSC]"
    private const val NWS = "[^$WSC]"
    private const val DOT = "[^\\n\\r\\u2028\\u2029]"
    private const val B0 = "(?<![A-Za-z0-9_])" // \b before a word character
    private const val B1 = "(?![A-Za-z0-9_])" // \b after a word character

    private fun re(src: String) = JsRegex(src)
    private fun reI(src: String) = JsRegex(src, asciiLowerSubject = true) // source must be lower-case ASCII

    private class Lang(val min: Int, val introMax: Int, val introMaxStrong: Int, val trailerMax: Int, val titleMax: Int)
    private val ZH = Lang(min = 12, introMax = 80, introMaxStrong = 200, trailerMax = 60, titleMax = 30)
    private val EN = Lang(min = 40, introMax = 220, introMaxStrong = 450, trailerMax = 160, titleMax = 90)
    private const val MAX_PIECES = 12

    private val DIGEST_WORDS = reI(
        "汇总|合集|盘点|速览|早报|晚报|午报|简讯|要闻|快讯|辟谣|谣言粉碎|一周|周报|日报|新闻摘要|热点|榜单|${B0}digest$B1|round-?up|briefing|news in brief|in brief|headlines|fact[- ]?checks?|myths?$B1|rumou?rs?$B1|debunk",
    )
    private val ARGUMENT_INTRO = reI(
        "原因|理由|因为|步骤|方法|技巧|建议|注意事项|如下[:：]?$WS*\\z|有[一二三四五六七八九十两0-9]+[点个条种][:：]?$WS*\\z|reasons?|steps?|tips?|ways?$B1|here'?s why|because",
    )
    private val STRONG_DIGEST = reI("汇总|盘点|辟谣|digest|round-?up|myths?|rumou?rs?")
    private val LABEL_HEAD = re(
        "^$WS*[【\\[]?$WS*(辟$WS*谣|误$WS*区|通$WS*报|科$WS*普|提$WS*醒|权$WS*威$WS*发$WS*布|快$WS*讯|解$WS*读)$WS*[】\\]]?(?:$WS+|[:：]$WS*)(?=$NWS)",
    )
    private val RUMOR_HEAD = re("^$WS*[【\\[(（]?$WS*(谣言|传言|网传|流言|误区|说法|提示|提醒|警示)$WS*[0-9一二三四五六七八九十]*$WS*[】\\])）]?$WS*[:：]")
    private val TRUTH_HEAD = re("^$WS*[【\\[(（]?$WS*(真相|辟谣|事实|核查|解读|结论|正解|详情)$WS*[0-9一二三四五六七八九十]*$WS*[】\\])）]?$WS*[:：]")
    private val CLAIM_HEAD_EN = reI("^$WS*(claim|rumou?r|myth)$WS*#?[0-9]*$WS*[:：]")
    private val FACT_HEAD_EN = reI("^$WS*(fact|truth|verdict|reality|the facts?)$WS*#?[0-9]*$WS*[:：]")
    private val BRACKET_TITLE = re("^$WS*【[^】]{2,40}】")
    private val SOURCE_LINE = reI("^$WS*[（(]?$WS*(来源|出处|source|via)$WS*[:：]")
    private val SENTENCE_END = re("[。；;！!？?]$WS*\\z")
    private val ITEM_1 = re("^$WS*([0-9]{1,2})$WS*[.．、)）]$WS*(?![0-9])")
    private val ITEM_2 = re("^$WS*[（(]$WS*([0-9]{1,2})$WS*[)）]")
    private val ITEM_3 = re("^$WS*([一二三四五六七八九十])$WS*[、.．]")
    private val ITEM_4 = re("^$WS*([①-⑳])")
    private val DOC_TITLE = re("^$WS*$NWS$DOT{1,38}(通告|通知|公告|通报|声明|倡议书|告知书|告市民书)$WS*\\z")
    private val DOC_DATE = re("^$WS*[0-9]{4}$WS*年$WS*[0-9]{1,2}$WS*月$WS*[0-9]{1,2}$WS*日$WS*\\z")
    private val ISSUER = re("^$WS*[^$WSC，。：:；;！!？?、]{4,30}$WS*\\z")
    private val ATTACHMENT = re("^$WS*(全文|附件|原文|附：|附:)")
    private val PARA_BREAK = Regex("\\n$WS*\\n")
    private val CN = mapOf('一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9, '十' to 10)

    private fun JsRegex.group1(s: String): String? = matcher(Subject(s)).find(0)?.group(1)

    private fun itemNo(line: String): Int? {
        ITEM_1.group1(line)?.let { return it.toInt() }
        ITEM_2.group1(line)?.let { return it.toInt() }
        ITEM_3.group1(line)?.let { return CN.getValue(it[0]) }
        ITEM_4.group1(line)?.let { return it[0].code - 0x2460 + 1 }
        return null
    }

    /** JS `[...String(s).replace(/\s+/g, '')].length`. */
    internal fun len(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) { n++; i += 2; continue }
            if (!isJsWhitespace(c.code)) n++
            i++
        }
        return n
    }

    private class Line(val l: String, val i: Int)

    /** JS `presplit(c)`. */
    fun presplit(c: Post): PresplitResult {
        val lang = if (c.lang == "zh") ZH else EN
        val lines = (c.text ?: "").replace("\r\n", "\n").split('\n')
        fun whole(why: String) = PresplitResult(false, why, listOf(c))
        val nonEmpty = lines.mapIndexedNotNull { i, l -> if (l.jsTrim().isNotEmpty()) Line(l, i) else null }
        if (nonEmpty.size < 2) return whole("one line")

        // (0) labelled blocks of a refutation digest
        val labelIdx = nonEmpty.filter { LABEL_HEAD.test(it.l) }.map { it.i }
        if (labelIdx.size >= 2) return cut(c, lines, labelIdx, "labelled_blocks", lang, true)

        // (a) rumour / truth blocks
        val rumorIdx = nonEmpty.filter { RUMOR_HEAD.test(it.l) || CLAIM_HEAD_EN.test(it.l) }.map { it.i }
        val truthIdx = nonEmpty.filter { TRUTH_HEAD.test(it.l) || FACT_HEAD_EN.test(it.l) }.map { it.i }
        if (rumorIdx.size >= 2 && truthIdx.size >= rumorIdx.size) {
            val ok = rumorIdx.withIndex().all { (k, ri) ->
                val nextRi = if (k + 1 < rumorIdx.size) rumorIdx[k + 1] else Int.MAX_VALUE
                truthIdx.any { ti -> ti > ri && ti < nextRi }
            }
            if (!ok) return whole("rumour/truth blocks not paired")
            val starts = rumorIdx.map { ri ->
                val prev = nonEmpty.lastOrNull { it.i < ri }
                val titleLike = prev != null && (BRACKET_TITLE.test(prev.l) ||
                    (itemNo(prev.l) != null && len(prev.l) <= lang.titleMax && !SENTENCE_END.test(prev.l)))
                if (titleLike && prev!!.i !in rumorIdx && prev.i !in truthIdx) prev.i else ri
            }
            return cut(c, lines, starts, "rumour_truth_blocks", lang, true)
        }
        if (rumorIdx.size >= 2) return whole("rumour heads without truth blocks: boundaries unclear")

        // (b) bracketed item titles 【…】 at line starts
        val brIdx = nonEmpty.filter { BRACKET_TITLE.test(it.l) }.map { it.i }
        if (brIdx.size >= 2) return cut(c, lines, brIdx, "bracketed_titles", lang, brIdx.size >= 3)

        // (d) embedded official documents
        when (val docs = documentBlocks(lines, lang)) {
            null -> {}
            is Docs.Whole -> return whole(docs.why)
            is Docs.Split -> return cut(c, lines, docs.starts, "embedded_document", lang, true, docs.ends)
        }

        // (c) numbered list + digest signal
        val num = nonEmpty.mapNotNull { x -> itemNo(x.l)?.let { x to it } }
        if (num.size >= 2) {
            val firstLine = nonEmpty[0].l
            val introLines = nonEmpty.filter { it.i < num[0].first.i }.map { it.l }
            val intro = introLines.joinToString(" ")
            val headline = c.headline ?: ""
            val signal = DIGEST_WORDS.test(headline) || DIGEST_WORDS.test(intro) || DIGEST_WORDS.test(firstLine)
            if (!signal) return whole("numbered list without a digest signal (one message with several points)")
            if (ARGUMENT_INTRO.test(introLines.lastOrNull() ?: "") && !STRONG_DIGEST.test(intro + headline)) {
                return whole("numbered list announces reasons, steps or tips")
            }
            val seq = num.map { it.second }
            if (seq[0] != 1) return whole("numbering does not start at 1")
            for (k in 1 until seq.size) if (seq[k] != seq[k - 1] + 1) return whole("numbering not sequential (nested or mixed lists)")
            return cut(c, lines, num.map { it.first.i }, "numbered_digest", lang, false)
        }
        return whole("no digest form")
    }

    /** JS `array.slice(start, end)` on a list (clamped; empty when end <= start). */
    private fun List<String>.jsSlice(start: Int, end: Int = size): List<String> {
        val from = if (start < 0) maxOf(size + start, 0) else minOf(start, size)
        val to = if (end < 0) maxOf(size + end, 0) else minOf(end, size)
        return if (from >= to) emptyList() else subList(from, to)
    }

    private fun cut(c: Post, lines: List<String>, starts: List<Int>, kind: String, lang: Lang, strong: Boolean, ends: List<Int>? = null): PresplitResult {
        if (starts.size > MAX_PIECES) return PresplitResult(false, "$kind: ${starts.size} items > $MAX_PIECES (whole post)", listOf(c))
        val firstStart = starts[0]
        val intro = lines.jsSlice(0, firstStart).joinToString("\n").jsTrim()
        if (len(intro) > (if (strong) lang.introMaxStrong else lang.introMax)) return PresplitResult(false, "$kind: intro too long (boundaries unclear)", listOf(c))
        var lastLine = lines.size
        while (lastLine > firstStart && lines[lastLine - 1].jsTrim().isEmpty()) lastLine--
        val srcLine = if (lastLine > starts.last() + 1 && SOURCE_LINE.test(lines[lastLine - 1]) && len(lines[lastLine - 1]) <= 60) lines[lastLine - 1].jsTrim() else null
        val endAll = if (srcLine != null) lastLine - 1 else lines.size
        val bodies = starts.indices.map { k ->
            val end = ends?.getOrNull(k) ?: if (k + 1 < starts.size) starts[k + 1] else endAll
            lines.jsSlice(starts[k], end).joinToString("\n").jsTrim()
        }
        val lens = bodies.map { len(it) }
        val paras = PARA_BREAK.split(bodies.last())
        val others = lens.dropLast(1).sorted()
        val median = others.getOrNull(others.size / 2) ?: 0
        if (!strong && paras.size > 1 && len(paras.drop(1).joinToString("")) > lang.trailerMax && lens.last() > 3 * median) {
            return PresplitResult(false, "$kind: long text after the last item (boundaries unclear)", listOf(c))
        }
        if (lens.any { it < lang.min }) return PresplitResult(false, "$kind: an item is too short to be a message", listOf(c))
        val total = lens.sum()
        if (lens.max() > 0.8 * total && bodies.size <= 3) return PresplitResult(false, "$kind: one item carries almost the whole text", listOf(c))
        val headline = if (!c.headline.isNullOrEmpty()) c.headline else if (intro.isNotEmpty() && len(intro) <= lang.introMax) intro.split('\n')[0] else ""
        return PresplitResult(
            true, kind,
            bodies.mapIndexed { k, t ->
                c.copy(
                    id = "${c.id}#p${k + 1}",
                    headline = headline,
                    text = if (srcLine != null) "$t\n$srcLine" else t,
                    piece = PieceInfo(k + 1, bodies.size, c.id, kind, c.headline.isNullOrEmpty() && headline.isNotEmpty(), srcLine != null),
                )
            },
        )
    }

    private sealed class Docs {
        class Whole(val why: String) : Docs()
        class Split(val starts: List<Int>, val ends: List<Int>) : Docs()
    }

    private class Seg(val s: Int, var e: Int, val doc: Boolean)

    private fun documentBlocks(lines: List<String>, lang: Lang): Docs? {
        val nonEmpty = lines.mapIndexedNotNull { i, l -> if (l.jsTrim().isNotEmpty()) Line(l, i) else null }
        val blocks = ArrayList<Seg>()
        var k = 0
        while (k < nonEmpty.size) {
            if (!DOC_TITLE.test(nonEmpty[k].l)) { k++; continue }
            var end: Int? = null
            for (m in k + 3 until nonEmpty.size) {
                if (DOC_TITLE.test(nonEmpty[m].l)) break
                if (DOC_DATE.test(nonEmpty[m].l) && ISSUER.test(nonEmpty[m - 1].l)) { end = nonEmpty[m].i; break }
            }
            if (end == null) { k++; continue }
            blocks.add(Seg(nonEmpty[k].i, end + 1, true))
            k = nonEmpty.indexOfFirst { it.i == end } + 1
        }
        if (blocks.isEmpty()) return null
        if (blocks.size > 1) return Docs.Whole("embedded documents: several notices (one matter; boundaries unclear)")
        val before = len(lines.jsSlice(0, blocks[0].s).joinToString("\n"))
        if (before > lang.introMax) return Docs.Whole("embedded document inside a report about it (text before it)")
        val afterFirst = lines.jsSlice(blocks[0].e).firstOrNull { it.jsTrim().isNotEmpty() } ?: ""
        if (ATTACHMENT.test(afterFirst)) return Docs.Whole("embedded document followed by its own full text or attachment")
        val segs = ArrayList<Seg>()
        var at = 0
        for (b in blocks) {
            if (b.s > at) segs.add(Seg(at, b.s, false))
            segs.add(b)
            at = b.e
        }
        if (at < lines.size) segs.add(Seg(at, lines.size, false))
        fun lenOf(g: Seg) = len(lines.jsSlice(g.s, g.e).joinToString("\n"))
        val pieces = ArrayList<Seg>()
        for (g in segs) {
            val l = lenOf(g)
            if (l == 0) continue
            if (!g.doc && l < 4 * lang.min) {
                if (pieces.isNotEmpty()) { pieces.last().e = g.e; continue }
                if (l > lang.introMaxStrong) return Docs.Whole("embedded document: unclear text before it")
                continue
            }
            pieces.add(Seg(g.s, g.e, g.doc))
        }
        if (pieces.size < 2) return Docs.Whole("embedded document: nothing else long enough to be its own message")
        return Docs.Split(pieces.map { it.s }, pieces.map { it.e })
    }
}

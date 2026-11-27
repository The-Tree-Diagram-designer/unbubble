package com.cognitivefirewall.android.core.text

/*
 * The prefilter's literature score (no literary work is read: novels, poetry, prose). It extends the
 * fiction score ([fictionLikeness], same threshold 50) with poetry recognised BY STRUCTURE and prose recognised ONLY BY AN
 * EXPLICIT MARKER. Cheap local surface rules on REDACTED text; never a judgment of truth, stance or quality; nothing kept.
 *
 * Why prose needs a marker: an unmarked first-person account ("我停了降压药以后……") may be exactly the level-5 content that
 * must be reminded; guessing "prose" from style would silence it. So prose counts only when the post labels itself or sits in
 * a literature venue.
 *
 * Families added to the fiction ones (each counted once; literature = total ≥ [LITERATURE_THRESHOLD_POINTS] = 50):
 *   CLASSICAL_VERSE  50  ≥ 4 clauses of exactly 5 (or exactly 7) Han characters making up ≥ 90 % of the clauses and ≥ 80 % of
 *                        the body's Han characters (五言 / 七言; rhyme is not checked). Note: rhymed folk jingles (顺口溜) with
 *                        claims also match: they are folk verse, and no verse is read.
 *   MODERN_VERSE     30 / 50  Chinese or English lineated verse: ≥ 6 short lines (zh 2–24 characters; en ≤ 70 characters,
 *                        ≤ 9 words, ≥ 70 % starting with a capital), ≥ 70 % without a sentence end, ≥ 70 % of the lines within
 *                        half to double the median length, and no list / UI line (numbered or bulleted lines, #, @, links,
 *                        clock times). 50 only with ≥ 10 lines, ≥ 90 % without a sentence end and ≥ 85 % within the band.
 *   GENRE_MARKER     50 / 30  the post labels itself: a tag #散文 #随笔 #美文 #诗 #诗歌 #现代诗 #古诗 #诗词 #词 #prose #poem
 *                        #poems #poetry …, or a title word 散文 现代诗 诗歌 诗词 古诗 组诗 小诗 美文 七律 五律 七绝 五绝 律诗 绝句, a
 *                        common 词牌 name in the 调名·题目 form, 【诗】 / （词） brackets, "poem" / "poetry" (50); 随笔 or "prose" in the title (30:
 *                        "投资随笔" and the like are opinion posts). A bare 诗 or 词 in a title is not a marker (史诗, 歌词, 台词).
 *   VENUE            50  the board / bar / page name, when the reader could read it: 诗歌 诗词 现代诗 古诗 散文 文学 舞文弄墨 小说
 *                        poetry poems literature fiction (诗歌吧, 舞文弄墨, 天涯文学 …).
 */

enum class LiteratureCue { FICTION, CLASSICAL_VERSE, MODERN_VERSE, GENRE_MARKER, VENUE }

/** Never contains text: the total, the decision, the literature cue families, the fiction cue families inside it, and which
 *  marker rule fired ([marker]: one of [MARKER_RULES], a code from this file's vocabulary, never post text). */
data class LiteratureLikeness(val score: Int, val literature: Boolean, val cues: List<LiteratureCue>, val fictionCues: List<FictionCue>, val fictionScore: Int,
    val marker: String? = null)

/** The marker rule codes (closed vocabulary). */
val MARKER_RULES: List<String> = listOf("tag", "title_genre_word", "title_ci_pattern", "title_bracket", "title_en", "title_weak")

const val LITERATURE_THRESHOLD_POINTS: Int = FICTION_THRESHOLD_POINTS

private val HAN = Regex("[\\u3400-\\u9fff\\uf900-\\ufaff]")
private val CLAUSE_SPLIT = Regex("[，,。.！!？?；;、：:\\n\\s]+")
private val SENTENCE_END = Regex("[。！？!?.…]['\"”’」』)）]*$")
private val LIST_OR_UI = Regex("^\\s*(?:\\d{1,3}[.、)）]|[-•·*▪●○]|[（(]?[一二三四五六七八九十]+[）)、])|[#@]|https?://|www\\.|\\d{1,2}:\\d{2}")

private val STRONG_TAG = Regex("#(?:散文|随笔|美文|诗歌|现代诗|古诗|诗词|原创诗歌|prose|poems?|poetry|poetrycommunity|haiku)|#(?:诗|词)(?=$|[\\s#，,。！!？?])", RegexOption.IGNORE_CASE)
private val TITLE_STRONG_ZH = listOf("散文", "现代诗", "诗歌", "诗词", "古诗", "组诗", "小诗", "美文", "七律", "五律", "七绝", "五绝", "律诗", "绝句")
// 词牌 names only in the 调名·题目 form ("浣溪沙·春景"): bare, several are also film / TV / flower names (满江红, 临江仙, 虞美人).
private val TITLE_CI = Regex("(?:浣溪沙|水调歌头|念奴娇|沁园春|蝶恋花|鹧鸪天|西江月|临江仙|满江红|如梦令|菩萨蛮|清平乐|虞美人|卜算子|江城子|破阵子|青玉案|雨霖铃)\\s*[·•・.．]")
private val TITLE_BRACKET = Regex("[【（(〔\\[](?:诗|词|散文|随笔|现代诗)[】）)〕\\]]")
private val TITLE_STRONG_EN = Regex("\\b(?:poem|poems|poetry)\\b", RegexOption.IGNORE_CASE)
private val TITLE_WEAK = Regex("随笔|\\bprose\\b", RegexOption.IGNORE_CASE)
private val VENUE_WORDS = Regex("诗歌|诗词|现代诗|古诗|散文|文学|舞文弄墨|小说|poetry|poems|literature|fiction", RegexOption.IGNORE_CASE)

/** The literature score of a text with its title / headline and (when the reader could read it) its board / bar name. */
fun literatureLikeness(text: String, title: String? = null, venue: String? = null): LiteratureLikeness {
    val fiction = fictionLikeness(text, title)
    val cues = ArrayList<LiteratureCue>()
    var score = 0
    if (fiction.score > 0) { score += fiction.score; cues += LiteratureCue.FICTION }

    val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() && (HAN.containsMatchIn(it) || it.any(Char::isLetterOrDigit)) }
    val classical = classicalVerse(text)
    if (classical) { score += 50; cues += LiteratureCue.CLASSICAL_VERSE }
    val modern = if (classical) 0 else modernVerse(lines)
    if (modern > 0) { score += modern; cues += LiteratureCue.MODERN_VERSE }

    val t = title?.trim().orEmpty()
    val rule = when {
        STRONG_TAG.containsMatchIn(text) || STRONG_TAG.containsMatchIn(t) -> "tag"
        TITLE_STRONG_ZH.any { t.contains(it) } -> "title_genre_word"
        TITLE_CI.containsMatchIn(t) -> "title_ci_pattern"
        TITLE_BRACKET.containsMatchIn(t) -> "title_bracket"
        TITLE_STRONG_EN.containsMatchIn(t) -> "title_en"
        TITLE_WEAK.containsMatchIn(t) -> "title_weak"
        else -> null
    }
    val marker = when (rule) { null -> 0; "title_weak" -> 30; else -> 50 }
    if (marker > 0) { score += marker; cues += LiteratureCue.GENRE_MARKER }

    if (venue != null && VENUE_WORDS.containsMatchIn(venue)) { score += 50; cues += LiteratureCue.VENUE }

    return LiteratureLikeness(score, score >= LITERATURE_THRESHOLD_POINTS, cues, fiction.cues, fiction.score, rule)
}

/** 五言 / 七言: ≥ 4 all-Han clauses of the same length 5 or 7, ≥ 90 % of the clauses, ≥ 80 % of the body's Han characters. */
private fun classicalVerse(text: String): Boolean {
    val clauses = text.split(CLAUSE_SPLIT).map { it.trim() }.filter { c -> c.isNotEmpty() && HAN.containsMatchIn(c) }
    if (clauses.size < 4) return false
    val pure = clauses.filter { c -> c.all { HAN.matches(it.toString()) } }
    for (n in listOf(5, 7)) {
        val verse = pure.count { it.length == n }
        if (verse < 4 || verse < 0.9 * clauses.size) continue
        val hanTotal = HAN.findAll(text).count()
        if (verse * n >= 0.8 * hanTotal) return true
    }
    return false
}

/** Lineated verse (zh or en): 0, 30 or 50 points (see the file comment). */
private fun modernVerse(lines: List<String>): Int {
    if (lines.size < 6 || lines.any { LIST_OR_UI.containsMatchIn(it) }) return 0
    val zh = lines.count { HAN.containsMatchIn(it) } >= lines.size * 0.7
    val len = lines.map { l -> if (zh) l.count { !it.isWhitespace() } else l.length }
    val shortOk = if (zh) len.all { it in 2..24 } else len.all { it in 2..70 } && lines.all { it.split(Regex("\\s+")).size <= 9 }
    if (!shortOk) return 0
    if (!zh && lines.count { it.first().isUpperCase() } < lines.size * 0.7) return 0
    val noEnd = lines.count { !SENTENCE_END.containsMatchIn(it) }.toDouble() / lines.size
    val median = len.sorted()[len.size / 2].toDouble()
    val inBand = len.count { it >= median / 2 && it <= median * 2 }.toDouble() / lines.size
    if (noEnd < 0.7 || inBand < 0.7) return 0
    return if (lines.size >= 10 && noEnd >= 0.9 && inBand >= 0.85) 50 else 30
}

package com.cognitivefirewall.android.freetier.law

import com.cognitivefirewall.android.core.text.JsRegex
import com.cognitivefirewall.android.core.text.Subject
import com.cognitivefirewall.android.core.text.asciiLower
import com.cognitivefirewall.android.core.text.isJsWhitespace
import com.cognitivefirewall.android.core.text.jsTrim
import com.cognitivefirewall.android.freetier.text.PieceInfo
import com.cognitivefirewall.android.freetier.text.Post
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Exact port of the G2.1 compilation splitter, the JS reference ([VERSION], source sha256
 * [SOURCE_SHA256]): the "G2.1 第 2 追加款" clause, enacted in law v1.1 = v3.22 and verbatim the
 * same through the launch law v3.33 (the reference stamps it law v3.31, [LAW_STAMP]). g21-split-1.1 = 1.0 + the five fixes
 * (a)–(e) that only let a split through where a 1.0 check refused for a reason that did not apply (daily-digest genre cues,
 * a refutation column of paired labels of two or more kinds without a title cue, a weak "4、7月…" item number between items
 * 3 and 5, a subheading naming the collection as its title, a closing subheading such as 【微语】 as background) and the
 * boundary change (f) (credit lines at the very end of the post are background). A post made of several
 * mutually unrelated, self-complete items ("今日辟谣", "新闻两则" kinds) is judged item by item; the collection's title and lead
 * are background for every item (G2.1-①); items linked by argument, or any doubt, keep the whole post (G2.1-②, so every check
 * can only refuse a split); only the visible layout and content count, never the publisher, and each item is still read to
 * its end (G2.1-③). The rules and the law clause each serves are commented in the JS reference.
 *
 * Port rules: every regex source is built here exactly as the reference builds it ([RX]; the parity test compares them with
 * the golden's copy) and matched with [JsRegex] (surrogates masked, so classes and counts work on UTF-16 code units as in JS)
 * on an ASCII-lowered subject; no engine flags. Offsets are UTF-16 indices (Kotlin String indices = JS string indices);
 * lengths count code points without JS whitespace; integer arithmetic only. Parity: CompilationSplitterParityTest over
 * the reference's golden cases. Pure Kotlin (no Android types).
 *
 * Used only when the loaded law pack's mode is in [LAW_MODES] (FreeTierAnalyzer); law v3.21 never runs it.
 */
object CompilationSplitter {
    const val VERSION: String = "g21-split-1.1"
    /** The reference's stamp: the clause is the same from v3.22 to v3.33; the reference names v3.31 (sha256 0525fa07…). */
    const val LAW_STAMP: String = "law v3.31"
    const val LAW_SHA256: String = "0525fa07f33c5551082a4e3a75b3e19519e1cb160e30cb76942158589ee7e470"
    /** sha256 of the JS reference this file ports (compilation-split.mjs on the training side; the golden names the same sha256). */
    const val SOURCE_SHA256: String = "6d60b06e1dd485073f02decdc81b3dee9e4d2220702e1f6e043c28a57e470ce0"

    /** Law modes in which G2.1 第 2 追加款 is in force (law v1.1 = v3.22, and the launch law v3.33). */
    val LAW_MODES: Set<String> = setOf("v3.22", "v3.33")
    fun appliesTo(lawMode: String): Boolean = lawMode in LAW_MODES

    private class Lim(val min: Int, val leadMax: Int, val trailerMax: Int)
    private val ZH = Lim(min = 20, leadMax = 200, trailerMax = 60)
    private val EN = Lim(min = 60, leadMax = 450, trailerMax = 160)
    const val MAX_ITEMS: Int = 12
    const val OVERLAP_PCT: Int = 30
    const val OVERLAP_MIN_SHARED: Int = 3

    // ------------------------------------------------------------------------------------------------ regex sources
    private val IDSP: String = 0x3000.toChar().toString() // ideographic space
    private const val NL: String = "\n"
    private const val NB: String = "(?<![a-z0-9_])"
    private const val NA: String = "(?![a-z0-9_])"
    private const val NUMZH: String = "[一二两三四五六七八九十0-9０-９]"
    private val SP: String = "[ ${IDSP}]"
    private const val MANY: String = "(?:[两二三四五六七八九]|十[一二三四五六七八九]?|[2-9２-９]|[1-9１-９][0-9０-９])"
    private fun spaced(w: String): String = w.map { it.toString() }.joinToString("${SP}*")
    private fun spacedAlt(ws: List<String>): String = ws.joinToString("|") { spaced(it) }

    /** The regex sources, in the reference's order (identical strings; see the class comment). */
    val RX: Map<String, String> = linkedMapOf(
        "CUE" to listOf(
            "今日辟谣|辟谣(?:合集|汇总|集锦|速递|榜|周报|月报|日报|专栏)|谣言(?:粉碎|榜|汇总|合集)|一周辟谣|每日辟谣",
            "新闻${MANY}则|${MANY}则(?:新闻|消息|简讯|快讯|要闻|资讯|辟谣)",
            "(?:新闻|财经|科技|体育|健康|今日|每日|周末|[0-9０-９]{1,2}月[0-9０-９]{1,2}日)(?:早报|晚报|午报|夜报|早餐|简报)",
            """(?:^|[${NL}【\[（(｜|丨:：\-—${IDSP} ])(?:早报|晚报|午报|夜报|简报)""",
            // 1.1 (a): "晨报" after a day word or a boundary (a paper named "…晨报" is no cue), and "N秒读懂世界"
            """(?:今日|每日|每天|周末|[0-9０-９]{1,2}月[0-9０-９]{1,2}日)晨报|(?:^|[${NL}【\[（(｜|丨:：\-—${IDSP} ])晨报""",
            "[0-9０-９]{1,3}秒(?:读懂|看懂)(?:世界|天下|全球|新闻)",
            "要闻|新闻(?:速览|摘要|汇总|合集|集锦|一览|速递|盘点)",
            "(?:今日|每日|一周|本周|财经|新闻|早间|午间|晚间|夜间|国际|国内|[0-9０-９]{1,2}月[0-9０-９]{1,2}日)(?:快讯|简讯)|(?:快讯|简讯)(?:合集|汇总|速览|一览|集锦)",
            "(?:今日|每日|一周|本周|上周|周末|每周)(?:要闻|新闻|热点|简报|速览|回顾|盘点|快讯|资讯|大事)",
            "(?:资讯|消息|热点|热搜)(?:汇总|速递|速览|快报|合集|一览|盘点)",
            """${NB}(?:news|weekly|daily|morning|evening|weekend|world|business|tech|sports|health)[ \-]?(?:briefs?|briefing|digest|round-?up|recap|wrap|wrap-up|bulletin)${NA}""",
            "${NB}(?:briefs|in brief|news digest|week in review|top stories|top headlines|quick hits|news bites|fact[- ]?checks|myths busted|debunked myths)${NA}",
            "${NB}what you (?:may have |might have )?missed${NA}|${NB}[0-9]{1,2} (?:things|stories) (?:you |we )?(?:may have |might have )?missed${NA}",
        ).joinToString("|"),
        "ARGUMENT" to listOf(
            "原因|理由|为什么|为何|因为|所以|步骤|方法|办法|技巧|攻略|教程|指南|建议|注意事项|如何|怎样|怎么|几点",
            "${NUMZH}{1,2}(?:点|个原因|个理由|条建议|个建议|个方法|个步骤|个技巧|个习惯|种方法|大原因|大理由)",
            "看法|观点|分析|评论|心得|体会|感想|论证|启示|教训|规律|秘诀|好处|坏处|危害|区别|复盘|点评",
            "${NB}(?:reasons?|why|because|steps?|tips?|ways to|how to|how i|lessons?|arguments?|guide|tutorial|takeaways?|thoughts|my take|analysis|opinion|explained|benefits|dangers|mistakes|signs)${NA}",
        ).joinToString("|"),
        "ANNOUNCED" to """(?:说|称|表示|写道|指出|宣布|通知|规定|要求|强调|提出|如下|发文|公告|said|says|wrote|writes|stated|announced|reads)[ ${IDSP}]*[:：][ ${IDSP}]*(?![^\n])""",
        "CONNECTIVE_START" to listOf(
            "^(?:因此|所以|因而|于是|总之|综上|可见|由此|这说明|这表明|这意味着|这也说明|这就是说|那么|其次|再次|再者|此外|另外|而且|并且|同时|但是|然而|不过|最后|首先|第二|第三|另一方面|相反|同样|也就是说|换句话说|例如|比如|但)",
            "^(?:therefore|thus|hence|so|this shows|this means|that is why|that's why|as a result|consequently|in conclusion|overall|also|moreover|furthermore|additionally|in addition|besides|plus|and|but|however|similarly|likewise|second|secondly|third|thirdly|finally|lastly|first|firstly|for example|for instance|another|on the other hand|meanwhile)${NA}",
        ).joinToString("|"),
        "XREF" to listOf(
            "(?:上|前)一(?:条|则|点|项)|(?:以上|上述|前面|前述)(?:几|各|这几|${NUMZH}{1,2})(?:条|则|点|项|个)|第${NUMZH}{1,2}(?:条|则|点|项)(?:所|中|里|提到|说)|同上条",
            "${NB}(?:the previous (?:point|item|story|one)|the points above|the items above|all of the above|each of the above|as (?:noted|mentioned) in (?:point|item|story) [0-9]|see (?:point|item|story) [0-9])${NA}",
        ).joinToString("|"),
        "SYNTH_START" to listOf(
            "^(?:综上|总之|总而言之|总的来说|由此可见|归根结底|所以说|综合来看|可见)",
            "^(?:in conclusion|to sum up|in summary|overall|all in all|taken together|in short)${NA}",
        ).joinToString("|"),
        "LABEL_HEAD" to """^[【\[]?${SP}*(?:${spacedAlt(listOf("谣言", "传言", "网传", "流言", "误区", "科普", "声明", "通报", "提示", "提醒", "警示", "快讯", "预警", "权威发布"))})${SP}*[】\]]?(?:${SP}*[:：]|${SP}+)${SP}*(?=[^ ${IDSP}])""",
        "LABEL_ANY" to """^[【\[]?${SP}*[一-龥](?:${SP}*[一-龥]){1,3}${SP}*[】\]]?(?:${SP}*[:：]|${SP}+)${SP}*(?=[^ ${IDSP}])""",
        "BODY" to """^[【\[]?${SP}*(?:${spacedAlt(listOf("真相", "详情", "事实", "核查", "结论", "正解"))})${SP}*[】\]]?${SP}*[:：]""",
        "FOOTER" to """^[（(【\[]?[ ${IDSP}]*(?:来源|出处|转载|转自|编辑|责编|责任编辑|作者|记者|校对|审核|声明|免责|版权|原标题|原文|链接|点击|关注|点赞|欢迎|扫码|本文|微语|晨语|寄语|心语|语录|金句|每日一句|source|via|edited|editor|reporting|disclaimer|copyright|follow|subscribe|share|link|read more)""",
        // 1.1 (f): a credit line of the whole collection at the very end of the post (a role word at the line start, then a colon)
        "CREDIT" to """^(?:来源|出处|转载|转自|编辑|责编|责任编辑|值班编辑|实习编辑|作者|记者|通讯员|校对|责任校对|审核|审校|终审|统筹|策划|执行|监制|出品|设计|美编|主编|文字|摄影|摄像|制图|海报|视觉|剪辑|原标题|source|via|editor|edited by|reporting by)[ ${IDSP}]*[:：]""",
    )
    /** 1.1 (b): the section labels of a refutation / notice column (compared in code, not a regex). */
    val COLUMN_LABELS: List<String> = listOf("谣言", "传言", "网传", "流言", "辟谣", "误区", "科普", "通报", "提示", "提醒", "警示", "预警", "关注", "声明", "快讯", "权威发布")
    const val COLUMN_MIN_DISTINCT: Int = 2
    private val RE: Map<String, JsRegex> = RX.mapValues { (_, v) -> JsRegex(v) }
    private fun re(k: String): JsRegex = RE.getValue(k)

    // ------------------------------------------------------------------------------------------------ character helpers
    private const val CJK_NUM = "一二三四五六七八九"
    private const val NUMERAL_CHARS = "一二两三四五六七八九十0123456789０１２３４５６７８９"
    private const val SEP_CHARS = "-—–_*=~·•─━＝＊－～"
    private const val OPEN_Q = "“「『"
    private const val CLOSE_Q = "”」』"
    private val CUE_EDGE: String = NL + "【[（(｜|丨:：-— " + IDSP
    private const val HEAD_SEP = "—-｜|丨:：【】（）()[]"
    private const val SENT_END = "。！？!?.；;…"
    private val LEAD_PUNCT: String = " \t" + IDSP + "，,：:、.．!！?？。；;…—-*#\"“”'‘’「」『』()（）[]【】"
    private const val FUNCTION_CHARS = "的了是在和有我你他她它们这那也就都而及与或被把对为以于之其等个一不上中下到说要会可能将已还又很最更所着过来去得地吗呢吧啊么些每各某该此彼并且但因由从向给让使如若虽则即乃亦只没无非再便才却仍曾正比跟同"
    private val STOPWORDS: Set<String> = (
        "that this with from have were they them their there what when where which while will would could should " +
            "about after before been being into more most much many some such than then these those very also just only over under " +
            "said says your yours ours here does done make made like other each both even ever every because through again against " +
            "between during without within people year years time today week news report reported according still same well back " +
            "know think really things thing going want need first last next told tell call called including include whom whose " +
            "whether yeah okay sure maybe right left good great little long high take takes taken give given come comes came look " +
            "looks looked find found work works used using makes"
        ).split(' ').toSet()
    private val REPLY_CASE = listOf("【背景】", "【待判断", "[Context]", "[To judge", "（背景）", "（以下是第")
    private val FAMILY_ORDER = listOf("arabic", "paren", "cjk", "circled", "di", "label", "bracket", "heading")
    private val NUMBERED = setOf("arabic", "paren", "cjk", "circled", "di")

    private fun isDigit(c: Int) = c in 0x30..0x39 || c in 0xFF10..0xFF19
    private fun digitVal(c: Int) = if (c <= 0x39) c - 0x30 else c - 0xFF10
    private fun isSpace(c: Int) = c == 0x20 || c == 0x09 || c == 0x3000 || c == 0xA0
    private fun isCjk(c: Int) = c in 0x4E00..0x9FFF || c in 0x3400..0x4DBF
    private fun isAsciiLetter(c: Int) = c in 0x61..0x7A || c in 0x41..0x5A
    private fun isCjkNumChar(ch: Char) = ch == '十' || CJK_NUM.indexOf(ch) >= 0
    private fun String.has(ch: Char) = indexOf(ch) >= 0

    /** JS `len`: code points with JS whitespace removed (a surrogate pair once, a lone surrogate once). */
    fun len(s: String): Int {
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

    private fun cjkNum(s: String): Int {
        if (s.length == 1) return if (s == "十") 10 else CJK_NUM.indexOf(s[0]) + 1
        if (s.length == 2) {
            if (s[0] == '十' && CJK_NUM.has(s[1])) return 10 + CJK_NUM.indexOf(s[1]) + 1
            if (s[0] == '二' && s[1] == '十') return 20
        }
        return 0
    }

    /** JS `langOf`. */
    fun langOf(text: String, lang: String?): String {
        if (lang != null && asciiLower(lang).startsWith("zh")) return "zh"
        if (lang != null && lang.isNotEmpty()) return "en"
        var cjk = 0
        var lat = 0
        for (ch in text) { val c = ch.code; if (isCjk(c)) cjk++ else if (isAsciiLetter(c)) lat++ }
        return if (cjk * 3 >= lat && cjk > 0) "zh" else "en"
    }

    /** JS `tokensOf`. */
    fun tokensOf(s: String): Set<String> {
        val out = HashSet<String>()
        val low = asciiLower(s)
        for (i in 0 until low.length - 1) {
            val a = low[i].code
            val b = low[i + 1].code
            if (isCjk(a) && isCjk(b) && !FUNCTION_CHARS.has(low[i]) && !FUNCTION_CHARS.has(low[i + 1])) out.add(low.substring(i, i + 2))
        }
        val w = StringBuilder()
        for (i in 0..low.length) {
            val c = if (i < low.length) low[i].code else 0
            if (c in 0x61..0x7A) { w.append(low[i]); continue }
            if (w.length >= 4 && w.toString() !in STOPWORDS) out.add(w.toString())
            w.setLength(0)
        }
        return out
    }

    // ------------------------------------------------------------------------------------------------ lines and markers
    private class Line(val s: Int, val e: Int, val ts: Int, val te: Int)
    /** [word]: the CJK characters of a label or 【subheading】 (1.1 (b)); [weak]: a "N、<digit>" arabic marker (1.1 (c)). */
    private class Marker(val fam: String, val n: Int?, val body: Int, val word: String? = null, val weak: Boolean = false)
    private class Mark(val line: Int, val n: Int?, val body: Int)

    private fun linesOf(text: String): List<Line> {
        val out = ArrayList<Line>()
        var s = 0
        for (i in 0..text.length) {
            if (i == text.length || text[i].code == 0x0A) {
                var ts = s
                var te = i
                while (ts < te && isJsWhitespace(text[ts].code)) ts++
                while (te > ts && isJsWhitespace(text[te - 1].code)) te--
                out.add(Line(s, i, ts, te))
                s = i + 1
            }
        }
        return out
    }

    private fun isSeparator(text: String, l: Line): Boolean {
        if (l.ts == l.te) return false
        var n = 0
        for (i in l.ts until l.te) {
            if (SEP_CHARS.has(text[i])) n++ else if (!isSpace(text[i].code)) return false
        }
        return n >= 3
    }

    /** JS `markerOf`: a known label, else a numbered / subheading family, else any short label (fam "label?", kept only when a
     *  body label follows; a numbered label such as "谣言一：" never). */
    private fun markerOf(text: String, l: Line): Marker? {
        val s = l.ts
        val e = l.te
        if (s >= e) return null
        val c0 = text[s].code
        if (c0 == 0x3E || c0 == 0xFF1E) return null
        val line = asciiLower(text.substring(s, e))
        if (re("BODY").test(line)) return null
        re("LABEL_HEAD").matcher(Subject(line)).find(0)?.let { return Marker("label", null, s + (it.end - it.index), cjkOnly(it.value)) }
        markerOther(text, s, e)?.let { return it }
        val lm = re("LABEL_ANY").matcher(Subject(line)).find(0) ?: return null
        for (ch in lm.value) if (NUMERAL_CHARS.has(ch)) return null
        return Marker("label?", null, s + (lm.end - lm.index), cjkOnly(lm.value))
    }

    /** The CJK characters of s, in order (a section label without its spaces, brackets and colon). */
    private fun cjkOnly(s: String): String = buildString { for (ch in s) if (isCjk(ch.code)) append(ch) }

    /** JS `markerOther`: the numbered and subheading families. */
    private fun markerOther(text: String, s: Int, e: Int): Marker? {
        val c0 = text[s].code
        fun skipSp(i0: Int): Int { var i = i0; while (i < e && isSpace(text[i].code)) i++; return i }
        // arabic
        if (isDigit(c0)) {
            var i = s
            var n = 0
            while (i < e && i - s < 3 && isDigit(text[i].code)) { n = n * 10 + digitVal(text[i].code); i++ }
            if (i - s <= 2 && !(i < e && isDigit(text[i].code))) {
                val j = skipSp(i)
                if (j < e && ".．、)）".has(text[j])) {
                    val k = skipSp(j + 1)
                    if (!(k < e && isDigit(text[k].code)) && n >= 1) return Marker("arabic", n, k)
                    // 1.1 (c): "4、7月…" may be item 4 or a range: a weak marker, kept only where it continues the list exactly
                    if (text[j] == '、' && n >= 1) return Marker("arabic", n, k, weak = true)
                }
            }
            return null
        }
        // paren
        if (text[s] == '(' || text[s] == '（') {
            var i = skipSp(s + 1)
            var n = 0
            val d0 = i
            while (i < e && i - d0 < 3 && isDigit(text[i].code)) { n = n * 10 + digitVal(text[i].code); i++ }
            if (i > d0 && i - d0 <= 2) {
                val j = skipSp(i)
                if (j < e && (text[j] == ')' || text[j] == '）') && n >= 1) return Marker("paren", n, skipSp(j + 1))
            }
            return null
        }
        // cjk numeral
        if (isCjkNumChar(text[s])) {
            var i = s
            while (i < e && i - s < 3 && isCjkNumChar(text[i])) i++
            val n = if (i - s <= 2) cjkNum(text.substring(s, i)) else 0
            if (n != 0) {
                val j = skipSp(i)
                if (j < e && (text[j] == '、' || text[j] == '．' || (text[j] == '.' && !(j + 1 < e && isDigit(text[j + 1].code))))) return Marker("cjk", n, skipSp(j + 1))
            }
            return null
        }
        // circled
        if (c0 in 0x2460..0x2473) return Marker("circled", c0 - 0x2460 + 1, skipSp(s + 1))
        // 第N条 / 第N则
        if (text[s] == '第') {
            var i = s + 1
            var n = 0
            if (i < e && isDigit(text[i].code)) {
                val d0 = i
                while (i < e && i - d0 < 3 && isDigit(text[i].code)) { n = n * 10 + digitVal(text[i].code); i++ }
                if (i - d0 > 2) n = 0
            } else {
                val d0 = i
                while (i < e && i - d0 < 3 && isCjkNumChar(text[i])) i++
                n = if (i - d0 >= 1 && i - d0 <= 2) cjkNum(text.substring(d0, i)) else 0
            }
            if (n != 0 && i < e && (text[i] == '条' || text[i] == '则')) return Marker("di", n, skipSp(i + 1))
            return null
        }
        // 【subheading】
        if (text[s] == '【') {
            var i = s + 1
            while (i < e && text[i] != '】' && i - s <= 41) i++
            if (i < e && text[i] == '】' && i - s - 1 >= 2 && i - s - 1 <= 40) return Marker("bracket", null, skipSp(i + 1), cjkOnly(text.substring(s + 1, i)))
            return null
        }
        // markdown heading or a whole bold line
        if (text[s] == '#') {
            var i = s
            while (i < e && text[i] == '#') i++
            if (i - s <= 4 && i < e && text[i] == ' ' && i + 1 < e && !isJsWhitespace(text[i + 1].code)) return Marker("heading", null, e)
            return null
        }
        if (text.startsWith("**", s) && e - s >= 6 && text.startsWith("**", e - 2)) {
            val inner = text.substring(s + 2, e - 2)
            if (!inner.has('*') && len(inner) >= 2 && len(inner) <= 80) return Marker("heading", null, e)
        }
        return null
    }

    // ------------------------------------------------------------------------------------------------ results
    data class Item(val text: String, val start: Int, val end: Int, val endConfirmed: Boolean?)

    /** JS result: {split:false, reason, version, law} or {split:true, reason, version, law, mode, cue, background,
     *  background_spans, items}. */
    data class Result(
        val split: Boolean,
        val reason: String,
        val mode: String? = null,
        val cue: String? = null,
        val background: String? = null,
        val backgroundSpans: List<Pair<Int, Int>> = emptyList(),
        val items: List<Item> = emptyList(),
    ) {
        fun toJson(): JsonObject {
            val m = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
            m["split"] = JsonPrimitive(split)
            m["reason"] = JsonPrimitive(reason)
            m["version"] = JsonPrimitive(VERSION)
            m["law"] = JsonPrimitive(LAW_STAMP)
            if (split) {
                m["mode"] = JsonPrimitive(mode)
                m["cue"] = JsonPrimitive(cue)
                m["background"] = JsonPrimitive(background)
                m["background_spans"] = JsonArray(backgroundSpans.map { JsonArray(listOf(JsonPrimitive(it.first), JsonPrimitive(it.second))) })
                m["items"] = JsonArray(
                    items.map {
                        JsonObject(mapOf("text" to JsonPrimitive(it.text), "start" to JsonPrimitive(it.start), "end" to JsonPrimitive(it.end), "end_confirmed" to (it.endConfirmed?.let { b -> JsonPrimitive(b) } ?: JsonNull)))
                    },
                )
            }
            return JsonObject(m)
        }
    }

    private fun no(reason: String) = Result(false, reason)

    // ------------------------------------------------------------------------------------------------ the splitter
    /** JS `split({text, end_confirmed, headline, lang})`. */
    fun split(text0: String?, endConfirmed: Boolean?, headline0: String? = null, lang0: String? = null): Result {
        val text = text0 ?: ""
        val headline = headline0 ?: ""
        val lim = if (langOf(text, lang0) == "zh") ZH else EN
        for (m in REPLY_CASE) if (text.contains(m)) return no("reply case (collector context markers)")

        val lines = linesOf(text)
        val depth = IntArray(lines.size)
        run {
            var d = 0
            lines.forEachIndexed { li, l ->
                depth[li] = d
                for (i in l.s until l.e) { if (OPEN_Q.has(text[i])) d++ else if (CLOSE_Q.has(text[i]) && d > 0) d-- }
            }
        }
        val sep = BooleanArray(lines.size) { isSeparator(text, lines[it]) }
        val marks = arrayOfNulls<Marker>(lines.size)
        for (i in lines.indices) marks[i] = if (sep[i] || depth[i] > 0) null else markerOf(text, lines[i])
        fun nextNonBlank(i: Int): Int { var j = i + 1; while (j < lines.size && lines[j].ts == lines[j].te) j++; return j }
        fun bodyAt(j: Int) = j < lines.size && re("BODY").test(asciiLower(text.substring(lines[j].ts, lines[j].te)))
        for (i in lines.indices) {
            val m = marks[i] ?: continue
            if (m.fam != "label?" && m.fam != "bracket") continue
            if (bodyAt(nextNonBlank(i))) marks[i] = Marker("label", m.n, m.body, m.word, m.weak) else if (m.fam == "label?") marks[i] = null
        }
        val paired = ArrayList<Int>()
        for (i in lines.indices) if (marks[i]?.fam == "label" && bodyAt(nextNonBlank(i))) paired.add(i)
        if (paired.size >= 2) for (i in lines.indices) if (marks[i]?.fam == "label" && i !in paired) marks[i] = null
        // 1.1 (c): a weak arabic marker is an item number only between the plain markers n-1 and n+1 (or first before a plain 2,
        // or last after a plain n-1)
        run {
            val ar = lines.indices.filter { marks[it]?.fam == "arabic" }
            val drop = ArrayList<Int>()
            for (a in ar.indices) {
                val m = marks[ar[a]]!!
                if (!m.weak) continue
                val prev = if (a > 0) marks[ar[a - 1]] else null
                val next = if (a + 1 < ar.size) marks[ar[a + 1]] else null
                val okPrev = if (prev != null) !prev.weak && prev.n == m.n!! - 1 else m.n == 1
                val okNext = if (next != null) !next.weak && next.n == m.n!! + 1 else prev != null
                if (!(okPrev && okNext)) drop.add(ar[a])
            }
            for (i in drop) marks[i] = null
        }
        // 1.1 (d): a subheading that names the collection (it carries the cue) above a numbered list is the collection's title
        run {
            val first = lines.indices.firstOrNull { marks[it] != null } ?: -1
            if (first >= 0 && (marks[first]!!.fam == "bracket" || marks[first]!!.fam == "heading") && re("CUE").test(asciiLower(text.substring(lines[first].ts, lines[first].te)))) {
                val counts = HashMap<String, Int>()
                for (i in first + 1 until lines.size) { val m = marks[i] ?: continue; if (m.fam in NUMBERED) counts.merge(m.fam, 1, Int::plus) }
                if (counts.values.any { it >= 2 }) marks[first] = null
            }
        }

        // ---- structure
        val fams = HashMap<String, MutableList<Mark>>()
        for (i in lines.indices) { val m = marks[i] ?: continue; fams.getOrPut(m.fam) { ArrayList() }.add(Mark(i, m.n, m.body)) }
        val cands = FAMILY_ORDER.filter { (fams[it]?.size ?: 0) >= 2 }
        val mode: String
        var starts: List<Int> = emptyList()
        var closedBy: String? = null
        val bodies = ArrayList<Int>()
        var leadLines: List<Int> = emptyList()
        var trailerLines: List<Int> = emptyList()
        val itemLineRanges = ArrayList<IntArray>()
        fun nonBlank(i: Int) = lines[i].ts < lines[i].te && !sep[i]
        if (cands.isNotEmpty()) {
            val fam = cands.reduce { a, b -> if (fams.getValue(b)[0].line < fams.getValue(a)[0].line) b else a }
            var ms: List<Mark> = fams.getValue(fam)
            if ((fam == "heading" || fam == "bracket") && ms.size >= 2 && ms[0].body >= lines[ms[0].line].te) {
                var hasBody = false
                var i = ms[0].line + 1
                while (i < ms[1].line && !hasBody) { if (nonBlank(i)) hasBody = true; i++ }
                if (!hasBody) ms = ms.drop(1)
                if (ms.size < 2) return no("fewer than 2 items")
            }
            if (ms[0].n != null) for (k in ms.indices) if (ms[k].n != k + 1) return no("numbering not 1..n (nested, restarted or mixed lists)")
            mode = "marker:$fam"
            starts = ms.map { it.line }
            ms.forEach { bodies.add(it.body) }
            leadLines = (0 until starts[0]).filter { nonBlank(it) }
            // 1.1 (e): in a numbered list, a subheading after the last item, of a kind no earlier item contains, starts the closing text
            fun closerAt(i: Int): Boolean {
                val m = marks[i]
                if (fam !in NUMBERED || m == null || (m.fam != "bracket" && m.fam != "heading")) return false
                for (j in starts[0] until starts[starts.size - 1]) if (marks[j]?.fam == m.fam) return false
                return true
            }
            val tl = ArrayList<Int>()
            for (k in starts.indices) {
                var end = if (k + 1 < starts.size) starts[k + 1] else lines.size
                if (k == starts.size - 1) {
                    for (i in starts[k] + 1 until lines.size) {
                        if (sep[i]) { end = i; closedBy = "separator"; for (j in i + 1 until lines.size) if (nonBlank(j)) tl.add(j); break }
                        if (closerAt(i)) { end = i; closedBy = "subheading"; for (j in i until lines.size) if (nonBlank(j)) tl.add(j); break }
                    }
                    // 1.1 (f): otherwise the credit lines at the very end of the post are the collection's closing text
                    if (closedBy == null) {
                        var c = -1
                        var i = lines.size - 1
                        while (i > starts[k]) {
                            if (nonBlank(i)) { if (re("CREDIT").test(asciiLower(text.substring(lines[i].ts, lines[i].te)))) c = i else break }
                            i--
                        }
                        if (c > 0) { end = c; closedBy = "credit"; for (j in c until lines.size) if (nonBlank(j)) tl.add(j) }
                    }
                }
                itemLineRanges.add(intArrayOf(starts[k], end))
            }
            trailerLines = tl
        } else if (sep.any { it }) {
            val blocks = ArrayList<List<Int>>()
            var cur = ArrayList<Int>()
            for (i in lines.indices) { if (sep[i]) { if (cur.isNotEmpty()) blocks.add(cur); cur = ArrayList() } else if (nonBlank(i)) cur.add(i) }
            if (cur.isNotEmpty()) blocks.add(cur)
            if (blocks.size < 2) return no("no item structure")
            mode = "separator"
            fun blockText(b: List<Int>) = text.substring(lines[b[0]].ts, lines[b[b.size - 1]].te)
            var first = 0
            var last = blocks.size - 1
            val b0 = blockText(blocks[0])
            if (re("CUE").test(asciiLower(b0)) || (blocks[0].size == 1 && len(b0) <= lim.trailerMax && !SENT_END.has(text[lines[blocks[0][0]].te - 1]))) { leadLines = blocks[0]; first = 1 }
            if (last > first && re("FOOTER").test(asciiLower(blockText(blocks[last])))) { trailerLines = blocks[last]; last-- }
            val st = ArrayList<Int>()
            for (b in first..last) { st.add(blocks[b][0]); bodies.add(lines[blocks[b][0]].ts); itemLineRanges.add(intArrayOf(blocks[b][0], blocks[b][blocks[b].size - 1] + 1)) }
            starts = st
        } else {
            return no("no item structure")
        }

        // ---- spans
        fun spanOf(from: Int, to: Int): IntArray? {
            var a = -1
            var b = -1
            for (i in from until to) if (nonBlank(i)) { if (a < 0) a = lines[i].ts; b = lines[i].te }
            return if (a < 0) null else intArrayOf(a, b)
        }
        val items = ArrayList<IntArray>()
        for (r in itemLineRanges) spanOf(r[0], r[1])?.let { items.add(it) }
        if (items.size < 2) return no("fewer than 2 items")
        if (items.size > MAX_ITEMS) return no("more than $MAX_ITEMS items")
        val leadSpan = if (leadLines.isNotEmpty()) Pair(lines[leadLines[0]].ts, lines[leadLines[leadLines.size - 1]].te) else null
        val trailerSpan = if (trailerLines.isNotEmpty()) Pair(lines[trailerLines[0]].ts, lines[trailerLines[trailerLines.size - 1]].te) else null
        val lead = leadSpan?.let { text.substring(it.first, it.second) } ?: ""
        val trailer = trailerSpan?.let { text.substring(it.first, it.second) } ?: ""
        val itemText = items.map { text.substring(it[0], it[1]) }
        val lens = itemText.map { len(it) }

        // ---- sizes
        if (len(lead) > lim.leadMax) return no("lead too long (an article with a list inside)")
        if (trailer.isNotEmpty() && !re("FOOTER").test(asciiLower(trailer)) && !re("CREDIT").test(asciiLower(trailer)) && len(trailer) > lim.trailerMax) return no("long text after the last item")
        if (closedBy == "subheading") { // 1.1 (e): every subheading block of the closing text on its own
            var from = 0
            for (t in 1..trailerLines.size) {
                if (t < trailerLines.size && !(marks[trailerLines[t]] != null && (marks[trailerLines[t]]!!.fam == "bracket" || marks[trailerLines[t]]!!.fam == "heading"))) continue
                val block = asciiLower(text.substring(lines[trailerLines[from]].ts, lines[trailerLines[t - 1]].te))
                if (!re("FOOTER").test(block) && !re("CREDIT").test(block) && len(block) > lim.trailerMax) return no("long text after the last item")
                from = t
            }
        }
        if (lens.any { it < lim.min }) return no("an item is too short to be self-complete")
        val wordsAt = items.indices.map { k ->
            val l0 = lines[itemLineRanges[k][0]]
            var p = maxOf(items[k][0], bodies[k])
            if (p >= l0.te) {
                p = items[k][1]
                for (i in itemLineRanges[k][0] + 1 until itemLineRanges[k][1]) if (nonBlank(i)) { p = lines[i].ts; break }
            }
            minOf(p, items[k][1])
        }
        for (k in items.indices) {
            var hasEnd = false
            var i = wordsAt[k]
            while (i < items[k][1] && !hasEnd) { if (SENT_END.has(text[i])) hasEnd = true; i++ }
            if (!hasEnd && lens[k] < 2 * lim.min) return no("an item has no complete sentence")
        }
        val total = lens.sum()
        if (items.size <= 3 && lens.max() * 5 > total * 4) return no("one item carries most of the text")
        if (mode.removePrefix("marker:") in NUMBERED && mode.startsWith("marker:") && (trailer.isEmpty() || closedBy == "credit")) {
            val others = lens.dropLast(1).sorted()
            val median = others[others.size / 2]
            if (lens.last() > 3 * median && lens.last() > lim.leadMax) return no("last item much longer than the others (closing text?)")
        }

        // ---- cue and the argument / quotation vetoes
        val frame = asciiLower("$headline\n$lead")
        val cueM = re("CUE").matcher(Subject(frame)).find(0)
        var cue: String? = null
        if (cueM != null) {
            var c0 = 0 // the cue as matched, without the boundary character some alternatives start with
            val cm = cueM.value
            while (c0 < cm.length && CUE_EDGE.has(cm[c0])) c0++
            cue = cm.substring(c0)
        } else if (mode == "marker:label") {
            // 1.1 (b): every item is a paired column label of COLUMN_LABELS, at least two kinds
            val words = ArrayList<String>()
            for (i in starts) {
                val w = marks[i]!!.word
                if (i !in paired || w !in COLUMN_LABELS) { words.clear(); break }
                if (w!! !in words) words.add(w)
            }
            if (words.size >= COLUMN_MIN_DISTINCT) cue = "labels:${words.joinToString("/")}"
        }
        if (cue == null) return no("no compilation cue in the title or lead")
        val segs = ArrayList<String>()
        run {
            val cur = StringBuilder()
            for (i in 0..headline.length) {
                if (i == headline.length || HEAD_SEP.has(headline[i])) { val t = cur.toString().jsTrim(); if (t.isNotEmpty()) segs.add(t); cur.setLength(0) } else cur.append(headline[i])
            }
        }
        val argFrame = asciiLower((segs.filter { sg -> !(len(sg) >= 4 && itemText.any { it.contains(sg) }) } + lead).joinToString("\n"))
        if (re("ARGUMENT").test(argFrame)) return no("the title or lead announces reasons, steps or an analysis")
        if (leadSpan != null) {
            val ll = lines[leadLines[leadLines.size - 1]]
            if (re("ANNOUNCED").test(asciiLower(text.substring(ll.ts, ll.te)))) return no("the list is quoted or announced as one text")
        }

        // ---- items do not lean on each other
        for (k in items.indices) {
            var p = wordsAt[k]
            while (p < items[k][1] && LEAD_PUNCT.has(text[p])) p++
            if (p < items[k][1] && re("CONNECTIVE_START").test(asciiLower(text.substring(p, minOf(items[k][1], p + 40))))) return no("an item opens with a connective (one argument)")
        }
        for (t in itemText + trailer) if (re("XREF").test(asciiLower(t))) return no("an item refers to another item")
        run {
            val r = itemLineRanges[itemLineRanges.size - 1]
            val closing = ArrayList<Int>()
            for (i in r[0] + 1 until r[1]) if (nonBlank(i)) closing.add(i)
            closing.addAll(trailerLines)
            for (i in closing) {
                var p = lines[i].ts
                while (p < lines[i].te && LEAD_PUNCT.has(text[p])) p++
                if (re("SYNTH_START").test(asciiLower(text.substring(p, minOf(lines[i].te, p + 40))))) return no("a closing text sums the items up (one argument)")
            }
        }
        val toks = itemText.map { tokensOf(it) }
        var pairs = 0
        var related = 0
        for (i in toks.indices) for (j in i + 1 until toks.size) {
            pairs++
            var shared = 0
            for (t in toks[i]) if (t in toks[j]) shared++
            val m = minOf(toks[i].size, toks[j].size)
            if (shared >= OVERLAP_MIN_SHARED && shared * 100 >= OVERLAP_PCT * m) related++
        }
        if (related * 2 > pairs) return no("the items share most of their vocabulary (one topic)")

        // ---- split
        val bg = listOfNotNull(leadSpan, trailerSpan)
        return Result(
            split = true,
            reason = "$mode: ${items.size} unrelated items, cue $cue",
            mode = mode,
            cue = cue,
            background = bg.joinToString("\n") { text.substring(it.first, it.second) },
            backgroundSpans = bg,
            items = items.mapIndexed { k, it -> Item(itemText[k], it[0], it[1], if (k + 1 < items.size) true else endConfirmed) },
        )
    }

    /**
     * JS `unitsOfPost` without the pre-split fallback: the G2.1 item units of a split post (id <post id>#p<k>, headline = the
     * post's headline and the background joined by '\n', text = the item, piece kind "g21:<mode>"), or the post itself.
     * The end_confirmed of unit k is [Result.items][k].endConfirmed.
     */
    fun units(post: Post, r: Result): List<Post> {
        if (!r.split) return listOf(post)
        val headline = listOf(post.headline ?: "", r.background ?: "").filter { it.isNotEmpty() }.joinToString("\n")
        return r.items.mapIndexed { k, it ->
            post.copy(id = "${post.id}#p${k + 1}", headline = headline, text = it.text, piece = PieceInfo(k + 1, r.items.size, post.id, "g21:${r.mode}", introAsHeadline = false, sourceLineAppended = false))
        }
    }
}

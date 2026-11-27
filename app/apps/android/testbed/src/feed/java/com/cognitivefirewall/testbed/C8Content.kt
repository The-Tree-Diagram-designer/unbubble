package com.cognitivefirewall.testbed

/**
 * C8: SYNTHETIC content of the native end-of-article screens (debug-only
 * testbed, never shipped). A made-up town and made-up people; nothing is copied from anywhere.
 *
 * One article = a title, [PARAGRAPHS] body paragraphs with two in-article subheadings and two in-article figures (the
 * look-alikes that make "a non-paragraph row" a false end signal), then "评论 / Comments" with [COMMENTS] comment rows,
 * then "相关推荐 / Related" with [RELATED] rows. The rows carry no ids: the probe's signals see only what a real app's
 * rows expose; the true end of the body comes from [C8Truth] (in-process, written by the screen itself).
 */
object C8Content {
    const val PARAGRAPHS = 36
    const val COMMENTS = 12
    const val RELATED = 8

    /** Paragraph numbers (1-based) followed by an in-article subheading / figure. */
    val SUBHEADS = setOf(9, 21)
    val FIGURES = setOf(14, 28)

    enum class Role {
        TITLE,
        BODY,

        /** The last body paragraph (the true end of the article body). */
        BODY_LAST,
        SUBHEAD,
        FIGURE,
        HDR_COMMENTS,
        COMMENT,
        HDR_RELATED,
        RELATED,
        POST,
        SUGGEST,
        AD,
    }

    class Row(val role: Role, val text: String, val secondary: String? = null)

    private val places = listOf("柳湾镇", "北渠", "石桥街", "老磨坊", "东堤", "苇塘")
    private val people = listOf("林小舟", "韩青禾", "周远帆", "苏晴川", "郑一苇", "陆星野", "白露", "程木")
    private val things = listOf("夜市", "渡口", "图书角", "菜园", "旧码头", "钟楼", "河堤步道", "社区厨房")

    private fun pick(list: List<String>, i: Int) = list[((i * 7 + 3) % list.size + list.size) % list.size]

    /** Body paragraph [n] (1-based), about 130–190 characters. */
    fun paragraph(n: Int): String {
        val p = pick(places, n)
        val q = pick(people, n + 2)
        val t = pick(things, n + 5)
        return "第${n}段。${p}的${t}在这个季节又热闹起来，${q}说每天傍晚都有人沿着河堤散步，顺路看看新开的摊位。" +
            "镇上的志愿者把去年的记录翻出来对照，发现来往的人比往年多了一些，但具体多少还没有人认真数过。" +
            "有人提议下个月在${pick(places, n + 1)}再试一次，也有人担心周末的停车位不够用。" +
            "大家约好等天气转凉以后再坐下来商量。"
    }

    fun article(): List<Row> {
        val out = ArrayList<Row>()
        out += Row(Role.TITLE, "柳湾镇的夏夜：河堤边的新摊位")
        for (n in 1..PARAGRAPHS) {
            out += Row(if (n == PARAGRAPHS) Role.BODY_LAST else Role.BODY, paragraph(n))
            if (n in SUBHEADS) out += Row(Role.SUBHEAD, if (n == SUBHEADS.min()) "傍晚的渡口" else "秋天的计划")
            if (n in FIGURES) out += Row(Role.FIGURE, "图：${pick(places, n)}的${pick(things, n)}（示意）")
        }
        out += Row(Role.HDR_COMMENTS, "评论 / Comments")
        for (c in 1..COMMENTS) out += Row(Role.COMMENT, pick(people, c), comment(c))
        out += Row(Role.HDR_RELATED, "相关推荐 / Related")
        for (r in 1..RELATED) out += Row(Role.RELATED, "${pick(places, r + 4)}：${pick(things, r + 1)}的${r}个小故事")
        return out
    }

    /** Index of the last body paragraph in [rows] (the end of the article body). */
    fun lastBodyIndex(rows: List<Row>): Int = rows.indexOfFirst { it.role == Role.BODY_LAST }

    fun comment(c: Int): String = when (c % 3) {
        0 -> "去过一次，${pick(things, c)}确实不错。"
        1 -> "希望${pick(places, c)}也能办一个，周末带孩子去看看，顺便问问摊主下次什么时候再来，还想买上次那种手工果酱。"
        else -> "停车确实是个问题。"
    }

    /** The whole body as ONE text (the single-TextView screen). */
    fun bodyText(): String = (1..PARAGRAPHS).joinToString("\n\n") { paragraph(it) }

    /** Short posts of the feed screen; every 7th row is a suggestion card, every 11th an ad. */
    fun feed(count: Int = 48): List<Row> {
        val out = ArrayList<Row>()
        for (i in 1..count) {
            when {
                i % 11 == 0 -> out += Row(Role.AD, "推广", "${pick(places, i)}${pick(things, i)}周末开放，欢迎预约参观。")
                i % 7 == 0 -> out += Row(Role.SUGGEST, "推荐关注", "${pick(people, i)} · ${pick(people, i + 1)} · ${pick(people, i + 3)}")
                else -> out += Row(Role.POST, pick(people, i), "今天在${pick(places, i)}看到${pick(things, i + 2)}，人不少，排了二十分钟队。#$i")
            }
        }
        return out
    }
}

/**
 * C8 ground truth, in this process only (the probe is a service of the same testbed process): which C8 screen is in front
 * and whether the article body has ended on it — its last body paragraph is completely on screen or above the viewport.
 * Each screen writes it from its own layout (never from accessibility). A feed has no article ([hasArticle] false).
 */
object C8Truth {
    @Volatile
    var screen: String = "none"

    @Volatile
    var hasArticle: Boolean = false

    @Volatile
    var bodyEnded: Boolean = false

    /** Rows (or lines) of the article the screen has rendered so far vs in total (the paged list grows). */
    @Volatile
    var loadedRows: Int = 0

    @Volatile
    var totalRows: Int = 0

    fun enter(name: String, article: Boolean, total: Int) {
        screen = name
        hasArticle = article
        bodyEnded = false
        loadedRows = 0
        totalRows = total
    }
}

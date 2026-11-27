package com.cognitivefirewall.android.core.text

/*
 * The prefilter's fiction score (the app never analyses novels; law v3.33 has no fiction class and is frozen, so fiction is
 * dropped before the model, like the claim-likeness deny-list). Cheap local surface rules, never
 * a model, never a judgment of truth, stance or quality. Run on REDACTED text. Nothing here keeps or logs text; the result
 * carries a number and cue codes only.
 *
 * THRESHOLD 50. A normal post judged "fiction" is a post whose
 * real claims are never checked; at 50 the FT-05 dev sets lose 9 of 1,839 posts, none at level ≥ 4 (measured). Points per
 * family (each family counted once):
 *   CHAPTER_HEADING   50  a short line that is a chapter heading: "第一百二十章 …", "第3回：…", "第二卷 …", "Chapter 12", "Chapter
 *                         Twelve: …", a lone "Prologue" / "Epilogue". Not when the text carries law articles (第…条: regulations
 *                         have 第一章 总则), not "Chapter 11" & co. when the text speaks of bankruptcy.
 *   READER_CHROME     25 per distinct reader / web-novel phrase, at most 50: 上一章 下一章 加入书架 章节目录 本章完 求月票
 *                         求推荐票 投推荐票 打赏作者, Next / Previous chapter, Add to library, Chapter list ("目录" and "Table of
 *                         contents" alone are every report's and do not count).
 *   DIALOGUE          20 / 30  ≥ 4 quotations with ≥ 3 speaker tags / ≥ 8 with ≥ 5 (他说：“…”, “…”她说, "…," he said). News
 *                         quotes people too, so dialogue alone never reaches the threshold.
 *   FICTION_TAG       45 strong (#小说 #连载 #原创小说 #短篇小说 #网文 #同人 原创小说 盐选故事 #fiction #shortstory #fanfic #wattpad
 *                         #ao3 …) / 20 weak (#故事 #鬼故事 #story #amwriting 【原创】 …).
 *   FICTION_DISCLAIMER 45 纯属虚构, 如有雷同, "this is a work of fiction" … (satire says it too: alone it does not decide).
 *   SERIAL_MARK       35 未完待续 / （待续） / to be continued; 20 全文完.
 * fiction = score ≥ [FICTION_THRESHOLD_POINTS] (50): a chapter heading or two reader phrases decide alone; dialogue, a tag,
 * a disclaimer or a serial mark alone do not (a strong tag + a weak serial mark, dialogue + a weak tag, … do).
 */

enum class FictionCue { CHAPTER_HEADING, READER_CHROME, DIALOGUE, FICTION_TAG, FICTION_DISCLAIMER, SERIAL_MARK }

/** Never contains text: points, the decision and the cue families found. */
data class FictionLikeness(val score: Int, val fiction: Boolean, val cues: List<FictionCue>)

const val FICTION_THRESHOLD_POINTS: Int = 50

private const val CN_NUM = "0-9０-９零〇一二三四五六七八九十百千万两"
private val ZH_CHAPTER = Regex("^第\\s*[$CN_NUM]{1,7}\\s*[章回卷](?:\\s|[：:、.．\\-—_]|$)")
private val ZH_LAW_ARTICLE = Regex("第\\s*[$CN_NUM]{1,6}\\s*条")
private val EN_CHAPTER = Regex(
    "^(?:chapter|ch\\.)\\s*(?:\\d{1,4}|[ivxlcdm]{1,7}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|" +
        "fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty)(?:\\s|[:.\\-—–]|$)",
    RegexOption.IGNORE_CASE,
)
private val EN_LONE = Regex("^(?:prologue|epilogue)$", RegexOption.IGNORE_CASE)
private val BANKRUPT = Regex("bankrupt", RegexOption.IGNORE_CASE)

private val ZH_CHROME = listOf("上一章", "下一章", "加入书架", "章节目录", "本章完", "求月票", "求推荐票", "投推荐票", "打赏作者")
private val EN_CHROME = listOf("next chapter", "previous chapter", "prev chapter", "add to library", "chapter list")

private val ZH_TAG_A = Regex("[说道问答喊叫嚷笑叹吼骂][道着了]?[：:]\\s*[“「『\"]")
private val ZH_TAG_B = Regex("[”」』\"]\\s*[，,。]?\\s*(?:他|她|我|你|它)(?:们)?[\\u4e00-\\u9fff]{0,3}?(?:说|道|问|答|喊|叫)")
private val EN_TAG_A = Regex("[,!?][\"”]\\s+(?:he|she|i|they|we|you)\\s+(?:said|asked|replied|whispered|shouted|muttered|yelled|cried|snapped|sighed|answered)\\b", RegexOption.IGNORE_CASE)
private val EN_TAG_B = Regex("\\b(?:said|asked|replied|whispered|shouted|muttered|yelled|snapped|sighed)\\s+(?:he|she)\\b", RegexOption.IGNORE_CASE)

private val STRONG_TAGS = listOf("#小说", "#连载", "#原创小说", "#短篇小说", "#网文", "#网络小说", "#同人", "原创小说", "盐选故事",
    "#fiction", "#shortstory", "#shortstories", "#flashfiction", "#fanfic", "#fanfiction", "#wattpad", "#ao3", "#webnovel")
private val WEAK_TAGS = listOf("#故事", "#小故事", "#鬼故事", "#story", "#amwriting", "#writingcommunity", "【原创】", "（原创）", "(原创)")
private val DISCLAIMERS = listOf("纯属虚构", "如有雷同", "本故事为虚构", "work of fiction", "this story is fiction", "this is fiction", "fictional story")
private val SERIAL_STRONG = listOf("未完待续", "（待续）", "(待续)", "to be continued")
private val SERIAL_WEAK = listOf("全文完")

/** The fiction score of a text (and its title / headline when separate). */
fun fictionLikeness(text: String, title: String? = null): FictionLikeness {
    val all = if (title.isNullOrBlank()) text else title + "\n" + text
    val lower = all.lowercase()
    val cues = ArrayList<FictionCue>()
    var score = 0

    val lines = all.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    val law = ZH_LAW_ARTICLE.containsMatchIn(all)
    val bankrupt = BANKRUPT.containsMatchIn(all)
    val chapter = lines.any { l ->
        val n = l.codePointCount(0, l.length)
        (!law && n <= 40 && ZH_CHAPTER.containsMatchIn(l)) || (!bankrupt && n <= 60 && (EN_CHAPTER.containsMatchIn(l) || EN_LONE.matches(l)))
    }
    if (chapter) { score += 50; cues += FictionCue.CHAPTER_HEADING }

    val chrome = ZH_CHROME.count { all.contains(it) } + EN_CHROME.count { lower.contains(it) }
    if (chrome > 0) { score += minOf(50, 25 * chrome); cues += FictionCue.READER_CHROME }

    val quotes = all.count { it == '“' || it == '「' || it == '『' } + all.count { it == '"' } / 2
    val tags = ZH_TAG_A.findAll(all).count() + ZH_TAG_B.findAll(all).count() + EN_TAG_A.findAll(all).count() + EN_TAG_B.findAll(all).count()
    val dialogue = when { quotes >= 8 && tags >= 5 -> 30; quotes >= 4 && tags >= 3 -> 20; else -> 0 }
    if (dialogue > 0) { score += dialogue; cues += FictionCue.DIALOGUE }

    val tag = when { STRONG_TAGS.any { lower.contains(it) } -> 45; WEAK_TAGS.any { lower.contains(it) } -> 20; else -> 0 }
    if (tag > 0) { score += tag; cues += FictionCue.FICTION_TAG }

    if (DISCLAIMERS.any { lower.contains(it) }) { score += 45; cues += FictionCue.FICTION_DISCLAIMER }

    val serial = when { SERIAL_STRONG.any { lower.contains(it) } -> 35; SERIAL_WEAK.any { lower.contains(it) } -> 20; else -> 0 }
    if (serial > 0) { score += serial; cues += FictionCue.SERIAL_MARK }

    return FictionLikeness(score, score >= FICTION_THRESHOLD_POINTS, cues)
}

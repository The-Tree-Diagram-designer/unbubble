package com.cognitivefirewall.android.ui.reminder

/*
 * Search terms for "Look it up" (rules on the marked sentence, no model). The terms are what the user's own browser sends to
 * the user's own search engine after the user taps; they never leave the phone otherwise.
 *
 * - A named source: the clue (source name plus title or document number) and a date when the sentence has one.
 * - A public record: the body and the date (T3c) or the clue.
 * - Otherwise, pieces of the sentence that find an original: 《titles》, “quotes”, document numbers, dates; failing that, the
 *   sentence's leading key words.
 * Never words like 谣言 / 辟谣 / 真假 / fact check; about five words at most; the language follows the post (nothing is
 * translated). Pure; never logs its input.
 */
object SearchTerms {
    /** About five words at most. */
    const val MAX_WORDS: Int = 5

    /** A cap for unspaced (CJK) text, where "words" are not separated. */
    const val MAX_CHARS: Int = 32

    private val BANNED = listOf(
        "谣言", "辟谣", "真假", "真相", "是真的吗", "是不是真的", "假新闻", "查证",
        "fact check", "fact-check", "factcheck", "fact checking", "debunk", "debunked", "hoax", "rumor", "rumour", "fake news", "true or false",
    )
    private val TITLE = Regex("《([^》]{1,40})》")
    private val QUOTE = Regex("[“「『\"]([^”」』\"]{2,30})[”」』\"]")
    private val DOC_NO = Regex("[\\p{IsHan}]{1,10}[〔\\[（(]\\d{4}[〕\\]）)]\\s?\\d{1,5}\\s?号|第\\s?\\d{1,6}\\s?号|\\bNo\\.\\s?\\d{1,6}\\b")
    private val DATE = Regex(
        "\\d{4}年\\d{1,2}月(?:\\d{1,2}日)?|\\d{1,2}月\\d{1,2}日|\\d{4}-\\d{1,2}-\\d{1,2}|" +
            "\\b(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*\\.? \\d{1,2}(?:, \\d{4})?\\b",
    )
    private val DOC_LEAD = Regex("出自|来自|根据|依据|按照|参照|规定|文件|见|据|按")
    private val LEAD_FILLER = Regex("^(?:据说|听说|网传|有人说|据悉|据报道|最新消息|紧急通知|转发|注意)[：:，,\\s]*")
    private val PUNCT = Regex("[\\p{P}\\p{S}&&[^-'’]]+")
    private val STOP = setOf(
        "the", "a", "an", "and", "or", "but", "of", "to", "in", "on", "for", "with", "is", "are", "was", "were", "be", "been",
        "it", "its", "this", "that", "these", "those", "just", "so", "as", "at", "by", "from", "they", "their", "you", "your",
        "we", "our", "i", "my", "he", "she", "his", "her", "them", "there", "has", "have", "had", "will", "would", "can",
        "could", "should", "do", "does", "did", "not", "no", "all", "any", "if", "then", "than", "about", "into", "once",
        "it's", "fine", "very", "really", "said", "says",
    )
    private val HAN = Regex("\\p{IsHan}")

    /** The prefilled terms, or null when nothing usable is left. */
    fun build(sentence: String, clue: String? = null, body: String? = null, date: String? = null): String? {
        val parts = LinkedHashSet<String>()
        clue?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += unquote(it) }
        body?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        date?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        if (parts.isEmpty()) {
            TITLE.findAll(sentence).forEach { parts += it.groupValues[1] }
            DOC_NO.findAll(sentence).forEach { parts += docNumber(it.value) }
            if (parts.isEmpty()) QUOTE.findAll(sentence).forEach { parts += it.groupValues[1] }
        }
        if (parts.isNotEmpty() && date == null) DATE.find(sentence)?.let { parts += it.value }
        val raw = if (parts.isEmpty()) keywords(sentence) else parts.joinToString(" ")
        return limit(clean(raw)).takeIf { it.isNotBlank() }
    }

    /** 《Title》 marks become spaces: "国家卫健委《高血压防治指南》" → "国家卫健委 高血压防治指南". */
    private fun unquote(s: String): String = TITLE.replace(s) { " " + it.groupValues[1] + " " }.replace(Regex("\\s+"), " ").trim()

    /** A document number without the words that lead into it ("出自国办发〔2024〕12号" → "国办发〔2024〕12号"). */
    private fun docNumber(match: String): String {
        val compact = match.replace(" ", "")
        val cut = DOC_LEAD.findAll(compact).lastOrNull()?.range?.last ?: -1
        return compact.substring(cut + 1)
    }

    private fun clean(s: String): String {
        var out = s
        for (word in BANNED) out = out.replace(word, " ", ignoreCase = true)
        return out.replace(Regex("\\s+"), " ").trim()
    }

    /** Leading key words of the sentence: Latin text drops stop words; Han text keeps its first characters. */
    private fun keywords(sentence: String): String {
        val text = LEAD_FILLER.replace(sentence.trim(), "")
        return if (HAN.containsMatchIn(text)) {
            PUNCT.replace(text, " ").replace(Regex("\\s+"), " ").trim()
        } else {
            PUNCT.replace(text, " ").split(Regex("\\s+")).filter { it.isNotEmpty() && it.lowercase() !in STOP }.joinToString(" ")
        }
    }

    private fun limit(s: String): String {
        val words = s.split(' ').filter { it.isNotEmpty() }.take(MAX_WORDS).joinToString(" ")
        // Spaced (Latin) text is limited by words only; unspaced Han text also by characters.
        if (words.length <= MAX_CHARS || !HAN.containsMatchIn(words)) return words
        val cut = words.take(MAX_CHARS)
        val lastSpace = cut.lastIndexOf(' ')
        return (if (lastSpace >= MAX_CHARS / 2 && !HAN.containsMatchIn(cut.substring(lastSpace))) cut.substring(0, lastSpace) else cut).trim()
    }
}

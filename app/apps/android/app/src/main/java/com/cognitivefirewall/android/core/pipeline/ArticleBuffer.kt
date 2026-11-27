package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.MAX_ENVELOPE_TEXT_CHARS
import com.cognitivefirewall.android.core.gating.incompleteUnitCue
import com.cognitivefirewall.android.core.text.*

/** Supplied by the existing guarded ScreenTextWalk, only after first dwell. Memory only. */
class ArticleScreen(
    val title: String?, val container: String, val web: Boolean,
    val end: Boolean, val hasMore: Boolean, val lastBodyVisible: Boolean,
    val truncated: Boolean = false,
    /** A browser's address-bar host when it could be read (the literature block's URL layer); memory only, never stored. */
    val host: String? = null,
) {
    override fun toString(): String = "ArticleScreen(end=$end)"
}

/** Bounded read-so-far article buffer. Only redacted sentences enter it; never cached to disk. */
class ArticleBuffer(title: String) {
    var title: String = title
        private set
    private val sentences = LinkedHashSet<String>()
    private var chars = 0
    private var opening: List<String> = emptyList()
    var full = false
        private set

    fun append(redacted: String, hasMore: Boolean, hardCut: Boolean = false): ReadingContext {
        val incoming = splitClaims(redacted)
        if (opening.isEmpty()) opening = incoming.take(2).map { if (it.length > 600) it.substring(0, boundaryCut(it, 600)) else it }
        for (s in incoming) {
            if (s in sentences) continue
            if (chars + s.length > MAX_BUFFER_CHARS) { full = true; break }
            sentences += s
            chars += s.length
        }
        val all = sentences.toList()
        val priority = LinkedHashSet<String>()
        priority += title
        priority += opening
        // Claims travel with neighbours; stance and its supporting neighbourhood are retained.
        val rankedClaims = all.indices.filter { claimLikeness(all[it]).score > 0 }
        val explicitStance = all.indices.filter { AUTHOR_STANCE.containsMatchIn(all[it]) }
        val stance = all.indices.filter { STANCE.containsMatchIn(all[it]) }
        for (i in (rankedClaims.take(1) + explicitStance + stance + rankedClaims).distinct()) {
            for (j in maxOf(0, i - 1)..minOf(all.lastIndex, i + 1)) priority += all[j]
        }
        priority += all.filter { claimLikeness(it).likelyClaim }
        var remaining = MAX_ENVELOPE_TEXT_CHARS
        val selected = priority.filter { s ->
            if (s.length + 1 > remaining) false else { remaining -= s.length + 1; true }
        }.toSet()
        // Preserve reading order on the wire after allocating by priority.
        val text = (listOf(title) + opening + all).distinct().filter { it in selected }.joinToString("\n")
        val tail = incoming.lastOrNull().orEmpty()
        return ReadingContext(text, hardCut || incompleteUnitCue(tail) != null || full, hasMore || full)
    }

    fun clear() { sentences.clear(); opening = emptyList(); chars = 0; title = "" }

    companion object {
        const val MAX_BUFFER_CHARS = 64_000
        private val AUTHOR_STANCE = Regex("作者.{0,8}(反对|支持|认为|赞同|结论)|(?:the author|we|I) (?:argue|conclude|believe|reject|support)", RegexOption.IGNORE_CASE)
        private val STANCE = Regex("反对|赞同|支持|认为|说明|表明|因此|然而|但是|证据|数据|结论|不成立|没有依据|according|however|therefore|evidence|conclude|argue|support|reject|because", RegexOption.IGNORE_CASE)
    }
}

/** C8's measured native-row rule, shared by the production adapter and JVM tests. */
data class ArticleRow(val chars: Int, val heading: Boolean, val clickable: Boolean, val fullyVisible: Boolean)
data class ArticleEnd(val confirmed: Boolean, val bodyEnd: Int)
fun detectArticleEnd(rows: List<ArticleRow>, canScrollForward: Boolean): ArticleEnd {
    val last = rows.indexOfLast { !it.heading && !it.clickable && it.chars >= 40 }
    if (last < 0 || !rows[last].fullyVisible) return ArticleEnd(false, last)
    val clickableAfterBody = rows.drop(last + 1).any { it.clickable }
    return ArticleEnd(clickableAfterBody || !canScrollForward, last)
}

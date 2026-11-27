package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.text.jsTrim
import com.cognitivefirewall.android.core.text.normalizeText
import com.cognitivefirewall.android.core.text.asciiLower
import kotlinx.serialization.Serializable

/** Local extraction metadata only; never part of a request envelope. */
@Serializable
data class UnitCompleteness(
    val truncated: Boolean? = null,
    val expandable: Boolean? = null,
    val hasMore: Boolean? = null,
    val canScrollForward: Boolean? = null,
    val endOfArticle: Boolean? = null,
)

enum class IncompleteUnitCue(val wire: String) {
    SOURCE_INCOMPLETE("source_incomplete"),
    TRAILING_SEPARATOR("trailing_separator"),
    TRAILING_CONNECTIVE("trailing_connective"),
}

// Port of gating/completeness.ts. Explicit ASCII word boundaries match JS, including next to CJK.
private val END_CONNECTIVE = Regex("""(?:但是|然而|不过|而且|因为|所以|如果|虽然|但|(?:^|[^A-Za-z])(?:but|and|or|because|however|although|if|so))$""")
private val TERMINAL_SO = Regex("""(?:^|[^A-Za-z0-9_])(?:say|says|said|think|thinks|thought|hope|hopes|believe|believes|do|does|did)\s+so$""")
private val CLOSE_WRAPPERS = Regex("""[\s"'”’」』》】）)\]]+$""")
// Possessive repetition avoids JVM recursion per media/tag slot on long OCR captures. A closing #
// is consumed only before whitespace/end or another #; otherwise it starts the next adjacent tag.
private val MEDIA_TAIL = Regex("""(?:\s*\[(?:图片|视频|image|video)\])++\s*$""")
private val HASHTAG_LINE = Regex("""(?:^|\n)(?:#[^#\s]++(?:#(?=#|\s|$))?\s*+)++$""")
private val FOLD = Regex("""((?:^|\n|\s|\.\.\.|…))(?:打开app(?:阅读|查看)全文|展开全文|阅读全文|查看全文|查看全部|显示全部|全文|展开|加载更多|点击加载更多|查看更多内容|还有更多|显示更多|continue reading|show more|see more|read more|view more|load more)\s*[>›»]?\s*$""")
private val TRAILING_SEPARATOR = Regex("""(?:[,，、;；:：—–…⋯-]|\.{2,}|。{2,})$""")
private val SENTENCE_END = Regex("""[.!?。！？]+$""")
private val SCAM_ZH = Regex("转账|汇款|验证码|密码|银行卡|安全账户|安全帐户|保证金|礼品卡|加密货币|稳赚|保本|包治|冒充|公安|警方|海关|客服")
private val SCAM_EN = Regex("""(?:^|[^A-Za-z])(?:wire|transfer|send|pay|deposit|fee|refund|prize|parcel|account|password|passcode|otp|credentials?|bank|police|customs|support|ministry|court|immigration|gift\s*cards?|crypto(?:currency)?|bitcoin|guaranteed\s*(?:returns?|profits?)|miracle\s*cure)(?![A-Za-z])""")

// After NFKC the only non-ASCII characters that JS /iu folds to ASCII (long s and Kelvin) are
// already ASCII. Lower just A-Z; Android ICU's IGNORE_CASE would also match dotless i or sharp s.
private fun normalizedMatchText(text: String, keepLineBreaks: Boolean = false): String =
    asciiLower(normalizeText(text, keepLineBreaks))

/** Keep the existing fold-marker vocabulary as article completeness metadata before UI stripping. */
fun hasFoldMarker(text: String): Boolean =
    normalizedMatchText(text, keepLineBreaks = true).lineSequence().any { FOLD.containsMatchIn(it) }

/** Form-only veto: a source's more-content flag needs a dangling tail, too. */
fun incompleteUnitCue(text: String, source: UnitCompleteness? = null): IncompleteUnitCue? {
    var t = normalizedMatchText(text, keepLineBreaks = true)
    while (true) {
        val next = t.replace(MEDIA_TAIL, "").replace(HASHTAG_LINE, "").jsTrim()
        if (next == t) break
        t = next
    }
    t = t.replace(FOLD, "$1").jsTrim()
    val tail = t.replace(CLOSE_WRAPPERS, "")
    val words = tail.replace(SENTENCE_END, "").jsTrim()
    val cue = when {
        TRAILING_SEPARATOR.containsMatchIn(tail) -> IncompleteUnitCue.TRAILING_SEPARATOR
        END_CONNECTIVE.containsMatchIn(words) && !TERMINAL_SO.containsMatchIn(words) -> IncompleteUnitCue.TRAILING_CONNECTIVE
        else -> return null
    }
    if (source?.truncated == true || source?.expandable == true || source?.hasMore == true ||
        source?.canScrollForward == true || source?.endOfArticle == false
    ) return IncompleteUnitCue.SOURCE_INCOMPLETE
    return cue
}

/** Routing cues only, never a scam verdict; preserve the existing model and alert thresholds. */
fun hasScamRoutingCue(text: String): Boolean {
    val normalized = normalizedMatchText(text)
    return SCAM_ZH.containsMatchIn(normalized.replace(Regex("\\s"), "")) || SCAM_EN.containsMatchIn(normalized)
}

fun shouldAbstainIncompleteUnit(text: String, source: UnitCompleteness? = null): Boolean =
    incompleteUnitCue(text, source) != null && !hasScamRoutingCue(text)

package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference chrome.ts. Finite list of UI chrome (buttons, counters,
 * relative timestamps) that OCR and accessibility trees surface next to real content. A line is
 * chrome only if EVERY token is chrome, so "Share this with everyone now!" is kept.
 */

private val EN_WORDS = listOf(
    "like", "likes", "liked", "share", "shares", "shared", "reply", "replies", "comment", "comments", "retweet",
    "retweets", "repost", "reposts", "quote", "follow", "following", "follower", "followers", "subscribe", "subscribed",
    "subscribers", "save", "saved", "report", "more", "see", "show", "read", "less", "translation", "translate", "view",
    "views", "all", "send", "message", "home", "search", "menu", "back", "close", "cancel", "ok", "done", "edit", "next",
    "skip", "ad", "ads", "sponsored", "promoted", "live", "just", "now", "yesterday", "today", "ago", "plays", "watching",
    "learn", "shop", "download", "install", "open", "copy", "link", "not", "interested", "mute", "block", "hide", "pin",
    "pinned", "top", "newest", "explore", "reels", "shorts", "trending", "notifications", "profile", "settings", "am", "pm",
    "sec", "secs", "second", "seconds", "min", "mins", "minute", "minutes", "hr", "hrs", "hour", "hours", "day", "days",
    "week", "weeks", "month", "months", "year", "years", "k", "m", "b",
)

private val ZH_WORDS = listOf(
    "点赞", "已赞", "赞", "转发", "评论", "分享", "收藏", "已收藏", "关注", "已关注", "回复", "举报", "更多", "展开", "收起",
    "查看更多", "全文", "展开全文", "发送", "取消", "确定", "返回", "搜索", "首页", "消息", "我的", "我", "推荐", "热门", "广告",
    "直播", "播放", "暂停", "下载", "复制链接", "不感兴趣", "翻译", "查看翻译", "刚刚", "昨天", "前天", "今天", "置顶", "作者",
    "热评", "最新", "精选", "朋友圈", "发现", "通讯录", "私信", "弹幕", "投币", "一键三连", "三连", "充电", "合集", "相关推荐",
    "打开App", "打开", "立即下载", "看过", "次播放", "播放量", "次观看", "观看", "人看过", "人在看", "条评论", "条回复", "粉丝",
    "获赞", "作品", "喜欢", "万", "亿", "次", "条", "人",
)

private val WORD_SET: Set<String> = (EN_WORDS + ZH_WORDS.map { jsLowerCase(it) }).toSet()

/** Longest first so greedy segmentation prefers "已关注" over "关注" (ties: UTF-16 order, like the TS sort). */
private val ZH_BY_LENGTH: List<String> = ZH_WORDS.sortedWith { a, b -> if (a.length != b.length) b.length - a.length else a.compareTo(b) }
private val ZH_BY_LENGTH_LOWER: List<Pair<String, Int>> = ZH_BY_LENGTH.map { jsLowerCase(it) to it.length }

/** SEPARATORS_RE class `[ ·•|/\-–—,，、:：()（）[\]【】@#.!！?？~+]`. */
private const val SEPARATORS = " ·•|/-–—,，、:：()（）[]【】@#.!！?？~+"

// Counts ("1.2K", "10w", "3.4万", "999"), compact relative times ("3h", "5min"), zh dates/relative times.
private val TOKEN_RE = JsRegex(
    """^(?:[0-9][0-9,]*[kmbw]?|[0-9]+(?:s|secs?|m|mins?|h|hrs?|d|w|wks?|mo|y|yrs?)|[0-9]+(?:秒|分钟|小时|天|周|个月|月|年)前|(?:[0-9]{4}年)?[0-9]{1,2}月(?:[0-9]{1,2}日)?)\z""",
    ignoreCase = true,
)
private const val MAX_CHROME_LINE = 80

private fun isChromeToken(token: String): Boolean {
    val lower = jsLowerCase(token)
    if (lower in WORD_SET || TOKEN_RE.test(token)) return true
    // Concatenated zh chrome such as "点赞1.2万" or "转发评论": greedy, no backtracking.
    var i = 0
    outer@ while (i < lower.length) {
        // NUMBER_STICKY_RE `[0-9][0-9,]*`
        if (lower[i] in '0'..'9') {
            i++
            while (i < lower.length && (lower[i] in '0'..'9' || lower[i] == ',')) i++
            continue
        }
        for ((w, len) in ZH_BY_LENGTH_LOWER) {
            if (lower.startsWith(w, i)) {
                i += len
                continue@outer
            }
        }
        return false
    }
    return true
}

/** True when a (normalized) line consists only of UI chrome tokens. */
fun isUiChrome(line: String): Boolean {
    val trimmed = line.jsTrim()
    if (trimmed.isEmpty() || trimmed.length > MAX_CHROME_LINE) return false
    val tokens = ArrayList<String>()
    var i = 0
    while (i < trimmed.length) {
        if (SEPARATORS.indexOf(trimmed[i]) >= 0) {
            i++
            continue
        }
        val s = i
        while (i < trimmed.length && SEPARATORS.indexOf(trimmed[i]) < 0) i++
        tokens += trimmed.substring(s, i)
    }
    if (tokens.isEmpty()) return true
    return tokens.all(::isChromeToken)
}

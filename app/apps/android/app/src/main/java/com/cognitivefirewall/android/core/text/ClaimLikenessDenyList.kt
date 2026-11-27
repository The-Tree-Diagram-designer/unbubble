package com.cognitivefirewall.android.core.text

/*
 * Deny-list tables and scanners of the local claim prefilter: port of the "deny list" section of the TypeScript
 * reference claim-likeness module. Every table is pinned to `parameters` of packages/contracts/vectors/claim-likeness.v1.json
 * by ClaimLikenessVectorsTest (regex `source` and `flags` verbatim, lexicons in order). Do not edit by hand: change the TS
 * reference, regenerate the vectors, then this file.
 *
 * Neutrality: every rule describes FORM only (handles, dates, counts, greeting words, UI labels,
 * hashtags, negation). No lexicon contains stance, party, ideology or religion vocabulary, and evaluative or agreeing
 * greeting reactions come in mirror pairs ([GREETING_REACTION_PAIRS]) so mirror replies are treated alike.
 *
 * JS semantics: the patterns are non-`u` JS regexes, matched on a surrogate-masked copy ([Subject], code-unit counting)
 * through [PortedRegex], which compiles the published source in its java.util.regex / ICU form ([javaRegexSource]);
 * `\p{L}` / `\p{N}` (with `u`) are code-point based ([hasLetter], [hasNumber]); lowercasing is the root-locale JS
 * `toLowerCase` ([jsLowerCase]). Lengths are UTF-16 code units. Nothing here logs or stores text.
 */

// ------------------------------------------------------------------------------------- regex support

/**
 * The java.util.regex (and Android ICU) form of a published JS (non-`u`) source, compiled WITHOUT any engine flag, for
 * the constructs the engines read differently:
 * - `$` outside a class becomes `\z` (Java/ICU `$` also matches before a final line terminator; JS without `m` means end
 *   of input), and `.` becomes the JS dot class (anything but LF, CR, U+2028, U+2029; Java/ICU `.` also excludes U+0085).
 * - Classes are re-emitted item by item with every ASCII punctuation character escaped: a literal `[` (Java/ICU would
 *   open a nested class), `&&` (Java/ICU intersection), `[:` (ICU POSIX class syntax), `-` and `^` read the same everywhere.
 * - The JS-only escape `\/` becomes `/`.
 * - [foldAsciiCase] (the JS `i` flag): the source is LOWERCASED (ASCII letters outside classes lowered; a class also gets
 *   the lowercase image of every A-Z it lists), to be matched against the subject with ASCII A-Z lowered ([JsRegex]
 *   `asciiLowerSubject`, same length and indices), never with CASE_INSENSITIVE. That is ASCII-only case folding, exactly
 *   JS `i` without `u`. Java CASE_INSENSITIVE is ASCII-only on the JVM but Unicode-aware with FULL case folding on Android
 *   (ICU ignores UNICODE_CASE: sharp s would match "ss", dotted capital I an "i", long s an "s", the Kelvin sign a "k").
 *   No published `i` source has a non-ASCII cased letter (checked here).
 * Anything else the rewrite does not know fails loudly at class load (tests): escapes other than `\n \r \t` and escaped
 * punctuation, inline groups other than `(?:` `(?=` `(?!`, and the JS empty classes `[]` / `[^]`.
 */
internal fun javaRegexSource(js: String, foldAsciiCase: Boolean = false): String {
    val sb = StringBuilder(js.length + 16)
    var i = 0
    while (i < js.length) {
        val c = js[i]
        when {
            c == '\\' -> {
                require(i + 1 < js.length) { "trailing backslash" }
                val n = js[i + 1]
                when {
                    n == '/' -> sb.append('/')
                    n == 'n' || n == 'r' || n == 't' -> sb.append(c).append(n)
                    n.code < 0x80 && !isAsciiLetterCode(n.code) && !isAsciiDigitCode(n.code) -> sb.append(c).append(n)
                    else -> throw IllegalArgumentException("unsupported escape \\$n")
                }
                i += 2
            }
            c == '[' -> i = appendClass(js, i, foldAsciiCase, sb)
            c == '$' -> {
                sb.append("\\z")
                i++
            }
            c == '.' -> {
                sb.append("[^\\n\\r\\u2028\\u2029]")
                i++
            }
            c == '(' && i + 1 < js.length && js[i + 1] == '?' -> {
                require(i + 2 < js.length && js[i + 2] in ":=!") { "unsupported group (?${js.getOrNull(i + 2) ?: ""}" }
                sb.append(js, i, i + 3)
                i += 3
            }
            foldAsciiCase && isAsciiLetterCode(c.code) -> {
                sb.append((c.code or 0x20).toChar())
                i++
            }
            else -> {
                require(!(foldAsciiCase && c.code >= 0x80 && Character.toUpperCase(c) != Character.toLowerCase(c))) { "non-ASCII cased letter in an i pattern" }
                sb.append(c)
                i++
            }
        }
    }
    return sb.toString()
}

/** One class member of a JS class: a code unit, or a range of code units. */
private fun classAtom(js: String, at: Int): Pair<Char, Int> {
    val c = js[at]
    if (c != '\\') return c to at + 1
    require(at + 1 < js.length) { "trailing backslash" }
    val n = js[at + 1]
    val v = when {
        n == 'n' -> '\n'
        n == 'r' -> '\r'
        n == 't' -> '\t'
        n.code < 0x80 && !isAsciiLetterCode(n.code) && !isAsciiDigitCode(n.code) -> n
        else -> throw IllegalArgumentException("unsupported class escape \\$n")
    }
    return v to at + 2
}

private fun appendClassChar(c: Char, sb: StringBuilder) {
    when {
        c == '\n' -> sb.append("\\n")
        c == '\r' -> sb.append("\\r")
        c == '\t' -> sb.append("\\t")
        c.code < 0x80 && !isAsciiLetterCode(c.code) && !isAsciiDigitCode(c.code) && c != ' ' -> sb.append('\\').append(c)
        else -> sb.append(c)
    }
}

private fun appendClassRange(lo: Char, hi: Char, sb: StringBuilder) {
    appendClassChar(lo, sb)
    if (hi != lo) {
        sb.append('-')
        appendClassChar(hi, sb)
    }
}

/** Re-emits the JS class starting at [open] (`[`) in the engine-neutral form (see [javaRegexSource]); returns the index after `]`. */
private fun appendClass(js: String, open: Int, foldAsciiCase: Boolean, sb: StringBuilder): Int {
    var i = open + 1
    val negated = i < js.length && js[i] == '^'
    if (negated) i++
    require(i < js.length && js[i] != ']') { "empty JS class" }
    val ranges = ArrayList<Pair<Char, Char>>()
    while (true) {
        require(i < js.length) { "unterminated class" }
        if (js[i] == ']') break
        val (lo, afterLo) = classAtom(js, i)
        i = afterLo
        if (i + 1 < js.length && js[i] == '-' && js[i + 1] != ']') {
            val (hi, afterHi) = classAtom(js, i + 1)
            require(hi >= lo) { "reversed class range" }
            ranges += lo to hi
            i = afterHi
        } else {
            ranges += lo to lo
        }
    }
    sb.append('[')
    if (negated) sb.append('^')
    for ((lo, hi) in ranges) {
        require(!(foldAsciiCase && (lo.code >= 0x80 || hi.code >= 0x80) && (lo..hi).any { Character.toUpperCase(it) != Character.toLowerCase(it) })) {
            "non-ASCII cased letter in an i pattern class"
        }
        appendClassRange(lo, hi, sb)
    }
    if (foldAsciiCase) {
        // The lowercase image of every A-Z the class lists: the subject is matched with ASCII A-Z lowered, so a class
        // member X must also accept x (JS `i` canonicalizes both sides; a negated class then rejects both cases too).
        // Only the lowercase letters the class does not list already (a duplicate range would only slow the engine down).
        val listed = BooleanArray(128)
        for ((lo, hi) in ranges) for (c in lo.code..minOf(hi.code, 127)) listed[c] = true
        var c = 'a'.code
        while (c <= 'z'.code) {
            if (listed[c - 0x20] && !listed[c]) {
                var end = c
                while (end + 1 <= 'z'.code && listed[end + 1 - 0x20] && !listed[end + 1]) end++
                appendClassRange(c.toChar(), end.toChar(), sb)
                c = end + 1
            } else {
                c++
            }
        }
    }
    sb.append(']')
    return i + 1
}

/** One published JS regex (`source` + `flags`) and its compiled java.util.regex form; immutable and thread-safe. */
internal class PortedRegex(val source: String, val ignoreCase: Boolean = false) {
    private val regex = JsRegex(javaRegexSource(source, foldAsciiCase = ignoreCase), asciiLowerSubject = ignoreCase)

    /** The compiled engine pattern, never with engine flags ([javaRegexSource]); for tests. */
    internal val compiled: java.util.regex.Pattern get() = regex.pattern

    val flags: String get() = if (ignoreCase) "i" else ""

    /** JS `re.test(s)` (non-global). */
    fun test(s: String): Boolean = regex.test(s)

    /**
     * JS `s.replace(globalRe, …)`: every match, leftmost first and non-overlapping (an empty match advances one code
     * unit), replaced by [replacement]. Null when nothing matched (the caller keeps `s`).
     */
    fun replaceAllOrNull(s: String, replacement: (JsMatch) -> String): String? {
        val m = regex.matcher(Subject(s))
        var out: StringBuilder? = null
        var last = 0
        var from = 0
        while (from <= s.length) {
            val match = m.find(from) ?: break
            val sb = out ?: StringBuilder(s.length).also { out = it }
            sb.append(s, last, match.index).append(replacement(match))
            last = match.end
            from = if (match.end > match.index) match.end else match.end + 1
        }
        val sb = out ?: return null
        sb.append(s, last, s.length)
        return sb.toString()
    }

    /** `s.replace(globalRe, '$1 ')` (the metadata and weight template), or `s` itself when nothing matched. */
    fun replaceWithBoundary(s: String): String = replaceAllOrNull(s) { (it.group(1) ?: "") + " " } ?: s
}

/** `\p{L}` by code point (TS `/\p{L}/u`), from the reference's Unicode table ([isLetterCp]), not the platform's. */
internal fun hasLetter(s: String): Boolean {
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        if (isLetterCp(cp)) return true
        i += Character.charCount(cp)
    }
    return false
}

/** `\p{N}` by code point (TS `/\p{N}/u`), from the reference's Unicode table ([isNumberCp]). */
internal fun hasNumber(s: String): Boolean {
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        if (isNumberCp(cp)) return true
        i += Character.charCount(cp)
    }
    return false
}

/** Han code points of the greeting / UI-label scans (BMP ext A + unified, compatibility, and everything from plane 2 on). */
private fun isHanCodePoint(cp: Int): Boolean = cp in 0x3400..0x9FFF || cp in 0xF900..0xFAFF || cp >= 0x20000

private fun isAsciiTokenCodePoint(cp: Int): Boolean = cp in 0x30..0x39 || cp in 0x61..0x7A

/** Units grouped by first UTF-16 code unit, longest first, ties in code-unit order (a pure speed-up of the greedy scans). */
private fun byFirstUnit(units: List<String>): Map<Char, List<String>> {
    val sorted = units.sortedWith(compareByDescending<String> { it.length }.thenBy { it })
    val m = LinkedHashMap<Char, MutableList<String>>()
    for (u in sorted) m.getOrPut(u[0]) { ArrayList() } += u
    return m
}

/** Greedy, longest-first segmentation of [run] into units (grouped by first code unit); no backtracking. */
private fun segmentsInto(run: String, units: Map<Char, List<String>>): Boolean {
    var i = 0
    outer@ while (i < run.length) {
        for (unit in units[run[i]].orEmpty()) {
            if (run.startsWith(unit, i)) {
                i += unit.length
                continue@outer
            }
        }
        return false
    }
    return true
}

// ------------------------------------------------------------------------------------- metadata

/** The deny reasons metadata stripping can produce ([ClaimCue] subset); HANDLE_OR_USERNAME is the stronger one. */
enum class MetadataKind(val cue: ClaimCue) {
    HANDLE_OR_USERNAME(ClaimCue.HANDLE_OR_USERNAME),
    TIMESTAMP_OR_COUNT(ClaimCue.TIMESTAMP_OR_COUNT),
    ;

    val wire: String get() = cue.wire
}

/**
 * One metadata pattern: ONE leading capture group (the left boundary, kept); every match is replaced by `$1 `. [hint] is
 * a cheap necessary condition (the pattern can only match where it matches), so skipping on a miss is a pure speed-up.
 */
internal class ClaimMetadataPattern(val kind: MetadataKind, val regex: PortedRegex, internal val hint: JsRegex) {
    fun mayMatch(s: String): Boolean = hint.test(s)
}

/** Han ranges used by the metadata patterns (BMP ext A + unified), written as literal characters. */
private const val HAN = "㐀-鿿"
private const val MONTHS = "september|february|november|december|january|october|august|april|march|june|july|sept|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec"

private fun meta(kind: MetadataKind, source: String, hint: String, ignoreCase: Boolean = false, hintIgnoreCase: Boolean = false) =
    ClaimMetadataPattern(kind, PortedRegex(source, ignoreCase), JsRegex(javaRegexSource(hint, foldAsciiCase = hintIgnoreCase), asciiLowerSubject = hintIgnoreCase))

/**
 * Metadata that OCR and accessibility trees surface next to content: handles and default usernames, clock times, dates,
 * relative times, "posted / edited" stamps, device stamps and counts (TS CLAIM_METADATA_PATTERNS, in order). Every match
 * is replaced by `$1 `; the deny rules then look at what is left, so "@lina_w · 3h" alone is denied while "@lina_w: the
 * bridge reopens Friday" keeps its content. Stripping only decides the deny reason; selection returns whole claims.
 */
internal val CLAIM_METADATA_PATTERNS: List<ClaimMetadataPattern> = listOf(
    // @handles (Latin, or Han/mixed up to 12 characters), u/name and r/name, default usernames
    meta(MetadataKind.HANDLE_OR_USERNAME, "(^|[^A-Za-z0-9_.+-])@(?:[A-Za-z0-9_][A-Za-z0-9_.]{0,29}(?![A-Za-z0-9_])|[${HAN}A-Za-z0-9_-]{1,12}(?=[ :,]|\$))", "@"),
    meta(MetadataKind.HANDLE_OR_USERNAME, "(^|[^A-Za-z0-9_/])[ur]\\/[A-Za-z0-9_-]{2,30}(?![A-Za-z0-9_-])", "/"),
    meta(MetadataKind.HANDLE_OR_USERNAME, "()(?:匿名用户|(?:用户|网友|游客|访客)[_-]?[A-Za-z0-9_-]{0,16}[0-9]{2}[A-Za-z0-9_-]{0,16})", "用户|网友|游客|访客"),
    meta(MetadataKind.HANDLE_OR_USERNAME, "(^|[^A-Za-z0-9])(?:user|guest)[_-]?[0-9]{3,12}(?![A-Za-z0-9])", "[0-9]", ignoreCase = true),
    // like summaries naming an account: "Liked by lina_w and 1,234 others"
    meta(
        MetadataKind.HANDLE_OR_USERNAME,
        "(^|[^A-Za-z])liked by [A-Za-z0-9_.]{1,30} and (?:[0-9][0-9,.]{0,12}[KkMm]? )?others(?![A-Za-z])",
        "liked by",
        ignoreCase = true,
        hintIgnoreCase = true,
    ),
    // bare usernames with an underscore ("lina_w"); never inside a redaction token such as [CRYPTO_ADDRESS]
    meta(MetadataKind.HANDLE_OR_USERNAME, "(^|[^A-Za-z0-9_.@/[])[A-Za-z0-9]+_[A-Za-z0-9_]*(?![A-Za-z0-9_\\]])", "_"),
    // clock times, numeric and written dates
    meta(MetadataKind.TIMESTAMP_OR_COUNT, "(^|[^0-9:A-Za-z])(?:[Aa]t )?[0-9]{1,2}:[0-5][0-9](?::[0-5][0-9])?(?![0-9])(?: ?[AaPp]\\.?[Mm]\\.?(?![A-Za-z]))?", "[0-9]:[0-5]"),
    meta(
        MetadataKind.TIMESTAMP_OR_COUNT,
        "(^|[^0-9])(?:[0-9]{4}[-./][0-9]{1,2}[-./][0-9]{1,2}|[0-9]{1,2}[-./][0-9]{1,2}[-./][0-9]{2,4}|[0-9]{1,2}-[0-9]{1,2})(?![0-9])",
        "[0-9][-./][0-9]",
    ),
    meta(MetadataKind.TIMESTAMP_OR_COUNT, "(^|[^A-Za-z])(?:$MONTHS)\\.? [0-9]{1,2}(?:st|nd|rd|th)?(?:,? [0-9]{4})?(?![A-Za-z0-9])", "[0-9]", ignoreCase = true),
    meta(MetadataKind.TIMESTAMP_OR_COUNT, "(^|[^0-9])[0-9]{1,2} (?:$MONTHS)\\.?(?:,? [0-9]{4})?(?![A-Za-z])", "[0-9]", ignoreCase = true),
    meta(MetadataKind.TIMESTAMP_OR_COUNT, "(^|[^0-9])(?:[0-9]{4}年(?:[0-9]{1,2}月(?:[0-9]{1,2}[日号])?)?|[0-9]{1,2}月[0-9]{1,2}[日号])", "[年月]"),
    meta(MetadataKind.TIMESTAMP_OR_COUNT, "(^|[^0-9])(?:凌晨|早上|上午|中午|下午|傍晚|晚上|今晚|今天|昨天|明天)?[0-9]{1,2}(?:点|时)(?:[0-9]{1,2}分|半)?", "[点时]"),
    // relative times and "posted / edited" stamps
    meta(MetadataKind.TIMESTAMP_OR_COUNT, "(^|[^0-9])[0-9]{1,4} ?(?:秒|分钟|小时|天|周|个月|年)前", "前"),
    meta(MetadataKind.TIMESTAMP_OR_COUNT, "()(?:发布|编辑|更新|发表|修改)于", "于"),
    meta(MetadataKind.TIMESTAMP_OR_COUNT, "(^|[^A-Za-z])IP ?属地(?::? ?[$HAN]{2,3})?", "属地"),
    meta(
        MetadataKind.TIMESTAMP_OR_COUNT,
        "(^|[^A-Za-z0-9])[0-9]{1,3} ?(?:seconds?|secs?|minutes?|mins?|hours?|hrs?|days?|weeks?|wks?|months?|mos?|years?|yrs?|[smhdwy]) ago(?![A-Za-z])",
        "ago",
        ignoreCase = true,
        hintIgnoreCase = true,
    ),
    meta(MetadataKind.TIMESTAMP_OR_COUNT, "(^|[^A-Za-z0-9.,])[0-9]{1,3}(?:mo|[smhdwy])(?![A-Za-z0-9])", "[0-9]", ignoreCase = true),
    meta(
        MetadataKind.TIMESTAMP_OR_COUNT,
        "(^|[^A-Za-z])(?:streamed live|premiered|published|uploaded|updated|edited|posted)(?: on| at)?(?![A-Za-z])",
        "ed",
        ignoreCase = true,
        hintIgnoreCase = true,
    ),
    // "posted from" device / client stamps: "来自 iPhone 15 Pro", "来自微博weibo.com", "来自Android客户端"; not "来自北京…"
    meta(
        MetadataKind.TIMESTAMP_OR_COUNT,
        "(^|[^${HAN}A-Za-z0-9])来自 ?(?:[A-Za-z][A-Za-z0-9._+-]{0,19}(?: [A-Za-z0-9][A-Za-z0-9._+-]{0,19}){0,3})?(?:客户端|微博)?(?: ?weibo\\.com)?(?![A-Za-z0-9$HAN])",
        "来自",
    ),
    // counts: "1.2K views", "10万+阅读", "999+ 条评论"
    meta(
        MetadataKind.TIMESTAMP_OR_COUNT,
        "(^|[^0-9.,])[0-9][0-9,.]{0,12}(?: ?[KMBW])?\\+? ?(?:subscribers?|followers?|comments?|retweets?|reposts?|upvotes?|replies|shares?|views?|likes?|plays?|reads?|reply)(?![A-Za-z])",
        "[0-9]",
        ignoreCase = true,
    ),
    meta(
        MetadataKind.TIMESTAMP_OR_COUNT,
        "(^|[^0-9.,])[0-9][0-9,.]{0,12}(?: ?[KkMmBbWw]|万|亿)?\\+? ?(?:次播放|次观看|播放量|阅读量|浏览量|次阅读|次浏览|人看过|人在看|人观看|条评论|条回复|播放|观看|阅读|浏览|评论|回复|点赞|转发|收藏|粉丝|获赞|热度|人气|在看|赞)",
        "[0-9]",
    ),
)

/** Replacement template of every metadata (and weight-ignored) pattern: keeps the boundary character. */
const val CLAIM_METADATA_REPLACEMENT: String = "\$1 "

/** [stripClaimMetadata] result: the remaining core and the strongest metadata kind removed (null: nothing removed). [toString] never prints text. */
data class StrippedMetadata(val core: String, val kind: MetadataKind?) {
    override fun toString(): String = "StrippedMetadata(length=${core.length}, kind=$kind)"
}

/** Strips [CLAIM_METADATA_PATTERNS] in order; `kind` is the strongest kind removed (handle_or_username > timestamp_or_count). */
fun stripClaimMetadata(sentence: String): StrippedMetadata {
    var core = sentence
    var kind: MetadataKind? = null
    for (p in CLAIM_METADATA_PATTERNS) {
        if (!p.mayMatch(core)) continue
        val replaced = p.regex.replaceAllOrNull(core) { (it.group(1) ?: "") + " " } ?: continue
        core = replaced
        if (kind == null || p.kind == MetadataKind.HANDLE_OR_USERNAME) kind = p.kind
    }
    return StrippedMetadata(core, kind)
}

// ------------------------------------------------------------------------------------- greetings

/**
 * Greeting, thanks, farewell, acknowledgement and laughter words (lowercase ASCII tokens). A sentence is
 * `greeting_or_thanks` when EVERY token is one of these, a [GREETING_REACTION_PATTERN] token or a zh greeting unit.
 * Evaluative reactions come in positive / negative pairs ([GREETING_REACTION_PAIRS]); no stance, party, ideology or
 * religion word is listed (religious and other holiday greetings are sent alike).
 */
internal val GREETING_WORDS_EN: List<String> = listOf(
    // greetings and farewells
    "hi", "hello", "hey", "heya", "hiya", "howdy", "yo", "sup", "wassup", "greetings", "morning", "mornin", "afternoon", "evening",
    "night", "nite", "gm", "gn", "good", "day", "bye", "goodbye", "cya", "ttyl", "later", "laters", "see", "soon", "tomorrow",
    "tonight", "today", "then", "take", "care", "stay", "have", "an", "fun", "weekend", "week", "rest", "sleep", "slept",
    "sweet", "dreams", "hope", "get", "luck", "wishes", "regards", "xoxo", "xo", "hugs", "hug", "kisses",
    "miss", "happy", "birthday", "bday", "hbd", "anniversary", "merry", "back", "welcome",
    "omw", "on", "way", "brb", "anyway", "anyways", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    // thanks, politeness, acknowledgement
    "thanks", "thank", "thanx", "thnx", "thx", "tnx", "ty", "tysm", "tyvm", "appreciate", "appreciated", "much", "so", "very",
    "a", "lot", "lots", "for", "everything", "again", "sharing", "info", "update", "please", "pls", "plz", "sorry", "np",
    "problem", "worries", "anytime", "cheers", "congrats", "congratulations", "well", "done", "job", "one", "noted", "got",
    "ok", "okay", "okey", "k", "kk", "alright", "sure", "fine", "of", "course", "sounds", "really", "indeed", "exactly", "same",
    "too", "also", "as", "and", "lmk", "idk", "ikr", "gg", "wp", "fr", "quick", "question", "excuse", "btw",
    // two-word chat phrases (Hi there, Same here, Let's go, Hold on, Just kidding, Talk soon, Can't wait)
    "there", "here", "go", "come", "let", "lets", "be", "hold", "wait", "can", "just", "kidding", "talk", "call", "almost",
    "pleasure",
    // address and pronouns
    "all", "guys", "everyone", "everybody", "folks", "friends", "fam", "man", "bro", "dude", "mate", "sis", "dear", "babe",
    "buddy", "pal", "y", "ya", "u", "you", "your", "yours", "me", "my", "i", "we", "us", "it", "this", "that", "the",
    "s", "re", "m", "ve",
    // auxiliaries and their negation, always both forms (so It's not true / It isn't true / I don't agree mirror It's true /
    // It is true / I do agree). The 'll and 'd contractions are not listed: won't / wouldn't tokenize as won / wouldn + t, and
    // "won" is also a result (We won! vs We lost!), so I'll ... is sent like I won't ...
    "is", "isn", "are", "aren", "am", "was", "wasn", "were", "weren", "do", "don", "does", "doesn", "did", "didn", "haven",
    "cannot", "not", "t",
    // exclamations
    "wow", "omg", "oh", "gosh", "oops", "ouch", "phew", "yikes", "hooray", "woohoo", "bruh", "smh", "lmao", "lol", "rofl",
    // paired reactions (GREETING_REACTION_PAIRS)
    "yes", "no", "yeah", "nope", "yep", "nah", "true", "false", "right", "wrong", "agree", "disagree", "agreed", "disagreed",
    "like", "dislike", "love", "hate", "loved", "hated", "nice", "nasty", "great", "terrible", "awesome", "awful", "amazing",
    "horrible", "cool", "lame", "perfect", "pathetic", "excellent", "poor", "lovely", "ugly", "wonderful", "dreadful",
    "yay", "boo", "bad", "sad", "brilliant", "rubbish", "neat", "gross", "best", "worst", "real", "fake", "badly", "totally",
    "definitely", "absolutely",
)

/** Laughter, elongations and chat interjections, as whole lowercase ASCII tokens (at most [GREETING_TOKEN_MAX_CHARS]). */
internal val GREETING_REACTION_PATTERN: PortedRegex = PortedRegex(
    "^(?:a?(?:h+a+)+h*|(?:h+e+)+h*|(?:h+i+)+|(?:j+a+){2,}j*|x+d+|l+o+l+(?:o+l+)*z*|l+m+f*a+o+|r+o+f+l+|w{3,}|h+e+y+|h+e+l+o+|y+o+|y+a+y+|y+e+s+|y+e+a+h*|y+e+p+|y+u+p+|n+o+|n+o+p+e+|n+a+h+|o+k+|o+k+a+y+|k+|w+o+w+|w+h*o+a+|o+m+g+|o+h+|a+h+|a+w+|u+g+h+|h+m+|u+m+|u+h+|e+r+m*|m+e+h+|b+y+e+|o+o+p+s+|t+h+x+|6{3,}|23{2,})\$",
)

/** zh greeting / thanks / acknowledgement / laughter units, matched greedily (longest first) over Han runs. */
internal val GREETING_UNITS_ZH: List<String> = listOf(
    // laughter and interjections
    "哈", "呵", "嘿", "嘻", "嘎", "噗", "噗嗤", "嘤", "呜", "呜呜", "啧", "笑死", "笑死我了", "笑哭", "笑出声", "好笑", "绝了",
    "天哪", "天啊", "我的天", "卧槽", "我去", "啊这", "好家伙", "无语", "泪目", "哭了",
    // acknowledgement
    "好的", "好滴", "好嘞", "好哒", "好吧", "好", "行", "行吧", "嗯", "恩", "哦", "噢", "喔", "嗷", "啊", "呀", "哇", "哇塞", "收到",
    "了解", "明白", "知道了", "知道", "懂了", "可以", "不客气", "不用谢", "不用", "客气", "是啊", "请问", "一下", "怎么了", "在", "干嘛",
    // apologies and chat phrases
    "对不起", "抱歉", "不好意思", "打扰了", "麻烦", "好久不见", "欢迎", "欢迎回来", "晚点", "聊", "么么哒", "同意",
    // thanks
    "谢谢", "谢", "多谢", "感谢", "感恩", "谢啦", "谢了", "辛苦了", "辛苦", "麻烦了",
    // greetings, farewells and wishes
    "你好", "您好", "大家好", "哈喽", "嗨", "早", "早安", "早上好", "上午好", "中午好", "下午好", "晚上好", "晚安", "午安", "再见",
    "拜拜", "拜", "回见", "明天见", "下次见", "回头见", "改天见", "待会见", "一会见", "恭喜", "祝贺", "生日快乐",
    "周末愉快", "快乐", "愉快", "加油", "今天",
    // paired reactions (GREETING_REACTION_PAIRS)
    "对", "错", "对的", "错的", "是的", "不是", "好棒", "好烂", "真棒", "真烂", "棒", "烂", "好看", "难看", "喜欢", "讨厌", "开心",
    "难过", "赞", "踩", "真的", "假的", "差", "坏", "坏的", "差的", "没问题", "有问题", "没事", "有事", "没关系", "有关系", "爱你", "恨你",
    // copula and negation (so 都不是真的 / 我不喜欢 / 我没同意 mirror 都是真的 / 我喜欢 / 我同意了)
    "是", "不", "没",
    // particles, address, pronouns and intensifiers
    "了", "啦", "呢", "吧", "哟", "哎", "唉", "嘛", "呗", "哒", "滴", "耶", "嘞", "咯", "喽", "呐", "欸", "诶", "亲", "亲爱的", "宝",
    "宝子", "宝贝", "姐妹", "姐妹们", "兄弟", "兄弟们", "家人们", "老铁", "大家", "各位", "朋友们", "你", "您", "我", "们", "也", "都",
    "很", "非常", "太", "真", "超", "要",
)

/** Evaluative or agreeing reactions and their mirror; both members of a pair are greeting words or neither (tested). */
internal val GREETING_REACTION_PAIRS: List<Pair<String, String>> = listOf(
    "yes" to "no", "yeah" to "nope", "yep" to "nah", "true" to "false", "right" to "wrong", "agree" to "disagree",
    "agreed" to "disagreed", "like" to "dislike", "love" to "hate", "loved" to "hated", "nice" to "nasty", "great" to "terrible",
    "awesome" to "awful", "amazing" to "horrible", "cool" to "lame", "perfect" to "pathetic", "excellent" to "poor",
    "lovely" to "ugly", "wonderful" to "dreadful", "yay" to "boo", "good" to "bad", "happy" to "sad", "brilliant" to "rubbish",
    "neat" to "gross", "best" to "worst", "well" to "badly", "对" to "错", "对的" to "错的", "是的" to "不是", "好棒" to "好烂", "真棒" to "真烂",
    "棒" to "烂", "好看" to "难看", "喜欢" to "讨厌", "开心" to "难过", "赞" to "踩", "真的" to "假的", "好" to "差", "好" to "坏",
    "好的" to "坏的", "好的" to "差的", "没问题" to "有问题", "没事" to "有事", "没关系" to "有关系", "real" to "fake", "爱你" to "恨你",
)

/** Longer cores are never greeting-only (bounds the greedy scan); longer ASCII tokens are never greeting words. */
const val GREETING_MAX_CHARS: Int = 200
const val GREETING_TOKEN_MAX_CHARS: Int = 32

private val GREETING_WORD_SET: Set<String> = GREETING_WORDS_EN.toHashSet()
private val GREETING_UNITS_BY_FIRST: Map<Char, List<String>> = byFirstUnit(GREETING_UNITS_ZH)

private fun isGreetingToken(token: String): Boolean =
    token.length <= GREETING_TOKEN_MAX_CHARS && (token in GREETING_WORD_SET || GREETING_REACTION_PATTERN.test(token))

/**
 * True when [core] (a normalized sentence with metadata stripped) is only greeting / thanks / laughter: scanned by code
 * point after root-locale lowercasing, ASCII letter/digit runs must be greeting tokens, Han runs must segment into
 * [GREETING_UNITS_ZH], any other letter or number (kana, Hangul, accented Latin…) means "not a greeting", everything
 * else (spaces, punctuation, symbols, emoji) separates tokens. At least one token.
 */
fun isGreetingOnly(core: String): Boolean {
    if (core.length > GREETING_MAX_CHARS) return false
    val lower = jsLowerCase(core)
    var tokens = 0
    val latin = StringBuilder()
    val han = StringBuilder()
    fun flush(): Boolean {
        if (latin.isNotEmpty()) {
            tokens++
            if (!isGreetingToken(latin.toString())) return false
            latin.setLength(0)
        }
        if (han.isNotEmpty()) {
            tokens++
            if (!segmentsInto(han.toString(), GREETING_UNITS_BY_FIRST)) return false
            han.setLength(0)
        }
        return true
    }
    var i = 0
    while (i < lower.length) {
        val cp = lower.codePointAt(i)
        val n = Character.charCount(cp)
        if (isAsciiTokenCodePoint(cp)) {
            if (han.isNotEmpty() && !flush()) return false
            latin.append(lower, i, i + n)
        } else if (isHanCodePoint(cp)) {
            if (latin.isNotEmpty() && !flush()) return false
            han.append(lower, i, i + n)
        } else if (isLetterOrNumber(cp)) {
            return false
        } else if (!flush()) {
            return false
        }
        i += n
    }
    return flush() && tokens > 0
}

// ------------------------------------------------------------------------------------- UI labels and hashtags

/**
 * UI labels the chrome lists (Chrome.kt) do not cover: navigation, buttons, placeholders, players, feeds and chat status
 * of typical Western and Chinese apps. A sentence is `ui_chrome` when, after metadata and hashtags are stripped, it is
 * only these labels ([isUiLabelOnly]). Pure UI vocabulary: no stance, topic, party, ideology or religion word, and no
 * word that carries a claim on its own. Phrases are lowercase ASCII tokens separated by single spaces.
 */
internal val UI_LABEL_PHRASES_EN: List<String> = listOf(
    // threads, replies, comments
    "show this thread", "show replies", "show more replies", "show more", "show less", "show all", "see all", "see more", "see less",
    "see translation", "see original", "view all", "view replies", "view more replies", "view more comments", "view more", "view profile",
    "view post", "hide replies", "load more", "load more replies", "load more comments", "load more posts", "add a comment", "add comment",
    "write a comment", "write a reply", "post a reply", "post your reply", "leave a comment", "replying to", "in reply to",
    "be the first to comment", "no comments yet", "most relevant", "most recent", "newest first", "oldest first", "top comments",
    "all comments", "sort by", "liked by", "and others", "others",
    // feeds and recommendations
    "suggested for you", "suggested", "recommended for you", "for you", "people you may know", "you might like", "you may also like",
    "more like this", "more from", "related posts", "related articles", "related videos", "top stories", "who to follow",
    "what s happening", "trending", "trending now", "trending in", "explore", "join the conversation", "turn on notifications",
    "turn on post notifications", "notifications", "follow back", "follows you", "add friend", "add to story", "your story",
    "create story", "paid partnership", "paid partnership with", "sponsored", "promoted", "ad", "ads", "advertisement", "skip ad",
    "skip ads", "visit site", "learn more", "shop now", "verified", "verified account", "translate post", "translate tweet",
    "translate", "translation", "edited",
    // players
    "original audio", "original sound", "watch again", "watch later", "watch now", "watch live", "up next", "autoplay",
    "autoplay is on", "autoplay is off", "tap to unmute", "tap to watch", "tap to expand", "tap to see more", "tap for sound",
    "swipe up", "swipe up to see more", "swipe for more", "swipe to see more", "scroll for more", "captions", "subtitles",
    "full screen", "fullscreen", "quality", "playback speed", "play", "pause", "mute", "unmute", "volume",
    // app, account, paywall, cookie and error screens
    "get the app", "open app", "open in app", "install app", "app", "sign up", "log in", "sign in", "create account",
    "continue reading", "keep reading", "read more", "read full story", "read the full story", "subscribe", "subscribe to read",
    "subscribe to unlock", "already a subscriber", "privacy policy", "terms of service", "cookie settings", "cookie preferences",
    "accept all", "reject all", "manage cookies", "back to top", "go to top", "loading", "loading more", "retry", "try again",
    "tap to retry", "something went wrong", "no more results", "no results", "you re all caught up", "all caught up",
    // chat status
    "message sent", "sent", "seen", "delivered", "read", "typing", "is typing", "active now", "online", "last seen", "new message",
    "new messages", "unread messages", "mark as read", "type a message", "write a message", "send a message",
    // single chrome words (Chrome.kt), so they combine with the phrases above
    "more", "less", "reply", "replies", "share", "like", "likes", "comment", "comments", "save", "report", "block", "hide",
    "copy link", "not interested", "pin", "pinned", "home", "search", "menu", "settings", "profile", "close", "cancel", "next",
    "previous", "skip", "back", "done", "ok", "live", "now", "just now", "today", "yesterday", "follow", "following", "followers",
    "post", "posts", "thread", "story", "stories", "reel", "reels", "shorts", "video", "videos", "photo", "photos", "tweet",
    "repost", "quote", "bookmark", "download", "install", "open", "send", "message", "messages", "chat", "chats", "audio", "sound",
)

/** zh UI labels, matched greedily (longest first) over Han runs, like [GREETING_UNITS_ZH]. */
internal val UI_LABEL_UNITS_ZH: List<String> = listOf(
    // threads, replies, comments
    "展开", "收起", "全文", "展开全文", "收起全文", "查看", "更多", "查看更多", "评论", "全部评论", "回复", "共", "条", "暂无", "暂无评论",
    "暂无回复", "没有更多了", "没有更多", "已经到底了", "到底了", "评论区", "抢沙发", "说点什么", "写评论", "发表评论", "发一条友善的评论",
    "友善评论", "热评", "置顶", "作者赞过", "赞过", "点赞", "赞", "最新", "最热", "热门", "精选",
    // feeds, search and recommendations
    "热搜", "热搜榜", "热榜", "微博热搜", "相关搜索", "相关推荐", "大家都在搜", "大家还在搜", "猜你喜欢", "为你推荐", "推荐", "关注",
    "已关注", "互相关注", "回关", "取消关注", "粉丝", "私信", "广告", "了解更多", "推荐阅读", "相关阅读", "延伸阅读", "往期回顾",
    "往期推荐", "查看详情", "点击查看", "点击", "点击上方蓝字关注我们", "点击上方蓝字", "关注我们", "阅读全文", "阅读原文", "查看原文",
    "原创", "赞赏", "在看", "分享", "分享到", "分享到朋友圈", "分享给朋友", "朋友圈", "转发", "收藏", "已收藏", "举报", "不感兴趣",
    "屏蔽", "翻译", "查看翻译", "显示原文",
    // players and live streams
    "直播", "直播中", "正在直播", "直播回放", "回放", "人在看", "看过", "播放", "暂停", "弹幕", "发弹幕", "一键三连", "投币", "充电", "合集",
    "选集", "倍速", "清晰度", "高清", "字幕", "全屏", "小窗", "静音", "取消静音",
    // gestures, loading and errors
    "上滑", "下滑", "左滑", "右滑", "上滑查看更多", "双击", "屏幕", "双击屏幕点赞", "长按", "复制", "长按复制", "加载中", "正在加载",
    "加载更多", "点击加载更多", "加载失败", "点击重试", "重试", "网络不给力", "网络异常", "刷新", "下拉刷新",
    // app, account and chat status
    "打开", "内打开", "下载", "立即下载", "已读", "未读", "已送达", "对方正在输入", "正在输入", "撤回", "消息", "新消息", "条新消息",
    "视频号", "公众号", "小程序", "服务号", "订阅号", "订阅", "已订阅", "购物车", "待付款", "待发货", "待收货", "待评价", "退换货", "首页",
    "我的", "发现", "通讯录", "设置", "搜索", "搜一搜", "看一看", "扫一扫", "万", "亿",
)

/** Longer cores are never UI labels (as Chrome.kt MAX_CHROME_LINE). */
const val UI_LABEL_MAX_CHARS: Int = 80

/** The phrases as word lists grouped by first word, most words first, ties by the joined phrase in code-unit order. */
private val UI_PHRASES_BY_FIRST: Map<String, List<List<String>>> = run {
    val sorted = UI_LABEL_PHRASES_EN.map { it.split(' ') }.sortedWith(compareByDescending<List<String>> { it.size }.thenBy { it.joinToString(" ") })
    val m = HashMap<String, MutableList<List<String>>>()
    for (p in sorted) m.getOrPut(p[0]) { ArrayList() } += p
    m
}
private val UI_UNITS_BY_FIRST: Map<Char, List<String>> = byFirstUnit(UI_LABEL_UNITS_ZH)

/** Counts between labels ("3 new messages" after stripping is "3 …"): TS `/^[0-9]+[kmbw]?$/` on a lowercase ASCII token. */
private fun isUiNumberToken(t: String): Boolean {
    val end = if (t.isNotEmpty() && t[t.length - 1] in "kmbw") t.length - 1 else t.length
    if (end == 0) return false
    for (k in 0 until end) if (!isAsciiDigitCode(t[k].code)) return false
    return true
}

private class ScriptToken(val text: String, val han: Boolean)

/** Root-lowercased code-point scan into ASCII [0-9a-z] runs and Han runs; null when another letter or number occurs. */
private fun scriptTokens(core: String): List<ScriptToken>? {
    val tokens = ArrayList<ScriptToken>()
    val cur = StringBuilder()
    var curHan = false
    fun flush() {
        if (cur.isNotEmpty()) tokens += ScriptToken(cur.toString(), curHan)
        cur.setLength(0)
    }
    val lower = jsLowerCase(core)
    var i = 0
    while (i < lower.length) {
        val cp = lower.codePointAt(i)
        val n = Character.charCount(cp)
        val ascii = isAsciiTokenCodePoint(cp)
        val han = !ascii && isHanCodePoint(cp)
        if (ascii || han) {
            if (cur.isNotEmpty() && curHan != han) flush()
            cur.append(lower, i, i + n)
            curHan = han
        } else if (isLetterOrNumber(cp)) {
            return null
        } else {
            flush()
        }
        i += n
    }
    flush()
    return tokens
}

/**
 * True when [core] (metadata stripped) is only UI labels: ASCII tokens covered left to right by [UI_LABEL_PHRASES_EN]
 * (longest phrase first, whole tokens, no backtracking) or by count tokens, Han runs segmenting into
 * [UI_LABEL_UNITS_ZH], any other letter or number means "not UI", at least one label, at most [UI_LABEL_MAX_CHARS].
 */
fun isUiLabelOnly(core: String): Boolean {
    if (core.length > UI_LABEL_MAX_CHARS) return false
    val tokens = scriptTokens(core) ?: return false
    var labels = 0
    var i = 0
    outer@ while (i < tokens.size) {
        val t = tokens[i]
        if (t.han) {
            if (!segmentsInto(t.text, UI_UNITS_BY_FIRST)) return false
            labels++
            i++
            continue
        }
        for (phrase in UI_PHRASES_BY_FIRST[t.text].orEmpty()) {
            if (i + phrase.size <= tokens.size && phrase.indices.all { k -> !tokens[i + k].han && tokens[i + k].text == phrase[k] }) {
                labels++
                i += phrase.size
                continue@outer
            }
        }
        if (!isUiNumberToken(t.text)) return false
        i++
    }
    return labels > 0
}

/**
 * Topic hashtags: Weibo `#话题#` (no space, line break or `#` inside, at most 40) and single `#tag` (up to a space or
 * punctuation). A sentence that is ONLY hashtags (and UI labels) is a list of topic links, `ui_chrome`, whatever the tags
 * say. Hashtags are stripped only for this test: they still count towards the length of a sentence with other content.
 */
internal val HASHTAG_PATTERNS: List<PortedRegex> = listOf(PortedRegex("#[^#\\n ]{1,40}#"), PortedRegex("#[^#\\n ,.!?;:。、]{1,40}"))

/** [stripHashtags] result. [toString] never prints text. */
data class StrippedHashtags(val rest: String, val found: Boolean) {
    override fun toString(): String = "StrippedHashtags(length=${rest.length}, found=$found)"
}

/** [core] with every [HASHTAG_PATTERNS] match replaced by a space, and whether one was found. */
fun stripHashtags(core: String): StrippedHashtags {
    if (core.indexOf('#') < 0) return StrippedHashtags(core, false)
    var rest = core
    var found = false
    for (p in HASHTAG_PATTERNS) {
        val replaced = p.replaceAllOrNull(rest) { " " } ?: continue
        rest = replaced
        found = true
    }
    return StrippedHashtags(rest, found)
}

/** Only hashtags and / or UI labels (after metadata stripping): a list of links and buttons, `ui_chrome`. */
internal class UiOrHashtag(val only: Boolean, val found: Boolean)

internal fun uiOrHashtagOnly(core: String): UiOrHashtag {
    val (rest, found) = stripHashtags(core)
    if (found && !hasLetter(rest) && !hasNumber(rest)) return UiOrHashtag(true, found)
    return UiOrHashtag(isUiLabelOnly(rest), found)
}

/**
 * A hashtag-context text: not sendable on its own, but it travels with sendable text of the same item (it names the
 * subject or carries a label: "#洛川大桥", "#业主群段子", "#satire"). True when, after metadata stripping, it has a hashtag
 * and only hashtags and UI labels are left, and no handle or username was stripped (a handle never travels).
 */
fun isHashtagContext(text: String): Boolean {
    if (text.indexOf('#') < 0) return false
    val (core, kind) = stripClaimMetadata(normalizeText(text))
    return isHashtagContextCore(core, kind)
}

internal fun isHashtagContextCore(core: String, kind: MetadataKind?): Boolean {
    if (kind == MetadataKind.HANDLE_OR_USERNAME || core.indexOf('#') < 0) return false
    val ui = uiOrHashtagOnly(core)
    return ui.found && ui.only
}

// ------------------------------------------------------------------------------------- length

/**
 * What the length rule ([claimLikenessMinWeight]) does not count. Negation, so a claim and its negation weigh the same:
 * "not", do-support with its negation ("don't", "does not") and the "n't" of a contraction ("isn't" weighs like "is");
 * zh 不, and 没 before 有. And redaction tokens, which stand for a value, not a word. Every match is replaced by `$1 `
 * (one leading capture group), in order.
 */
internal val CLAIM_WEIGHT_IGNORED_PATTERNS: List<PortedRegex> = listOf(
    PortedRegex("(^|[^A-Za-z])(?:(?:do|does|did)(?:n${APOS}t| not)|not)(?![A-Za-z])", ignoreCase = true),
    PortedRegex("(n)${APOS}t(?![A-Za-z])", ignoreCase = true),
    PortedRegex("()不"),
    PortedRegex("()没(?=有)"),
    PortedRegex("()\\[(?:EMAIL|PHONE|CARD|IBAN|ID_NUMBER|SSN|OTP|PASSWORD|ACCOUNT|BALANCE|CRYPTO_ADDRESS|URL_SECRET|IP)\\]"),
)

/** Length-rule weight of a sentence: [textWeight] after [CLAIM_WEIGHT_IGNORED_PATTERNS]. */
fun claimWeight(core: String): Int {
    var s = core
    for (p in CLAIM_WEIGHT_IGNORED_PATTERNS) s = p.replaceWithBoundary(s)
    return textWeight(s)
}

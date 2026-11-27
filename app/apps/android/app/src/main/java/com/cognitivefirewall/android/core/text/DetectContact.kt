package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference detect-contact.ts: email addresses and phone numbers.
 */

private fun isLatinExtLetter(c: Int) = c in 0xC0..0x24F && c != 0xD7 && c != 0xF7

private fun isEmailLocalCode(c: Int) =
    isAsciiAlnumCode(c) || c == 0x2E || c == 0x5F || c == 0x25 || c == 0x2B || c == 0x2D || isLatinExtLetter(c)

/** DOMAIN_LABEL class `[A-Za-z0-9À-ÖØ-öø-ɏ-]`. */
private fun isDomainLabelCode(c: Int) =
    isAsciiAlnumCode(c) || c in 0xC0..0xD6 || c in 0xD8..0xF6 || c in 0xF8..0x24F || c == 0x2D

/** '@', OCR-spaced ' @ ', and the "[at]" / "(at)" / "{at}" spellings. */
private val AT_RE = JsRegex(""" ?(?:@|[\[({][Aa][Tt][\])}]) ?""", start = startsWithOneOf(" @[({"))

/**
 * Exact equivalent of the sticky TS regex `LABEL(?:\.LABEL)*\.[A-Za-z]{2,24}` at [p] (LABEL =
 * one or more label characters, never '.'): the greedy loop takes every `.LABEL`, then the engine
 * backs off whole iterations until `.` + 2-24 ASCII letters follows (shortening a label can never
 * help, because the character after a shortened label is a label character, not '.'). Written as
 * code because java.util.regex recurses once per loop iteration (stack overflow on long domains).
 * Returns the end of the match, or -1.
 */
private fun emailDomainEnd(text: String, p: Int): Int {
    var i = p
    while (i < text.length && isDomainLabelCode(text[i].code)) i++
    if (i == p) return -1
    val ends = ArrayList<Int>()
    ends += i
    while (i + 1 < text.length && text[i] == '.' && isDomainLabelCode(text[i + 1].code)) {
        i++
        while (i < text.length && isDomainLabelCode(text[i].code)) i++
        ends += i
    }
    for (k in ends.indices.reversed()) {
        val e = ends[k]
        if (text.codeAt(e) != '.'.code) continue
        var n = 0
        while (n < 24 && isAsciiLetterCode(text.codeAt(e + 1 + n))) n++
        if (n >= 2) return e + 1 + n
    }
    return -1
}

/** Anchored at each '@' instead of a leading `[...]+@` regex, which backtracks quadratically. */
internal val email: Detector = FnDetector(RedactionKind.EMAIL, "email") { s ->
    val text = s.raw
    val out = ArrayList<TextRange>()
    val matcher = AT_RE.matcher(s)
    var from = 0
    var lastIndex = 0
    while (true) {
        val m = matcher.find(lastIndex) ?: break
        lastIndex = m.end
        val at = m.index
        var start = at
        while (start > from && isEmailLocalCode(text.codeAt(start - 1))) start--
        val local = text.substring(start, at)
        if (start == at || local.none { isAsciiAlnumCode(it.code) || it.code in 0xC0..0x24F }) continue
        val atText = m.value
        // Spaced "@" needs a local part that is not a plain word ("find us @ www.example.com" keeps its website).
        if (atText != "@" && atText.jsTrim() == "@" && local.none { it == '.' || it == '_' || it == '+' || it == '-' || it in '0'..'9' }) continue
        val domainEnd = emailDomainEnd(text, at + atText.length)
        if (domainEnd < 0) continue
        from = domainEnd
        out += TextRange(start, from)
        lastIndex = from
    }
    out
}

/** Optional extension ("x204", "ext. 42"). */
private const val EXT = """(?: ?(?:[xX]|[eE][xX][tT](?:ension)?\.?) ?[0-9]{1,6})?"""

// Up to 3 separator characters between groups ("+1 555 -0100" after a line wrap).
private val E164_RE = JsRegex("""(\+[0-9]{1,3}(?:[ .\-]{0,3}(?:\([0-9]{1,4}\)|[0-9]{1,4})){1,6})$EXT""", start = startsWithOneOf("+"))
private val CN_MOBILE_RE = JsRegex("""(?:(?:00)?86[ .\-]?)?1[3-9][0-9](?:[ .\-]?[0-9]{4}){2}""", start = startsWithOneOf("081"))
private val TW_MOBILE_RE = JsRegex("""(?:(?:00)?886[ .\-]?9[0-9]{2}|09[0-9]{2})[ .\-]?[0-9]{3}[ .\-]?[0-9]{3}""", start = startsWithOneOf("08"))
private val US_PHONE_RE = JsRegex("""(?:1[ .\-]?)?(?:\([2-9][0-9]{2}\) ?|[2-9][0-9]{2}[ .\-]?)[0-9]{3}[ .\-]?[0-9]{4}$EXT""", start = startsWithOneOf("1(23456789"))

// China/Taiwan landlines: 0 + 1-3 digit area code, in parentheses or followed by a space/dash.
private val CN_LANDLINE_RE = JsRegex("""(?:\(0[1-9][0-9]{0,2}\) ?|0[1-9][0-9]{0,2}[ \-])[0-9]{3,4}[ \-]?[0-9]{4}""", start = startsWithOneOf("(0"))
private val LOCAL_PHONE_KEYWORD_RE = keywordRegex(
    listOf("call", "phone", "tel", "telephone", "whatsapp", "telegram", "wechat", "viber", "contact", "hotline", "mobile", "cell", "text me", "sms"),
    listOf("电话", "手机", "致电", "拨打", "联系", "热线", "微信", "客服", "電話", "手機", "撥打", "聯繫", "聯絡", "熱線"),
    """[^0-9\n]{0,12}?(1[0-9]{2}[ \-]?[0-9]{4}[ \-]?[0-9]{4}|[2-9][0-9]{2,3}[ \-][0-9]{4}|[2-9][0-9]{6,7})""",
)

internal val phone: Detector = FnDetector(RedactionKind.PHONE, "phone") { s ->
    val text = s.raw
    scanLeftBounded(E164_RE, s) { m ->
        val n = digitsOf(m.group(1) ?: "").length
        if (n < 7 || n > 15 || !boundedLeft(text, m.index)) {
            null
        } else {
            val end = m.end
            if (boundedRight(text, end) && text.codeAt(end) != '%'.code) TextRange(m.index, end) else null
        }
    }
}

internal val cnMobile: Detector = FnDetector(RedactionKind.PHONE, "cn_mobile") { s -> scanLeftBounded(CN_MOBILE_RE, s) { m -> bounded(m, s.raw) } }

internal val usPhone: Detector = FnDetector(RedactionKind.PHONE, "us_phone") { s ->
    val text = s.raw
    scanLeftBounded(US_PHONE_RE, s) { m ->
        val r = bounded(m, text)
        if (r != null && text.codeAt(r.end) != '%'.code && text.codeAt(m.index - 1) != '$'.code) r else null
    }
}

internal val cnLandline: Detector = FnDetector(RedactionKind.PHONE, "cn_landline") { s -> scanLeftBounded(CN_LANDLINE_RE, s) { m -> bounded(m, s.raw) } }

internal val twMobile: Detector = FnDetector(RedactionKind.PHONE, "tw_mobile") { s -> scanLeftBounded(TW_MOBILE_RE, s) { m -> bounded(m, s.raw) } }

internal val localPhone: Detector = FnDetector(RedactionKind.PHONE, "local_phone_keyword") { s ->
    val text = s.raw
    scan(LOCAL_PHONE_KEYWORD_RE, s) { m ->
        val r = tailRange(m, m.group(1) ?: "")
        when {
            !boundedRight(text, r.end) || CURRENCY_BEFORE_RE.test(text.jsSlice(maxOf(0, r.start - 4), r.start)) -> null
            AMOUNT_UNIT_AFTER_RE.test(text.jsSlice(r.end, r.end + 12)) -> null
            else -> r
        }
    }
}

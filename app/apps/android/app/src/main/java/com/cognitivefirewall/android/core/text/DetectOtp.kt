package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference detect-otp.ts: OTP / verification codes (keyword window,
 * either side, plus lists of codes). All regexes here run on short clause slices (<= 48 units)
 * and only through `test()` (a boolean), so the extra first-character lookaheads in the verb,
 * money and promo patterns (and the alternation order inside them) cannot change a result.
 */

private val OTP_CJK = listOf(
    "验证码", "校验码", "动态码", "短信码", "动态密码", "确认码", "认证码", "一次性密码", "动态口令", "身份验证器",
    "驗證碼", "校驗碼", "動態碼", "簡訊碼", "動態密碼", "確認碼", "認證碼", "一次性密碼", "動態口令",
)
private val OTP_LATIN = listOf("otp", "2fa", "mfa", "passcode", "passcodes", "code", "codes", "verification", "verify", "one-time password", "one time password", "authenticator")
private val OTP_KW = keywordSource(OTP_LATIN, OTP_CJK)
private val OTP_START = KeywordStart.of(OTP_LATIN, OTP_CJK)

/** No bare "code": used when the keyword FOLLOWS a 6+ char code ("482913 Example verification code"). */
private val OTP_STRONG_KW = keywordSource(
    listOf("otp", "2fa", "mfa", "passcode", "verification", "verify", "one-time", "one time", "authenticator", "authentication", "login code", "sign-in code", "security code"),
    OTP_CJK,
)
private const val CONNECTOR = """(?:[ :：=#>\-]|is(?![A-Za-z])|was(?![A-Za-z])|are(?![A-Za-z])|为|是|為)"""

/** Tier A: keyword immediately before the code, joined only by connectors ("code is", "验证码："). */
private val OTP_TIGHT_BEFORE_RE = JsRegex(OTP_KW + CONNECTOR + """{0,6}\z""", ignoreCase = true, start = OTP_START)

/** Tier A2: an entry verb right before the code ("Enter 4829 to continue", "请输入482913完成验证"). */
private val USE_VERB_BEFORE_RE = JsRegex(
    """(?:(?:^|[^A-Za-z])(?=[uUeEiItTkKsS])(?:use|enter|input|type|key in|submit)(?: (?:the|this|your))?|(?=[输填使輸])(?:输入|填写|使用|輸入|填寫))[ :：]{0,2}\z""",
    ignoreCase = true,
    start = KeywordStart("uUeEiItTkKsS", "输填使輸"),
)

/** Tier B: code first (optionally bracketed or quoted), then "is ... code" / "是...验证码". */
private val OTP_AFTER_RE = JsRegex(
    """^[)\]）】」』"'”’]? ?(?:(?:is|are|was|as)(?![A-Za-z])|是|为|為|\(|（|-|,|，)[^0-9\n]{0,30}?""" + OTP_KW,
    ignoreCase = true,
)

/** Tier C: keyword earlier in the same clause with no digits in between (6+ digit or alnum codes only). */
private val OTP_LOOSE_BEFORE_RE = JsRegex(OTP_KW + """[^0-9]{0,32}\z""", ignoreCase = true, start = OTP_START)

/** Tier D: a strong keyword shortly after a 6+ digit/alnum code, unless a money verb makes it an amount. */
private val OTP_LOOSE_AFTER_RE = JsRegex("""^[^0-9,，]{0,32}?""" + OTP_STRONG_KW, ignoreCase = true)

private val MONEY_VERB_BEFORE_RE = JsRegex(
    """(?:(?:^|[^A-Za-z])(?=[sSpPtTwWdDiIeEgGrRcC])(?:send|pay|paid|transfer|wire|deposit|invest|withdraw|earn|win|won|get|receive|refund|charge|cost|price)(?![A-Za-z])|(?=[转汇支付充投提赚返收价轉匯])(?:转账|转|汇款|汇|支付|付款|充值|投资|提现|赚|返现|收款|价格|轉帳|匯款))[^0-9]{0,12}\z""",
    ignoreCase = true,
    start = KeywordStart("sSpPtTwWdDiIeEgGrRcC", "转汇支付充投提赚返收价轉匯"),
)

/** Promo/coupon/referral codes are scam signal ("Use promo code AB12CD for 50% off"), never OTPs. */
private val PROMO_BEFORE_RE = JsRegex(
    """(?=[pPcCdDvVrRiIgGbB])(?:promo|promotion|promotional|coupon|discount|voucher|referral|invite|invitation|gift|redeem|redemption|bonus)[ \-]?codes?[ :：=#\-]*\z""",
    ignoreCase = true,
    start = startsWithOneOf("pPcCdDvVrRiIgGbB"),
)

private val UNIT_AFTER_RE = JsRegex(
    """^ ?(?:%|元|块|万|千|百|美元|dollars?(?![A-Za-z])|usdt?(?![A-Za-z])|btc|eth|rmb|cny|mins?(?![A-Za-z])|minutes?|secs?(?![A-Za-z])|seconds?|hours?|hrs?(?![A-Za-z])|days?(?![A-Za-z])|weeks?|months?|years?|分钟|秒|小时|天|个|次|人|倍|年|月|日|号|楼|室|件|份|条|张|名|岁|times(?![A-Za-z])|x(?![A-Za-z])|points?(?![A-Za-z])|pts|views?(?![A-Za-z])|likes?(?![A-Za-z])|followers?|users?(?![A-Za-z])|people|members?|km(?![A-Za-z])|kg(?![A-Za-z])|steps?(?![A-Za-z]))""",
    ignoreCase = true,
)

/** Between two codes of a list: nothing, or one list separator ("482913, 771204", "482913、771204"). */
private val LIST_SEP_RE = JsRegex("""^ ?(?:[,，、;；/|]|or|and|和|或|及)? ?\z""", ignoreCase = true)

/** TS `HARD_STOP_RE = /[。!?]|\.(?: |$)/`. */
private fun hasHardStop(gap: String): Boolean {
    for (i in gap.indices) {
        val c = gap[i]
        if (c == '。' || c == '!' || c == '?') return true
        if (c == '.' && (i + 1 == gap.length || gap[i + 1] == ' ')) return true
    }
    return false
}

private class OtpCandidate(
    val start: Int,
    val end: Int,
    val digits: Int,
    val alnum: Boolean,
    /** "6", "3x2" (482 913), "1x6" (4 8 2 9 1 3), "a6" (A7K9Q2); list items chain on equal shapes. */
    val shape: String,
)

private fun letterDigitTransitions(s: String): Int {
    var n = 0
    for (i in 1 until s.length) {
        if ((s[i - 1].code <= 0x39) != (s[i].code <= 0x39)) n++
    }
    return n
}

private fun allDigits(s: String) = s.isNotEmpty() && s.all { it in '0'..'9' }

private fun otpCandidates(text: String): List<OtpCandidate> {
    // ASCII_TOKEN_RE `[A-Za-z0-9]+`
    val starts = ArrayList<Int>()
    val ends = ArrayList<Int>()
    var p = 0
    while (p < text.length) {
        if (!isAsciiAlnumCode(text[p].code)) {
            p++
            continue
        }
        val q0 = p
        while (p < text.length && isAsciiAlnumCode(text[p].code)) p++
        starts += q0
        ends += p
    }
    val out = ArrayList<OtpCandidate>()
    var i = 0
    while (i < starts.size) {
        val s = text.substring(starts[i], ends[i])
        if (s.length in 1..4 && allDigits(s)) {
            // Equal-length digit groups joined by one space or dash: "482 913", "48 29 13", "4 8 2 9 1 3", "4829 1357".
            var j = i
            var total = s.length
            while (j + 1 < starts.size && starts[j + 1] == ends[j] + 1) {
                val sep = text[ends[j]]
                val ns = text.substring(starts[j + 1], ends[j + 1])
                if ((sep != ' ' && sep != '-') || ns.length != s.length || !allDigits(ns) || total + ns.length > 8) break
                total += ns.length
                j++
            }
            if (j > i && total >= 4) {
                out += OtpCandidate(starts[i], ends[j], total, false, "${s.length}x${j - i + 1}")
                i = j + 1
                continue
            }
        }
        if (s.length in 4..8 && allDigits(s)) {
            out += OtpCandidate(starts[i], ends[i], s.length, false, s.length.toString())
        } else if (s.length == 6 && s.any { it in '0'..'9' } && s.any { isAsciiLetterCode(it.code) } && letterDigitTransitions(s) >= 2) {
            out += OtpCandidate(starts[i], ends[i], digitsOf(s).length, true, "a6")
        }
        i++
    }
    return out
}

private fun isAmountOrQuantity(before: String, after: String): Boolean =
    CURRENCY_BEFORE_RE.test(before) || UNIT_AFTER_RE.test(after)

/**
 * Reference order:
 * `if (amount || promo) false; if (tight || after) true; if (verb && !year) true; if (short) false;
 * if (loose) true; return looseAfter && !money`. Every test is a pure function of the clause
 * slices, so this evaluates the same boolean
 * `!(amount || promo) && (tight || after || (verb && !year) || (!short && (loose || (looseAfter && !money))))`
 * with the positive tiers first: text without any OTP keyword never pays for the exclusion tests.
 */
private fun acceptOtp(text: String, c: OtpCandidate): Boolean {
    val before = clauseBefore(text, c.start, 48)
    val after = clauseAfter(text, c.end, 48)
    val positive = OTP_TIGHT_BEFORE_RE.test(before) || OTP_AFTER_RE.test(after) ||
        // An entry verb alone is weak evidence: "Enter 2026 in the year field" is not a code.
        (USE_VERB_BEFORE_RE.test(before) && !isYear(text.substring(c.start, c.end))) ||
        ((c.alnum || c.digits >= 6) && (OTP_LOOSE_BEFORE_RE.test(before) || (OTP_LOOSE_AFTER_RE.test(after) && !MONEY_VERB_BEFORE_RE.test(before))))
    return positive && !(isAmountOrQuantity(before, after) || PROMO_BEFORE_RE.test(before))
}

/** A later item of a code list: same clause, no digits between, a list separator or the same shape. */
private fun chainsTo(text: String, prev: OtpCandidate, c: OtpCandidate): Boolean {
    val gap = text.jsSlice(prev.end, c.start)
    if (gap.length > 32 || gap.any { it in '0'..'9' } || hasHardStop(gap)) return false
    if (!LIST_SEP_RE.test(gap) && prev.shape != c.shape) return false
    return !isAmountOrQuantity(clauseBefore(text, c.start, 48), clauseAfter(text, c.end, 48))
}

internal val otp: Detector = FnDetector(RedactionKind.OTP, "otp") { s ->
    val text = s.raw
    val out = ArrayList<TextRange>()
    var prev: OtpCandidate? = null
    for (c in otpCandidates(text)) {
        if (acceptOtp(text, c) || (prev != null && chainsTo(text, prev, c))) {
            out += TextRange(c.start, c.end)
            prev = c
        }
    }
    out
}

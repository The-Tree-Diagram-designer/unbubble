package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference detect-bank.ts: IBAN, payment cards, CVV, balances,
 * account numbers.
 */

// ---------------------------------------------------------------------------------------------
// IBAN (ISO 13616, mod-97); after an explicit IBAN keyword also without the checksum
// ---------------------------------------------------------------------------------------------

private val IBAN_RE = JsRegex("""[A-Za-z]{2}[0-9]{2}(?:[ \-]?[A-Za-z0-9]){11,30}""", start = startsWithOneOf(ASCII_LETTERS))

internal val iban: Detector = FnDetector(RedactionKind.IBAN, "iban") { s ->
    val text = s.raw
    scanLeftBounded(IBAN_RE, s) { m ->
        if (!boundedLeft(text, m.index)) return@scanLeftBounded null
        val raw = m.value
        // Greedy matching may swallow a following word; try each separator-aligned end, longest first.
        var found: TextRange? = null
        for (end in raw.length downTo 15) {
            if (end < raw.length && raw[end] != ' ' && raw[end] != '-') continue
            val candidate = raw.substring(0, end).trimEnd(' ', '-')
            val compact = candidate.filter { it != ' ' && it != '-' }
            if (compact.length < 15 || compact.length > 34 || !ibanValid(compact)) continue
            val stop = m.index + candidate.length
            if (!boundedRight(text, stop)) continue
            found = TextRange(m.index, stop)
            break
        }
        found
    }
}

private val IBAN_KEYWORD_RE = keywordRegex(
    listOf("iban", "iban number", "iban no", "iban no."), listOf("国际银行账号", "國際銀行帳號"),
    """(?: ?(?:is|:|：|=|#|-|号码|为|是)){0,3} ?([A-Za-z]{2}[0-9]{2}(?:[ \-]?[A-Za-z0-9]){11,30})""",
)

/** OCR-garbled or fake-checksum IBANs after the keyword; trailing letters-only words are given back. */
internal val ibanKeyword: Detector = FnDetector(RedactionKind.IBAN, "iban_keyword") { s ->
    val text = s.raw
    scan(IBAN_KEYWORD_RE, s) { m ->
        val value = m.group(1) ?: ""
        val r = tailRange(m, value)
        val groups = value.split(' ', '-').toMutableList()
        while (groups.size > 2 && isAllAsciiLetters(groups.last())) groups.removeAt(groups.size - 1)
        val kept = groups.joinToString(" ").length // separators are single characters, so lengths line up
        if (groups.joinToString("").length < 15) return@scan null
        val end = r.start + kept
        if (boundedRight(text, end)) TextRange(r.start, end) else null
    }
}

// ---------------------------------------------------------------------------------------------
// Payment cards (13-19 digits, Luhn, IIN first digit 2-6) and CVV
// ---------------------------------------------------------------------------------------------

private fun cardDigitsOk(digits: CharSequence): Boolean =
    digits.length in 13..19 && digits[0] in '2'..'6' && luhnValid(digits.toString())

private class DigitGroup(val start: Int, val end: Int, val digits: String)

private fun isAsciiDigit(c: Char) = c in '0'..'9'

/**
 * TS `card` with DIGIT_RUN_RE `[0-9]+(?:[ -]{1,3}[0-9]+)*` written as an exact scan: a run starts
 * at the first digit at or after `from`, and each further group needs 1-3 separators followed by
 * a digit (more separators fail the iteration; nothing follows the loop, so it never backtracks).
 * Code instead of a regex because java.util.regex recurses once per group ("1 1 1 …" overflowed).
 */
internal val card: Detector = FnDetector(RedactionKind.CARD, "card") { s ->
    val text = s.raw
    val len = text.length
    val out = ArrayList<TextRange>()
    var from = 0
    while (true) {
        var runStart = from
        while (runStart < len && !isAsciiDigit(text[runStart])) runStart++
        if (runStart >= len) break
        val groups = ArrayList<DigitGroup>()
        var e = runStart
        while (e < len && isAsciiDigit(text[e])) e++
        groups += DigitGroup(runStart, e, text.substring(runStart, e))
        while (true) {
            var q = e
            while (q < len && q - e < 4 && (text[q] == ' ' || text[q] == '-')) q++
            val seps = q - e
            if (seps !in 1..3 || q >= len || !isAsciiDigit(text[q])) break
            val gs = q
            e = q
            while (e < len && isAsciiDigit(text[e])) e++
            groups += DigitGroup(gs, e, text.substring(gs, e))
        }
        val runEnd = e
        from = runEnd
        // Try every contiguous window of digit groups; prefer the longest valid card at each start.
        var i = 0
        while (i < groups.size) {
            val first = groups[i]
            if (i == 0 && !boundedLeft(text, runStart)) {
                i++
                continue
            }
            val digits = StringBuilder()
            var best = -1
            for (j in i until groups.size) {
                digits.append(groups[j].digits)
                if (digits.length > 19) break
                val atRunEnd = j == groups.size - 1
                if ((!atRunEnd || boundedRight(text, runEnd)) && cardDigitsOk(digits)) best = j
            }
            if (best >= 0) {
                out += TextRange(first.start, groups[best].end)
                i = best + 1
            } else {
                i++
            }
        }
    }
    out
}

/** "4111.1111.1111.1111" / "4111/1111/1111/1111": one consistent separator, Luhn-checked like `card`. */
private val CARD_DOTTED_RE = JsRegex("""[0-9]{3,6}([./])[0-9]{3,6}(?:\1[0-9]{1,6}){1,3}""", start = startsWithOneOf(DIGITS))

internal val cardDotted: Detector = FnDetector(RedactionKind.CARD, "card_dotted") { s ->
    val text = s.raw
    scanLeftBounded(CARD_DOTTED_RE, s) { m ->
        val r = bounded(m, text)
        if (r == null || text.codeAt(m.index - 1) == '.'.code || (text.codeAt(r.end) == '.'.code && isAsciiDigitCode(text.codeAt(r.end + 1)))) {
            null
        } else if (cardDigitsOk(digitsOf(m.value))) {
            r
        } else {
            null
        }
    }
}

private val CVV_RE = keywordRegex(
    listOf("cvv", "cvv2", "cvc", "cvc2", "cvn", "cvn2", "cid"), listOf("安全码", "卡验证码", "验证值", "安全碼", "卡片驗證碼"),
    """(?: ?(?:is|:|：|=|为|是|為|码|碼)){0,2} ?([0-9]{3,4})""",
)

internal val cvv: Detector = FnDetector(RedactionKind.CARD, "cvv") { s ->
    scan(CVV_RE, s) { m ->
        val r = tailRange(m, m.group(1) ?: "")
        if (boundedRight(s.raw, r.end)) r else null
    }
}

// ---------------------------------------------------------------------------------------------
// Balances (only after balance/available keywords; ordinary amounts stay — they are scam signals)
// ---------------------------------------------------------------------------------------------

// `(?:,[0-9]{3})*` has a fixed-length body, which java.util.regex matches iteratively.
private val AMOUNT =
    """(?:(?:US\${'$'}|HK\${'$'}|RMB|CNY|USD|HKD|EUR|GBP|JPY|[${'$'}¥€£₹]) ?)?-?[0-9]+(?:,[0-9]{3})*(?:\.[0-9]{1,2})?(?: ?(?:万元|万|元|块|美元|港币|USDT|USD|CNY|RMB|BTC|ETH|dollars?))?"""

private val BALANCE_RE = keywordRegex(
    listOf("balance", "balances", "available", "avail", "available balance", "current balance", "account balance", "available credit", "remaining balance"),
    listOf("可用余额", "账户余额", "当前余额", "存款余额", "余额", "可用额度", "可用", "结余", "餘額", "总资产", "總資產", "账户总额", "帳戶總額"),
    """(?: ?(?:is|of|:|：|=|-|balance|credit|funds|amount|余额|额度|金额|为|是|約|约|人民币|\((?:元|¥|\${'$'}|CNY|RMB|USD)\))){0,4} ?($AMOUNT)""",
)

internal val balance: Detector = FnDetector(RedactionKind.BALANCE, "balance") { s ->
    val text = s.raw
    scan(BALANCE_RE, s) { m ->
        val value = m.group(1) ?: ""
        val r = tailRange(m, value)
        val next = text.codeAt(r.end)
        if (!boundedRight(text, r.end) || next == '/'.code || next == ':'.code || next == '%'.code) return@scan null
        // A bare integer followed by a word is a quantity ("available 24 hours"), not a balance.
        if (isBareInteger(value) && startsWithOptionalSpaceThenWord(text.jsSlice(r.end, r.end + 2))) return@scan null
        r
    }
}

/** TS `/^-?[0-9]+$/`. */
private fun isBareInteger(v: String): Boolean {
    val body = if (v.startsWith("-")) v.substring(1) else v
    return body.isNotEmpty() && body.all { it in '0'..'9' }
}

/** TS `/^ ?[A-Za-z㐀-鿿]/`. */
private fun startsWithOptionalSpaceThenWord(s: String): Boolean {
    val i = if (s.startsWith(" ")) 1 else 0
    val c = s.codeAt(i)
    return isAsciiLetterCode(c) || c in 0x3400..0x9FFF
}

// ---------------------------------------------------------------------------------------------
// Account numbers after account keywords (4-20 digits, masks allowed)
// ---------------------------------------------------------------------------------------------

// The trailing `(?:[ -][0-9*•]+)*` is possessive (`*+`): it ends the pattern, so the first greedy
// path always succeeds and possessive matching is identical; it avoids java.util.regex recursing
// once per group.
private val ACCOUNT_RE = keywordRegex(
    listOf("account", "accounts", "acct", "a/c", "routing", "aba", "card", "debit card", "credit card", "checking", "savings", "qq"),
    listOf(
        "银行卡号", "银行账号", "银行账户", "账号", "帐号", "帳號", "账户", "帐户", "帳戶", "卡号", "卡號", "尾号", "尾號", "户号", "戶號",
        "末四位", "后四位", "後四碼", "银行卡", "銀行卡", "储蓄卡", "儲蓄卡", "信用卡", "金融卡", "QQ号",
    ),
    """((?: ?(?:numbers?|num|no\.?|nr|#|ending(?: in| with)?|ends(?: in| with)?|last 4(?: digits)?|last four(?: digits)?|is|:|：|=|-|号码|號碼|号|號|尾号|尾號|末四位|后四位|为|為|是|[*•xX]{2,})){0,5}) ?([0-9*•]+(?:[ \-][0-9*•]+)*+)""",
)

internal val account: Detector = FnDetector(RedactionKind.ACCOUNT, "account") { s ->
    val text = s.raw
    scan(ACCOUNT_RE, s) { m ->
        val gap = m.group(1) ?: ""
        val value = m.group(2) ?: ""
        val digits = digitsOf(value)
        val r = tailRange(m, value)
        when {
            digits.length < 4 || digits.length > 20 || value.length > 40 || !boundedRight(text, r.end) -> null
            AMOUNT_UNIT_AFTER_RE.test(text.jsSlice(r.end, r.end + 8)) -> null
            // "account 2025 report": a bare year with no explicit connector is not an account number.
            gap.jsTrim().isEmpty() && isYear(value) -> null
            else -> r
        }
    }
}

/** Masked partial numbers ("****1234", "•• 5678") are account/card tails whatever the label says. */
private val MASKED_DIGITS_RE = JsRegex("""[*•]{2,24}[ \-]?[0-9]{2,6}""", start = startsWithOneOf("*•"))

internal val maskedAccount: Detector = FnDetector(RedactionKind.ACCOUNT, "masked_account") { s ->
    scan(MASKED_DIGITS_RE, s) { m -> if (boundedRight(s.raw, m.end)) TextRange(m.index, m.end) else null }
}

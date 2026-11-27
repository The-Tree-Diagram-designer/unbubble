package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference redact-signals.ts. Sensitive-screen heuristics: a
 * banking/wallet/credential screen is not uploaded at all, even redacted, because what redaction
 * misses there (names, partial numbers, merchant history) is exactly the private part.
 */

// A masked field next to a secret label ('Password ••••', 'CVV •••', '交易密码 ○○○○○○').
private val MASKED_SECRET_RE = JsRegex(
    """(?:password|passcode|pin|cvv|cvc|密码|密碼|口令|安全码|安全碼)[^\n]{0,8}?[*•●·○◯⚫]{3,}""",
    ignoreCase = true,
    start = startsWithOneOf("pPcC密口安"),
)

/** An in-app PIN / payment-password prompt. Generic "enter your PIN/password" is left out on purpose. */
private val PIN_PROMPT_RE = JsRegex(
    """(?:^|[^a-z])(?:enter|input|type) (?:your |the )?(?:app|mobile banking|banking|transaction|payment|[0-9]-digit) (?:pin|passcode)(?![a-z])|(?:请输入|請輸入)[^。\n]{0,6}?(?:交易密码|支付密码|取款密码|交易密碼|支付密碼|提款密碼)""",
    // Case-sensitive pattern on lowercased text: the boundary is `[^a-z]`.
    start = KeywordStart("eit", "请請") { it in 0x61..0x7A },
)

private fun digitAt(s: String, i: Int) = isAsciiDigitCode(s.codeAt(i))

/** A match starts with `^`/one non-[0-9.,] character, then at most `[+-] (currency≤3) ` before the first digit. */
private val TWO_DECIMAL_AMOUNT_RE = JsRegex(
    """(?:^|[^0-9.,])([+\-]?) ?(?:[${'$'}¥€£]|USD|CNY|RMB)? ?[0-9]{1,3}(?:,[0-9]{3})*\.[0-9]{2}(?![0-9%])""",
    start = StartFilter { s, p -> (p..p + 7).any { digitAt(s, it) } },
)

/** Every branch has a digit at `p` (月/日 branch) or right after one boundary character. */
private val DATE_OR_TIME_RE = JsRegex(
    """(?:^|[^0-9])(?:[0-9]{4}[\-/.])?[0-9]{1,2}[\-/][0-9]{1,2}(?![0-9])|[0-9]{1,2}月[0-9]{1,2}日|(?:^|[^0-9])[0-9]{1,2}:[0-9]{2}(?![0-9])""",
    start = StartFilter { s, p -> digitAt(s, p) || digitAt(s, p + 1) },
)

/** A digit at `p` (start of text) or right after one non-alphanumeric boundary character. */
private val NUMBERED_WORD_RE = JsRegex(
    """(?:^|[^0-9A-Za-z])([0-9]{1,2})(?:[.)] ?| )([a-z]{3,8})(?![A-Za-z])""",
    start = StartFilter { s, p -> (p == 0 && digitAt(s, 0)) || (p < s.length && !isAsciiAlnumCode(s[p].code) && digitAt(s, p + 1)) },
)

/** UI labels that appear on statements/account pages but rarely in messages people read. */
private val BANKING_UI_TERMS = listOf(
    "available balance", "current balance", "account summary", "recent transactions", "transaction history",
    "pending transactions", "statement balance", "routing number", "account details", "credit limit", "minimum payment",
    "recovery phrase", "seed phrase", "private key",
    "交易明细", "收支明细", "账户明细", "我的账户", "总资产", "可用余额", "账户余额", "转账记录", "账单明细", "信用额度",
    "最低还款", "助记词", "私钥",
    // Card, transfer and keypad screens (each still needs a second signal to reach the threshold).
    "card details", "card number", "cardholder", "card holder", "expiry", "expiration date", "valid thru", "freeze card",
    "lock card", "confirm transfer", "confirm payment", "transfer amount", "beneficiary", "sort code", "secure keyboard",
    "forgot password", "forgot pin",
    "转账成功", "收款人", "收款账号", "收款账户", "付款账户", "转账金额", "附言", "交易成功", "交易时间", "流水号", "安全键盘",
    "忘记密码", "银行卡管理", "开户行", "持卡人", "冻结卡片", "交易明細", "可用餘額", "帳戶餘額", "總資產", "轉帳成功", "收款帳號",
    "忘記密碼", "安全鍵盤",
)

private inline fun count(re: JsRegex, text: Subject, pred: (JsMatch) -> Boolean = { true }): Int {
    val matcher = re.matcher(text)
    var n = 0
    var from = 0
    while (true) {
        val m = matcher.find(from) ?: break
        if (pred(m)) n++
        from = if (m.end == m.index) m.end + 1 else m.end
    }
    return n
}

private fun looksLikeTransactionList(text: Subject): Boolean {
    val amounts = count(TWO_DECIMAL_AMOUNT_RE, text)
    if (amounts < 3) return false
    val signed = count(TWO_DECIMAL_AMOUNT_RE, text) { (it.group(1) ?: "") != "" }
    return signed >= 2 || count(DATE_OR_TIME_RE, text) >= 2
}

private fun looksLikeSeedPhraseList(text: Subject): Boolean {
    val numbers = HashSet<Int>()
    val matcher = NUMBERED_WORD_RE.matcher(text)
    var from = 0
    while (true) {
        val m = matcher.find(from) ?: break
        from = m.end
        val n = (m.group(1) ?: "").toInt()
        if (n in 1..24) numbers += n
    }
    return numbers.size >= 12
}

/** [normalized] is the detection view of the input (line breaks joined), so wrapped labels still match. */
internal fun sensitiveSignalsFor(normalized: String, counts: IntArray): List<SensitiveSignal> {
    fun c(kind: RedactionKind) = counts[kind.ordinal]
    val subject = Subject(normalized)
    val lower = jsLowerCase(normalized)
    val found = HashSet<SensitiveSignal>()
    if (c(RedactionKind.CARD) > 0) found += SensitiveSignal.CARD_NUMBER
    if (c(RedactionKind.ACCOUNT) > 0) found += SensitiveSignal.ACCOUNT_NUMBER
    if (c(RedactionKind.IBAN) > 0) found += SensitiveSignal.IBAN
    if (c(RedactionKind.BALANCE) > 0) found += SensitiveSignal.BALANCE
    if (c(RedactionKind.PASSWORD) > 0 || MASKED_SECRET_RE.test(subject) || PIN_PROMPT_RE.test(lower)) found += SensitiveSignal.PASSWORD_FIELD
    if (c(RedactionKind.OTP) == 1) found += SensitiveSignal.OTP
    if (c(RedactionKind.OTP) >= 2) found += SensitiveSignal.MULTIPLE_OTPS
    if (c(RedactionKind.ID_NUMBER) + c(RedactionKind.SSN) > 0) found += SensitiveSignal.GOVERNMENT_ID
    if (looksLikeTransactionList(subject)) found += SensitiveSignal.TRANSACTION_LIST
    if (BANKING_UI_TERMS.count { lower.contains(it) } >= 2) found += SensitiveSignal.BANKING_UI
    if (looksLikeSeedPhraseList(subject)) found += SensitiveSignal.SEED_PHRASE_LIST
    return SensitiveSignal.entries.filter { it in found }
}

internal fun sensitiveScreenFor(signals: List<SensitiveSignal>): Boolean = signals.sumOf { it.weight } >= SENSITIVE_SCREEN_THRESHOLD

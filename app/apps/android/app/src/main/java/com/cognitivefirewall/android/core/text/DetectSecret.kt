package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference detect-secret.ts: seed phrases, passwords / PINs / key
 * material after a keyword.
 */

/** One seed word, optionally numbered as wallets display them ("1. apple", "12) lima", "3 cherry"). */
private const val SEED_WORD = """(?:[0-9]{1,2}[.)]? ?)?[a-z]{3,8}"""

/** Seed/recovery phrases: the whole 12-24 word list after the keyword is one secret. */
private val SEED_PHRASE_RE = keywordRegex(
    listOf("seed phrase", "recovery phrase", "secret recovery phrase", "mnemonic", "seed words"), listOf("助记词", "助記詞"),
    """ ?(?:is|[:：=]|为|是)? ?((?:$SEED_WORD[ ,]{1,2}){11,23}$SEED_WORD)""",
)

/** A numbered 12-24 word list without any keyword is a wallet backup screen too. */
private val SEED_LIST_RE = JsRegex("""(?:[0-9]{1,2}[.)]? ?[a-z]{3,8}[ ,]{1,2}){11,23}[0-9]{1,2}[.)]? ?[a-z]{3,8}""", ignoreCase = true, start = startsWithOneOf(DIGITS))

internal val seedPhrase: Detector = FnDetector(RedactionKind.PASSWORD, "seed_phrase") { s ->
    scan(SEED_PHRASE_RE, s) { m ->
        val r = tailRange(m, m.group(1) ?: "")
        if (boundedRight(s.raw, r.end)) r else null
    }
}

internal val seedPhraseList: Detector = FnDetector(RedactionKind.PASSWORD, "seed_phrase_list") { s ->
    val text = s.raw
    scan(SEED_LIST_RE, s) { m ->
        if (m.index > 0 && isAsciiAlnumCode(text.codeAt(m.index - 1))) {
            null
        } else if (boundedRight(text, m.end)) {
            TextRange(m.index, m.end)
        } else {
            null
        }
    }
}

/**
 * Separator: strong (`:` `=` `为` `是`, also "is:"), weak (`is`, `-`, `->`, `=>`: letters-only values are
 * prose), or none (value must contain a digit: "密码123456", "PIN 0000"; Latin keywords need a space).
 * Reference value group `([!-~•●·]{1,256})` ends the pattern; it is measured in code (scanTailValue).
 */
private val PASSWORD_RE = keywordRegex(
    listOf(
        "password", "passwords", "passwd", "pwd", "pswd", "pw", "p/w", "pin", "passcode", "private key", "secret key", "seed phrase",
        "recovery phrase", "mnemonic", "api key", "api_key", "apikey", "access key", "access token", "auth token", "client secret", "bearer",
    ),
    listOf("支付密码", "登录密码", "交易密码", "取款密码", "密码", "口令", "私钥", "助记词", "密钥", "密碼", "私鑰", "密鑰", "金鑰", "授权码", "授權碼"),
    """(?: ?(?:码|碼|code|number|no\.?))?( ?(?:[:：=]|is(?![A-Za-z])(?: ?[:：=])?|->|=>|-|为|是|為)| ?) ?(?=[!-~•●·])""",
)

/** PASSWORD_MORE_RE class `[!-~•●·]`. */
private fun isPasswordChar(c: Char) = c in '!'..'~' || c == '•' || c == '●' || c == '·'

/** TS `/^[*•●·xX]+$/`. */
private fun isMaskOnly(s: String) = s.isNotEmpty() && s.all { it == '*' || it == '•' || it == '●' || it == '·' || it == 'x' || it == 'X' }

private val PASSWORD_STOPWORDS: Set<String> = setOf(
    "required", "incorrect", "invalid", "wrong", "expired", "expiring", "expire", "expires", "weak", "strong", "changed",
    "reset", "updated", "not", "too", "the", "a", "an", "your", "my", "case-sensitive", "missing", "empty", "needed",
    "being", "now", "set", "same", "different", "correct", "ok", "compromised", "protected", "secure", "safe", "hidden",
    "about", "going", "still", "also", "very", "due", "below", "above", "here", "there", "sent", "shown", "saved",
    "stored", "encrypted", "unknown", "none", "null", "n/a", "leaked", "stolen", "easy", "short", "long", "never",
)

private val MAX_STOPWORD_LENGTH = PASSWORD_STOPWORDS.maxOf { it.length }

private fun isStopword(value: String) = value.length <= MAX_STOPWORD_LENGTH && value.lowercase() in PASSWORD_STOPWORDS

internal val password: Detector = FnDetector(RedactionKind.PASSWORD, "password") { s ->
    val text = s.raw
    scanTailValue(PASSWORD_RE, s, MAX_VALUE_SCAN, ::isPasswordChar) { m, valueStart, valueEnd ->
        val sepRaw = m.group(1) ?: ""
        val sep = sepRaw.jsTrim().lowercase()
        // Decide on the bounded match first; extending a value that is then rejected would make
        // every retry O(n) again ("pw-pw-pw-…").
        val raw = text.substring(valueStart, valueEnd)
        val value = stripTrailingPunct(raw)
        if (value.isEmpty() || isToken(raw) || isMaskOnly(value) || isStopword(value)) return@scanTailValue null
        // TS `m[0].endsWith(' ' + raw)`: the whole match ends with the value, so only the character before it matters.
        val spaceBeforeValue = valueStart - 1 >= m.index && text[valueStart - 1] == ' '
        val lettersOnly = isAllAsciiLetters(value)
        if (sep.isEmpty()) {
            // No separator: only digit-bearing values, and a Latin keyword must not be glued to it.
            // TS `m[0].slice(0, m[0].length - raw.length - sepRaw.length)`.
            val keywordEnd = valueStart - sepRaw.length
            var cjkKeyword = false
            for (k in m.index until keywordEnd) if (text[k].code in 0x3400..0x9FFF) cjkKeyword = true
            if (value.none { it in '0'..'9' } || value.length < 4) return@scanTailValue null
            // "Pin 2026 goals": a bare year after an English keyword is not a PIN.
            if (!cjkKeyword && ((sepRaw != " " && !spaceBeforeValue) || isYear(value))) return@scanTailValue null
        } else if (sep == "is" && lettersOnly) {
            // English "is" is natural language ("password is expiring").
            return@scanTailValue null
        } else if (sep == "-" || sep == "->" || sep == "=>") {
            // Dashes are weak: need a space around them and no prose.
            if (lettersOnly || !(sepRaw.startsWith(" ") || spaceBeforeValue)) return@scanTailValue null
        }
        val start = valueStart
        // A letters-only value followed by more lowercase words is prose ("PIN: please call us").
        if (lettersOnly) {
            val next = text.jsSlice(start + raw.length, start + raw.length + 2)
            if (next.length == 2 && next[0] == ' ' && next[1] in 'a'..'z') return@scanTailValue null
        }
        val full = extendValue(text, start, raw, ::isPasswordChar)
        trimTrailingPunct(full.range, full.value)
    }
}

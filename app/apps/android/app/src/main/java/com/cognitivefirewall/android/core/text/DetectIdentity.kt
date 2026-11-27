package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference detect-identity.ts: China resident ID (18 with checksum,
 * legacy 15), keyword-anchored IDs, US SSN.
 */

private val CN_ID18_RE = JsRegex("""[1-9][0-9]{5}[ \-]?(?:18|19|20)[0-9]{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12][0-9]|3[01])[ \-]?[0-9]{3}[0-9Xx]""", start = startsWithOneOf("123456789"))
private val CN_ID15_RE = JsRegex("""[1-9][0-9]{5}[0-9]{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12][0-9]|3[01])[0-9]{3}""", start = startsWithOneOf("123456789"))

/**
 * After an ID keyword: a first group with a digit, then up to 4 more space/dash groups that start
 * with a digit (or a lone check letter X).
 */
private val ID_KEYWORD_RE = keywordRegex(
    listOf(
        "id number", "id no", "id no.", "id #", "identity card", "identity number", "passport number", "passport no", "passport no.", "passport",
        "national id", "tax id", "driver's license", "driver’s license", "drivers license", "driver license", "driving licence", "driving license",
    ),
    listOf(
        "身份证号码", "身份证号", "身份证", "证件号码", "证件号", "护照号码", "护照号", "身份證", "身份證號", "身分證", "身分證字號", "身分證號",
        "護照號碼", "居民身份证", "社会保障号码", "社保卡号", "驾驶证号", "驾照号", "驾驶证",
    ),
    """(?: ?(?:is|:|：|=|#|-|为|是|為|号码|号|號碼|號|字号|字號)){0,3} ?([A-Za-z0-9]{1,20}(?:[ \-](?:[0-9][A-Za-z0-9]{0,19}|[Xx](?![A-Za-z0-9]))){0,4})""",
)

private fun withoutSpaceOrDash(s: String) = s.filter { it != ' ' && it != '-' }

internal val cnResidentId: Detector = FnDetector(RedactionKind.ID_NUMBER, "cn_resident_id") { s ->
    scanLeftBounded(CN_ID18_RE, s) { m -> if (cnResidentIdValid(withoutSpaceOrDash(m.value))) bounded(m, s.raw) else null }
}

internal val cnLegacyId: Detector = FnDetector(RedactionKind.ID_NUMBER, "cn_resident_id_legacy") { s ->
    scanLeftBounded(CN_ID15_RE, s) { m -> if (cnLegacyIdPlausible(m.value)) bounded(m, s.raw) else null }
}

internal val keywordId: Detector = FnDetector(RedactionKind.ID_NUMBER, "keyword_id") { s ->
    scan(ID_KEYWORD_RE, s) { m ->
        val value = m.group(1) ?: ""
        val compact = withoutSpaceOrDash(value)
        val first = value.split(' ', '-')[0]
        if (compact.length < 6 || compact.length > 24 || digitsOf(value).length < 5 || first.none { it in '0'..'9' }) {
            null
        } else {
            val r = tailRange(m, value)
            if (boundedRight(s.raw, r.end)) r else null
        }
    }
}

private val SSN_RE = JsRegex("""([0-9]{3})([\- .])([0-9]{2})\2([0-9]{4})""", start = startsWithOneOf(DIGITS))
private val SSN_KEYWORD_RE = keywordRegex(
    listOf("ssn", "social security number", "social security no", "social security"), emptyList(),
    """(?: ?(?:is|:|=|#|number|no\.?)){0,3} ?([0-9]{9})""",
)

internal val ssn: Detector = FnDetector(RedactionKind.SSN, "ssn") { s ->
    val text = s.raw
    scanLeftBounded(SSN_RE, s) { m ->
        if (!ssnPlausible(m.group(1) ?: "", m.group(3) ?: "", m.group(4) ?: "")) return@scanLeftBounded null
        // Dotted "123.45.6789" is an SSN; a longer dotted chain ("1.123.45.6789") is a version or IP-like id.
        if (m.group(2) == "." && (text.codeAt(m.index - 1) == '.'.code || text.codeAt(m.end) == '.'.code)) return@scanLeftBounded null
        bounded(m, text)
    }
}

internal val ssnKeyword: Detector = FnDetector(RedactionKind.SSN, "ssn_keyword") { s ->
    scan(SSN_KEYWORD_RE, s) { m ->
        val value = m.group(1) ?: ""
        val r = tailRange(m, value)
        if (ssnPlausible(value.jsSlice(0, 3), value.jsSlice(3, 5), value.jsSlice(5)) && boundedRight(s.raw, r.end)) r else null
    }
}

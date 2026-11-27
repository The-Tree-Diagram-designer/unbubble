package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference detect-url.ts: URL credentials, secret parameters,
 * capability tokens in paths/fragments, IPv4.
 */

private val URL_USERINFO_RE = JsRegex("""([A-Za-z][A-Za-z0-9+.\-]{1,15}://)([^ \n/@:]+:[^ \n/@]+)@""", start = startsWithOneOf(ASCII_LETTERS))

internal val urlUserinfo: Detector = FnDetector(RedactionKind.URL_SECRET, "url_userinfo") { s ->
    // The regex needs "://" (exact prefilter).
    if (!s.raw.contains("://")) return@FnDetector emptyList()
    scan(URL_USERINFO_RE, s) { m ->
        val scheme = m.group(1) ?: ""
        val userinfo = m.group(2) ?: ""
        if (isToken(userinfo)) {
            null
        } else {
            val start = m.index + scheme.length
            TextRange(start, start + userinfo.length)
        }
    }
}

/** Parameter names are split into words (separators and camelCase), so `api-key`, `authToken`, `_token` match. */
private val SECRET_PARAM_WORDS = setOf(
    "token", "tokens", "secret", "key", "apikey", "sig", "signature", "password", "passwd", "pwd", "pass", "pw", "passcode",
    "otp", "code", "auth", "authorization", "session", "sessionid", "sid", "ticket", "jwt", "credential", "credentials",
    "verifier", "pin", "hash", "accesstoken", "authtoken", "idtoken", "refreshtoken", "sessiontoken", "accesskey",
    "secretkey", "privatekey", "clientsecret",
)

/** `country_code=US`, `promo_code=SAVE20`, `sort_key=price` are not secrets (and promo codes are scam signal). */
private val BENIGN_QUALIFIERS = setOf(
    "country", "lang", "language", "locale", "zip", "post", "postal", "area", "currency", "promo", "coupon", "discount",
    "referral", "ref", "invite", "error", "status", "response", "product", "color", "colour", "region", "iso", "campaign",
    "source", "qr", "bar", "item", "sku", "airport", "city", "state", "sort", "search", "map", "group", "order",
)

private fun paramWords(name: String): List<String> {
    // name.replace(/([a-z0-9])([A-Z])/g, '$1 $2'): non-overlapping, left to right.
    val spaced = StringBuilder(name.length + 8)
    var i = 0
    while (i < name.length) {
        val c = name[i]
        if ((c in 'a'..'z' || c in '0'..'9') && i + 1 < name.length && name[i + 1] in 'A'..'Z') {
            spaced.append(c).append(' ').append(name[i + 1])
            i += 2
        } else {
            spaced.append(c)
            i++
        }
    }
    val lower = spaced.toString().lowercase()
    val out = ArrayList<String>()
    val word = StringBuilder()
    for (c in lower) {
        if (c in 'a'..'z' || c in '0'..'9') {
            word.append(c)
        } else if (word.isNotEmpty()) {
            out += word.toString()
            word.setLength(0)
        }
    }
    if (word.isNotEmpty()) out += word.toString()
    return out
}

internal fun isSecretParamName(name: String): Boolean {
    val words = paramWords(name)
    val secret = words.filter { it in SECRET_PARAM_WORDS }
    if (secret.isEmpty()) return false
    return !(secret.all { it == "code" || it == "key" } && words.any { it in BENIGN_QUALIFIERS })
}

// Reference: `[?&#;]([A-Za-z_][A-Za-z0-9_.-]{0,48})=([^&# \n]{1,256})`; the value class is measured in code (scanTailValue).
private val URL_PARAM_RE = JsRegex("""[?&#;]([A-Za-z_][A-Za-z0-9_.\-]{0,48})=(?=[^&# \n])""", start = startsWithOneOf("?&#;"))

private fun isUrlParamValueChar(c: Char): Boolean = c != '&' && c != '#' && c != ' ' && c != '\n'

internal val urlSecretParam: Detector = FnDetector(RedactionKind.URL_SECRET, "url_secret_param") { s ->
    val text = s.raw
    // The regex needs "=" (exact prefilter).
    if (text.indexOf('=') < 0) return@FnDetector emptyList()
    scanTailValue(URL_PARAM_RE, s, MAX_VALUE_SCAN, ::isUrlParamValueChar) { m, valueStart, valueEnd ->
        if (!isSecretParamName(m.group(1) ?: "")) return@scanTailValue null
        val full = extendValue(text, valueStart, text.substring(valueStart, valueEnd), ::isUrlParamValueChar)
        if (stripTrailingPunct(full.value).isEmpty() || isToken(full.value)) null else trimTrailingPunct(full.range, full.value)
    }
}

private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

/** TS `UUID_RE`: 8-4-4-4-12 hex digits, nothing else. */
private fun isUuid(p: String): Boolean {
    if (p.length != 36) return false
    for (i in p.indices) {
        val dash = i == 8 || i == 13 || i == 18 || i == 23
        if (dash) {
            if (p[i] != '-') return false
        } else if (!isHex(p[i])) {
            return false
        }
    }
    return true
}

private fun isRandomPart(p: String): Boolean {
    if (p.length < 16 || !p.all { isAsciiAlnumCode(it.code) }) return false
    val digits = p.count { it in '0'..'9' }
    return digits >= 3 && p.length - digits >= 3 && letterDigitSwitches(p) >= 3
}

/**
 * Capability tokens: a UUID, or a 16+ char alphanumeric run mixing letters and digits (reset
 * links, magic links, share keys after `#`). Hyphenated slugs ("earn-5000-in-24-hours") are kept.
 */
internal fun isCapabilityToken(piece: String): Boolean {
    if (isUuid(piece)) return true
    return piece.split('-', '_', '.', '~').any(::isRandomPart)
}

private val URL_RE = JsRegex("""(?:[A-Za-z][A-Za-z0-9+.\-]{1,15}://|www\.)[^ \n<>"'`]+""", start = startsWithOneOf(ASCII_LETTERS))

/** URL_PIECE_RE class: ASCII-only pieces, so text glued after a URL does not hide a token. */
private fun isUrlPieceChar(c: Char) = isAsciiAlnumCode(c.code) || c == '_' || c == '.' || c == '~' || c == '-'

/** URL_TAIL_RE class `[A-Za-z0-9_-]`. */
private fun isUrlTailChar(c: Char) = isAsciiAlnumCode(c.code) || c == '_' || c == '-'

internal val urlToken: Detector = FnDetector(RedactionKind.URL_SECRET, "url_token") { s ->
    val text = s.raw
    // URL_RE needs "://" or "www." (exact prefilter).
    if (!text.contains("://") && !text.contains("www.")) return@FnDetector emptyList()
    val out = ArrayList<TextRange>()
    val matcher = URL_RE.matcher(s)
    var from = 0
    while (true) {
        val m = matcher.find(from) ?: break
        from = m.end
        val url = m.value
        val dd = url.indexOf("//")
        val hostStart = if (dd >= 0) dd + 2 else 0
        var pathStart = -1
        for (k in hostStart until url.length) {
            val c = url[k]
            if (c == '/' || c == '?' || c == '#') {
                pathStart = k
                break
            }
        }
        if (pathStart < 0) continue // host only: domains are scam signal, never redacted
        var last: TextRange? = null
        var p = pathStart
        while (p < url.length) {
            if (!isUrlPieceChar(url[p])) {
                p++
                continue
            }
            var q = p
            while (q < url.length && isUrlPieceChar(url[q])) q++
            val raw = url.substring(p, q)
            val piece = stripTrailingPunct(raw)
            val range = TextRange(m.index + p, m.index + p + piece.length)
            last = if (piece.length == raw.length) range else null
            if (!isToken(piece) && isCapabilityToken(piece)) {
                out += range
                last = null
            }
            p = q
        }
        // A URL wrapped onto the next OCR line: "…/reset/AbC123dEf" + " " + "456GhI789".
        val urlEnd = m.index + url.length
        if (last != null && last.end == urlEnd && text.codeAt(urlEnd) == 0x20) {
            val tStart = urlEnd + 1
            var tEnd = tStart
            while (tEnd < text.length && tEnd - tStart < 256 && isUrlTailChar(text[tEnd])) tEnd++
            if (tEnd > tStart) {
                val stop = tEnd
                if (boundedRight(text, stop) && isCapabilityToken(text.jsSlice(last.start, urlEnd) + text.substring(tStart, tEnd))) {
                    out += TextRange(last.start, stop)
                    from = stop
                }
            }
        }
    }
    out
}

private const val OCTET = "(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])"
private val IPV4_RE = JsRegex("$OCTET(?:\\.$OCTET){3}", start = startsWithOneOf(DIGITS))
private val VERSION_BEFORE_RE = JsRegex("""(?:^|[^A-Za-z])(?:v|ver|version|release|build)[ .:]*\z|版本号?[ :：]*\z""", ignoreCase = true)

internal val ipv4: Detector = FnDetector(RedactionKind.IP, "ipv4") { s ->
    val text = s.raw
    scanLeftBounded(IPV4_RE, s) { m ->
        val end = m.end
        when {
            !boundedLeft(text, m.index) || text.codeAt(m.index - 1) == '.'.code -> null
            !boundedRight(text, end) || (text.codeAt(end) == '.'.code && isAsciiAlnumCode(text.codeAt(end + 1))) -> null
            m.value.split('.').all { it.length == 1 } -> null // "1.2.3.4" reads as a version
            VERSION_BEFORE_RE.test(text.jsSlice(maxOf(0, m.index - 12), m.index)) -> null
            else -> TextRange(m.index, end)
        }
    }
}

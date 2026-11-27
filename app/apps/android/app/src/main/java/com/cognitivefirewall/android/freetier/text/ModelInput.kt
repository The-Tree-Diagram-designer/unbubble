package com.cognitivefirewall.android.freetier.text

import com.cognitivefirewall.android.core.text.RedactionKind
import com.cognitivefirewall.android.core.text.isLetterCp
import com.cognitivefirewall.android.core.text.isNumberCp
import com.cognitivefirewall.android.core.text.normalizeText
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * cf-model-input-1 on the phone: the text the student sees must be written the way its training text was written.
 *
 * TRAINING: every POOL05 / bulk text was minimised by the collector (its `minimizeText`: e-mail -> [redacted-email], link ->
 * [link:<host>] (or [redacted-url]), @handle / QQ / WeChat ->
 * [redacted-account], 18-digit id and SSN -> [redacted-id], IPv4 -> [redacted-ip], digit runs of >= 9 digits (not dates) ->
 * [redacted-number]); FT-05's export split it with sentences.mjs `sentencesOf` on that raw text; the norm-input-1 step
 * then normalised EACH SENTENCE (product normalizeText, no line breaks; `[images:N]` -> `[image]`), sentence count unchanged.
 *
 * PHONE: the reading flow gets text the host has already redacted with core/text redactSensitive (privacy first: its tokens
 * [PHONE], [OTP], [EMAIL] ... and its normalizeText with line breaks, i.e. NFKC BEFORE any sentence split). [prepare] turns that
 * into the training's writing, keeping a map back to the screen text:
 *  1. the collector's rules, in its order, on what the phone redaction left (links, handles, messengers, ids, IPs, numbers);
 *  2. the phone's own tokens -> the training placeholder of the same kind ([phoneTokenPlaceholder]; OTP / password / balance
 *     have no training counterpart and take the nearest one, see there);
 *  3. [restoreCjkTerminators]: NFKC turned the fullwidth ！ ？ into ASCII ! ?, and sentences.mjs only cuts after ASCII ! ? when
 *     whitespace and a capital follow, so Chinese posts would lose most of their sentence boundaries (measured on FT-05 dev +
 *     dev-supp, 1,839 units: zh units whose model sentences equal the training's 580 / 1,225 without this step, 1,119 / 1,225
 *     with it; zh sentences 74.7% -> 99.0%; en 598 -> 597 / 614). A 1:1 character swap, so offsets do not move.
 * Then the caller splits pieces / sentences on [MappedText.text] (Presplit / CompilationSplitter / Sentences: exact ports run
 * on the training's raw form) and feeds [normalizeSentence] of each sentence to the tokenizer. F4 pointers name a sentence
 * index; [MappedText.originalRange] maps that sentence's span back to the screen text (a reminder names its sentence).
 *
 * Not reproduced (documented gaps): forum user names the collector pseudonymised (用户N / userN) — the phone cannot know them;
 * the collector ran on raw text and NFKC came later, so fullwidth URLs / digits are matched here after NFKC; WHATWG URL host
 * parsing is approximated ([hostOf]: NFKC + lower case + Punycode instead of UTS 46); the "…" that NFKC writes as "..." can cut
 * an English sentence the raw text did not cut; media markers: the reading flow emits none yet (the host may insert [IMAGE] /
 * [VIDEO] for image / video nodes; the model learned F1 missing_media from them). Pure Kotlin; no text is kept or logged.
 */
object ModelInput {
    const val VERSION = "cf-model-input-1"
    /** Training's media placeholders (the host inserts them for image / video nodes when it can see them). */
    const val IMAGE = "[image]"
    const val VIDEO = "[video]"

    /** The training placeholders (privacy.ts minimizeText; norm-input-1.mjs header). */
    const val EMAIL = "[redacted-email]"
    const val URL = "[redacted-url]"
    const val ACCOUNT = "[redacted-account]"
    const val ID = "[redacted-id]"
    const val NUMBER = "[redacted-number]"
    const val IP = "[redacted-ip]"

    /** The phone redaction token of [kind] -> the training placeholder of the same kind. `when` is exhaustive: a new redaction
     *  kind will not compile until it is mapped. */
    fun phoneTokenPlaceholder(kind: RedactionKind): String = when (kind) {
        RedactionKind.EMAIL -> EMAIL
        RedactionKind.PHONE -> NUMBER // the collector's >= 9-digit rule caught phone numbers
        RedactionKind.CARD -> NUMBER // a card number is a long digit run
        RedactionKind.IBAN -> NUMBER // the collector would have caught its digit run
        RedactionKind.ID_NUMBER -> ID
        RedactionKind.SSN -> ID // privacy.ts: SSN -> [redacted-id]
        RedactionKind.ACCOUNT -> NUMBER // bank account digits after a keyword (cofacts scrub: keyword numbers -> number)
        RedactionKind.OTP -> NUMBER // no counterpart (the collector kept short codes as digits): nearest = a number
        RedactionKind.BALANCE -> NUMBER // no counterpart (the collector kept amounts): nearest = a number
        RedactionKind.PASSWORD -> ID // no counterpart: nearest = an identifier
        RedactionKind.CRYPTO_ADDRESS -> ACCOUNT // an address names an account
        RedactionKind.URL_SECRET -> URL // a secret left outside a link (a link itself becomes [link:<host>] first)
        RedactionKind.IP -> IP
    }

    /** cf-model-input-1 of one sentence (norm-input-1.mjs normalizeSentence): product normalizeText, `[images:N]` -> `[image]`. */
    fun normalizeSentence(s: String): String = IMAGES_N.matcher(normalizeText(s)).replaceAll(Matcher.quoteReplacement(IMAGE))

    /** The training's writing of [text] (steps 1-3 above) with a map back to [text]. */
    fun prepare(text: String): MappedText {
        val m = minimize(text)
        return m.build(restoreCjkTerminators(m.text))
    }

    /** Steps 1-2 only (the collector's rules, then the phone tokens); [prepare] adds the terminator swap. */
    internal fun minimizeOnly(text: String): MappedText = minimize(text).let { it.build(it.text) }

    private fun minimize(text: String): Mapper {
        val m = Mapper(text)
        m.regex(CRLF) { "\n" }
        m.regex(EMAIL_RE) { EMAIL }
        m.regex(URL_RE) { linkOf(it) }
        m.handles()
        m.regex(QQ_RE) { ACCOUNT }
        m.regex(WECHAT_RE) { ACCOUNT }
        m.regex(CN_ID_RE) { ID }
        m.regex(IPV4_RE) { IP }
        m.regex(SSN_RE) { ID }
        m.regex(LONG_NUMBER_RE) { v -> if (DATE.matcher(jsTrim(v)).matches() || v.count { it in '0'..'9' } < 9) null else NUMBER }
        for (k in RedactionKind.entries) m.literal(k.token, phoneTokenPlaceholder(k))
        return m
    }

    /**
     * Sentence split for the reading flow's buffer (ReadingSession's injected splitter): [restoreCjkTerminators] then the
     * student's exact sentences.mjs port; returns substrings of [text] (the swap is 1:1, so positions are the same).
     */
    fun splitSentences(text: String): List<String> {
        val restored = restoreCjkTerminators(text)
        val parts = Sentences.splitSentences(restored)
        val out = ArrayList<String>(parts.size)
        var from = 0
        for (p in parts) {
            val at = restored.indexOf(p, from)
            if (at < 0) { out.add(p); continue }
            out.add(text.substring(at, at + p.length)); from = at + p.length
        }
        return out
    }

    /**
     * ASCII ! / ? -> fullwidth ！ / ？ where the raw text most likely had the fullwidth form: the nearest non-terminator character
     * on the left is CJK, or the one on the right is CJK and the left one is not an ASCII letter ("abc?中文" stays). Runs of
     * terminators are skipped when looking for the neighbours. Same length as the input.
     */
    fun restoreCjkTerminators(text: String): String {
        if (text.indexOf('!') < 0 && text.indexOf('?') < 0) return text
        val c = text.toCharArray()
        fun isTerm(ch: Char) = ch == '!' || ch == '?' || ch == '！' || ch == '？'
        for (i in c.indices) {
            if (c[i] != '!' && c[i] != '?') continue
            var j = i - 1
            while (j >= 0 && isTerm(c[j])) j--
            var k = i + 1
            while (k < c.size && isTerm(c[k])) k++
            val prev = if (j >= 0) Character.codePointBefore(text, j + 1) else -1
            val next = if (k < c.size) Character.codePointAt(text, k) else -1
            val prevAsciiLetter = prev in 'A'.code..'Z'.code || prev in 'a'.code..'z'.code
            if (isCjk(prev) || (isCjk(next) && !prevAsciiLetter)) c[i] = if (c[i] == '!') '！' else '？'
        }
        return String(c)
    }

    private fun isCjk(cp: Int): Boolean {
        if (cp < 0) return false
        if (cp in 0x3000..0x303F || cp in 0xFF00..0xFFEF || cp == 0x201C || cp == 0x201D || cp == 0x2018 || cp == 0x2019) return true
        return when (Character.UnicodeScript.of(cp)) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
            else -> false
        }
    }

    // ------------------------------------------------------------------------------------------------ the collector's rules
    /** JS `\s` (WhiteSpace + LineTerminator), spelled out: java.util.regex's `\s` is ASCII only. */
    private const val JS_WS = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"
    private val CRLF: Pattern = Pattern.compile("\\r\\n?")
    private val EMAIL_RE: Pattern = Pattern.compile("[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}", Pattern.CASE_INSENSITIVE)
    private val URL_RE: Pattern = Pattern.compile("(?:https?://|www\\.)[^$JS_WS<>]+", Pattern.CASE_INSENSITIVE)
    private val QQ_RE: Pattern = Pattern.compile("(?:QQ|qq|扣扣|企鹅号)[$JS_WS]*(?:号码?|群)?[$JS_WS]*[:：]?[$JS_WS]*[0-9]{5,12}")
    private val WECHAT_RE: Pattern = Pattern.compile("(?:微信号?|威信|薇信|V信|vx|VX|wx|WX|WeChat|wechat)[$JS_WS]*[:：]?[$JS_WS]*[A-Za-z][-_A-Za-z0-9]{5,19}")
    private val CN_ID_RE: Pattern = Pattern.compile("(?<![0-9A-Za-z])[0-9]{17}[0-9Xx](?![0-9A-Za-z])")
    private val IPV4_RE: Pattern = Pattern.compile("(?<![0-9.])(?:(?:25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])\\.){3}(?:25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(?![0-9.])")
    private val SSN_RE: Pattern = Pattern.compile("(?<![0-9])[0-9]{3}-[0-9]{2}-[0-9]{4}(?![0-9])")
    private val LONG_NUMBER_RE: Pattern = Pattern.compile("(?<![0-9])(?:\\+?[0-9][0-9 ()-]{7,}[0-9])(?![0-9])")
    private val DATE: Pattern = Pattern.compile("[0-9]{4}[-/.][0-9]{1,2}[-/.][0-9]{1,2}(?:[ T][0-9]{1,2})?")
    private val IMAGES_N: Pattern = Pattern.compile("\\[images:[0-9]+]")
    private val WWW: Pattern = Pattern.compile("^www\\.", Pattern.CASE_INSENSITIVE)

    private fun jsTrim(s: String): String {
        var a = 0; var b = s.length
        while (a < b && isJsSpace(s[a])) a++
        while (b > a && isJsSpace(s[b - 1])) b--
        return s.substring(a, b)
    }

    private fun isJsSpace(c: Char): Boolean = when (c.code) {
        0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0xA0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF -> true
        else -> c.code in 0x2000..0x200A
    }

    /** privacy.ts: `[link:${new URL(www ? 'http://' + v : v).hostname.toLowerCase()}]`, '[redacted-url]' when the URL does not parse. */
    internal fun linkOf(value: String): String = hostOf(if (WWW.matcher(value).find()) "http://$value" else value)?.let { "[link:$it]" } ?: URL

    /**
     * WHATWG URL `hostname` of an http(s) URL, approximated: authority after "//" up to / ? # \ ; userinfo (up to the last @)
     * dropped; ":port" must be digits (else no URL); a domain goes through [domainToAscii] (NFKC + lower case + Punycode, an
     * approximation of WHATWG's UTS 46; java.net is off limits in shipped code) and must not contain a forbidden host code point;
     * a host whose last label is numeric must be a dotted-decimal IPv4; "[...]"
     * (IPv6) is kept as written. Lower-cased. null = the URL would not parse.
     */
    internal fun hostOf(url: String): String? {
        val schemeEnd = url.indexOf("://").takeIf { it > 0 } ?: return null
        val rest = url.substring(schemeEnd + 3).trimStart('/', '\\')
        var end = rest.length
        for ((i, ch) in rest.withIndex()) if (ch == '/' || ch == '?' || ch == '#' || ch == '\\') { end = i; break }
        var auth = rest.substring(0, end)
        auth = auth.substring(auth.lastIndexOf('@') + 1)
        if (auth.startsWith("[")) {
            val close = auth.indexOf(']'); if (close < 0) return null
            val tail = auth.substring(close + 1)
            if (tail.isNotEmpty() && !(tail.startsWith(":") && tail.substring(1).all { it in '0'..'9' })) return null
            return auth.substring(0, close + 1).lowercase()
        }
        val colon = auth.lastIndexOf(':')
        if (colon >= 0) {
            if (!auth.substring(colon + 1).all { it in '0'..'9' }) return null
            auth = auth.substring(0, colon)
        }
        if (auth.isEmpty()) return null
        val decoded = percentDecode(auth) ?: return null
        val ascii = domainToAscii(decoded) ?: return null
        if (ascii.isEmpty() || ascii.any { it.code <= 0x20 || it.code == 0x7F || it in FORBIDDEN_HOST }) return null
        val labels = ascii.split('.')
        val last = labels.lastOrNull { it.isNotEmpty() } ?: return null
        if (last.all { it in '0'..'9' } || (last.startsWith("0x", ignoreCase = true) && last.length > 2 && last.substring(2).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' })) {
            val parts = (if (labels.last().isEmpty()) labels.dropLast(1) else labels)
            if (parts.size != 4 || parts.any { p -> p.isEmpty() || !p.all { it in '0'..'9' } || p.length > 3 || p.toInt() > 255 }) return null
            return parts.joinToString(".") { it.toInt().toString() }
        }
        return ascii.lowercase()
    }

    private const val FORBIDDEN_HOST = "#%/:<>?@[\\]^|"

    /**
     * Domain to ASCII, approximating UTS 46 (WHATWG `domainToASCII`, non-transitional, no DNS length check): NFKC, the
     * ideographic full stops as dots, lower case, then every non-ASCII label -> "xn--" + Punycode (RFC 3492). null when a label
     * cannot be encoded.
     */
    internal fun domainToAscii(host: String): String? {
        val mapped = java.text.Normalizer.normalize(host, java.text.Normalizer.Form.NFKC).replace('\u3002', '.').replace('\uFF0E', '.').replace('\uFF61', '.').lowercase()
        val labels = mapped.split('.')
        val out = ArrayList<String>(labels.size)
        for (label in labels) out.add(if (label.all { it.code < 0x80 }) label else "xn--" + (punycode(label) ?: return null))
        return out.joinToString(".")
    }

    /** RFC 3492 Punycode encoding of one label (code points); null on overflow. */
    internal fun punycode(label: String): String? {
        val cps = label.codePoints().toArray()
        val out = StringBuilder()
        for (c in cps) if (c < 0x80) out.append(c.toChar())
        val b = out.length
        var h = b
        if (b > 0) out.append('-')
        var n = 128; var delta = 0L; var bias = 72
        fun digit(d: Int): Char = if (d < 26) ('a' + d) else ('0' + (d - 26))
        fun adapt(d0: Long, num: Int, first: Boolean): Int {
            var d = if (first) d0 / 700 else d0 / 2
            d += d / num
            var k = 0
            while (d > 455) { d /= 35; k += 36 }
            return (k + 36 * d / (d + 38)).toInt()
        }
        while (h < cps.size) {
            val m = cps.filter { it >= n }.minOrNull() ?: return null
            delta += (m - n).toLong() * (h + 1); n = m
            for (c in cps) {
                if (c < n) delta++
                if (c == n) {
                    var q = delta
                    var k = 36
                    while (true) {
                        val t = if (k <= bias) 1 else if (k >= bias + 26) 26 else k - bias
                        if (q < t) break
                        out.append(digit((t + (q - t) % (36 - t)).toInt()))
                        q = (q - t) / (36 - t)
                        k += 36
                    }
                    out.append(digit(q.toInt()))
                    bias = adapt(delta, h + 1, h == b)
                    delta = 0; h++
                }
            }
            delta++; n++
            if (delta > Int.MAX_VALUE) return null
        }
        return out.toString()
    }

    private fun percentDecode(s: String): String? {
        if (s.indexOf('%') < 0) return s
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        val raw = s.toByteArray(Charsets.UTF_8)
        while (i < raw.size) {
            val b = raw[i]
            if (b == '%'.code.toByte() && i + 2 < raw.size && hex(raw[i + 1]) >= 0 && hex(raw[i + 2]) >= 0) { bytes.write(hex(raw[i + 1]) * 16 + hex(raw[i + 2])); i += 3 } else { bytes.write(b.toInt()); i++ }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    private fun hex(b: Byte): Int = when (val c = b.toInt().toChar()) { in '0'..'9' -> c - '0'; in 'a'..'f' -> c - 'a' + 10; in 'A'..'F' -> c - 'A' + 10; else -> -1 }

    /** Sequential replacements with a per-character map back to the source text. */
    private class Mapper(val original: String) {
        var text: String = original
        /** For each char of [text]: the source range [from, to) it stands for. */
        private var from = IntArray(original.length) { it }
        private var to = IntArray(original.length) { it + 1 }

        fun regex(p: Pattern, repl: (String) -> String?) {
            val m = p.matcher(text)
            val edits = ArrayList<Triple<Int, Int, String>>()
            while (m.find()) { val r = repl(m.group()); if (r != null && r != m.group()) edits.add(Triple(m.start(), m.end(), r)) }
            apply(edits)
        }

        fun literal(token: String, repl: String) {
            var i = text.indexOf(token)
            if (i < 0) return
            val edits = ArrayList<Triple<Int, Int, String>>()
            while (i >= 0) { edits.add(Triple(i, i + token.length, repl)); i = text.indexOf(token, i + token.length) }
            apply(edits)
        }

        /** privacy.ts `/(?<![\p{L}\p{N}])@[\p{L}\p{N}_.-]+/gu` with the reference's Unicode tables (core/text isLetterCp / isNumberCp). */
        fun handles() {
            val s = text
            val edits = ArrayList<Triple<Int, Int, String>>()
            var i = 0
            while (i < s.length) {
                if (s[i] != '@') { i++; continue }
                val prevOk = i == 0 || Character.codePointBefore(s, i).let { !isLetterCp(it) && !isNumberCp(it) }
                var j = i + 1
                while (j < s.length) {
                    val cp = s.codePointAt(j)
                    if (isLetterCp(cp) || isNumberCp(cp) || cp == '_'.code || cp == '.'.code || cp == '-'.code) j += Character.charCount(cp) else break
                }
                if (prevOk && j > i + 1) { edits.add(Triple(i, j, ACCOUNT)); i = j } else i++
            }
            apply(edits)
        }

        private fun apply(edits: List<Triple<Int, Int, String>>) {
            if (edits.isEmpty()) return
            val sb = StringBuilder(text.length)
            val nf = IntArray(text.length + edits.sumOf { it.third.length }); val nt = IntArray(nf.size)
            var n = 0; var last = 0
            for ((a, b, r) in edits) {
                for (k in last until a) { sb.append(text[k]); nf[n] = from[k]; nt[n] = to[k]; n++ }
                val f = from[a]; val t = to[b - 1]
                for (ch in r) { sb.append(ch); nf[n] = f; nt[n] = t; n++ }
                last = b
            }
            for (k in last until text.length) { sb.append(text[k]); nf[n] = from[k]; nt[n] = to[k]; n++ }
            text = sb.toString(); from = nf.copyOf(n); to = nt.copyOf(n)
        }

        fun build(final: String): MappedText { require(final.length == text.length); return MappedText(original, final, from, to) }
    }
}

/**
 * [text] = the model-input writing of [original] ([ModelInput.prepare]). [originalRange] maps a span of [text] back to
 * [original]; a placeholder maps to the whole source span it replaced. [toString] never prints text.
 */
class MappedText internal constructor(val original: String, val text: String, private val from: IntArray, private val to: IntArray) {
    /** [start, end) of [text] -> [start, end) of [original]; null for an empty or out-of-range span. */
    fun originalRange(start: Int, end: Int): IntRange? {
        if (start < 0 || end > text.length || start >= end) return null
        return from[start] until to[end - 1]
    }

    /** True when nothing was rewritten (the restore step may still have swapped ! ? into ！ ？). */
    val unchanged: Boolean get() = text.length == original.length && from.indices.all { from[it] == it && to[it] == it + 1 }

    override fun toString(): String = "MappedText(chars=${original.length} -> ${text.length})"
}

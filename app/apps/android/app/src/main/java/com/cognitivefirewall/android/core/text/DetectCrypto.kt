package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference detect-crypto.ts: crypto addresses (format heuristics
 * only; no base58check/bech32 checksum).
 */

private const val BASE58 = "1-9A-HJ-NP-Za-km-z"
private val ETH_RE = JsRegex("""0[xX][0-9a-fA-F]{1,40}""", start = startsWithOneOf("0"))
private val BECH32_RE = JsRegex("""(?:bc1|tb1|BC1|TB1)[02-9ac-hj-np-zAC-HJ-NP-Z]{1,87}""", start = startsWithOneOf("btBT"))
private val BASE58_BTC_RE = JsRegex("[13][$BASE58]{25,34}", start = startsWithOneOf("13"))
private val TRON_RE = JsRegex("T[$BASE58]{33}", start = startsWithOneOf("T"))

/** Any other base58 run (Solana 32-44, XRP r…, LTC L/M…, DOGE D…): random-looking, 26-44 chars. */
private val BASE58_ANY_RE = JsRegex("[$BASE58]{8,44}")

private fun isHexChar(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

private fun isBech32Char(c: Char) =
    c == '0' || c in '2'..'9' || c == 'a' || c == 'c' || c in 'd'..'h' || c in 'j'..'n' || c in 'p'..'z' ||
        c == 'A' || c == 'C' || c in 'D'..'H' || c in 'J'..'N' || c in 'P'..'Z'

private fun isBase58Char(c: Char) =
    c in '1'..'9' || c in 'A'..'H' || c in 'J'..'N' || c in 'P'..'Z' || c in 'a'..'k' || c in 'm'..'z'

private fun looksRandom(s: String): Boolean =
    s.any { it in '0'..'9' } && s.jsSlice(1).any { it in 'A'..'Z' } && s.any { it in 'a'..'z' }

/** Sticky tail regex `[class]{1,max}` at [at]: length of the run (0 = no match). */
private inline fun tailRun(text: String, at: Int, max: Int, cls: (Char) -> Boolean): Int {
    var n = 0
    while (at + n < text.length && n < max && cls(text[at + n])) n++
    return n
}

/**
 * Addresses are long, so OCR often wraps them: the view then shows "<part> <part>". When the
 * first part alone is shorter than [minAlone], the next space-separated run is joined and the
 * whole is validated; a complete address followed by a word is never joined.
 */
private inline fun addressRange(
    text: String,
    m: JsMatch,
    minAlone: Int,
    tailMax: Int,
    tailClass: (Char) -> Boolean,
    ok: (String) -> Boolean,
): TextRange? {
    if (!boundedLeft(text, m.index)) return null
    val v = m.value
    val end = m.end
    if (v.length >= minAlone) return if (ok(v) && boundedRight(text, end)) TextRange(m.index, end) else null
    if (text.codeAt(end) != 0x20) return null
    val n = tailRun(text, end + 1, tailMax, tailClass)
    if (n == 0) return null
    val stop = end + 1 + n
    return if (ok(v + text.substring(end + 1, stop)) && boundedRight(text, stop)) TextRange(m.index, stop) else null
}

private fun ethOk(s: String) = s.length == 42 && s[0] == '0' && (s[1] == 'x' || s[1] == 'X') && (2 until 42).all { isHexChar(s[it]) }

// BIP-173: one case only.
private fun bech32Ok(s: String) = s.length in 28..90 && (s == s.lowercase() || s == s.uppercase())

private fun base58Ok(s: String) = s.length in 26..44 && looksRandom(s)

internal val eth: Detector = FnDetector(RedactionKind.CRYPTO_ADDRESS, "eth_address") { s ->
    scanLeftBounded(ETH_RE, s) { m -> addressRange(s.raw, m, 42, 40, ::isHexChar, ::ethOk) }
}

internal val bech32: Detector = FnDetector(RedactionKind.CRYPTO_ADDRESS, "btc_bech32") { s ->
    scanLeftBounded(BECH32_RE, s) { m -> addressRange(s.raw, m, 28, 90, ::isBech32Char, ::bech32Ok) }
}

private fun wholeRandom(text: String, m: JsMatch): TextRange? =
    if (looksRandom(m.value) && boundedLeft(text, m.index) && boundedRight(text, m.end)) TextRange(m.index, m.end) else null

internal val base58Btc: Detector = FnDetector(RedactionKind.CRYPTO_ADDRESS, "btc_base58") { s -> scanLeftBounded(BASE58_BTC_RE, s) { m -> wholeRandom(s.raw, m) } }

internal val tron: Detector = FnDetector(RedactionKind.CRYPTO_ADDRESS, "tron_address") { s -> scanLeftBounded(TRON_RE, s) { m -> wholeRandom(s.raw, m) } }

/** Also catches BTC/TRON addresses wrapped across lines (the specific detectors need them whole). */
internal val base58Any: Detector = FnDetector(RedactionKind.CRYPTO_ADDRESS, "base58_address") { s ->
    scanLeftBounded(BASE58_ANY_RE, s) { m -> addressRange(s.raw, m, 26, 44, ::isBase58Char, ::base58Ok) }
}

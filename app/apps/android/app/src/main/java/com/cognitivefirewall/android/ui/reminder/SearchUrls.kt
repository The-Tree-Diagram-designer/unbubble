package com.cognitivefirewall.android.ui.reminder

/*
 * "Look it up" search addresses (the engine the user picked once; the normal results page, AI overviews included, never a
 * light variant such as Google's udm=14). Percent-encoding is done here (UTF-8, RFC 3986 unreserved
 * characters kept, a space as %20) so no network API is imported anywhere (ManifestPolicyTest). Pure.
 */
object SearchUrls {
    fun url(engine: SearchEngine, terms: String): String {
        val q = encode(terms.trim())
        return when (engine) {
            SearchEngine.GOOGLE -> "https://www.google.com/search?q=$q"
            SearchEngine.BING -> "https://www.bing.com/search?q=$q"
            SearchEngine.BAIDU -> "https://www.baidu.com/s?wd=$q"
            SearchEngine.DUCKDUCKGO -> "https://duckduckgo.com/?q=$q"
        }
    }

    private const val HEX = "0123456789ABCDEF"

    fun encode(s: String): String = buildString {
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (c < 0x80 && (ch.isLetterOrDigit() || ch in "-._~")) {
                append(ch)
            } else {
                append('%').append(HEX[c shr 4]).append(HEX[c and 0xF])
            }
        }
    }
}

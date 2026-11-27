package com.cognitivefirewall.android.platform.subtitle

/** Local PP-OCR configurations. The product uses [V6_TINY]; the others exist for the debug subtitle arm only. No ML Kit
 * engines (no Google Play services). */
enum class Engine(val wire: String, val model: String, val recognitionOnly: Boolean = false) {
    V6_TINY("v6-tiny", "PP-OCRv6_tiny"),
    V6_SMALL("v6-small", "PP-OCRv6_small"),
    V5_MOBILE("v5-mobile", "PP-OCRv5_mobile"),
    V6_TINY_REC("v6-tiny-rec", "PP-OCRv6_tiny", true),
    V6_SMALL_REC("v6-small-rec", "PP-OCRv6_small", true),
    V5_MOBILE_REC("v5-mobile-rec", "PP-OCRv5_mobile", true),
    ;

    companion object {
        fun of(wire: String?): Engine? = entries.firstOrNull { it.wire == wire }
    }
}

package com.cognitivefirewall.android.ui.reminder

/*
 * The reminder settings (device only). Defaults: pop up every nudge (level 4 and up), to-check items never one by one (only
 * the to-check list and the daily digest; the user may switch each kind on), the daily digest notification OFF until the user
 * turns it on (asked during first-run setup), no search engine until the user picks one on the first "Look it up", ephemeral
 * search off.
 */

/** When nudges pop up (ST2–ST4). */
enum class DeliveryMode {
    /** ST2, default: every nudge pops up (level 4 and up). */
    ALL,

    /** ST3: only personal-safety nudges (level 5) pop up; the others get no notification, only the record and digest (ST3b). */
    LEVEL5_ONLY,

    /** ST4: nothing pops up; nudges go to the daily digest and the record. */
    QUIET,
}

/** The engine the user picked once (normal results page with AI overviews). */
enum class SearchEngine { GOOGLE, BING, BAIDU, DUCKDUCKGO }

/** The engines offered for [offerBaidu] (true only in the Chinese UI, resource look_up_offers_baidu), in display order. */
fun offeredEngines(offerBaidu: Boolean): List<SearchEngine> =
    if (offerBaidu) SearchEngine.entries else SearchEngine.entries.filter { it != SearchEngine.BAIDU }

/** The stored engine when this UI offers it; null otherwise (Baidu picked in the Chinese UI, now English: ask again). */
fun usableEngine(stored: SearchEngine?, offerBaidu: Boolean): SearchEngine? = stored?.takeIf { it in offeredEngines(offerBaidu) }

data class ReminderSettings(
    val deliveryMode: DeliveryMode = DeliveryMode.ALL,
    /** Per-item notifications for "you could look this up" items (default off: list + digest only). */
    val lookUpPerItem: Boolean = false,
    /** Per-item notifications for check-before-you-pay items (default off). */
    val payCheckPerItem: Boolean = false,
    /** ST9: the daily digest notification (at most one a day, none on days with nothing). OFF by default; first-run setup asks. */
    val digestNotification: Boolean = false,
    /** Null until the user picks one on the first "Look it up". */
    val searchEngine: SearchEngine? = null,
    /** Ephemeral Custom Tab, default off; shown only where the browser supports it. */
    val ephemeralSearch: Boolean = false,
)

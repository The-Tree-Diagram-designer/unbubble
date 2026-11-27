package com.cognitivefirewall.android.app

import android.content.Context
import com.cognitivefirewall.android.BuildConfig
import java.io.File

/** App-private file (debug builds only) holding a clock offset in ms for the excerpt TTL check. */
const val DEBUG_EXCERPT_CLOCK_FILE: String = "debug_excerpt_clock_offset_ms"

/** The offset is bounded: 0 to 30 days ahead (never back, so a test can never keep an excerpt longer). */
private const val MAX_FORWARD_MS: Long = 30L * 24 * 60 * 60 * 1000

/**
 * The clock of the encrypted 24-hour excerpt store (data.HistoryExcerptStore). Release builds: always the wall clock.
 * Debug builds only (BuildConfig.DEBUG): a test offset read from the app-private file [DEBUG_EXCERPT_CLOCK_FILE], which
 * only `adb shell run-as` (debuggable build) can write; no component is exported for it. It lets a test show
 * that an excerpt is gone after the TTL without a 24-hour wait. The offset only moves this clock FORWARD (excerpts look
 * older and are deleted sooner, never later); it changes nothing else.
 */
fun excerptClock(context: Context): () -> Long {
    if (!BuildConfig.DEBUG) return System::currentTimeMillis
    val file = File(context.applicationContext.filesDir, DEBUG_EXCERPT_CLOCK_FILE)
    return { System.currentTimeMillis() + debugOffsetMs(file) }
}

private fun debugOffsetMs(file: File): Long = try {
    if (file.isFile) file.readText().trim().toLong().coerceIn(0L, MAX_FORWARD_MS) else 0L
} catch (_: java.io.IOException) {
    0L
} catch (_: NumberFormatException) {
    0L
} catch (_: SecurityException) {
    0L
}

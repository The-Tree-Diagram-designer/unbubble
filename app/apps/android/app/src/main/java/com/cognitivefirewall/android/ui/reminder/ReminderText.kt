package com.cognitivefirewall.android.ui.reminder

import androidx.annotation.StringRes
import com.cognitivefirewall.android.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * Wording keys → string resources (strings_reminder.xml in res/values and res/values-zh-rCN).
 */
object ReminderText {
    @StringRes
    fun consequence(key: ConsequenceKey): Int = when (key) {
        ConsequenceKey.C1 -> R.string.consequence_c1
        ConsequenceKey.C2 -> R.string.consequence_c2
        ConsequenceKey.C3 -> R.string.consequence_c3
        ConsequenceKey.C4 -> R.string.consequence_c4
        ConsequenceKey.C5 -> R.string.consequence_c5
        ConsequenceKey.C6 -> R.string.consequence_c6
        ConsequenceKey.C7 -> R.string.consequence_c7
        ConsequenceKey.C8 -> R.string.consequence_c8
        ConsequenceKey.C9 -> R.string.consequence_c9
        ConsequenceKey.C10 -> R.string.consequence_c10
        ConsequenceKey.C11 -> R.string.consequence_c11
        ConsequenceKey.C12 -> R.string.consequence_c12
        ConsequenceKey.C13 -> R.string.consequence_c13
    }

    /** The short form for notification bodies and list rows (N1 / N2 / N3a). */
    @StringRes
    fun shortConsequence(key: ConsequenceKey): Int = when (key) {
        ConsequenceKey.C1 -> R.string.consequence_short_c1
        ConsequenceKey.C2 -> R.string.consequence_short_c2
        ConsequenceKey.C3 -> R.string.consequence_short_c3
        ConsequenceKey.C4 -> R.string.consequence_short_c4
        ConsequenceKey.C5 -> R.string.consequence_short_c5
        ConsequenceKey.C6 -> R.string.consequence_short_c6
        ConsequenceKey.C7 -> R.string.consequence_short_c7
        ConsequenceKey.C8 -> R.string.consequence_short_c8
        ConsequenceKey.C9 -> R.string.consequence_short_c9
        ConsequenceKey.C10 -> R.string.consequence_short_c10
        ConsequenceKey.C11 -> R.string.consequence_short_c11
        ConsequenceKey.C12 -> R.string.consequence_short_c12
        ConsequenceKey.C13 -> R.string.consequence_short_c13
    }

    /**
     * The fact line (R*-C): one plain line saying what the post lacks. No question, no statement form, no advice.
     * Each R row, variants included, has its own line.
     */
    @StringRes
    fun fact(key: ReasonKey): Int = when (key) {
        ReasonKey.R1 -> R.string.fact_r1
        ReasonKey.R1H -> R.string.fact_r1h
        ReasonKey.R1A -> R.string.fact_r1a
        ReasonKey.R2 -> R.string.fact_r2
        ReasonKey.R2P -> R.string.fact_r2p
        ReasonKey.R3 -> R.string.fact_r3
        ReasonKey.R3H -> R.string.fact_r3h
        ReasonKey.R4 -> R.string.fact_r4
        ReasonKey.R5 -> R.string.fact_r5
        ReasonKey.R6 -> R.string.fact_r6
        ReasonKey.R7 -> R.string.fact_r7
        ReasonKey.R8 -> R.string.fact_r8
        ReasonKey.R9 -> R.string.fact_r9
        ReasonKey.R10 -> R.string.fact_r10
        ReasonKey.R11 -> R.string.fact_r11
        ReasonKey.R12 -> R.string.fact_r12
        ReasonKey.R13 -> R.string.fact_r13
        ReasonKey.R14 -> R.string.fact_r14
    }

    /**
     * The fact line for the manual card's case B (the item could not be pinned to one sentence, so the line
     * says "this claim" (这个论断), never "this sentence"). Rows that don't name the sentence reuse [fact].
     */
    @StringRes
    fun factClaim(key: ReasonKey): Int = when (key) {
        ReasonKey.R1 -> R.string.fact_claim_r1
        ReasonKey.R1H -> R.string.fact_claim_r1h
        ReasonKey.R2 -> R.string.fact_claim_r2
        ReasonKey.R2P -> R.string.fact_claim_r2p
        ReasonKey.R3 -> R.string.fact_claim_r3
        ReasonKey.R3H -> R.string.fact_claim_r3h
        ReasonKey.R4 -> R.string.fact_claim_r4
        ReasonKey.R7 -> R.string.fact_claim_r7
        else -> fact(key)
    }

    /** The detail page's time line (D2a): "今天 21:05" / "Today, 9:05 PM" on the same day, else "11月19日 21:05". */
    fun time(atMs: Long, nowMs: Long, zone: ZoneId, locale: Locale, todayFormat: String, datePattern: String, clockPattern: String): String {
        val at = Instant.ofEpochMilli(atMs).atZone(zone)
        return if (at.toLocalDate() == Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()) {
            String.format(locale, todayFormat, DateTimeFormatter.ofPattern(clockPattern, locale).format(at))
        } else {
            DateTimeFormatter.ofPattern(datePattern, locale).format(at)
        }
    }
}

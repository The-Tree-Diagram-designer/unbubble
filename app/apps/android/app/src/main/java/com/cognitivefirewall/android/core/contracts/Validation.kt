package com.cognitivefirewall.android.core.contracts

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Validation helpers equivalent to the zod schemas/refinements of the TypeScript contracts.
 *
 * Like zod, validation happens at trust boundaries (decode, before network send, before
 * persistence); the pure reducers do no runtime validation. A validation failure must never
 * silently upgrade permissions: callers drop the item (fail closed).
 *
 * Issue messages are fixed strings and paths; they never contain field values, so they are safe
 * to count in telemetry (no screen text can leak through an error message).
 */
data class ContractIssue(val path: String, val message: String)

/** Thrown by [requireValid] / [ContractJson] validated decoders. Carries no field values. */
class ContractViolationException(val issues: List<ContractIssue>) :
    IllegalArgumentException("contract violation: " + issues.joinToString { "${it.path}: ${it.message}" })

/** Throws [ContractViolationException] when [issues] is non-empty. */
fun requireValid(issues: List<ContractIssue>) {
    if (issues.isNotEmpty()) throw ContractViolationException(issues)
}

/** Small builder so validators read like the zod schema they mirror. */
class IssueCollector(private val prefix: String = "") {
    private val issues = mutableListOf<ContractIssue>()

    fun add(path: String, message: String) {
        issues += ContractIssue(join(path), message)
    }

    fun check(ok: Boolean, path: String, message: String) {
        if (!ok) add(path, message)
    }

    /** z.string().min(min).max(max) — lengths in UTF-16 code units, exactly like JS `.length`. */
    fun stringLength(value: String?, path: String, min: Int = 0, max: Int = Int.MAX_VALUE) {
        if (value == null) return
        if (value.length < min) add(path, "too short (min $min)")
        if (value.length > max) add(path, "too long (max $max)")
    }

    /** z.number().int().min(min).max(max) on an integral Kotlin value. */
    fun intRange(value: Long?, path: String, min: Long = Long.MIN_VALUE, max: Long = Long.MAX_VALUE) {
        if (value == null) return
        if (value < min || value > max) add(path, "out of range [$min, $max]")
    }

    /** z.number().min(min).max(max): NaN and infinities fail, like zod 4. */
    fun numberRange(value: Double?, path: String, min: Double = -Double.MAX_VALUE, max: Double = Double.MAX_VALUE) {
        if (value == null) return
        if (!value.isFinite() || value < min || value > max) add(path, "out of range [$min, $max]")
    }

    fun isoDateTime(value: String?, path: String) {
        if (value == null) return
        if (!IsoTime.isDateTimeWithOffset(value)) add(path, "not an ISO-8601 date-time with offset")
    }

    fun matches(value: String?, regex: Regex, path: String, message: String) {
        if (value == null) return
        if (!regex.matches(value)) add(path, message)
    }

    fun nested(path: String, child: List<ContractIssue>) {
        for (issue in child) {
            val combined = when {
                path.isEmpty() -> issue.path
                issue.path.isEmpty() -> path
                else -> "$path.${issue.path}"
            }
            issues += ContractIssue(join(combined), issue.message)
        }
    }

    fun result(): List<ContractIssue> = issues.toList()

    private fun join(path: String): String = if (prefix.isEmpty()) path else if (path.isEmpty()) prefix else "$prefix.$path"
}

/** Regexes copied from the zod schemas. Kotlin `Regex.matches` is a whole-input match (no `$`-before-newline quirk). */
object ContractPatterns {
    /** LanguageTagSchema. */
    val LANGUAGE_TAG = Regex("[a-z]{2,3}(-[A-Za-z0-9]{2,8})*")

    /** ContentEnvelope.contentId. */
    val CONTENT_ID = Regex("[A-Za-z0-9_-]{16,128}")

    /** InstallIdSchema. */
    val INSTALL_ID = Regex("[A-Za-z0-9_-]{16,64}")

    /** ClientRequestIdSchema. */
    val CLIENT_REQUEST_ID = Regex("[A-Za-z0-9_-]{8,64}")
}

/**
 * ISO-8601 helpers.
 *
 * - [isDateTimeWithOffset] is exactly zod 4.6 `z.string().datetime({ offset: true })` (regex copied
 *   from zod/v4/core/regexes.js): seconds required, any number of fraction digits, `Z` or `±HH:mm`.
 * - [parseMillis] emulates JS `Date.parse` for the ISO forms our code produces and consumes:
 *   `YYYY-MM-DD` (UTC) and `YYYY-MM-DDTHH:mm[:ss[.fff…]](Z|±HH:mm)`, fraction truncated to ms. It is a
 *   strict SUBSET of `Date.parse`: anything else (RFC-2822 strings, local times without offset,
 *   expanded years, out-of-range days such as Feb 30 which V8 rolls over) returns null. Every caller
 *   treats null as "unparsable", which fails closed (block / never expire / invalid_timestamp).
 */
object IsoTime {
    private const val DATE_SOURCE =
        "(?:(?:\\d\\d[2468][048]|\\d\\d[13579][26]|\\d\\d0[48]|[02468][048]00|[13579][26]00)-02-29|" +
            "\\d{4}-(?:(?:0[13578]|1[02])-(?:0[1-9]|[12]\\d|3[01])|(?:0[469]|11)-(?:0[1-9]|[12]\\d|30)|(?:02)-(?:0[1-9]|1\\d|2[0-8])))"
    private val ZOD_DATETIME_OFFSET =
        Regex("${DATE_SOURCE}T(?:(?:[01]\\d|2[0-3]):[0-5]\\d:[0-5]\\d(?:\\.\\d+)?(?:Z|([+-](?:[01]\\d|2[0-3]):[0-5]\\d)))")

    private val PARSE =
        Regex("(\\d{4})-(\\d{2})-(\\d{2})(?:T(\\d{2}):(\\d{2})(?::(\\d{2})(?:\\.(\\d+))?)?(Z|([+-])(\\d{2}):(\\d{2})))?")

    private val ISO_MILLIS: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    fun isDateTimeWithOffset(value: String): Boolean = ZOD_DATETIME_OFFSET.matches(value)

    fun parseMillis(value: String): Long? {
        val m = PARSE.matchEntire(value) ?: return null
        val g = m.groupValues
        return try {
            val date = LocalDate.of(g[1].toInt(), g[2].toInt(), g[3].toInt())
            if (g[4].isEmpty()) return date.atStartOfDay().toEpochSecond(ZoneOffset.UTC) * 1000L
            val hour = g[4].toInt()
            val minute = g[5].toInt()
            val second = if (g[6].isEmpty()) 0 else g[6].toInt()
            if (hour > 23 || minute > 59 || second > 59) return null
            val millis = if (g[7].isEmpty()) 0 else g[7].padEnd(3, '0').substring(0, 3).toInt()
            val offsetMinutes = if (g[8] == "Z") {
                0
            } else {
                val oh = g[10].toInt()
                val om = g[11].toInt()
                if (oh > 23 || om > 59) return null
                (oh * 60 + om) * (if (g[9] == "-") -1 else 1)
            }
            val local = LocalDateTime.of(date.year, date.monthValue, date.dayOfMonth, hour, minute, second)
            local.toEpochSecond(ZoneOffset.UTC) * 1000L + millis - offsetMinutes * 60_000L
        } catch (_: RuntimeException) {
            null
        }
    }

    /** JS `new Date(ms).toISOString()` for years 0000–9999. */
    fun formatMillis(epochMillis: Long): String = ISO_MILLIS.format(Instant.ofEpochMilli(epochMillis))
}

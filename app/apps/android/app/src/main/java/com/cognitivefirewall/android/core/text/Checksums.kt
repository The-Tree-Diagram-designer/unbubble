package com.cognitivefirewall.android.core.text

/*
 * Port of the TypeScript reference checksums.ts. Checksum validators that keep numeric
 * redaction precise: a 16-digit order number survives, a Luhn-valid card does not. All operate on
 * ASCII digit strings without separators.
 */

private fun allAsciiDigits(s: String): Boolean = s.all { it in '0'..'9' }

/** Luhn (mod 10) check used by payment cards (>= 2 ASCII digits). */
fun luhnValid(digits: String): Boolean {
    if (digits.length < 2 || !allAsciiDigits(digits)) return false
    var sum = 0
    var double = false
    for (i in digits.length - 1 downTo 0) {
        var d = digits[i].code - 48
        if (double) {
            d *= 2
            if (d > 9) d -= 9
        }
        sum += d
        double = !double
    }
    return sum % 10 == 0
}

private fun isUpperOrDigit(c: Char) = c in 'A'..'Z' || c in '0'..'9'

/** ISO 13616 IBAN: 2 letters, 2 check digits, 11..30 alphanumerics; mod-97 of the rearranged number is 1. */
fun ibanValid(compact: String): Boolean {
    val s = compact.uppercase()
    if (s.length !in 15..34) return false
    if (s[0] !in 'A'..'Z' || s[1] !in 'A'..'Z' || s[2] !in '0'..'9' || s[3] !in '0'..'9') return false
    for (i in 4 until s.length) if (!isUpperOrDigit(s[i])) return false
    val rearranged = s.substring(4) + s.substring(0, 4)
    var rem = 0
    for (ch in rearranged) {
        val code = ch.code
        val value = if (code <= 57) code - 48 else code - 55
        rem = if (value >= 10) (rem * 100 + value) % 97 else (rem * 10 + value) % 97
    }
    return rem == 1
}

private val CN_ID_WEIGHTS = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
private const val CN_ID_CHECK = "10X98765432"

private fun validDate(year: Int, month: Int, day: Int): Boolean {
    if (month < 1 || month > 12 || day < 1) return false
    val leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
    val days = intArrayOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)[month - 1]
    return day <= days
}

/** GB 11643-1999 18-character resident ID: area, YYYYMMDD birth date, sequence, ISO 7064 MOD 11-2 check. */
fun cnResidentIdValid(id: String): Boolean {
    val s = id.uppercase()
    if (s.length != 18 || s[0] !in '1'..'9' || !allAsciiDigits(s.substring(0, 17)) || (s[17] !in '0'..'9' && s[17] != 'X')) return false
    if (!validDate(s.substring(6, 10).toInt(), s.substring(10, 12).toInt(), s.substring(12, 14).toInt())) return false
    var sum = 0
    for (i in 0 until 17) sum += (s[i].code - 48) * CN_ID_WEIGHTS[i]
    return CN_ID_CHECK[sum % 11] == s[17]
}

/** Legacy 15-digit resident ID (pre-1999): no check digit, so only the YYMMDD birth date is validated. */
fun cnLegacyIdPlausible(id: String): Boolean {
    if (id.length != 15 || id[0] !in '1'..'9' || !allAsciiDigits(id)) return false
    return validDate(1900 + id.substring(6, 8).toInt(), id.substring(8, 10).toInt(), id.substring(10, 12).toInt())
}

/** US SSN/ITIN structure: area not 000/666, group not 00, serial not 0000 (9xx kept: ITINs are sensitive too). */
fun ssnPlausible(area: String, group: String, serial: String): Boolean =
    area != "000" && area != "666" && group != "00" && serial != "0000"

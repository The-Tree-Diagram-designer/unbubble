package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The generated `\p{L}` / `\p{N}` tables (UnicodeLetterNumber.kt, from the reference's Node runtime) that replace
 * java.lang.Character in the text port: their shape, a few pinned code points newer than the JDK's and older devices'
 * Unicode tables (expected values from the TypeScript reference, Node 24.19 / Unicode 17.0), and agreement with this
 * JVM's java.lang.Character for every code point both know.
 */
class UnicodeLetterNumberTest {
    private fun isJvmLetter(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER, Character.OTHER_LETTER -> true
        else -> false
    }

    private fun isJvmNumber(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
        else -> false
    }

    @Test
    fun tablesHaveTheReferenceShape() {
        assertEquals("17.0", LETTER_NUMBER_UNICODE_VERSION)
        // Code point totals of JS /\p{L}/u and /\p{N}/u on the reference runtime (a hand edit of the table changes them).
        var letters = 0
        for (k in 0 until UNICODE_LETTERS.size) letters += UNICODE_LETTERS.end(k) - UNICODE_LETTERS.start(k) + 1
        var numbers = 0
        for (k in 0 until UNICODE_NUMBERS.size) numbers += UNICODE_NUMBERS.end(k) - UNICODE_NUMBERS.start(k) + 1
        assertEquals(145672, letters)
        assertEquals(1924, numbers)
        assertEquals(684, UNICODE_LETTERS.size)
        assertEquals(146, UNICODE_NUMBERS.size)
        for (cp in 0xD800..0xDFFF) assertFalse(isLetterOrNumber(cp))
    }

    @Test
    fun pinsCodePointsNewerThanThePlatformTables() {
        // Letters in the reference (CJK U+9FFD-9FFF: Unicode 14; ext B tail: 14; ext C tail: 15; ext I: 15.1; ext H: 15.0;
        // ext J: 17.0; Ol Onal U+1E5D0: 16.0); java.lang.Character on Java 17 (Unicode 13) calls them unassigned.
        for (cp in listOf(0x9FFD, 0x9FFF, 0x2A6DE, 0x2B739, 0x2EBF0, 0x2EE5D, 0x31350, 0x323AF, 0x323B0, 0x1E5D0)) {
            assertTrue("U+%X is a letter".format(cp), isLetterCp(cp))
            assertFalse("U+%X is not a number".format(cp), isNumberCp(cp))
        }
        // Numbers (Garay U+10D40, Kirat Rai U+16D70, Ol Onal U+1E5F1 digits: Unicode 16.0).
        for (cp in listOf(0x10D40, 0x16D70, 0x1E5F1)) {
            assertTrue("U+%X is a number".format(cp), isNumberCp(cp))
            assertFalse("U+%X is not a letter".format(cp), isLetterCp(cp))
        }
        // Neither: unassigned after ext J, an emoji newer than Java 17, ASCII punctuation.
        for (cp in listOf(0x3347F, 0x33480, 0x1FAE8, 0x21, 0x5F)) assertFalse("U+%X".format(cp), isLetterOrNumber(cp))
        fun s(cp: Int) = String(Character.toChars(cp))
        assertTrue(hasLetter(s(0x31350)))
        assertFalse(hasLetter(s(0x10D40)))
        assertTrue(hasNumber(s(0x10D40)))
        assertTrue(hasLetterOrNumber(s(0x9FFD)))
    }

    /** Where this JVM assigns a code point, the reference agrees (no General_Category change between the versions matters). */
    @Test
    fun agreesWithThisJvmWhereverItAssignsTheCodePoint() {
        val differences = ArrayList<String>()
        var known = 0
        for (cp in 0..0x10FFFF) {
            if (cp in 0xD800..0xDFFF || Character.getType(cp) == Character.UNASSIGNED.toInt()) continue
            known++
            if (isLetterCp(cp) != isJvmLetter(cp) || isNumberCp(cp) != isJvmNumber(cp)) differences += "U+%04X".format(cp)
        }
        assertTrue(known > 200_000)
        assertEquals("code points classified differently from java.lang.Character", emptyList<String>(), differences)
    }
}

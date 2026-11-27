package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/text/checksums.test.ts. */
class ChecksumsTest {
    @Test
    fun luhnAcceptsPublishedTestCardNumbers() {
        for (n in listOf("4111111111111111", "5555555555554444", "378282246310005", "6011111111111117", "3566002020360505", "6200000000000005", "6222000000000009", "6222000000000000004")) {
            assertTrue(n, luhnValid(n))
        }
    }

    @Test
    fun luhnRejectsSingleDigitChangesAndNonDigits() {
        assertFalse(luhnValid("4111111111111112"))
        assertFalse(luhnValid("4111 1111 1111 1111"))
        assertFalse(luhnValid(""))
        assertFalse(luhnValid("０"))
    }

    @Test
    fun ibanAcceptsStandardSamplesInAnyCase() {
        assertTrue(ibanValid("GB82WEST12345698765432"))
        assertTrue(ibanValid("DE89370400440532013000"))
        assertTrue(ibanValid("FR1420041010050500013M02606"))
        assertTrue(ibanValid("gb82west12345698765432"))
    }

    @Test
    fun ibanRejectsBadCheckDigitsAndMalformedStrings() {
        assertFalse(ibanValid("GB82WEST12345698765433"))
        assertFalse(ibanValid("GB82 WEST 1234"))
        assertFalse(ibanValid("1282WEST12345698765432"))
    }

    @Test
    fun chinaResidentIdValidatesCheckCharacterAndBirthDate() {
        assertTrue(cnResidentIdValid("11010519491231002X"))
        assertTrue(cnResidentIdValid("11010519491231002x"))
        assertTrue(cnResidentIdValid("440524188001010014"))
        assertFalse(cnResidentIdValid("110105194912310021"))
        assertFalse(cnResidentIdValid("110105194902300021")) // Feb 30
        assertFalse(cnResidentIdValid("01010519491231002X"))
    }

    @Test
    fun legacyIdChecksTheBirthDateOnly() {
        assertTrue(cnLegacyIdPlausible("110105491231002"))
        assertFalse(cnLegacyIdPlausible("110105491331002"))
        assertFalse(cnLegacyIdPlausible("11010549123100"))
    }

    @Test
    fun ssnRejectsImpossibleStructuresAndKeepsItinLike9xx() {
        assertTrue(ssnPlausible("123", "45", "6789"))
        assertTrue(ssnPlausible("987", "65", "4321"))
        assertFalse(ssnPlausible("000", "45", "6789"))
        assertFalse(ssnPlausible("666", "45", "6789"))
        assertFalse(ssnPlausible("123", "00", "6789"))
        assertFalse(ssnPlausible("123", "45", "0000"))
    }
}

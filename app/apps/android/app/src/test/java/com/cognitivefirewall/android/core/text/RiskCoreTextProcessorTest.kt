package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real TextProcessor behind the existing seam; every failure path fails closed. */
class RiskCoreTextProcessorTest {
    private val p: TextProcessor = RiskCoreTextProcessor

    @Test
    fun redactsAndReportsVocabularyNamesOnly() {
        assertTrue(p.ported)
        val r = p.redact("Mail jane@example.com, code 482913") as RedactionOutcome.Redacted
        assertEquals("Mail [EMAIL], code [OTP]", r.text)
        assertEquals(2, r.count)
        assertEquals(listOf("email", "otp"), r.kinds)
        assertFalse(r.sensitiveScreenLikely)
        assertEquals(listOf("otp"), r.sensitiveSignals)
        assertFalse(r.toString().contains("Mail"))
        // IBAN + OTP reach the threshold: the caller must skip the upload.
        val screen = p.redact("IBAN DE89370400440532013000 and code 482913") as RedactionOutcome.Redacted
        assertEquals("IBAN [IBAN] and code [OTP]", screen.text)
        assertTrue(screen.sensitiveScreenLikely)
        assertEquals(listOf("iban", "otp"), screen.sensitiveSignals)
    }

    @Test
    fun flagsSensitiveScreens() {
        val r = p.redact("Checking ****1234\nAvailable balance $2,500.00\nRecent transactions") as RedactionOutcome.Redacted
        assertTrue(r.sensitiveScreenLikely)
    }

    @Test
    fun guardsSplitsAndIdentifies() {
        assertTrue(p.containsLikelySecret("my code is 482913"))
        assertFalse(p.containsLikelySecret("[OTP] [PHONE] latency_ms=420"))
        assertEquals(listOf("Send the [OTP] to [PHONE] now.", "They will refund you today."), p.splitClaims("Send the [OTP] to [PHONE] now. They will refund you today.", "en"))
        assertEquals(listOf("好。今天的天气非常好,适合出门散步。"), p.splitClaims("好。今天的天气非常好，适合出门散步。", null))
        assertEquals("yGYH_UmFrGyp1kIRsAq1GZ-QKqR0j2yO", p.contentIdFor("Send 0.5 BTC now to double your money in 24 hours.", "fake-install-salt-0001"))
        assertNull(p.contentIdFor("x", "short-salt"))
    }

    @Test
    fun redactedOutcomeNeverPrintsText() {
        assertFalse(RedactionOutcome.Redacted("secret text", 0, emptyList(), false).toString().contains("secret"))
        assertFalse(redactSensitive("secret 482913").toString().contains("secret"))
    }

}

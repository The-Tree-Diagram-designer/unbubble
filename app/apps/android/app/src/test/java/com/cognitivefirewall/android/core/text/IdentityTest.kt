package com.cognitivefirewall.android.core.text

import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.ConsentProof
import com.cognitivefirewall.android.core.contracts.ConsentProofKind
import com.cognitivefirewall.android.core.contracts.ContentCoverage
import com.cognitivefirewall.android.core.contracts.ContentEnvelope
import com.cognitivefirewall.android.core.contracts.ContentSource
import com.cognitivefirewall.android.core.contracts.ContractIssue
import com.cognitivefirewall.android.core.contracts.ExtractionMeta
import com.cognitivefirewall.android.core.contracts.ExtractionMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/text/identity.test.ts (known answers are the cross-platform contract). */
class IdentityTest {
    private val salt = "fake-install-salt-0001"
    private val claim = "Send 0.5 BTC now to double your money in 24 hours."

    @Test
    fun contentIdMatchesTheCrossPlatformKnownAnswers() {
        assertEquals("yGYH_UmFrGyp1kIRsAq1GZ-QKqR0j2yO", contentIdFor(claim, salt))
        assertEquals("yumX08E-vmUElNaMcM9bdVWs1Al6bAsP", contentIdFor("转账5000元，马上返现10000元！", salt))
    }

    @Test
    fun contentIdIsStableAcrossTrivialVariationsAndDiffersAcrossSaltsAndTexts() {
        assertEquals(contentIdFor(claim, salt), contentIdFor("send 0.5 btc now, to double your money in 24 hours", salt))
        assertNotEquals(contentIdFor(claim, salt), contentIdFor(claim, "another-fake-salt-0002"))
        assertNotEquals(contentIdFor("Send 0.5 BTC now", salt), contentIdFor("Send 0.6 BTC now", salt))
    }

    @Test
    fun contentIdIsA32CharBase64UrlStringAcceptedByTheEnvelopeAndContainsNoText() {
        val id = contentIdFor(claim, salt)
        assertEquals(CONTENT_ID_LENGTH, id.length)
        assertTrue(Regex("^[A-Za-z0-9_-]{32}$").matches(id))
        assertFalse(id.lowercase().contains("btc"))
        val envelope = ContentEnvelope(
            source = ContentSource.MANUAL_PASTE,
            contentId = id,
            text = "Send 0.5 BTC now",
            contentCoverage = ContentCoverage.USER_SUPPLIED,
            observedAt = "2026-10-15T10:00:00.000Z",
            extraction = ExtractionMeta(extractedAt = "2026-10-15T10:00:00.100Z", method = ExtractionMethod.PASTE, qualitySignal = 1.0),
            consentProof = ConsentProof(kind = ConsentProofKind.MANUAL_SHARE, policyVersion = CONSENT_POLICY_VERSION),
            redactionCount = 0,
        )
        assertEquals(emptyList<ContractIssue>(), envelope.validate())
    }

    @Test
    fun refusesShortSalts() {
        assertThrows(IllegalArgumentException::class.java) { contentIdFor(claim, "short") }
        assertThrows(IllegalArgumentException::class.java) { dedupeKey(claim, salt = "short") }
    }

    @Test
    fun lonelySurrogatesHashLikeNode() {
        // Node encodes a lone surrogate as U+FFFD (EF BF BD); String.toByteArray would write '?'.
        // (Ids of "a\uD800b" and "a\uFFFDb" still differ: U+FFFD is \p{So}, so normalizeForKey turns it into a space.)
        assertTrue(utf8("a\uD800b").contentEquals("a\uFFFDb".toByteArray(Charsets.UTF_8)))
        assertTrue(utf8("\uDC00\uD800").contentEquals("\uFFFD\uFFFD".toByteArray(Charsets.UTF_8)))
        assertTrue(utf8("\uD800").contentEquals(byteArrayOf(0xEF.toByte(), 0xBF.toByte(), 0xBD.toByte())))
        assertTrue(utf8("😂").contentEquals("😂".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun dedupeKeyMatchesTheCrossPlatformKnownAnswers() {
        assertEquals("E0UPnTSBySa_r11ixLsid-qN9U8z0oTs", dedupeKey(claim))
        assertEquals("uIY3aobYlH5Bzv3NliB55AgH6XTCGbi2", dedupeKey(claim, appId = "com.example.social", captureSessionId = "sess-1"))
        assertEquals("RqcAI7xb3tHyIwVaBJzFQIQ4bWMj9hZF", dedupeKey(claim, appId = "com.example.social", captureSessionId = "sess-1", salt = salt))
    }

    @Test
    fun dedupeKeySeparatesAppAndSessionScopes() {
        val base = dedupeKey(claim)
        assertNotEquals(base, dedupeKey(claim, appId = "com.example.a"))
        assertNotEquals(dedupeKey(claim, captureSessionId = "sess-1"), dedupeKey(claim, captureSessionId = "sess-2"))
        assertNotEquals(dedupeKey("", appId = "ab"), dedupeKey("b", appId = "a"))
        assertEquals(dedupeKey("x", appId = "ab"), dedupeKey("x", appId = "a\u001Fb"))
    }

    @Test
    fun dedupeKeyIgnoresCasePunctuationAndSpacing() {
        assertEquals(dedupeKey("send money now"), dedupeKey("SEND money now!!"))
    }

    private fun key(n: Int) = dedupeKey("claim $n")

    @Test
    fun cacheReportsDuplicatesWithinTheTtlAndForgetsThemAfter() {
        var now = 0L
        val cache = TtlDedupeCache(10, 1000) { now }
        assertFalse(cache.checkAndAdd(key(1)))
        now = 999
        assertTrue(cache.checkAndAdd(key(1)))
        now = 1000
        assertFalse(cache.has(key(1)))
        assertFalse(cache.checkAndAdd(key(1)))
    }

    @Test
    fun aHitDoesNotExtendTheTtlAReAddDoes() {
        var now = 0L
        val cache = TtlDedupeCache(10, 1000) { now }
        cache.add(key(1))
        now = 900
        assertTrue(cache.has(key(1)))
        now = 1001
        assertFalse(cache.has(key(1)))
        cache.add(key(2))
        now = 1900
        cache.add(key(2))
        now = 2500
        assertTrue(cache.has(key(2)))
    }

    @Test
    fun evictsExpiredEntriesFirstThenTheLeastRecentlyUsed() {
        var now = 0L
        val cache = TtlDedupeCache(3, 1000) { now }
        cache.add(key(1))
        cache.add(key(2))
        cache.add(key(3))
        assertTrue(cache.has(key(1)))
        cache.add(key(4))
        assertFalse(cache.has(key(2)))
        assertTrue(cache.has(key(1)))
        assertEquals(3, cache.size)
        now = 500
        cache.add(key(5))
        assertFalse(cache.has(key(3)))
        now = 1200
        cache.add(key(6))
        assertEquals(2, cache.size)
        assertEquals(0, cache.prune())
    }

    @Test
    fun storesOnlyDigestShapedKeys() {
        val cache = TtlDedupeCache(3, 1000) { 0 }
        assertThrows(IllegalArgumentException::class.java) { cache.add("Send 0.5 BTC now to double your money") }
        assertThrows(IllegalArgumentException::class.java) { cache.add("short") }
    }

    @Test
    fun clearAndDeleteDropEntries() {
        val cache = TtlDedupeCache(3, 1000) { 0 }
        cache.add(key(1))
        cache.add(key(2))
        assertTrue(cache.delete(key(1)))
        assertEquals(1, cache.size)
        cache.clear()
        assertEquals(0, cache.size)
    }

    @Test
    fun validatesConstructorArguments() {
        assertThrows(IllegalArgumentException::class.java) { TtlDedupeCache(0, 1000) { 0 } }
        assertThrows(IllegalArgumentException::class.java) { TtlDedupeCache(10, 0) { 0 } }
    }
}

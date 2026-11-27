package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/text/captions.test.ts. */
class CaptionsTest {
    private class Setup(silenceGapMs: Long = DEFAULT_CAPTION_SILENCE_GAP_MS, maxClaimChars: Int = DEFAULT_CAPTION_MAX_CLAIM_CHARS) {
        var now = 0L
        val asm = CaptionAssembler(clock = { now }, silenceGapMs = silenceGapMs, maxClaimChars = maxClaimChars)
        val emitted = ArrayList<AssembledCaptionClaim>()

        fun at(t: Long, text: String, quality: Double? = null): List<AssembledCaptionClaim> {
            now = t
            val out = asm.push(CaptionFragment(text, t, quality))
            emitted += out
            return out
        }

        fun advance(t: Long): List<AssembledCaptionClaim> {
            now = t
            val out = asm.tick()
            emitted += out
            return out
        }

        fun texts() = emitted.map { it.text }
    }

    @Test
    fun classifiesEachRelation() {
        assertEquals(CaptionMergeKind.DUPLICATE, mergeCaptionText("Send money", "Send money").kind)
        assertEquals(CaptionMerge("Send money", CaptionMergeKind.EXTEND), mergeCaptionText("Send", "Send money"))
        assertEquals(CaptionMerge("Send money now", CaptionMergeKind.CONTAINED), mergeCaptionText("Send money now", "Send money"))
        assertEquals(CaptionMerge("Send money now to", CaptionMergeKind.JITTER), mergeCaptionText("Send rnoney now", "Send money now to"))
        assertEquals(CaptionMerge("I think we can", CaptionMergeKind.JITTER), mergeCaptionText("I think we sh", "I think we can"))
        assertEquals(
            CaptionMerge("Transfer the money to our new wallet", CaptionMergeKind.REWRITE),
            mergeCaptionText("Transfer the money to my account", "Transfer the money to our new wallet"),
        )
        assertEquals(CaptionMerge("we need to send the money today please", CaptionMergeKind.OVERLAP), mergeCaptionText("we need to send the money", "the money today please"))
        assertEquals(
            CaptionMerge("If you invest 1000 dollars today you will get 10000 back", CaptionMergeKind.APPEND),
            mergeCaptionText("If you invest 1000 dollars today", "you will get 10000 back"),
        )
    }

    @Test
    fun joinsChineseFragmentsWithoutASpace() {
        assertEquals("今天投资一万元下周就能赚十万", mergeCaptionText("今天投资一万元", "下周就能赚十万").text)
    }

    @Test
    fun requiresWholeWordOverlapsForLatinText() {
        assertEquals(0, overlapLength("we will pay them", "theme park tickets"))
        assertEquals(8, overlapLength("send it to the bank", "the bank account"))
        assertEquals(4, overlapLength("马上转账到安全账户", "安全账户里"))
    }

    @Test
    fun distanceHelpers() {
        assertEquals(3, editDistance("kitten", "sitting"))
        assertEquals(0, editDistance("same", "same"))
        assertEquals(3, editDistance("abcdef", "uvwxyz", 2))
        assertEquals(PrefixDistance(0, 10), prefixEditDistance("Send money", "Send money now"))
        assertEquals(2, prefixEditDistance("Send rnoney", "Send money now").distance)
        assertEquals(0, jitterLimit(3, 0.2))
        assertEquals(2, jitterLimit(10, 0.2))
    }

    @Test
    fun mergesRollingCaptionsAndFinalizesOnSentencePunctuation() {
        val s = Setup()
        s.at(0, "Send")
        s.at(300, "Send money")
        s.at(600, "Send money to this account")
        val out = s.at(900, "Send money to this account now.")
        assertEquals(listOf(AssembledCaptionClaim("Send money to this account now.", 0, 900, 4, 1.0, CaptionFinalizeReason.PUNCTUATION)), out)
        assertEquals("subtitle_fragment", out[0].coverage)
    }

    @Test
    fun neverReEmitsAFinalizedClaimWhenTheRollingLineIsReDisplayed() {
        val s = Setup()
        s.at(0, "Act now.")
        s.at(200, "Act now.")
        s.at(400, "Act now. Your account")
        s.at(600, "Act now. Your account is locked.")
        s.at(800, "Your account is locked.")
        s.at(1000, "Act now.")
        assertEquals(listOf("Act now.", "Your account is locked."), s.texts())
    }

    @Test
    fun doesNotStripANewSentenceThatMerelyStartsLikeTheLastClaim() {
        val s = Setup()
        s.at(0, "Act now.")
        s.at(500, "Act now or lose everything.")
        assertEquals(listOf("Act now.", "Act now or lose everything."), s.texts())
    }

    @Test
    fun suppressesAnExactRepeatEvenAfterOtherClaims() {
        val s = Setup()
        s.at(0, "Click the link below.")
        s.at(500, "It is free.")
        s.at(1000, "Click the link below.")
        assertEquals(listOf("Click the link below.", "It is free."), s.texts())
    }

    @Test
    fun treatsSmallOcrDifferencesAsTheSameLineAndPrefersTheBetterReading() {
        val s = Setup()
        s.at(0, "Your accourt is locked", 0.6)
        s.at(400, "Your account is locked", 0.95)
        s.at(800, "Your account is lockcd", 0.5)
        s.at(1200, "Your account is locked", 0.9)
        val out = s.asm.flush()
        assertEquals(1, out.size)
        assertEquals("Your account is locked", out[0].text)
        assertEquals(4, out[0].fragmentCount)
        assertTrue(out[0].qualitySignal < 0.9)
        assertTrue(out[0].qualitySignal > 0)
    }

    @Test
    fun dropsAJitteredReReadOfAnAlreadyFinalizedLine() {
        val s = Setup()
        s.at(0, "Send money now.")
        s.at(300, "Send rnoney now")
        s.at(600, "Send rnoney now. It is urgent.")
        assertEquals(listOf("Send money now.", "It is urgent."), s.texts())
    }

    @Test
    fun finalizesAfterASilenceGap() {
        val s = Setup(silenceGapMs = 2000)
        s.at(0, "It is urgent and secret")
        assertEquals(emptyList<AssembledCaptionClaim>(), s.advance(1500))
        val out = s.advance(2100)
        assertEquals(1, out.size)
        assertEquals("It is urgent and secret", out[0].text)
        assertEquals(CaptionFinalizeReason.SILENCE_GAP, out[0].finalizedBy)
        assertEquals(0.9, out[0].qualitySignal, 0.0)
        s.at(3000, "first line without end")
        val next = s.at(6000, "a new unrelated line")
        assertEquals(listOf("first line without end"), next.map { it.text })
        assertTrue(s.asm.hasPending)
    }

    @Test
    fun appendsConsecutiveSubtitleLinesWithinTheGap() {
        val s = Setup()
        s.at(0, "If you invest 1000 dollars today")
        s.at(1500, "If you invest 1000 dollars today")
        s.at(2500, "you will get 10000 back next week.")
        assertEquals(listOf("If you invest 1000 dollars today you will get 10000 back next week."), s.texts())
        assertEquals(0L, s.emitted[0].startedAt)
        assertEquals(2500L, s.emitted[0].endedAt)
    }

    @Test
    fun mergesChineseSubtitles() {
        val s = Setup()
        s.at(0, "今天投资一万元")
        s.at(500, "今天投资一万元")
        s.at(1000, "下周就能赚十万")
        s.at(1500, "下周就能赚十万！")
        s.at(2000, "下周就能赚十万！")
        s.at(2500, "机会难得？")
        assertEquals(listOf("今天投资一万元下周就能赚十万!", "机会难得?"), s.texts())
    }

    @Test
    fun handlesATwoLineCaptionBoxThatScrolls() {
        val s = Setup()
        s.at(0, "we need you to send the money")
        s.at(800, "send the money today before noon.")
        assertEquals(listOf("we need you to send the money today before noon."), s.texts())
    }

    @Test
    fun waitsOnATrailingDecimalPoint() {
        val s = Setup()
        assertEquals(emptyList<AssembledCaptionClaim>(), s.at(0, "They paid me 1."))
        assertEquals(listOf("They paid me 1.5 million."), s.at(300, "They paid me 1.5 million.").map { it.text })
    }

    @Test
    fun keepsTheRemainderAfterASentenceEndAsTheNextPendingLine() {
        val s = Setup()
        assertEquals(listOf("Act now."), s.at(0, "Act now. Your account").map { it.text })
        s.at(300, "Act now. Your account is locked")
        val out = s.asm.flush()
        assertEquals(listOf(Triple("Your account is locked", 0L, CaptionFinalizeReason.FLUSH)), out.map { Triple(it.text, it.startedAt, it.finalizedBy) })
    }

    @Test
    fun cutsAtMaxLengthOnAWordBoundary() {
        val s = Setup(maxClaimChars = 40)
        s.at(0, "one two three four five six seven eight nine ten eleven twelve")
        assertEquals(1, s.emitted.size)
        assertEquals(CaptionFinalizeReason.MAX_LENGTH, s.emitted[0].finalizedBy)
        assertTrue(s.emitted[0].text.length <= 40)
        assertFalse(s.emitted[0].text.endsWith(" "))
        val rest = s.asm.flush()
        assertEquals("one two three four five six seven eight nine ten eleven twelve", "${s.emitted[0].text} ${rest[0].text}")
    }

    @Test
    fun normalizesFragmentsAndIgnoresContentFreeOnes() {
        val s = Setup()
        assertEquals(emptyList<AssembledCaptionClaim>(), s.at(0, "   "))
        assertFalse(s.asm.hasPending)
        s.at(100, "Ｓｅｎｄ\u3000ｍｏｎｅｙ！")
        assertEquals(listOf("Send money!"), s.texts())
        s.at(200, "...")
        assertEquals(emptyList<AssembledCaptionClaim>(), s.asm.flush())
    }

    @Test
    fun resetDiscardsBufferedTextAndMemoryWithoutEmitting() {
        val s = Setup()
        s.at(0, "Click the link below.")
        s.at(100, "secret pending text")
        s.asm.reset()
        assertFalse(s.asm.hasPending)
        assertEquals(emptyList<AssembledCaptionClaim>(), s.asm.flush())
        assertEquals(listOf("Click the link below."), s.at(200, "Click the link below.").map { it.text })
    }

    @Test
    fun usesTheInjectedClockAndClampsTimeForward() {
        var now = 1000L
        val asm = CaptionAssembler(clock = { now })
        asm.push("Hello there")
        now = 1500
        val out = asm.push(CaptionFragment("Hello there friend.", at = 900))
        assertEquals(1000L, out[0].startedAt)
        assertEquals(1000L, out[0].endedAt)
    }

    @Test
    fun rejectsInvalidOptions() {
        assertThrows(IllegalArgumentException::class.java) { CaptionAssembler(clock = { 0 }, silenceGapMs = 0) }
        assertThrows(IllegalArgumentException::class.java) { CaptionAssembler(clock = { 0 }, jitterRatio = 1.0) }
        assertThrows(IllegalArgumentException::class.java) { CaptionAssembler(clock = { 0 }, maxClaimChars = 19) }
    }

    @Test
    fun neverPrintsTextInDiagnostics() {
        val claim = AssembledCaptionClaim("secret 482913", 0, 1, 1, 1.0, CaptionFinalizeReason.FLUSH)
        assertFalse(claim.toString().contains("482913"))
        assertFalse(CaptionFragment("secret 482913").toString().contains("482913"))
    }
}

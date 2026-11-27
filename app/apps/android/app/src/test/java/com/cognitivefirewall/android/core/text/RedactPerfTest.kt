package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Port of packages/risk-core/src/text/redact-perf.test.ts (README rule 12): a 50k-char OCR screen
 * must redact in < 200 ms per call. Each input repeats a fragment that drives one regex (or the
 * scan retry loop) into its worst case. JVM-specific additions cover java.util.regex's recursion
 * per group iteration (deep repetitions must neither overflow the stack nor go quadratic), astral
 * characters, and the other entry points (claims, keys, chrome) on the same inputs.
 */
class RedactPerfTest {
    private val n = 50_000

    private fun fill(unit: String, prefix: String = "", suffix: String = ""): String {
        val body = (prefix + unit.repeat((n + unit.length - 1) / unit.length)).substring(0, n - suffix.length)
        return body + suffix
    }

    private val adversarial: Map<String, String> = linkedMapOf(
        "digits" to fill("1"),
        "spacedDigits" to fill("1 "),
        "dashedDigits" to fill("1-"),
        "dottedDigits" to fill("1."),
        "slashedDigits" to fill("1/"),
        "cardGroups" to fill("4111 - "),
        "newlineDigits" to fill("\n1"),
        "atRuns" to fill("a@"),
        "atSpaced" to fill("a @ "),
        "atBracket" to fill("a[at]"),
        "longLocalPart" to fill("a", "", "@x"),
        "longDomain" to fill("a.", "x@"),
        "plusOnes" to fill("+1"),
        "plusGroups" to fill("+1 2 "),
        "extensions" to fill("5555550123x"),
        "passwordValue" to fill("x", "password: "),
        "passwordKeywords" to fill("password "),
        "pinKeywords" to fill("pin 1 "),
        "dashSeparators" to fill("pw-"),
        "arrowSeparators" to fill("pwd->"),
        "gluedTokens" to fill("password:[PASSWORD]"),
        "accountKeywords" to fill("account ", "", "1"),
        "cardKeywords" to fill("card 1 "),
        "codeKeywords" to fill("code 1 "),
        "codeGroups" to fill("code 12 34 "),
        "codeLists" to fill("482913, "),
        "hexPrefix" to fill("0x"),
        "seedWords" to fill("apple "),
        "seedNumbered" to fill("1 apple "),
        "seedAfterKeyword" to fill("apple ", "seed phrase: "),
        "otpKeywordZh" to fill("验证码"),
        "spacedCjk" to fill("验 证 码 "),
        "urlPath" to fill("a1", "https://example.com/"),
        "urlSlug" to fill("a1-", "https://example.com/"),
        "urlParams" to fill("?token="),
        "emptyParams" to fill("&a="),
        "unnamedParams" to fill("?a="),
        "semicolonParams" to fill(";a="),
        "queryChain" to fill("?x=1", "https://example.com/"),
        "userinfo" to fill("x:", "ab://"),
        "ibanLike" to fill("AB12"),
        "ibanKeyword" to fill("iban AB12 "),
        "idKeyword" to fill("身份证号 1 "),
        "idGroups" to fill("1 ", "身份证号 "),
        "confusables" to fill("Ра"),
        "combiningMarks" to fill("4\u0332"),
        "arabicDigits" to fill("٤"),
        "thousands" to fill("1,"),
        "balanceKeywords" to fill("balance 1,"),
        "alnumCodes" to fill("x1y2"),
        "base58" to fill("a1B"),
        "masks" to fill("*"),
        "maskedDigits" to fill("**1"),
        "phoneKeywordGap" to fill("call aaaa"),
        "landlines" to fill("010 "),
        "tokens" to fill("[OTP] "),
        "mixed" to fill("Call +1 555-0100, code 482913, card 4111 1111 1111 1111, mail a@example.com, 余额8,888.00元\n"),
        // JVM-specific: one long group repetition each (java.util.regex recurses per variable-length iteration).
        "accountValueGroups" to fill("1 ", "account "),
        "accountMaskGroups" to fill("•-", "card "),
        "balanceThousands" to fill(",000", "balance 1"),
        "twoDecimalThousands" to fill(",000", "$1", ".00"),
        "domainLabels" to fill("ab.", "jane@"),
        "dashedDomain" to fill("a-", "jane@b."),
        "seedListLong" to fill("1 apple 2 berry "),
        "astralPairs" to fill("a😂"),
        "astralPunct" to fill("!😂"),
        "loneSurrogates" to fill("\uD83D1"),
        "sigmas" to fill("ΑΣ8"),
        "tagCharacters" to fill("1\uDB40\uDC20"),
        "longWord" to fill("x"),
        "emailLike" to fill("a.b@c.d"),
    )

    @Test
    fun handlesEveryAdversarial50kInputInUnder200ms() {
        // Warm up regex compilation and the JIT on every input once (untimed).
        for (input in adversarial.values) redactSensitive(input)
        val slow = ArrayList<String>()
        for ((name, input) in adversarial) {
            assertEquals(name, n, input.length)
            // Best of up to 3 runs: measures the algorithm, not a busy host (quadratic cases take seconds).
            var best = Long.MAX_VALUE
            var run = 0
            while (run < 3 && best >= 200) {
                val t0 = System.nanoTime()
                redactSensitive(input)
                best = minOf(best, (System.nanoTime() - t0) / 1_000_000)
                run++
            }
            if (best >= 200) slow += "$name: $best ms"
        }
        assertEquals(emptyList<String>(), slow)
    }

    @Test
    fun otherEntryPointsStayFastAndNeverOverflowOnTheSameInputs() {
        val salt = "fake-install-salt-0001"
        for (input in adversarial.values) {
            splitClaims(input)
            normalizeForKey(input)
            contentIdFor(input, salt)
            isUiChrome(input)
        }
        val slow = ArrayList<String>()
        for ((name, input) in adversarial) {
            var best = Long.MAX_VALUE
            var run = 0
            while (run < 3 && best >= 200) {
                val t0 = System.nanoTime()
                splitClaims(redactSensitive(input).text)
                normalizeForKey(input)
                contentIdFor(input, salt)
                best = minOf(best, (System.nanoTime() - t0) / 1_000_000)
                run++
            }
            if (best >= 400) slow += "$name: $best ms"
        }
        assertEquals(emptyList<String>(), slow)
    }

    @Test
    fun processorNeverFailsOnTheAdversarialInputs() {
        for ((name, input) in adversarial) {
            val r = RiskCoreTextProcessor.redact(input)
            assertEquals(name, true, r is RedactionOutcome.Redacted)
        }
    }
}

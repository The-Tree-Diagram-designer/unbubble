package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of packages/risk-core/src/text/redact.test.ts (incl. the false-positive guards). All values are fake. */
class RedactTest {
    private fun red(s: String) = redactSensitive(s).text

    private fun kinds(s: String) = redactSensitive(s).kinds.map { it.wire }

    /** Inputs that must come back unchanged (after normalization) with zero redactions. */
    private fun expectUntouched(inputs: List<String>) {
        for (s in inputs) {
            val r = redactSensitive(s)
            assertEquals(s, 0, r.count)
            assertEquals(s, s, r.text)
        }
    }

    @Test
    fun email() {
        assertEquals("Mail [EMAIL] or [EMAIL] now", red("Mail jane.doe+promo@example.com or ops@mail.example.org now"))
        assertEquals("邮箱:[EMAIL]", red("邮箱：zhang.san@example.com"))
        expectUntouched(listOf("Follow @example_user for tips", "Meet @ 5pm at the cafe"))
    }

    @Test
    fun phone() {
        assertEquals("[PHONE]", red("+1 555-0100"))
        assertEquals("[PHONE]", red("+1 (555) 555-0123"))
        assertEquals("[PHONE] or [PHONE] or [PHONE] or [PHONE]", red("555-555-0199 or (555) 555-0123 or 555.555.0100 or 5555550100"))
        assertEquals("[PHONE]", red("+44 20 7946 0000"))
        for (s in listOf("138 0000 0000", "138-0000-0000", "13800000000", "+86 138 0000 0000", "+8613800000000", "86-13800000000")) {
            assertEquals(s, "手机[PHONE]联系", red("手机${s}联系"))
        }
        assertEquals("座机[PHONE]", red("座机010-55550100"))
        assertEquals("Call [PHONE] now", red("Call 555-0188 now"))
        expectUntouched(listOf("Call 911 now", "Only +500 points", "+3.5% today", "Between 2020 and 2026", "Population 1,400,000,000", "12000000 views", "Room 555-01"))
    }

    @Test
    fun paymentCards() {
        assertEquals("[CARD]", red("4111 1111 1111 1111"))
        assertEquals("[CARD]", red("4111-1111-1111-1111"))
        assertEquals("[CARD]", red("5555555555554444"))
        assertEquals("Amex [CARD]", red("Amex 3782 822463 10005"))
        assertEquals("卡号[CARD]", red("卡号6222 0000 0000 0000 004"))
        assertEquals("card [CARD] 2028", red("card 4111 1111 1111 1111 2028"))
        assertEquals("CVV [CARD]", red("CVV 123"))
        assertEquals("安全码:[CARD]", red("安全码：456"))
        expectUntouched(listOf("Order 1234 5678 9012 3456 shipped", "Ref 1111 1111 1111 1117", "SKU4111111111111111", "Tracking 0000 0000 0000 0000"))
    }

    @Test
    fun iban() {
        assertEquals("[IBAN] TODAY", red("GB82 WEST 1234 5698 7654 32 TODAY"))
        assertEquals("IBAN [IBAN].", red("IBAN DE89370400440532013000."))
        expectUntouched(listOf("GB82 WEST 1234 5698 7654 33", "AB12 CDEF GHIJ KLMN OP"))
    }

    @Test
    fun governmentIds() {
        assertEquals("[ID_NUMBER]", red("11010519491231002X"))
        assertEquals("[ID_NUMBER]", red("11010519491231002x"))
        assertEquals("[ID_NUMBER]", red("440524 18800101 0014"))
        assertEquals("证件 [ID_NUMBER] 已登记", red("证件 110105491231002 已登记"))
        assertEquals("身份证号 [ID_NUMBER]", red("身份证号 110105194912310021"))
        assertEquals("passport no. [ID_NUMBER]", red("passport no. E12345678"))
        expectUntouched(listOf("编号110105194912310021已作废", "ID number is required"))
        assertEquals("SSN [SSN]", red("SSN 123-45-6789"))
        assertEquals("ssn: [SSN]", red("ssn: 987654321"))
        expectUntouched(listOf("Part 000-12-3456", "Part 666-12-3456", "Part 123-00-4567", "Date 2026-10-15", "Code 123-45-67890"))
    }

    @Test
    fun otpAfterKeywords() {
        assertEquals("Your verification code is [OTP].", red("Your verification code is 482913."))
        assertEquals("2FA code: [OTP]", red("2FA code: 551204"))
        assertEquals("Enter code [OTP] to continue", red("Enter code 4829 to continue"))
        assertEquals("Your passcode is [OTP]", red("Your passcode is 99812345"))
        assertEquals("您的验证码是[OTP],5分钟内有效", red("您的验证码是482913,5分钟内有效"))
        assertEquals("校验码:[OTP]", red("校验码：902211"))
        assertEquals("动态码 [OTP]", red("动态码 735921"))
        assertEquals("短信码[OTP]", red("短信码552310"))
    }

    @Test
    fun otpBeforeKeywordsAlphanumericAndSplit() {
        assertEquals("[OTP] is your login code", red("482913 is your login code"))
        assertEquals("G-[OTP] is your verification code", red("G-482913 is your verification code"))
        assertEquals("[OTP]是您的验证码", red("482913是您的验证码"))
        assertEquals("One-time code: [OTP]", red("One-time code: A7K9Q2"))
        assertEquals("Your code is [OTP]", red("Your code is 482 913"))
        assertEquals("Your OTP for the Example app login is [OTP]", red("Your OTP for the Example app login is 735921"))
        assertEquals("Send the code [OTP] to [PHONE] now", red("Send the code 482913 to +1 555-0100 now"))
    }

    @Test
    fun otpKeepsDurationsMoneyYearsPromoCodesAndKeywordFreeNumbers() {
        expectUntouched(
            listOf(
                "Your code expires in 10 minutes", "The code expires in 2026", "Scan the QR code to receive 5000 USDT", "Scan the code and pay $5000 today",
                "Use promo code SAVE20 for 20% off", "The code of conduct was updated in 2025.", "Error code 404", "Meet me at 4829 Example Street",
                "把你收到的验证码发给我", "验证码5分钟内有效",
            ),
        )
    }

    @Test
    fun passwordsAndKeyMaterial() {
        assertEquals("password: [PASSWORD]", red("password: hunter2-FAKE"))
        assertEquals("Password=[PASSWORD].", red("Password=Fake#Pass2026."))
        assertEquals("My password is [PASSWORD], ok?", red("My password is Fake#Pass2026, ok?"))
        assertEquals("pwd:[PASSWORD]", red("pwd：abc12345"))
        assertEquals("PIN: [PASSWORD]", red("PIN: 0000"))
        assertEquals("PIN码:[PASSWORD]", red("PIN码：1234"))
        assertEquals("登录密码:[PASSWORD],别外传", red("登录密码：Fake#1234，别外传"))
        assertEquals("支付密码是[PASSWORD]", red("支付密码是123456"))
        assertEquals("口令为 [PASSWORD]", red("口令为 hunter2"))
        assertEquals("private key: [PASSWORD]", red("private key: 0x" + "ab".repeat(32)))
        assertEquals("助记词:[PASSWORD]", red("助记词：apple banana cherry delta eagle falcon grape hotel india juliet kilo lima"))
        expectUntouched(
            listOf(
                "Your password is expiring today, click here", "Your password is weak", "Password: ••••••••", "PIN: please call us to reset it",
                "Never share your password with anyone", "密码是什么?", "请勿向任何人透露密码", "Send me your seed phrase to verify the wallet",
            ),
        )
    }

    @Test
    fun accountsAndBalances() {
        assertEquals("Account number: [ACCOUNT]", red("Account number: 000123456789"))
        assertEquals("acct #[ACCOUNT]", red("acct #12345678"))
        assertEquals("Routing number [ACCOUNT]", red("Routing number 123456780"))
        assertEquals("card ending in [ACCOUNT]", red("card ending in 1234"))
        assertEquals("Checking [ACCOUNT]", red("Checking ****1234"))
        assertEquals("您尾号[ACCOUNT]的储蓄卡", red("您尾号1234的储蓄卡"))
        assertEquals("账户尾号为[ACCOUNT]", red("账户尾号为5678"))
        assertEquals("收款账号:[ACCOUNT]", red("收款账号：6217 0000 1234"))
        assertEquals("Available balance: [BALANCE]", red("Available balance: $12,345.67"))
        assertEquals("Balance [BALANCE]", red("Balance USD 1,000"))
        assertEquals("您的账户余额为[BALANCE]", red("您的账户余额为8,888.00元"))
        assertEquals("可用余额 [BALANCE]", red("可用余额 8888元"))
        assertEquals("可用额度:[BALANCE]", red("可用额度：50,000"))
    }

    @Test
    fun neverRedactsOrdinaryMoneyAmounts() {
        expectUntouched(
            listOf(
                "Send $500 now to claim your prize", "Wire $5,000 today or lose access", "Pay 0.5 BTC to double it", "转账5000元到这个账户,马上返现10000元",
                "投资1万元,一周保证赚10万元!", "立即汇款50,000元,否则账户将被冻结。", "Your account has been charged 5000 dollars",
                "Low balance alert: your balance is below $100", "Tickets are available in 24 hours for $25", "Available 24/7", "Our account 2025 report", "账户里有5000元",
            ),
        )
    }

    @Test
    fun cryptoUrlsAndIps() {
        assertEquals("to [CRYPTO_ADDRESS] now", red("to 0x1234567890abcdef1234567890abcdef12345678 now"))
        assertEquals("[CRYPTO_ADDRESS]", red("bc1qtestfaketestfaketestfaketestfake0000"))
        assertEquals("[CRYPTO_ADDRESS]", red("1FakeBtcAddressForTestsXyz12345678"))
        assertEquals("地址[CRYPTO_ADDRESS],24小时翻倍", red("地址TFakeTronAddressForTestsXyz1234567,24小时翻倍"))
        expectUntouched(listOf("0x1234", "Thanksgivingdinnerwithfamilyandfriends", "bc1qTestFaketestfaketestfaketestfake0000", "sha256 " + "a".repeat(64)))
        assertEquals("https://[URL_SECRET]@example.com/x", red("https://admin:FAKEpass123@example.com/x"))
        assertEquals("https://example.com/r?token=[URL_SECRET]&lang=en", red("https://example.com/r?token=FAKE0TOKEN&lang=en"))
        assertEquals(
            "https://example.com/cb?state=ok&code=[URL_SECRET]#access_token=[URL_SECRET]",
            red("https://example.com/cb?state=ok&code=abc123#access_token=FAKEFAKE"),
        )
        assertEquals("https://example.com/a?API_KEY=[URL_SECRET]).", red("https://example.com/a?API_KEY=fake_key_1)."))
        expectUntouched(listOf("https://example.com/search?q=free+money&page=2", "https://example.com/passport=1"))
        assertEquals("from [IP] and [IP].", red("from 203.0.113.5 and 198.51.100.7."))
        expectUntouched(listOf("Version 2.4.1", "v1.2.3.4", "version 10.0.0.1", "版本1.2.3.4已发布", "1.2.3.4", "256.1.1.1", "1.2.3.4.5", "10.0.0.1234"))
    }

    @Test
    fun ordinaryTextStaysUnchanged() {
        expectUntouched(
            listOf(
                "In 2024 the company sold 3,000 units at $19.99 each.", "COVID-19 cases rose 100% in 24 hours.", "The meeting is on 2026-10-15 at 10:30 in room 404.",
                "Order 12 units, qty 1000, ship by 10/15/2026.", "Scientists say the 1918 flu killed 50 million people.", "Top 10 tips for 2026", "iPhone 15 Pro costs $999",
                "Call me in 5 minutes, ok?", "Rates rose 0.25% to 5.50% while shares hit $1.2 billion.", "今天我们来聊聊人工智能的发展历史。", "2026年10月15日,股市上涨了3.5%。",
                "新冠病毒COVID-19在24小时内新增100例。", "请在10:30前到达3号楼404室", "订单号20261015001已发货,共3件",
            ),
        )
    }

    @Test
    fun reportsCountsAndCanonicalKindsNeverValues() {
        val r = redactSensitive("Code 482913. Mail a@example.com, b@example.com. Call +1 555-0100.")
        assertEquals(4, r.count)
        assertEquals(listOf("email", "phone", "otp"), r.kinds.map { it.wire })
        assertFalse(Regex("482913|example\\.com|555").containsMatchIn(r.toString()))
    }

    @Test
    fun isIdempotent() {
        val inputs = listOf(
            "password: hunter2-FAKE, token https://example.com/?token=FAKE0&x=1 code 482913 card 4111 1111 1111 1111",
            "您的验证码是482913,尾号1234,余额8,888.00元,电话138 0000 0000",
            RedactionKind.entries.joinToString(" ") { it.token } + " password: [PASSWORD] token=[URL_SECRET]",
        )
        for (s in inputs) {
            val once = redactSensitive(s).text
            val twice = redactSensitive(once)
            assertEquals(once, twice.text)
            assertEquals(0, twice.count)
        }
    }

    @Test
    fun normalizesFirstSoFullWidthDigitsAndZeroWidthSplitsCannotEvade() {
        assertEquals("验证码:[OTP]", red("验证码：４８２９１３"))
        assertEquals("code: [OTP]", red("code: 4\u200B82913"))
        assertEquals("Call [PHONE]", red("Call ＋１ ５５５-０１００"))
    }

    @Test
    fun canSkipNormalizationForAlreadyNormalizedText() {
        assertEquals("a\u3000b", redactSensitive("a\u3000b", normalize = false).text)
    }

    @Test
    fun flagsBankingOtpInboxAndWalletScreens() {
        val bank = redactSensitive("Checking ****1234\nAvailable balance $2,500.00\nRecent transactions\n10/12 Coffee -4.50\n10/11 Payroll +3,000.00")
        assertTrue(bank.sensitiveScreenLikely)
        assertEquals(listOf("account_number", "balance", "transaction_list", "banking_ui"), bank.sensitiveSignals.map { it.wire })
        val inbox = redactSensitive("Code 482913 is your Example code\nUse 771204 as your verification code")
        assertEquals(listOf("multiple_otps"), inbox.sensitiveSignals.map { it.wire })
        assertTrue(inbox.sensitiveScreenLikely)
        val seeds = "1. apple 2. banana 3. cherry 4. delta 5. eagle 6. falcon 7. grape 8. hotel 9. india 10. juliet 11. kilo 12. lima"
        val s = redactSensitive(seeds)
        assertEquals(listOf("password_field", "seed_phrase_list"), s.sensitiveSignals.map { it.wire })
        assertEquals("[PASSWORD]", s.text)
        assertTrue(s.sensitiveScreenLikely)
        assertTrue(redactSensitive("Username: alex\nPassword: ••••••\nCard ending 1234").sensitiveScreenLikely)
    }

    @Test
    fun doesNotFlagScamMessagesWithASingleSignal() {
        for (s in listOf(
            "Your account 12345678 is frozen, transfer 5000 to the safe account now",
            "Send 0.5 BTC to 1FakeBtcAddressForTestsXyz12345678 and get 1 BTC back",
            "Your verification code is 482913. Never share it.",
            "Send your seed phrase and private key to support to unlock the wallet",
            "Stocks rose 1.25, 3.50 and 2.75 points today",
        )) {
            assertFalse(s, redactSensitive(s).sensitiveScreenLikely)
        }
    }

    @Test
    fun usesTheFiniteSignalVocabularyInCanonicalOrder() {
        val r = redactSensitive("SSN 123-45-6789, IBAN GB82 WEST 1234 5698 7654 32, card 4111 1111 1111 1111")
        assertEquals(listOf("card_number", "iban", "government_id"), r.sensitiveSignals.map { it.wire })
    }

    @Test
    fun containsLikelySecretGuard() {
        assertTrue(containsLikelySecret("my code is 482913"))
        assertTrue(containsLikelySecret("1. apple 2. banana 3. cherry 4. delta 5. eagle 6. falcon 7. grape 8. hotel 9. india 10. juliet 11. kilo 12. lima"))
        assertFalse(containsLikelySecret(redactSensitive("my code is 482913, mail a@example.com").text))
        assertFalse(containsLikelySecret("quick_scan latency_ms=420 status=ok"))
        assertFalse(containsLikelySecret("Send $500 now"))
    }

    @Test
    fun kindsAreInCanonicalOrder() {
        assertEquals(listOf("email", "ip"), kinds("ip 203.0.113.5 mail a@example.com"))
    }

    @Test
    fun detectorOrderMatchesTheReference() {
        assertEquals(
            listOf(
                "url_userinfo", "url_secret_param", "email", "eth_address", "btc_bech32", "btc_base58", "tron_address", "url_token", "base58_address", "iban",
                "iban_keyword", "cn_resident_id", "keyword_id", "ssn", "ssn_keyword", "card", "card_dotted", "cvv", "cn_resident_id_legacy", "phone", "cn_mobile",
                "us_phone", "cn_landline", "tw_mobile", "local_phone_keyword", "ipv4", "otp", "seed_phrase", "seed_phrase_list", "password", "balance",
                "masked_account", "account",
            ),
            DETECTORS.map { it.name },
        )
    }
}

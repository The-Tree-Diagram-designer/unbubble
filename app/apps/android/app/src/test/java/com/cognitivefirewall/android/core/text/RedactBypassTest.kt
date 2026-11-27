package com.cognitivefirewall.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Port of packages/risk-core/src/text/redact-bypass.test.ts: regression tests for redaction
 * bypasses found in the adversarial review. Every value is fake. The pipeline check matters
 * because `splitClaims` re-joins lines: a value split across OCR lines reaches the envelope
 * contiguous.
 */
class RedactBypassTest {
    private fun red(s: String) = redactSensitive(s).text

    private fun uploaded(s: String) = splitClaims(red(s)).joinToString(" ")

    private fun expectGone(input: String, secrets: List<String>, kind: String) {
        val r = redactSensitive(input)
        val claims = splitClaims(r.text).joinToString(" ")
        for (v in secrets) {
            assertFalse("$input -> ${r.text}", r.text.contains(v))
            assertFalse("$input (claims)", claims.replace(" ", "").contains(v.replace(" ", "")))
        }
        assertTrue(input, kind in r.kinds.map { it.wire })
    }

    private fun expectUntouched(inputs: List<String>) {
        for (s in inputs) {
            val r = redactSensitive(s)
            assertEquals(s, 0, r.count)
            assertEquals(s, emptyList<RedactionKind>(), r.kinds)
        }
    }

    @Test
    fun b1ValuesSplitAcrossOcrLineBreaks() {
        expectGone("Your verification code is\n482913", listOf("482913"), "otp")
        expectGone("验证码\n482913", listOf("482913"), "otp")
        expectGone("Card number 4111 1111\n1111 1111", listOf("4111 1111", "1111 1111"), "card")
        expectGone("card 4111-1111-\n1111-1111", listOf("4111-1111", "1111-1111"), "card")
        expectGone("Card number:\n4111\n1111\n1111\n1111", listOf("4111"), "card")
        expectGone("Call me 138 0000\n0000", listOf("138 0000"), "phone")
        expectGone("+1 555\n-0100", listOf("555"), "phone")
        expectGone("password:\nhunter2-FAKE", listOf("hunter2-FAKE"), "password")
        expectGone("Available balance\n$2,500.00", listOf("2,500.00"), "balance")
        expectGone("余额：\n¥8,888.00", listOf("8,888.00"), "balance")
        expectGone("Account number:\n000123456789", listOf("000123456789"), "account")
        expectGone("账号：6222 0000\n0000 0000", listOf("6222 0000"), "account")
        expectGone("IBAN\nGB82 WEST 1234\n5698 7654 32", listOf("5698 7654"), "iban")
        expectGone("jane.doe@\nexample.com", listOf("jane.doe"), "email")
        expectGone("Seed phrase:\napple banana cherry delta eagle falcon\ngrape hotel india juliet kilo lima", listOf("banana", "juliet"), "password")
        expectGone("Send to 0x1234567890abcdef1234\n567890abcdef12345678 now", listOf("0x1234567890abcdef1234", "567890abcdef12345678"), "crypto_address")
        expectGone("TRON TFakeTronAddressFor\nTestsXyz1234567", listOf("TFakeTron", "TestsXyz"), "crypto_address")
        expectGone("https://example.com/reset/AbC123dEf\n456GhI789jKl now", listOf("AbC123dEf", "456GhI789"), "url_secret")
    }

    @Test
    fun b1KeepsTheLineStructureEverywhereElse() {
        assertEquals("Your code is\n[OTP]\nThanks", red("Your code is\n482913\nThanks"))
        assertEquals("Send to [CRYPTO_ADDRESS]\nand more", red("Send to 0x1234567890abcdef1234567890abcdef12345678\nand more"))
        assertEquals("https://example.com/reset/abc\nThanks for joining", red("https://example.com/reset/abc\nThanks for joining"))
    }

    @Test
    fun b2CodesInListsAndAuthenticatorScreens() {
        assertEquals("Your codes: [OTP], [OTP], [OTP]", red("Your codes: 482913, 771204, 553219"))
        assertEquals("Backup codes: [OTP], [OTP]", red("Backup codes: 1234 5678, 2345 6789"))
        assertEquals("验证码:[OTP]、[OTP]", red("验证码：482913、771204"))
        val r = redactSensitive("Authenticator · Example Bank 482 019 · Mail 771 203 · GameHub 090 311 · Codes refresh in 18s")
        assertEquals("Authenticator · Example Bank [OTP] · Mail [OTP] · GameHub [OTP] · Codes refresh in 18s", r.text)
        assertTrue(r.sensitiveScreenLikely)
        assertEquals("Your code is [OTP]. Order 771204 ships today", red("Your code is 482913. Order 771204 ships today"))
        assertEquals("Your code is [OTP], valid for 10 minutes", red("Your code is 482913, valid for 10 minutes"))
    }

    @Test
    fun b3OtpPhrasingsWithoutIsCode() {
        assertEquals("Use [OTP] to verify your account", red("Use 482913 to verify your account"))
        assertEquals("Enter [OTP] to sign in", red("Enter 482913 to sign in"))
        assertEquals("Enter [OTP] to continue", red("Enter 4829 to continue"))
        assertEquals("请输入[OTP]完成验证", red("请输入482913完成验证"))
        assertEquals("[OTP] Example verification code", red("482913 Example verification code"))
        assertEquals("([OTP]) is your code", red("(482913) is your code"))
        assertEquals("「[OTP]」是您的验证码", red("「482913」是您的验证码"))
        for (s in listOf("4 8 2 9 1 3", "48 29 13", "4829 1357", "4-8-2-9-1-3", "482-913")) assertEquals(s, "code: [OTP]", red("code: $s"))
        assertEquals("验证码 [OTP]", red("验证码 4 8 2 9 1 3"))
        expectUntouched(listOf("Send 500000 to verify your identity", "Pay 482913 for verification", "Enter 2026 in the year field", "Use promo code AB12CD for 50% off"))
    }

    @Test
    fun b4KeywordSpellingVariants() {
        assertEquals("密 码:[PASSWORD]", red("密 码：hunter2"))
        assertEquals("验 证 码:[OTP]", red("验 证 码：482913"))
        assertEquals("您的認證碼為[OTP]", red("您的認證碼為482913"))
        assertEquals("帳戶:[ACCOUNT]", red("帳戶：12345678"))
        assertEquals("卡號 [ACCOUNT]", red("卡號 6222 0000 0000 0000"))
        assertEquals("尾號[ACCOUNT]", red("尾號1234"))
        assertEquals("身分證字號 [ID_NUMBER]", red("身分證字號 A123456789"))
        assertEquals("電話:[PHONE]", red("電話：0912 345 678"))
        assertEquals("P/W: [PASSWORD]", red("P/W: hunter2-FAKE"))
        assertEquals("pw: [PASSWORD]", red("pw: hunter2-FAKE"))
        assertEquals("password is: [PASSWORD]", red("password is: hunter2-FAKE"))
        assertEquals("Password - [PASSWORD]", red("Password - hunter2-FAKE"))
        assertEquals("密码[PASSWORD]", red("密码123456"))
        assertEquals("账号admin 密码[PASSWORD]", red("账号admin 密码123456"))
        assertEquals("WiFi密码 [PASSWORD]", red("WiFi密码 12345678"))
        assertEquals("ATM PIN [PASSWORD]", red("ATM PIN 4829"))
        assertEquals("api key: [PASSWORD]", red("api key: FAKE-KEY-1234567890"))
        assertEquals("Bearer [PASSWORD]", red("Bearer fake-hbGciOiJIUzI1NiJ9.sig123"))
        expectUntouched(listOf("Never share your password with anyone", "Password - Required", "password-protected file", "密码错误3次将锁定", "PIN 2 times wrong"))
    }

    @Test
    fun b5InvisibleStyledForeignDigitAndLookAlikeEvasions() {
        assertEquals("code [OTP]", red("code 4\uDB40\uDC2082913"))
        assertEquals("code [OTP]", red("code 4\uFFF982913"))
        assertEquals("验证码:[OTP]", red("验证码：٤٨٢٩١٣"))
        assertEquals("Your code is [OTP]", red("Your code is ४८२९१३"))
        assertEquals("code [OTP]", red("code 4\u03328\u03322\u03329\u03321\u03323\u0332"))
        assertEquals("Call [PHONE]", red("Call +1 5\u20E35\u20E35\u20E3-0\u20E31\u20E30\u20E30\u20E3"))
        assertEquals("Раssword: [PASSWORD]", red("Раssword: hunter2-FAKE"))
        assertEquals("соdе: [OTP]", red("соdе: 482913"))
        assertEquals("Код 4829 готов", red("Код 4829 готов"))
    }

    @Test
    fun b6PhoneFormats() {
        assertEquals("Call [PHONE]", red("Call 555-555-0123x204"))
        assertEquals("Call [PHONE]", red("Call (555) 555-0123 ext. 42"))
        assertEquals("[PHONE]", red("+15555550123x9"))
        assertEquals("[PHONE]", red("0086 138 0000 0000"))
        assertEquals("[PHONE]", red("0086-13800000000"))
        assertEquals("[PHONE]", red("138.0000.0000"))
        assertEquals("手機 [PHONE]", red("手機 0912-345-678"))
        assertEquals("聯絡電話 [PHONE]", red("聯絡電話 (02) 2345-6789"))
        assertEquals("电话 [PHONE]", red("电话 88886666"))
        assertEquals("请添加理赔专员微信 [PHONE],并提供验证码", red("请添加理赔专员微信 100 0000 0000,并提供验证码"))
    }

    @Test
    fun b7CardsIbansIdsAndSsnsWithOtherSeparators() {
        assertEquals("[CARD]", red("4111.1111.1111.1111"))
        assertEquals("[CARD]", red("4111/1111/1111/1111"))
        assertEquals("IP [IP] from 4111.1111", red("IP 203.113.115.120 from 4111.1111"))
        expectUntouched(listOf("version 1.2.3.4", "Date 2026/10/15", "Totals 1234.5678.9012"))
        assertEquals("IBAN: [IBAN]", red("IBAN: GB82-WEST-1234-5698-7654-32"))
        assertEquals("iban [IBAN]", red("iban gb82 west 1234 5698 7654 32"))
        assertEquals("IBAN [IBAN] · Amount €250.00", red("IBAN GB00 TEST 0000 0000 0000 00 · Amount €250.00"))
        assertEquals("身份证号:[ID_NUMBER]", red("身份证号:000000 19000101 0000"))
        assertEquals("身份证号:[ID_NUMBER]", red("身份证号：110105-19491231-002X"))
        assertEquals("[ID_NUMBER]", red("110105-19491231-002X"))
        assertEquals("SSN [SSN]", red("SSN 123.45.6789"))
        expectUntouched(listOf("passport photo required", "ID number is required"))
    }

    @Test
    fun b8UrlSecrets() {
        for (name in listOf("api-key", "authToken", "X-Amz-Security-Token", "accesstoken", "_token", "session_id")) {
            assertEquals(name, "https://example.com/a?$name=[URL_SECRET]&x=1", red("https://example.com/a?$name=FAKEKEY123&x=1"))
        }
        expectUntouched(listOf("https://example.com/a?country_code=US&promo_code=SAVE20&lang=en", "https://example.com/search?q=free+money&page=2"))
        assertEquals("https://example.com/reset/[URL_SECRET]", red("https://example.com/reset/FAKE0TOKEN0123456789abcdefXYZ"))
        assertEquals("https://example.com/reset/[URL_SECRET]", red("https://example.com/reset/550e8400-e29b-41d4-a716-446655440000"))
        assertEquals("https://share.example/f/AbCd#[URL_SECRET]", red("https://share.example/f/AbCd#k3Yf9Q0z2Lm8Tx4Wv7Rb1Ns6Hd5Pg"))
        expectUntouched(listOf("https://example.com/how-to-earn-5000-dollars-in-24-hours", "https://example.com/watch?v=dQw4w9WgXcQ&t=42"))
    }

    @Test
    fun b9EmailsAndCryptoAddresses() {
        for (s in listOf("josé@example.com", "jane@exämple.com", "jane.doe @ example.com", "jane.doe[at]example.com", "jane.doe(at)example.com")) {
            assertEquals(s, "mail [EMAIL] now", red("mail $s now"))
        }
        assertEquals("联系我[EMAIL]", red("联系我jane@example.com"))
        expectUntouched(listOf("Follow @example_user for tips", "Meet @ 5pm at the cafe"))
        assertEquals("[CRYPTO_ADDRESS]", red("0X1234567890ABCDEF1234567890ABCDEF12345678"))
        assertEquals("Solana: [CRYPTO_ADDRESS]", red("Solana: 7FakeSoLAnaAddressForTestsXyz123456789abcd"))
        assertEquals("XRP [CRYPTO_ADDRESS]", red("XRP rFakeXrpAddressForTestsXyz12345678"))
        assertEquals("https://explorer.example/address/[CRYPTO_ADDRESS]", red("https://explorer.example/address/0x1234567890abcdef1234567890abcdef12345678"))
    }

    @Test
    fun b10SeedPhrasesShownAsNumberedLists() {
        assertEquals(
            "recovery phrase: [PASSWORD]",
            red("recovery phrase: 1 apple 2 banana 3 cherry 4 delta 5 echo 6 falcon 7 garden 8 harbor 9 island 10 jungle 11 kettle 12 lemon"),
        )
        assertEquals("[PASSWORD]", red("1. apple 2. banana 3. cherry 4. delta 5. eagle 6. falcon 7. grape 8. hotel 9. india 10. juliet 11. kilo 12. lima"))
        expectUntouched(listOf("1. Apple 2. Google 3. Amazon"))
    }

    @Test
    fun b11SensitiveScreensThatWereUploaded() {
        for (s in listOf(
            "Card details · Card number 4111 1111 1111 1111 · Expiry 12/99 · CVV ••• · Cardholder TEST USER · Freeze card",
            "Confirm transfer · To: SAMPLE LTD · IBAN GB00 TEST 0000 0000 0000 00 · Amount €250.00 · Enter your app PIN to authorize",
            "请输入6位交易密码 ○○○○○○ 忘记密码? 安全键盘保护中",
            "转账成功 收款人:李** 收款账号:6222 **** **** 0000 转账金额:¥100.00 附言:午饭钱",
        )) {
            assertTrue(s, redactSensitive(s).sensitiveScreenLikely)
        }
        for (s in listOf(
            "Your card is blocked. Enter your card number, expiry date and PIN at https://example.com/verify",
            "Example Bank will never ask for your PIN, password or one-time code.",
            "请输入您的银行卡密码完成验证，否则账户将被冻结",
        )) {
            assertFalse(s, redactSensitive(s).sensitiveScreenLikely)
        }
    }

    @Test
    fun guardsScamSignalAndOrdinaryNumbersSurvive() {
        expectUntouched(
            listOf(
                "Send $500 now and get 5000 USDT back in 24 hours", "double your money in 24 hours, guaranteed 300% returns", "转账5000元,24小时内返现10000元",
                "iPhone 15 Pro Max 256GB only $999, model A2849", "RTX 4090 now 1599 dollars", "iOS 18.2.1 update fixes 32 bugs", "Version 17.4.1 build 21E237",
                "Flight CA1234 departs 10:30, gate 22", "Order #20261015001 ships in 3 days", "ISBN 978-3-16-148410-0", "The 2026-10-15 meeting at 10:30 in room 1208",
                "原价299元现在只要99元,仅限前100名", "投资1万元,30天赚10万元", "每天签到领取888积分", "2026年10月15日 18:00前办理", "Scores 2026 - 1015 - 3344",
            ),
        )
    }

    @Test
    fun staysIdempotentAndLeavesNothingForContainsLikelySecret() {
        val inputs = listOf(
            "Your codes: 482913, 771204\nCard 4111.1111.1111.1111\n密 码：hunter2 https://example.com/r/FAKE0TOKEN0123456789abcdefXYZ",
            "Call 555-555-0123x204, IBAN GB82-WEST-1234-5698-7654-32, 身份证号:000000 19000101 0000, mail jane.doe[at]example.com",
        )
        for (s in inputs) {
            val once = red(s)
            assertEquals(once, red(once))
            assertFalse(once, containsLikelySecret(once))
            assertFalse(Regex("482913|771204|4111|hunter2|0123x|5698|19000101|jane").containsMatchIn(uploaded(s)))
        }
    }
}

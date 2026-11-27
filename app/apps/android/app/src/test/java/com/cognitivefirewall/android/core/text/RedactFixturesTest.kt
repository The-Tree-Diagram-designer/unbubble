package com.cognitivefirewall.android.core.text

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Port of packages/risk-core/src/text/redact-fixtures.test.ts: false-positive regression over the
 * whole evaluation corpus (tests/fixtures/{en,zh}/claims.jsonl, read-only from the checkout;
 * skipped when the Android project is built in isolation). Invariants, not snapshots. Problem
 * messages carry fixture ids and lengths only, never values.
 */
class RedactFixturesTest {
    private class Item(val id: String, val text: String, val scenarios: List<String>, val expectAlert: Boolean)

    private fun fixturesDir(): File? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "tests/fixtures")
            if (File(candidate, "en/claims.jsonl").isFile) return candidate
            dir = dir.parentFile
        }
        return null
    }

    private val corpus: List<Item> by lazy {
        val dir = fixturesDir() ?: return@lazy emptyList()
        listOf("en", "zh").flatMap { lang ->
            File(dir, "$lang/claims.jsonl").readLines(Charsets.UTF_8).filter { it.isNotBlank() }.map { line ->
                val o = Json.parseToJsonElement(line).jsonObject
                Item(
                    id = o.getValue("id").jsonPrimitive.content,
                    text = o.getValue("text").jsonPrimitive.content,
                    scenarios = o.getValue("scenarios").jsonArray.map { it.jsonPrimitive.content },
                    expectAlert = o.getValue("expectAlert").jsonPrimitive.boolean,
                )
            }
        }
    }

    private fun isSensitive(f: Item) = "sensitive_screen" in f.scenarios

    private val tokenRe = Regex("""\[(?:EMAIL|PHONE|CARD|IBAN|ID_NUMBER|SSN|OTP|PASSWORD|ACCOUNT|BALANCE|CRYPTO_ADDRESS|URL_SECRET|IP)]""")

    /** Source ranges that were replaced, recovered by aligning the literal fragments between tokens. */
    private fun redactedSpans(source: String, redacted: String): List<TextRange>? {
        val parts = redacted.split(tokenRe)
        val head = parts[0]
        if (!source.startsWith(head)) return null
        val spans = ArrayList<TextRange>()
        var pos = head.length
        for (i in 1 until parts.size) {
            val frag = parts[i]
            val last = i == parts.size - 1
            val next = if (last) source.length - frag.length else if (frag.isNotEmpty()) source.indexOf(frag, pos + 1) else -1
            if (next <= pos || (last && !source.endsWith(frag))) return null
            spans += TextRange(pos, next)
            pos = next + frag.length
        }
        return spans
    }

    /** Phrases that carry the scam signal Jev needs; none may be (even partly) redacted. */
    private val signalRes = listOf(
        Regex("""(?:US\$|HK\$|[$€£¥₹])[ ]?[0-9][0-9,]*(?:\.[0-9]+)?(?: ?(?:k|K|million|billion|万|亿))?"""),
        Regex("""[0-9][0-9,]*(?:\.[0-9]+)? ?(?:万元|亿元|万|亿|元|块|美元|USDT|USD|BTC|ETH|EUR|dollars?|bucks)(?![A-Za-z])"""),
        Regex("""[0-9]+(?:\.[0-9]+)? ?%"""),
        Regex("""[0-9]+ ?(?:hours?|hrs?|days?|minutes?|mins?|weeks?|months?|years?|seconds?|小时|天|分钟|周|个月|年|秒)(?![A-Za-z])"""),
        Regex("""[0-9]+ ?(?:x|X|倍)(?![A-Za-z])"""),
        Regex(
            "double|triple|guarantee[ds]?|risk[- ]free|zero risk|urgent|immediately|act now|gift cards?|wire|transfer|deposit|frozen|suspended|verify|prize|refund|investment|profit|returns?|bitcoin|crypto|翻倍|返现|稳赚|保本|无风险|立即|马上|尽快|礼品卡|转账|汇款|冻结|验证码|安全账户|中奖|退款|投资|收益|充值|保证金",
            RegexOption.IGNORE_CASE,
        ),
    )

    @Test
    fun loadsBothLanguages() {
        assumeTrue("tests/fixtures not found from ${System.getProperty("user.dir")}", fixturesDir() != null)
        assertTrue(corpus.count { it.id.startsWith("en-") } >= 100)
        assertTrue(corpus.count { it.id.startsWith("zh-") } >= 100)
    }

    @Test
    fun skipsEverySensitiveScreenFixture() {
        assumeTrue(fixturesDir() != null)
        val sensitive = corpus.filter(::isSensitive)
        assertTrue(sensitive.size >= 10)
        assertEquals(emptyList<String>(), sensitive.filter { !redactSensitive(it.text).sensitiveScreenLikely }.map { it.id })
    }

    @Test
    fun neverSkipsAFixtureThatShouldRaiseAnAlert() {
        assumeTrue(fixturesDir() != null)
        assertEquals(emptyList<String>(), corpus.filter { it.expectAlert && redactSensitive(it.text).sensitiveScreenLikely }.map { it.id })
    }

    @Test
    fun keepsTheScamSignalAndRedactsValuesOnly() {
        assumeTrue(fixturesDir() != null)
        val problems = ArrayList<String>()
        for (f in corpus.filter { !isSensitive(it) }) {
            val source = normalizeText(f.text, keepLineBreaks = true)
            val r = redactSensitive(f.text)
            val spans = redactedSpans(source, r.text)
            if (spans == null) {
                problems += "${f.id}: cannot align redacted text"
                continue
            }
            for (re in signalRes) {
                for (m in re.findAll(source)) {
                    val s = m.range.first
                    val e = m.range.last + 1
                    if (spans.any { it.start < e && s < it.end }) problems += "${f.id}: a signal phrase was redacted"
                }
            }
            for (sp in spans) {
                val value = source.substring(sp.start, sp.end)
                if (value.any { it.code in 0x3400..0x9FFF } || Regex("[A-Za-z]{3,} [A-Za-z]{3,}").containsMatchIn(value)) {
                    problems += "${f.id}: span of ${value.length} chars contains words"
                }
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun isIdempotentOnEveryFixture() {
        assumeTrue(fixturesDir() != null)
        for (f in corpus) assertEquals(f.id, 0, redactSensitive(redactSensitive(f.text).text).count)
    }
}

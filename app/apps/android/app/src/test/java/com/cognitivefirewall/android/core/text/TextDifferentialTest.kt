package com.cognitivefirewall.android.core.text

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Optional differential check against the TypeScript reference on a large generated corpus
 * (fuzzed fragments, the evaluation fixtures, the TS test literals, caption sequences; since the deny-list claim
 * prefilter also the claim vectors, the adversarial probes, the challenge sets and a claim fuzz, with the claimLikeness /
 * selectClaimSentences / deny-reason outputs). The corpus
 * is generated, never committed, by running the TS module with
 * apps/android/tools/text-diff/gen-text-diff.mts; the test is skipped unless `CF_TEXT_DIFF_FILE`
 * (or app/build/cf-text-diff/text-diff.json) exists.
 */
class TextDifferentialTest {
    @Serializable
    private class DiffCase(
        val input: String,
        val text: String,
        val count: Int,
        val kinds: List<String>,
        val screen: Boolean,
        val signals: List<String>,
        val nt: String,
        val ntk: String,
        val key: String,
        val lang: String,
        val claimsLang: String,
        val claims: List<String>,
        val rawClaims: List<String>,
        val sentences: List<String>,
        val chrome: List<Boolean>,
        val cid: String,
        val dk: String,
        val secret: Boolean,
        // Claim prefilter (optional: absent in corpora generated before the deny-list port).
        val cl: JsonArray? = null,
        val clRaw: JsonArray? = null,
        val sel: List<String>? = null,
        val selRaw: List<String>? = null,
        val selMax: Int? = null,
        val deny: List<String>? = null,
        val greet: Boolean? = null,
        val uiOnly: Boolean? = null,
        val cw: Int? = null,
        val meta: List<String>? = null,
        val tags: JsonArray? = null,
        val hctx: Boolean? = null,
        // Direct pattern parity on normalizeText(input): positive cues whose patterns match, rhetorical pattern, question test.
        val pc: List<String>? = null,
        val rq: Boolean? = null,
        val q: Boolean? = null,
    )

    private fun likenessOf(a: JsonArray): List<Any> =
        listOf<Any>(a[0].jsonPrimitive.double, a[1].jsonPrimitive.boolean) + a.drop(2).map { it.jsonPrimitive.content }

    private fun likenessOf(l: ClaimLikeness): List<Any> = listOf<Any>(l.score, l.likelyClaim) + l.cues.map { it.wire }

    @Serializable
    private class CaptionOpts(val silenceGapMs: Long, val maxClaimChars: Int, val jitterRatio: Double)

    @Serializable
    private class CaptionStep(
        val op: String,
        val now: Long,
        val text: String? = null,
        val at: Long? = null,
        val quality: Double? = null,
        val hasPending: Boolean,
        val out: List<JsonArray>,
    )

    @Serializable
    private class CaptionSeq(val opts: CaptionOpts, val steps: List<CaptionStep>)

    @Serializable
    private class DiffFile(val salt: String, val cases: List<DiffCase>, val captions: List<CaptionSeq>)

    private fun load(): DiffFile? {
        val path = System.getenv("CF_TEXT_DIFF_FILE") ?: File(System.getProperty("user.dir") ?: ".", "build/cf-text-diff/text-diff.json").path
        val f = File(path)
        if (!f.isFile) return null
        return Json { ignoreUnknownKeys = true }.decodeFromString(DiffFile.serializer(), f.readText(Charsets.UTF_8))
    }

    @Test
    fun matchesTheTypeScriptReference() {
        val file = load()
        assumeTrue("no differential corpus (set CF_TEXT_DIFF_FILE)", file != null)
        val d = file!!
        val mm = FieldMismatches()
        var unicodeGapCases = 0
        var claimCases = 0
        d.cases.forEachIndexed { i, c ->
            val where = "case $i"
            val r = redactSensitive(c.input)
            mm.expectEqual(where, "text", c.text, r.text)
            mm.expectEqual(where, "count", c.count, r.count)
            mm.expectEqual(where, "kinds", c.kinds, r.kinds.map { it.wire })
            mm.expectEqual(where, "screen", c.screen, r.sensitiveScreenLikely)
            mm.expectEqual(where, "signals", c.signals, r.sensitiveSignals.map { it.wire })
            mm.expectEqual(where, "normalizeText", c.nt, normalizeText(c.input))
            mm.expectEqual(where, "normalizeText(keep)", c.ntk, normalizeText(c.input, keepLineBreaks = true))
            // Key fields depend on the runtime's Unicode tables (\p{P}\p{S}, NFKC, case mappings). Code
            // points this JVM does not know (e.g. emoji newer than Java 17's Unicode 13) are a known,
            // documented divergence and are counted instead of compared.
            val unicodeGap = c.input.codePoints().anyMatch { Character.getType(it) == Character.UNASSIGNED.toInt() }
            if (unicodeGap) {
                unicodeGapCases++
            } else {
                mm.expectEqual(where, "normalizeForKey", c.key, normalizeForKey(c.input))
            }
            mm.expectEqual(where, "detectLanguage", c.lang, detectLanguage(c.input).wire)
            mm.expectEqual(where, "splitClaims", c.claims, splitClaims(r.text, TextLanguage.fromWire(c.claimsLang)))
            mm.expectEqual(where, "splitClaims(raw)", c.rawClaims, splitClaims(c.input, TextLanguage.UND, maxChars = 40 + (i % 60)))
            mm.expectEqual(where, "splitSentences", c.sentences, splitSentences(normalizeText(c.input)))
            mm.expectEqual(where, "isUiChrome", c.chrome, normalizeText(c.input, keepLineBreaks = true).split('\n').map { isUiChrome(it) })
            if (!unicodeGap) {
                mm.expectEqual(where, "contentIdFor", c.cid, contentIdFor(c.input, d.salt))
                val dk = dedupeKey(
                    c.input,
                    appId = if (i % 2 != 0) "com.example.app" else null,
                    captureSessionId = if (i % 5 != 0) "s${i % 7}" else null,
                    salt = if (i % 4 != 0) null else d.salt,
                )
                mm.expectEqual(where, "dedupeKey", c.dk, dk)
            }
            mm.expectEqual(where, "containsLikelySecret", c.secret, containsLikelySecret(c.input))
            if (c.cl != null) {
                claimCases++
                val lang = TextLanguage.fromWire(c.claimsLang)
                mm.expectEqual(where, "claimLikeness", likenessOf(c.cl), likenessOf(claimLikeness(r.text, lang)))
                c.clRaw?.let { mm.expectEqual(where, "claimLikeness(raw)", likenessOf(it), likenessOf(claimLikeness(c.input, TextLanguage.UND))) }
                c.sel?.let { mm.expectEqual(where, "selectClaimSentences", it, selectClaimSentences(r.text, lang)) }
                if (c.selRaw != null && c.selMax != null) {
                    val selLang = if (i % 2 != 0) TextLanguage.EN else TextLanguage.ZH
                    mm.expectEqual(where, "selectClaimSentences(raw)", c.selRaw, selectClaimSentences(c.input, selLang, c.selMax, maxChars = 40 + (i % 60)))
                }
                val nt = normalizeText(c.input)
                c.deny?.let { mm.expectEqual(where, "sentenceDenyReason", it, splitSentences(nt).map { s -> sentenceDenyReason(s, lang)?.wire ?: "" }) }
                val strip = stripClaimMetadata(nt)
                val tags = stripHashtags(strip.core)
                c.meta?.let { mm.expectEqual(where, "stripClaimMetadata", it, listOf(strip.core, strip.kind?.wire ?: "")) }
                c.tags?.let { mm.expectEqual(where, "stripHashtags", listOf<Any>(it[0].jsonPrimitive.content, it[1].jsonPrimitive.boolean), listOf<Any>(tags.rest, tags.found)) }
                c.greet?.let { mm.expectEqual(where, "isGreetingOnly", it, isGreetingOnly(strip.core)) }
                c.uiOnly?.let { mm.expectEqual(where, "isUiLabelOnly", it, isUiLabelOnly(tags.rest)) }
                c.cw?.let { mm.expectEqual(where, "claimWeight", it, claimWeight(nt)) }
                c.hctx?.let { mm.expectEqual(where, "isHashtagContext", it, isHashtagContext(c.input)) }
                val subject = Subject(nt)
                val latinText = nt.any { ch -> isAsciiLetterCode(ch.code) }
                c.pc?.let { pc ->
                    val found = POSITIVE_CLAIM_CUES.filter { cue -> CLAIM_CUE_PATTERNS.getValue(cue).any { p -> p.matches(subject, latinText) } }
                    mm.expectEqual(where, "cuePatterns", pc, found.map { it.wire })
                }
                c.rq?.let { mm.expectEqual(where, "rhetoricalPatterns", it, RHETORICAL_QUESTION_PATTERNS.any { p -> p.matches(subject, latinText) }) }
                c.q?.let { mm.expectEqual(where, "isQuestionSentence", it, isQuestionSentence(nt)) }
            }
        }
        d.captions.forEachIndexed { q, seq ->
            var now = 0L
            val asm = CaptionAssembler(clock = { now }, silenceGapMs = seq.opts.silenceGapMs, maxClaimChars = seq.opts.maxClaimChars, jitterRatio = seq.opts.jitterRatio)
            seq.steps.forEachIndexed { k, st ->
                now = st.now
                val out = when (st.op) {
                    "tick" -> asm.tick()
                    "flush" -> asm.flush()
                    "reset" -> {
                        asm.reset()
                        emptyList()
                    }
                    else -> asm.push(CaptionFragment(st.text ?: "", st.at, st.quality))
                }
                val expected = st.out.map { a ->
                    listOf(
                        a[0].jsonPrimitive.content,
                        a[1].jsonPrimitive.long,
                        a[2].jsonPrimitive.long,
                        a[3].jsonPrimitive.int,
                        a[4].jsonPrimitive.double,
                        a[5].jsonPrimitive.content,
                    )
                }
                val actual = out.map { listOf(it.text, it.startedAt, it.endedAt, it.fragmentCount, it.qualitySignal, it.finalizedBy.wire) }
                mm.expectEqual("caption $q step $k", "emitted", expected, actual)
                mm.expectEqual("caption $q step $k", "hasPending", st.hasPending, asm.hasPending)
            }
        }
        mm.assertNone("differential corpus (${d.cases.size} cases, ${d.captions.size} caption sequences)")
        println(
            "text differential: ${d.cases.size} cases ($claimCases with claim-prefilter fields), ${d.captions.size} caption sequences; " +
                "key fields skipped for $unicodeGapCases cases with code points unassigned in this JVM",
        )
    }

    /** Counts mismatches per field and keeps a few examples of each (escaped, so invisible characters show). */
    private class FieldMismatches(private val examplesPerField: Int = 3) {
        private val counts = LinkedHashMap<String, Int>()
        private val examples = ArrayList<String>()

        fun expectEqual(where: String, what: String, expected: Any?, actual: Any?) {
            if (expected == actual) return
            val n = (counts[what] ?: 0) + 1
            counts[what] = n
            if (n <= examplesPerField) examples += "$where: $what\n    expected: ${esc(expected)}\n    actual:   ${esc(actual)}"
        }

        private fun esc(v: Any?): String = buildString {
            for (c in v.toString()) if (c.code in 0x20..0x7E) append(c) else append("\\u%04X".format(c.code))
        }

        fun assertNone(summary: String) {
            if (counts.isNotEmpty()) org.junit.Assert.fail("$summary: $counts\n" + examples.joinToString("\n"))
        }
    }
}

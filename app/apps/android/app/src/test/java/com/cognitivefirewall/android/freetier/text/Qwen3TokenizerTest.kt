package com.cognitivefirewall.android.freetier.text

import com.cognitivefirewall.android.core.text.isLetterCp
import com.cognitivefirewall.android.core.text.isNumberCp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.util.regex.Pattern
import kotlin.random.Random

/**
 * The layer-2 (Qwen3 vocabulary) tokenizer. Offline checks on a SYNTHETIC byte-level vocabulary (the real tokenizer.json is not in
 * the repository): the pre-tokenizer scanner against java.util.regex running the same pattern (on code points whose Unicode classes the JDK
 * and our tables agree on), BPE priority order, the byte alphabet round trip, added tokens, the compact file, the encoder layout and
 * truncation. The real parity test reads the files job app01 writes (git-ignored local/bidirlm/...) and skips without them.
 */
class Qwen3TokenizerTest {
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun bc(b: Int) = String(Character.toChars(Qwen3Tokenizer.BYTE_CHARS[b]))

    /** A tokenizer.json in the Qwen3 layout: the 256 byte tokens, a few merges (rank order as given), added tokens. */
    private fun synthetic(merges: List<Pair<String, String>>, extraVocab: List<String> = emptyList(), ignoreMerges: Boolean = false,
                          normalizer: String = "NFC", pattern: String = Qwen3Tokenizer.SPLIT_PATTERN, addedNormalized: Boolean = false,
                          /** Extra added tokens after the four standard ones: content -> options (lstrip / rstrip / single_word / normalized). */
                          extraAdded: List<Pair<String, Set<String>>> = emptyList()): String {
        val vocab = LinkedHashMap<String, Int>()
        for (b in 0 until 256) vocab[bc(b)] = vocab.size
        for ((a, b) in merges) { vocab.putIfAbsent(a, vocab.size); vocab.putIfAbsent(b, vocab.size); vocab.putIfAbsent(a + b, vocab.size) }
        for (t in extraVocab) vocab.putIfAbsent(t, vocab.size)
        val base = vocab.size
        val added = listOf("<|endoftext|>", "<|im_start|>", "<|im_end|>", "<think>")
        val o = JsonObject(mapOf(
            "version" to JsonPrimitive("1.0"),
            "added_tokens" to JsonArray(added.mapIndexed { i, c -> JsonObject(mapOf("id" to JsonPrimitive(base + i), "content" to JsonPrimitive(c), "single_word" to JsonPrimitive(false),
                "lstrip" to JsonPrimitive(false), "rstrip" to JsonPrimitive(false), "normalized" to JsonPrimitive(addedNormalized), "special" to JsonPrimitive(i < 3))) } +
                extraAdded.mapIndexed { i, (c, o) -> JsonObject(mapOf("id" to JsonPrimitive(base + added.size + i), "content" to JsonPrimitive(c),
                    "single_word" to JsonPrimitive("single_word" in o), "lstrip" to JsonPrimitive("lstrip" in o), "rstrip" to JsonPrimitive("rstrip" in o),
                    "normalized" to JsonPrimitive("normalized" in o), "special" to JsonPrimitive(false))) }),
            "normalizer" to JsonObject(mapOf("type" to JsonPrimitive(normalizer))),
            "pre_tokenizer" to JsonObject(mapOf("type" to JsonPrimitive("Sequence"), "pretokenizers" to JsonArray(listOf(
                JsonObject(mapOf("type" to JsonPrimitive("Split"), "pattern" to JsonObject(mapOf("Regex" to JsonPrimitive(pattern))), "behavior" to JsonPrimitive("Isolated"), "invert" to JsonPrimitive(false))),
                JsonObject(mapOf("type" to JsonPrimitive("ByteLevel"), "add_prefix_space" to JsonPrimitive(false), "trim_offsets" to JsonPrimitive(false), "use_regex" to JsonPrimitive(false))),
            )))),
            "model" to JsonObject(mapOf("type" to JsonPrimitive("BPE"), "dropout" to kotlinx.serialization.json.JsonNull, "unk_token" to kotlinx.serialization.json.JsonNull,
                "continuing_subword_prefix" to JsonPrimitive(""), "end_of_word_suffix" to JsonPrimitive(""), "fuse_unk" to JsonPrimitive(false), "byte_fallback" to JsonPrimitive(false),
                "ignore_merges" to JsonPrimitive(ignoreMerges), "vocab" to JsonObject(vocab.mapValues { JsonPrimitive(it.value) }),
                "merges" to JsonArray(merges.mapIndexed { i, (a, b) -> if (i % 2 == 0) JsonPrimitive("$a $b") else JsonArray(listOf(JsonPrimitive(a), JsonPrimitive(b))) }))),
        ))
        return o.toString()
    }

    private fun tok(json: String) = Qwen3Tokenizer.fromTokenizerJson(json, sha(json.toByteArray()))

    /** Merges for common English / Chinese pieces of the byte alphabet (Ġ = space byte). */
    private val merges: List<Pair<String, String>> by lazy {
        val sp = bc(0x20)
        val zh = "中文".toByteArray(Charsets.UTF_8).map { bc(it.toInt() and 0xff) }
        listOf("t" to "h", "th" to "e", sp to "the", "i" to "n", "in" to "g", "e" to "r", sp to "t", "a" to "b", "b" to "c", "a" to "a", zh[0] to zh[1], (zh[0] + zh[1]) to zh[2],
            zh[3] to zh[4], (zh[3] + zh[4]) to zh[5], "'" to "s", sp to "a")
    }

    @Test fun preTokenizerScannerEqualsTheRegexEngine() {
        // code points both the JDK and our Unicode tables classify the same way (the JDK's Unicode version lags ours)
        val candidates = (0x20..0x7E) + listOf(0x09, 0x0A, 0x0D, 0x0B, 0x0C, 0x85, 0xA0, 0x3000, 0x2028, 0x2029, 0x202F, 0x200D, 0x200B, 0xFEFF, 0x0301, 0x17F, 0xE9, 0xC9, 0xDF) +
            (0x4E00..0x4E40) + (0x3041..0x3060) + (0xAC00..0xAC20) + (0x0410..0x0450) + (0x0660..0x0669) + (0xFF01..0xFF20) + (0x3001..0x3011) + listOf(0x2160, 0x00B2, 0x2026, 0x2014, 0x1F600, 0x1F44D, 0x1F3FD, 0x20000)
        val pool = candidates.filter { cp ->
            val jl = Character.isLetter(cp); val jn = Character.getType(cp).let { it == Character.DECIMAL_DIGIT_NUMBER.toInt() || it == Character.LETTER_NUMBER.toInt() || it == Character.OTHER_NUMBER.toInt() }
            jl == isLetterCp(cp) && jn == isNumberCp(cp)
        }
        assertTrue(pool.size > 300)
        val re = Pattern.compile(Qwen3Tokenizer.SPLIT_PATTERN, Pattern.UNICODE_CHARACTER_CLASS)
        val t = tok(synthetic(merges))
        val rnd = Random(20261121)
        val fixed = listOf("Hello world", " Hello  world ", "  abc", "a\n\nb", " \n x", "x\r\n\r\n  y", "I'm here, aren't you? It'S 'LL 'Ve", "'s's'", "，中文", "2026年11月",
            "a  \t b", "tab\tend\t", "end with spaces   ", "\u3000中文\u3000", "e\u0301", "😀👍🏽", "..!!??", " (x)", "\n", "", "ſ'ſ")
        val samples = fixed + List(3000) { buildString { repeat(rnd.nextInt(1, 40)) { appendCodePoint(pool[rnd.nextInt(pool.size)]) } } }
        for (s in samples) {
            val m = re.matcher(s); val want = ArrayList<String>()
            var at = 0
            while (at < s.length && m.find(at) && m.start() == at && m.end() > at) { want.add(s.substring(m.start(), m.end())); at = m.end() }
            assertEquals("regex must tile '$s'", s.length, at)
            assertEquals("pieces of '${s.codePoints().toArray().joinToString(" ") { "%x".format(it) }}'", want, t.pieces(s))
        }
    }

    @Test fun bpeMergesLowestRankThenLeftmost() {
        val t = tok(synthetic(listOf("b" to "c", "a" to "b", "a" to "a")))
        fun ids(s: String) = t.encode(s).map { t.decode(intArrayOf(it)) }
        assertEquals("rank 0 (b c) beats rank 1 (a b)", listOf("a", "bc"), ids("abc"))
        assertEquals("ties: the leftmost pair first", listOf("aa", "a"), ids("aaa"))
        assertEquals(listOf("aa", "aa"), ids("aaaa"))
    }

    @Test fun byteAlphabetRoundTripAndAddedTokens() {
        val t = tok(synthetic(merges))
        val sp = t.encode(" the")
        assertEquals(1, sp.size)
        assertEquals(listOf(t.addedTokenId("<|im_start|>")!!), t.encode("<|im_start|>").toList())
        val mixed = t.encode("a<|endoftext|>b<think>")
        assertEquals(t.addedTokenId("<|endoftext|>"), mixed[1]); assertEquals(t.addedTokenId("<think>"), mixed.last())
        val rnd = Random(7)
        val pool = (0x20..0x7E).toList() + listOf(0x0A, 0x09, 0x3000, 0xA0, 0x4E2D, 0x6587, 0x1F600, 0x0301, 0x65, 0xFF01, 0x2028)
        val specials = listOf("<|endoftext|>", "<|im_start|>", "<think>")
        repeat(2000) {
            val s = buildString { repeat(rnd.nextInt(0, 30)) { if (rnd.nextInt(20) == 0) append(specials[rnd.nextInt(specials.size)]) else appendCodePoint(pool[rnd.nextInt(pool.size)]) } }
            assertEquals(Normalizer.normalize(s, Normalizer.Form.NFC), t.decode(t.encode(s)))
        }
        assertEquals("NFC first", t.encode("é").toList(), t.encode("e\u0301").toList())
        assertEquals("an unpaired surrogate reads as U+FFFD", t.encode("\uFFFD").toList(), t.encode("\uD800").toList())
    }

    @Test fun ignoreMergesEmitsWholeTokens() {
        val plain = tok(synthetic(listOf("a" to "b"), extraVocab = listOf("abc")))
        val whole = tok(synthetic(listOf("a" to "b"), extraVocab = listOf("abc"), ignoreMerges = true))
        assertEquals(2, plain.encode("abc").size)
        assertEquals(1, whole.encode("abc").size)
    }

    @Test fun compactFileRoundTrip() {
        val json = synthetic(merges)
        val t = tok(json)
        val buf = ByteArrayOutputStream().also { t.writeCompact(it) }.toByteArray()
        val u = Qwen3Tokenizer.load(ByteArrayInputStream(buf))
        assertEquals(t.sourceSha256, u.sourceSha256); assertEquals(sha(json.toByteArray()), u.sourceSha256)
        for (s in listOf("the thing", "中文中文 the", "a<|im_start|>b", "aab bc", "")) assertArrayEquals(t.encode(s), u.encode(s))
    }

    @Test fun refusesOtherPipelines() {
        assertThrows(IllegalArgumentException::class.java) { tok(synthetic(merges, normalizer = "NFKC")) }
        assertThrows(IllegalArgumentException::class.java) { tok(synthetic(merges, pattern = "\\s+")) }
    }

    /**
     * Added-token options as tokenizers' AddedVocabulary.find_matches applies them (BidirLM's tokenizer.json has
     * `<|mask|>` 151663 with lstrip = true, which the parser used to refuse). Expected ids are built from the pieces tokenizers
     * would cut: the swallowed whitespace is not encoded at all.
     */
    @Test fun addedTokenOptionsFollowTokenizers() {
        val t = tok(synthetic(merges, extraAdded = listOf("<|mask|>" to setOf("lstrip"), "<R>" to setOf("rstrip"), "<W>" to setOf("single_word"), "é" to setOf("normalized"), "<B>" to setOf("lstrip", "rstrip"))))
        fun e(s: String) = t.encode(s).toList()
        val mask = t.addedTokenId("<|mask|>")!!; val r = t.addedTokenId("<R>")!!; val w = t.addedTokenId("<W>")!!; val acc = t.addedTokenId("é")!!; val b = t.addedTokenId("<B>")!!
        // lstrip: the whitespace run before the token goes into it, never past the previous match
        assertEquals(e("a") + mask + e(" b"), e("a <|mask|> b"))
        assertEquals(e("a") + mask, e("a \t\u3000<|mask|>"))
        assertEquals(listOf(mask), e("   <|mask|>"))
        assertEquals(listOf(t.addedTokenId("<|im_start|>")!!, mask), e("<|im_start|>  <|mask|>"))
        // rstrip: the whitespace after it
        assertEquals(e("a ") + r + e("x"), e("a <R>  \nx"))
        assertEquals(e("a ") + r, e("a <R>   "))
        // both
        assertEquals(e("x") + b + e("y"), e("x  <B>  y"))
        // single_word: only when no word character touches it; otherwise it is ordinary text
        assertEquals(e("a ") + w + e(" b"), e("a <W> b"))
        assertEquals(listOf(w), e("<W>"))
        val glued = t.encode("a<W>").toList()
        assertTrue("touching a word char: not the token", w !in glued)
        assertTrue(w !in e("<W>b") && w !in e("é<W>") && w in e("-<W>-"))
        // normalized: matched on the NFC text of the segments left by the raw pass
        assertEquals(e("a") + acc + e("b"), e("ae\u0301b"))
        assertEquals(e("a") + acc + e("b"), e("a\u00e9b"))
        // the compact file keeps the options
        val u = Qwen3Tokenizer.load(ByteArrayInputStream(ByteArrayOutputStream().also { t.writeCompact(it) }.toByteArray()))
        for (s in listOf("a <|mask|> b", "a <R>  x", "x  <B>  y", "a<W>", " <W> ", "ae\u0301b", "<|im_start|> <|mask|>")) assertArrayEquals(t.encode(s), u.encode(s))
    }

    /** A version-1 compact file (no option bytes) still loads, with no options. */
    @Test fun compactVersionOneStillLoads() {
        val t = tok(synthetic(merges))
        val v2 = ByteArrayOutputStream().also { t.writeCompact(it) }.toByteArray()
        // v1 = v2 without the trailing option byte of each added token and with version 1
        val d = java.io.DataInputStream(ByteArrayInputStream(v2))
        val out = ByteArrayOutputStream(); val o = java.io.DataOutputStream(out)
        o.writeInt(d.readInt()); d.readInt(); o.writeInt(1)
        val sha = ByteArray(32).also { d.readFully(it) }; o.write(sha)
        val size = d.readInt(); o.writeInt(size); o.writeInt(d.readInt())
        repeat(256) { o.writeInt(d.readInt()) }
        repeat(size + 1) { o.writeInt(d.readInt()) }
        val nb = d.readInt(); o.writeInt(nb); o.write(ByteArray(nb).also { d.readFully(it) })
        val nm = d.readInt(); o.writeInt(nm); repeat(nm * 3) { o.writeInt(d.readInt()) }
        val na = d.readInt(); o.writeInt(na)
        repeat(na) { o.writeInt(d.readInt()); val l = d.readInt(); o.writeInt(l); o.write(ByteArray(l).also { d.readFully(it) }); o.writeBoolean(d.readBoolean()); d.readUnsignedByte() }
        o.flush()
        val u = Qwen3Tokenizer.load(ByteArrayInputStream(out.toByteArray()))
        for (s in listOf("the thing", "a<|im_start|>b")) assertArrayEquals(t.encode(s), u.encode(s))
    }

    /** bakeoff_common.encode_items: <|im_start|> + per sentence (tokens + \n) + <|endoftext|>; markers = the \n positions; truncation. */
    @Test fun encoderLayoutAndTruncation() {
        val t = tok(synthetic(merges))
        val nl = t.encode("\n").single()
        val e = Qwen3Encoder(t, imStart = t.addedTokenId("<|im_start|>")!!, eot = t.addedTokenId("<|endoftext|>")!!, nl = nl, maxLen = 2048)
        val s = listOf("(no headline)", "the thing", "中文")
        val r = e.encode(s)
        val toks = s.map { t.encode(it) }
        val want = listOf(e.imStart) + toks.flatMap { it.toList() + nl } + e.eot
        assertEquals(want, r.ids.toList())
        assertEquals(listOf(toks[0].size + 1, toks[0].size + toks[1].size + 2, toks[0].size + toks[1].size + toks[2].size + 3), r.starts.toList())
        assertTrue(r.starts.all { r.ids[it] == nl }); assertEquals(2 + toks.sumOf { it.size + 1 }, r.fullLen); assertEquals(false, r.truncated)
        // a limit inside sentence 1: the sentence keeps its first tokens and gets its marker; the rest is dropped
        val lim = toks[0].size + 2 + 3 + 1 // im_start + s0 + nl + 3 tokens of s1 + its nl ... + eot
        val c = Qwen3Encoder(t, e.imStart, e.eot, nl, maxLen = lim).encode(s)
        assertTrue(c.truncated); assertEquals(lim, c.ids.size); assertEquals(2, c.starts.size); assertEquals(nl, c.ids[c.starts[1]]); assertEquals(e.eot, c.ids.last())
        assertEquals(toks[1].take(lim - 1 - (toks[0].size + 2) - 1), c.ids.toList().subList(toks[0].size + 2, c.starts[1]))
    }

    // ------------------------------------------------------------------------------------------------ real files (job app01)
    private val local = File(FreeTierFixtures.local, "bidirlm")

    /** Writes the compact file for the APK when CF_QWEN3_BIN_OUT is set (from local/bidirlm/tokenizer.json). */
    @Test fun buildCompactFileWhenAsked() {
        val out = System.getenv("CF_QWEN3_BIN_OUT")
        val src = File(local, "tokenizer.json")
        assumeTrue("CF_QWEN3_BIN_OUT not set or $src absent", out != null && src.isFile)
        val bytes = src.readBytes()
        val t = Qwen3Tokenizer.fromTokenizerJson(String(bytes, Charsets.UTF_8), sha(bytes))
        File(out!!).outputStream().use { t.writeCompact(it) }
        println("wrote $out: ${File(out).length()} bytes, $t")
    }

    @Test fun realTokenizerMatchesPython() {
        val src = File(local, "tokenizer.json"); val gold = File(local, "tok-golden.jsonl")
        assumeTrue("job app01 output absent: $src / $gold", src.isFile && gold.isFile)
        val bytes = src.readBytes()
        val t0 = System.nanoTime()
        val t = Qwen3Tokenizer.fromTokenizerJson(String(bytes, Charsets.UTF_8), sha(bytes))
        val buf = ByteArrayOutputStream().also { t.writeCompact(it) }.toByteArray()
        val u = Qwen3Tokenizer.load(ByteArrayInputStream(buf))
        println("qwen3 tokenizer from json ${(System.nanoTime() - t0) / 1_000_000} ms, compact ${buf.size} bytes, $u")
        var n = 0; val bad = ArrayList<String>()
        for (o in FreeTierFixtures.jsonl(gold)) {
            val text = o["text"]!!.jsonPrimitive.content
            val want = o["ids"]!!.jsonArray.map { it.jsonPrimitive.int }
            val got = u.encode(text).toList()
            if (got != want) bad.add("#${o["i"]} ${text.take(40)}: got ${got.take(20)} want ${want.take(20)}")
            n++
        }
        println("qwen3 tokenizer: ${n - bad.size}/$n identical")
        assertTrue("${bad.size} differ:\n" + bad.take(8).joinToString("\n"), bad.isEmpty())
        val enc = File(local, "enc-golden.jsonl")
        if (enc.isFile) {
            val probe = FreeTierFixtures.json.parseToJsonElement(File(local, "probe.json").readText()).jsonObject
            val nl = probe["nl_id"]!!.jsonArray.single().jsonPrimitive.int
            var m = 0
            for (o in FreeTierFixtures.jsonl(enc)) {
                val e = Qwen3Encoder(u, u.addedTokenId("<|im_start|>")!!, u.addedTokenId("<|endoftext|>")!!, nl, o["max_len"]!!.jsonPrimitive.int)
                    .encode(o["sentences"]!!.jsonArray.map { it.jsonPrimitive.content })
                assertEquals(o["ids"]!!.jsonArray.map { it.jsonPrimitive.int }, e.ids.toList())
                assertEquals(o["starts"]!!.jsonArray.map { it.jsonPrimitive.int }, e.starts.toList())
                m++
            }
            println("qwen3 encode_items: $m identical")
        }
    }
}

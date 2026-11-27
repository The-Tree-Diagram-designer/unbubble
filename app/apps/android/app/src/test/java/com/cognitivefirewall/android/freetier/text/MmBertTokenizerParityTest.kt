package com.cognitivefirewall.android.freetier.text

import com.cognitivefirewall.android.freetier.text.FreeTierFixtures.ints
import com.cognitivefirewall.android.freetier.text.FreeTierFixtures.jsonl
import com.cognitivefirewall.android.freetier.text.FreeTierFixtures.str
import com.cognitivefirewall.android.freetier.text.FreeTierFixtures.strings
import java.io.File
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * The tokenizer + encoder against the Python reference (scripts/ondevice/tok_golden.py on a GPU workstation: transformers 5.22.0,
 * tokenizers 0.23.3). Needs the git-ignored compact tokenizer (scripts/ondevice/build-tokenizer-bin.mjs); skips without it.
 */
class MmBertTokenizerParityTest {
    companion object {
        private var tok: MmBertTokenizer? = null

        @BeforeClass
        @JvmStatic
        fun load() {
            val f = FreeTierFixtures.tokenizerBin
            if (!f.isFile) return
            val rt = Runtime.getRuntime()
            System.gc()
            val before = rt.totalMemory() - rt.freeMemory()
            val t0 = System.nanoTime()
            val t = f.inputStream().use { MmBertTokenizer.load(it) }
            val ms = (System.nanoTime() - t0) / 1e6
            System.gc()
            val after = rt.totalMemory() - rt.freeMemory()
            println("tokenizer load ${"%.0f".format(ms)} ms (cold JVM), retained heap ~${(after - before) / (1 shl 20)} MiB, file ${f.length()} bytes")
            tok = t
        }

        fun tokenizer(): MmBertTokenizer {
            assumeTrue("tokenizer bin absent: ${FreeTierFixtures.tokenizerBin}", tok != null)
            return tok!!
        }
    }

    @Test
    fun builtFromThePinnedTokenizerJson() {
        val t = tokenizer()
        assertEquals("197d4cc5406ee12cc50c8b5511f2393cc32d9db321545979ce041c1199178356", t.sourceSha256)
        assertEquals(256000, t.vocabSize)
        val e = MmBertEncoder(t)
        assertEquals(listOf(2, 1, 7), listOf(e.clsId, e.sepId, e.sentId))
    }

    @Test
    fun syntheticTextsMatchPython() {
        val t = tokenizer()
        val texts = FreeTierFixtures.read("synthetic-texts.json").jsonObject["texts"]!!.strings()
        val want = FreeTierFixtures.read("tok-golden-synthetic.json").jsonObject["ids"]!!.jsonArray
        assertEquals(texts.size, want.size)
        val bad = texts.indices.mapNotNull { i ->
            val got = t.encode(texts[i])
            val w = want[i].ints()
            if (!got.contentEquals(w)) "#$i ${texts[i].take(50)}: got ${got.take(30)} want ${w.take(30)}" else null
        }
        println("synthetic tokenizer: ${texts.size - bad.size}/${texts.size} identical")
        if (bad.isNotEmpty()) throw AssertionError("${bad.size} differ:\n" + bad.take(5).joinToString("\n"))
    }

    @Test
    fun localDevItemsMatchEncodeItems() {
        val t = tokenizer()
        val gold = File(FreeTierFixtures.local, "tok-golden-dev.json")
        val dev = File(FreeTierFixtures.local, "student02-dev.jsonl")
        assumeTrue("local fixture absent: $gold / $dev", gold.isFile && dev.isFile)
        val g = FreeTierFixtures.json.parseToJsonElement(gold.readText()).jsonObject
        assertEquals(2048, g["max_len"]!!.jsonPrimitive.int)
        assertEquals(7, g["sent_id"]!!.jsonPrimitive.int)
        val want = g["items"]!!.jsonArray.map { it.jsonObject }
        val items = jsonl(dev).toList()
        assertEquals(want.size, items.size)
        val enc = MmBertEncoder(t, maxLen = 2048)
        val bad = ArrayList<String>()
        val times = ArrayList<Double>()
        repeat(2) { _ -> items.forEach { enc.encode(it["sentences"]!!.strings()) } } // warm-up (JIT)
        for ((k, it) in items.withIndex()) {
            val sents = it["sentences"]!!.strings()
            val t0 = System.nanoTime()
            val e = enc.encode(sents)
            times.add((System.nanoTime() - t0) / 1e6)
            val w = want[k]
            val same = it["id"].str() == w["id"].str() && e.ids.contentEquals(w["ids"]!!.ints()) && e.starts.contentEquals(w["starts"]!!.ints()) &&
                e.truncated == w["truncated"]!!.jsonPrimitive.boolean && e.fullLen == w["full_len"]!!.jsonPrimitive.int && e.nSent == w["n_sent"]!!.jsonPrimitive.int
            if (!same) bad.add(it["id"].str()!!)
        }
        val fl = want.map { it["full_len"]!!.jsonPrimitive.int }
        val sorted = times.sorted()
        fun pct(p: Double) = sorted[((sorted.size - 1) * p).toInt()]
        val longIdx = fl.indices.filter { fl[it] >= 1500 }
        println(
            "dev encode_items: ${items.size - bad.size}/${items.size} identical; truncated ${want.count { it["truncated"]!!.jsonPrimitive.boolean }}; " +
                "tokenize+encode ms p50 ${"%.3f".format(pct(0.5))} p90 ${"%.3f".format(pct(0.9))} p99 ${"%.3f".format(pct(0.99))} max ${"%.3f".format(sorted.last())}; " +
                "posts >= 1500 full tokens: ${longIdx.size}, their mean ${"%.2f".format(longIdx.map { times[it] }.average())} ms",
        )
        if (bad.isNotEmpty()) throw AssertionError("${bad.size} dev items differ: ${bad.take(5)}")
    }

    @Test
    fun longPostTiming() {
        val t = tokenizer()
        val texts = FreeTierFixtures.read("synthetic-texts.json").jsonObject["texts"]!!.strings().takeLast(3)
        val enc = MmBertEncoder(t)
        for (text in texts) {
            val sents = Sentences.sentencesOf(null, text)
            repeat(20) { enc.encode(sents) }
            val n = 20
            val t0 = System.nanoTime()
            var e: EncodedPost? = null
            repeat(n) { e = enc.encode(sents) }
            val ms = (System.nanoTime() - t0) / 1e6 / n
            val whole = System.nanoTime().let { s -> t.encode(text); (System.nanoTime() - s) / 1e6 }
            println("long synthetic post: ${text.length} chars, ${sents.size} sentences, full_len ${e!!.fullLen}, encode ${"%.2f".format(ms)} ms; whole text as one string ${"%.2f".format(whole)} ms")
        }
        // worst cases for BPE: one 20,000-character piece without any "▁" (CJK run, one repeated letter, mixed run)
        val cjk = texts[1].filter { it.code in 0x4E00..0x9FFF }.repeat(3).take(20000)
        for ((name, s) in listOf("CJK run" to cjk, "aaaa run" to "a".repeat(20000), "mixed run" to (cjk.take(10000) + "x9".repeat(5000)))) {
            repeat(5) { t.encode(s) }
            val t0 = System.nanoTime()
            val ids = t.encode(s)
            println("single piece $name: ${s.length} chars -> ${ids.size} tokens in ${"%.2f".format((System.nanoTime() - t0) / 1e6)} ms")
        }
    }
}

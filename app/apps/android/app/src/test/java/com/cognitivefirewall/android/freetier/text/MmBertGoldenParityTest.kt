package com.cognitivefirewall.android.freetier.text

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Layer-1 tokenizer + encoder against job app01's goldens (~4,000 synthetic texts + 800 encode_items rows per tokenizer, written
 * by transformers / tokenizers on a GPU workstation), for mmBERT-small AND mmBERT-base (STUDENT-05's primary layer 1: is its tokenizer the
 * one MmBertTokenizer was ported for?). Reads the git-ignored local/mmbert-<arm>/ (tokenizer.json, probe.json, tok-golden.jsonl,
 * enc-golden.jsonl from the job; tokenizer.bin built locally with `node scripts/ondevice/build-tokenizer-bin.mjs
 * local/mmbert-<arm>/tokenizer.json local/mmbert-<arm>/tokenizer.bin`). Skips without them.
 */
class MmBertGoldenParityTest {
    private fun check(arm: String) {
        val d = File(FreeTierFixtures.local, "mmbert-$arm")
        val bin = File(d, "tokenizer.bin"); val gold = File(d, "tok-golden.jsonl")
        assumeTrue("job app01 output / bin absent in $d", bin.isFile && gold.isFile)
        val tok = bin.inputStream().use { MmBertTokenizer.load(it) }
        println("mmbert-$arm: tokenizer.json sha256 ${tok.sourceSha256} (MmBertTokenizer was ported against 197d4cc5...)")
        var n = 0; val bad = ArrayList<String>()
        for (o in FreeTierFixtures.jsonl(gold)) {
            val text = o["text"]!!.jsonPrimitive.content
            val want = o["ids"]!!.jsonArray.map { it.jsonPrimitive.int }
            val got = tok.encode(text).toList()
            if (got != want) bad.add("#${o["i"]} ${text.take(40)}: got ${got.take(20)} want ${want.take(20)}")
            n++
        }
        println("mmbert-$arm tokenizer: ${n - bad.size}/$n identical")
        assertTrue("${bad.size} differ:\n" + bad.take(8).joinToString("\n"), bad.isEmpty())
        val enc = File(d, "enc-golden.jsonl")
        if (!enc.isFile) return
        var m = 0
        for (o in FreeTierFixtures.jsonl(enc)) {
            val e = MmBertEncoder(tok, o["max_len"]!!.jsonPrimitive.int).encode(o["sentences"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertEquals(o["ids"]!!.jsonArray.map { it.jsonPrimitive.int }, e.ids.toList())
            assertEquals(o["starts"]!!.jsonArray.map { it.jsonPrimitive.int }, e.starts.toList())
            assertEquals(o["truncated"]!!.jsonPrimitive.content.toBoolean(), e.truncated)
            m++
        }
        println("mmbert-$arm encode_items: $m identical")
    }

    @Test fun small() = check("small")
    @Test fun base() = check("base")
}

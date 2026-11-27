package com.cognitivefirewall.android.freetier.law

import com.cognitivefirewall.android.freetier.text.Post
import com.cognitivefirewall.android.freetier.text.Presplit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Parity of the Kotlin G2.1 compilation splitter with the JS reference (compilation-split.mjs, g21-split-1.1; the clause
 * of law v3.22 .. the launch law v3.33). Golden:
 * tools/ondevice-law/split-golden-11.mjs -> src/test/resources/freetier/split-golden.jsonl.gz (invented texts only: the
 * hand-written traps and positives and the seeded generator of scripts/ondevice/split-synthetic.mjs, every post the
 * reference's own tests split, and a seeded generator of the 1.1 shapes: digest cues, weak item numbers, collection titles,
 * closing subheadings, credit lines, label columns without a title cue).
 * Line 1 is the meta (version, reference sha256 and commit, the regex sources); every other line must give the same split
 * result JSON (reason strings, offsets, background, per-item end_confirmed), the same G2.1 units and the same law v3.22
 * composition (G2.1 first, then the pre-split, else whole). The training-pool golden (local/, git-ignored) runs when present.
 */
class CompilationSplitterParityTest {
    data class Report(val total: Int, val mismatches: Int, val splits: Int, val bySrc: Map<String, Int>, val examples: List<String>) {
        override fun toString() = "total=$total splits=$splits mismatches=$mismatches bySrc=$bySrc"
    }

    private fun str(e: JsonElement?): String? = if (e == null || e is JsonNull) null else e.jsonPrimitive.content

    private fun replay(input: InputStream): Report {
        var total = 0; var bad = 0; var splits = 0
        val bySrc = sortedMapOf<String, Int>(); val examples = ArrayList<String>()
        GZIPInputStream(input).bufferedReader(Charsets.UTF_8).useLines { lines ->
            var first = true
            for (line in lines) {
                if (line.isBlank()) continue
                val rec = Json.parseToJsonElement(line).jsonObject
                if (first) {
                    first = false
                    val meta = rec["meta"]!!.jsonObject
                    assertEquals(CompilationSplitter.VERSION, str(meta["splitter"]))
                    assertEquals(CompilationSplitter.LAW_STAMP, str(meta["law"]))
                    assertEquals(CompilationSplitter.LAW_SHA256, str(meta["law_sha256"]))
                    assertEquals("golden made from another reference", CompilationSplitter.SOURCE_SHA256, str(meta["source_sha256"]))
                    assertEquals(false, meta["source_dirty"]?.jsonPrimitive?.booleanOrNull)
                    val rx = meta["rx"]!!.jsonObject
                    assertEquals(rx.keys.toList(), CompilationSplitter.RX.keys.toList())
                    for ((k, v) in rx) assertEquals("regex source $k", str(v), CompilationSplitter.RX[k])
                    assertEquals(Presplit.SOURCE_SHA256, str(meta["presplit"]!!.jsonObject["sha256"]))
                    continue
                }
                total++
                val src = str(rec["src"])!!
                bySrc.merge(src, 1, Int::plus)
                val inp = rec["input"]!!.jsonObject
                val text = str(inp["text"]); val headline = str(inp["headline"]); val lang = str(inp["lang"])
                val ec = inp["end_confirmed"]?.let { if (it is JsonNull) null else it.jsonPrimitive.booleanOrNull }
                val r = CompilationSplitter.split(text, ec, headline, lang)
                if (r.split) splits++
                val problems = ArrayList<String>()
                if (r.toJson() != rec["out"]) problems.add("out: expected ${rec["out"].toString().take(600)}\n   actual ${r.toJson().toString().take(600)}")
                // the G2.1 units (id, headline = headline + background, text, end_confirmed, piece)
                val post = Post(id = "$src-${bySrc.getValue(src) - 1}", lang = lang, headline = headline, text = text) // the generator numbers posts per src
                if (r.split) {
                    val units = CompilationSplitter.units(post, r)
                    val got = JsonArray(
                        units.mapIndexed { k, u ->
                            JsonObject(
                                mapOf(
                                    "id" to JsonPrimitive(u.id), "headline" to JsonPrimitive(u.headline), "text" to JsonPrimitive(u.text),
                                    "end_confirmed" to (r.items[k].endConfirmed?.let { JsonPrimitive(it) } ?: JsonNull),
                                    "piece" to JsonObject(mapOf("k" to JsonPrimitive(u.piece!!.k), "n" to JsonPrimitive(u.piece!!.n), "of" to JsonPrimitive(u.piece!!.of), "kind" to JsonPrimitive(u.piece!!.kind), "splitter" to JsonPrimitive(CompilationSplitter.VERSION))),
                                ),
                            )
                        },
                    )
                    if (got != rec["units"]) problems.add("units differ: ${got.toString().take(300)}")
                } else if (rec.containsKey("units")) problems.add("units present for a non-split")
                // law v3.22 composition: G2.1 first, then presplit-md60 v2, else the whole post
                val by = if (r.split) "g21" else if (Presplit.presplit(post).split) "presplit" else "whole"
                if (by != str(rec["by"])) problems.add("by: expected ${str(rec["by"])} actual $by")
                if (problems.isNotEmpty()) {
                    bad++
                    if (examples.size < 6) examples.add("[$src] text=${text?.take(200)}\n  ${problems.joinToString("\n  ")}")
                }
            }
        }
        return Report(total, bad, splits, bySrc, examples)
    }

    @Test fun committedGoldenIsIdentical() {
        val r = replay(javaClass.classLoader!!.getResourceAsStream("freetier/split-golden.jsonl.gz") ?: error("split-golden.jsonl.gz missing"))
        println("G2.1 splitter parity (committed golden): $r")
        assertTrue("golden too small: $r", r.total > 3000 && r.splits > 300)
        assertEquals("mismatches:\n${r.examples.joinToString("\n")}", 0, r.mismatches)
    }

    @Test fun poolGoldenIsIdenticalWhenPresent() {
        val f = sequenceOf("", "app/", "apps/android/app/").map { File(it + "src/test/resources/freetier/local/split-golden-pool.jsonl.gz") }.firstOrNull { it.isFile }
        assumeTrue("local training-pool golden absent", f != null)
        val r = replay(f!!.inputStream())
        println("G2.1 splitter parity (local training-pool golden): $r")
        assertEquals("mismatches:\n${r.examples.joinToString("\n")}", 0, r.mismatches)
    }

    @Test fun appliesFromLawV322() {
        assertTrue(CompilationSplitter.appliesTo("v3.22"))
        assertTrue(CompilationSplitter.appliesTo("v3.33"))
        assertFalse(CompilationSplitter.appliesTo("v3.21"))
        assertEquals(listOf("v3.22", "v3.33"), (LawProgram.MODES.keys + LawProgram118.MODES.keys).filter { CompilationSplitter.appliesTo(it) })
        assertEquals("g21-split-1.1", CompilationSplitter.VERSION)
    }

    @Test fun offsetsAreUtf16AndFullWidthDigitsNumberItems() {
        val emoji = 0x1F600
        val e = String(Character.toChars(emoji))
        val text = listOf("今日要闻 $e", "１．${e}某地新建的跨江大桥今天正式通车，过江时间从四十分钟缩短到十分钟以内。", "２．某市启动老旧小区改造工程$e，今年计划完成一百个小区的管网和外立面更新。").joinToString("\r\n")
        val r = CompilationSplitter.split(text, false)
        assertTrue(r.reason, r.split)
        assertEquals("marker:arabic", r.mode)
        for (it in r.items) assertEquals(it.text, text.substring(it.start, it.end))
        assertEquals(text.indexOf("１．"), r.items[0].start)
        assertEquals(listOf(true, false), r.items.map { it.endConfirmed })
        assertEquals(3, CompilationSplitter.len("a${e} b"))
    }
}

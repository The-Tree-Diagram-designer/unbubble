package com.cognitivefirewall.android.freetier.text

import com.cognitivefirewall.android.freetier.text.FreeTierFixtures.jsonl
import com.cognitivefirewall.android.freetier.text.FreeTierFixtures.post
import com.cognitivefirewall.android.freetier.text.FreeTierFixtures.presplitJson
import com.cognitivefirewall.android.freetier.text.FreeTierFixtures.str
import com.cognitivefirewall.android.freetier.text.FreeTierFixtures.strings
import java.io.File
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Sentences + pre-split against the JS reference (golden from scripts/ondevice/gen-text-golden.mjs, node v24):
 * the committed synthetic fixture always, the local-only real-post fixtures when present.
 */
class TextFrontEndParityTest {
    private fun <T> report(name: String, total: Int, bad: List<T>) {
        println("$name: ${total - bad.size}/$total identical")
        if (bad.isNotEmpty()) throw AssertionError("$name: ${bad.size}/$total differ; first: ${bad.take(3).joinToString("\n")}")
    }

    @Test
    fun goldenMatchesTheJsSourcesThisPortIsPinnedTo() {
        val src = FreeTierFixtures.read("text-golden.json").jsonObject["sources"]!!.jsonObject
        assertEquals(Sentences.SOURCE_SHA256, src["sentences"]!!.jsonObject["sha256"].str())
        assertEquals(Presplit.SOURCE_SHA256, src["presplit"]!!.jsonObject["sha256"].str())
        assertEquals(Presplit.VERSION, src["presplit"]!!.jsonObject["version"].str())
    }

    @Test
    fun syntheticSentences() {
        val texts = FreeTierFixtures.read("synthetic-texts.json").jsonObject["texts"]!!.strings()
        val g = FreeTierFixtures.read("text-golden.json").jsonObject
        val split = g["split_sentences"]!!.jsonArray
        val bad = texts.indices.mapNotNull { i ->
            val got = Sentences.splitSentences(texts[i])
            val want = split[i].strings()
            if (got != want) "#$i ${texts[i].take(60)}: got $got want $want" else null
        }
        report("synthetic splitSentences", texts.size, bad)
        val posts = g["posts"]!!.jsonArray.map { post(it.jsonObject) }
        val of = g["sentences_of"]!!.jsonArray
        val bad2 = posts.indices.mapNotNull { i -> Sentences.sentencesOf(posts[i]).takeIf { it != of[i].strings() }?.let { "${posts[i].id}: $it" } }
        report("synthetic sentencesOf", posts.size, bad2)
    }

    @Test
    fun syntheticPresplit() {
        val g = FreeTierFixtures.read("text-golden.json").jsonObject
        val posts = g["posts"]!!.jsonArray.map { post(it.jsonObject) }
        val want = g["presplit"]!!.jsonArray
        val bad = posts.indices.mapNotNull { i ->
            val got = presplitJson(Presplit.presplit(posts[i]))
            if (got != want[i]) "${posts[i].id}: got $got\nwant ${want[i]}" else null
        }
        report("synthetic presplit", posts.size, bad)
        assertEquals(13, want.count { it.jsonObject["split"].str() == "true" })
    }

    @Test
    fun localPosts() {
        val f = File(FreeTierFixtures.local, "text-golden-posts.jsonl")
        assumeTrue("local fixture absent: $f", f.isFile)
        var n = 0
        val badSplit = ArrayList<String>()
        val badSent = ArrayList<String>()
        var pieces = 0
        for (o in jsonl(f)) {
            n++
            val p = post(o["post"]!!.jsonObject)
            val r = Presplit.presplit(p)
            if (presplitJson(r) != o["presplit"]) badSplit.add("${p.id}: ${presplitJson(r)}")
            if (Sentences.sentencesOf(p) != o["sentences_of"]!!.strings()) badSent.add(p.id)
            val ps = o["piece_sentences"]!!.jsonArray
            r.pieces.forEachIndexed { k, piece ->
                pieces++
                if (k >= ps.size || Sentences.sentencesOf(piece) != ps[k].strings()) badSent.add(piece.id)
            }
        }
        report("local presplit (fresh posts)", n, badSplit)
        report("local sentencesOf (fresh posts + their pieces)", n + pieces, badSent)
    }

    @Test
    fun localTrainingRecords() {
        val f = File(FreeTierFixtures.local, "text-golden-records.jsonl")
        assumeTrue("local fixture absent: $f", f.isFile)
        var n = 0
        val bad = ArrayList<String>()
        for (o in jsonl(f)) {
            n++
            val raw = o["raw"]!!.jsonObject
            val got = Sentences.sentencesOf(raw["headline"].str(), raw["text"].str())
            if (got != o["stored"]!!.strings()) bad.add(o["id"].str()!!)
        }
        report("local sentencesOf(raw) vs stored sentences (train + dev)", n, bad)
    }
}

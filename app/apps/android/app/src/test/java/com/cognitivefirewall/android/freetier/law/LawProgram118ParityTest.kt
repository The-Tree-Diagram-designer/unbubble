package com.cognitivefirewall.android.freetier.law

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Parity of the launch law program (law v3.33; [LawProgram118]) with its JS reference, law-program-1.18 mode 'v3.33'
 * (law-program.mjs, sha256 f2e64ef4…): the acceptance test of the port.
 * Golden: tools/ondevice-law/law-golden-v333.mjs -> src/test/resources/freetier/law-golden-v3.33.jsonl.gz (+ .meta.json with its
 * sha256): every option of every fact question, the typical-case fixtures of the JS tests, 20,000 seeded combinations of the
 * deciding facts, a seeded fuzz with every option (traces, scam traces, incidental traces, rules), MULTI-1 claims posts,
 * decideUnsure (flat, claims, targeted doubts), context-only replies, projection() of every option, invalid inputs. Every line
 * must give the same JSON tree (verdict, fact / scam channels, nudge scope, trace scope, every condition (gate) with its status,
 * reason and articles, the stakes level and item, the evidence, the trace record, cites, flags, the MULTI-1 record, the
 * decideUnsure record; projection classes) or the same error message: 100%, no tolerance.
 */
class LawProgram118ParityTest {
    private val packText = File("src/main/assets/freetier/law-pack-v3.33.json").readText()
    private val law = LawProgram118(LawPack.parse(packText))

    private fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    data class Report(val total: Int, val mismatches: Int, val bySource: Map<String, Int>, val byFn: Map<String, Int>, val errors: Int, val examples: List<String>) {
        override fun toString() = "total=$total mismatches=$mismatches errors(expected)=$errors bySource=$bySource byFn=$byFn"
    }

    @Test fun goldenIsIdentical() {
        val gz = javaClass.classLoader!!.getResourceAsStream("freetier/law-golden-v3.33.jsonl.gz")!!.readBytes()
        val meta = Json.parseToJsonElement(javaClass.classLoader!!.getResourceAsStream("freetier/law-golden-v3.33.meta.json")!!.readBytes().toString(Charsets.UTF_8)).jsonObject
        assertEquals("the golden is the file its meta names", meta["golden"]!!.jsonObject["sha256"]!!.jsonPrimitive.content, sha256(gz))
        assertEquals("golden made from another reference", law.spec.referenceSha256, meta["reference"]!!.jsonObject["sha256"]!!.jsonPrimitive.content)
        assertEquals("law-program-1.18", meta["reference"]!!.jsonObject["program"]!!.jsonPrimitive.content)
        assertEquals(law.spec.lawSha256, meta["law"]!!.jsonObject["sha256"]!!.jsonPrimitive.content)
        assertEquals(law.spec.lawSha256, meta["law_text"]!!.jsonObject["sha256"]!!.jsonPrimitive.content)
        assertEquals(law.pack.schemaSha256, meta["schema"]!!.jsonObject["sha256"]!!.jsonPrimitive.content)
        assertEquals("the pack is the one generated with the golden", meta["pack"]!!.jsonObject["sha256"]!!.jsonPrimitive.content, sha256(packText.toByteArray(Charsets.UTF_8)))
        val r = replay(gz)
        println("law parity v3.33 (law-program-1.18): $r")
        assertEquals(meta["golden"]!!.jsonObject["vectors"]!!.jsonPrimitive.content.toInt(), r.total)
        assertTrue("golden too small: $r", r.total > 50_000)
        for (src in listOf("fixture", "options", "pairs", "grid", "fuzz", "claims", "unsure", "targeted", "context", "projection", "invalid")) assertTrue("no $src lines", (r.bySource[src] ?: 0) > 0)
        assertTrue("grid", (r.bySource["grid"] ?: 0) >= 19_000)
        assertEquals("mismatches: ${r.examples.joinToString("\n")}", 0, r.mismatches)
    }

    @Test fun packAndProgramAreStamped() {
        assertEquals("law-program-1.18", LawProgram118.PROGRAM_VERSION)
        assertEquals("v3.33", law.mode)
        assertEquals("v3.33", LawEngine.LAUNCH_LAW)
        assertEquals("law-pack-v3.33.json", LawEngine.LAUNCH_LAW_PACK)
        assertEquals("4eb900cb4846e65bb451eb6fcad97f516858ef00f006a624486e7df7f9ce9b30", law.pack.lawSha256)
        assertEquals("law-program-1.18", law.pack.program)
        assertEquals("f2e64ef4fc3ff28742fe983a8017d2dcc9cfa0ba341c99c18bc578feb3016930", law.pack.programSourceSha256)
        assertEquals("facts-schema.v2.9.4", law.pack.schema)
        assertEquals("level_v324", law.pack.levelColumn)
        assertTrue(LawEngine.load(law.pack) is LawProgram118)
        assertTrue(LawEngine.load(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.21.json").readText())) is LawProgram)
        val d = law.decide(LawProgram118.Post.flat(factsOf("F1" to "yes", "F2" to "asserts_own", "F3" to "fact", "F5" to "none", "F6a" to "govt_misdeed", "F7" to "L_none", "F8" to "not_specific", "F9" to "none", "F10" to "none"))).toJson()
        assertEquals("nudge", d["verdict"]!!.jsonPrimitive.content)
        for (k in listOf("law", "law_base")) assertEquals("v3.33", d[k]!!.jsonPrimitive.content)
        assertEquals("facts-schema.v2.9.4", d["schema"]!!.jsonPrimitive.content)
        assertEquals("law-program-1.18", d["program"]!!.jsonPrimitive.content)
    }

    @Test fun aPackOfAnotherModeOrGuideIsRefused() {
        val wrongGuide = packText.replace("\"schema\": \"facts-schema.v2.9.4\"", "\"schema\": \"facts-schema.v2.9\"")
        assertTrue(wrongGuide != packText)
        assertThrows(IllegalArgumentException::class.java) { LawProgram118(LawPack.parse(wrongGuide)) }
        val unknown = packText.replace("\"mode\": \"v3.33\"", "\"mode\": \"v3.34\"")
        assertTrue(unknown != packText)
        assertThrows(IllegalArgumentException::class.java) { LawProgram118(LawPack.parse(unknown)) }
        assertThrows(IllegalArgumentException::class.java) { LawProgram(LawPack.parse(packText)) } // the 1.6 generation has no mode v3.33
    }

    // ------------------------------------------------------------------------------------------------ replay
    private fun replay(gz: ByteArray): Report {
        var total = 0; var bad = 0; var errs = 0
        val bySource = sortedMapOf<String, Int>(); val byFn = sortedMapOf<String, Int>(); val examples = mutableListOf<String>()
        var table: List<String> = emptyList()
        GZIPInputStream(gz.inputStream()).bufferedReader(Charsets.UTF_8).useLines { lines ->
            var n = 0
            for (line in lines) {
                if (line.isBlank()) continue
                n++
                val rec = Json.parseToJsonElement(line).jsonObject
                if (n == 1) { assertTrue(rec.containsKey("meta")); continue }
                if (n == 2) { table = rec["strings"]!!.jsonArray.map { it.jsonPrimitive.content }; continue }
                val src = rec["src"]!!.jsonPrimitive.content; val fn = rec["fn"]!!.jsonPrimitive.content
                val args = rec["args"] as JsonArray
                total++; bySource.merge(src, 1, Int::plus); byFn.merge(fn, 1, Int::plus)
                val expected: JsonElement? = rec["out"]?.let { decode(it, table) }; val expectedErr = rec["err"]?.jsonPrimitive?.content
                if (expectedErr != null) errs++
                val (actual, actualErr) = try { Pair(call(fn, args), null) } catch (e: RuntimeException) { Pair(null, e.message ?: e.toString()) }
                val same = if (expectedErr != null) actualErr == expectedErr else actualErr == null && actual == expected
                if (!same) {
                    bad++
                    if (examples.size < 8) examples.add("[$src $fn] args=${args.toString().take(500)}\n  expected=${(expectedErr ?: expected.toString()).take(1200)}\n  actual=  ${(actualErr ?: actual.toString()).take(1200)}${if (actual is JsonObject && expected is JsonObject) "\n  diff=" + diff(expected, actual).take(1500) else ""}")
                }
            }
        }
        return Report(total, bad, bySource, byFn, errs, examples)
    }

    /** The golden writes every output string as "~<base-36 index into the string table>". */
    private fun decode(e: JsonElement, table: List<String>): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { decode(it.value, table) })
        is JsonArray -> JsonArray(e.map { decode(it, table) })
        is JsonPrimitive -> if (e.isString && e.content.startsWith("~")) JsonPrimitive(table[e.content.substring(1).toInt(36)]) else e
    }

    private fun call(fn: String, args: JsonArray): JsonElement {
        if (fn == "projection") return sn(law.projection(args[0].jsonPrimitive.content, (args[1] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content))
        val post = post(args[0])
        val o = args.getOrNull(1) as? JsonObject ?: JsonObject(emptyMap())
        val trace = perClaim(o["trace"]); val inc = perClaim(o["incidental_trace"])
        val scamTrace = (o["scam_trace"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        val rules = (o["rules"] as? JsonObject)?.let { LawProgram118.Rules(truthyJson(it["doubting_forward"])) } ?: LawProgram118.Rules()
        return when (fn) {
            "decide" -> law.decide(post, trace, scamTrace, rules, inc, contextOnly = truthyJson(o["context_only"])).toJson()
            "decideUnsure" -> law.decideUnsure(post, unsure(o["unsure"]), trace, scamTrace, rules, inc).toJson()
            else -> error("fn $fn")
        }
    }

    private fun facts(o: JsonObject): Facts = Facts().apply { for ((k, v) in o) if (k != "claims") put(k, if (v is JsonNull) null else (v as? JsonPrimitive)?.content ?: v.toString()) }

    private fun post(e: JsonElement): LawProgram118.Post? {
        if (e !is JsonObject) return null
        if (!e.containsKey("claims")) return LawProgram118.Post.flat(facts(e))
        val cs = e["claims"] as? JsonArray
        return LawProgram118.Post.ofClaims(facts(e), cs?.map { (it as? JsonObject)?.let { c -> facts(c) } })
    }

    private fun perClaim(e: JsonElement?): LawProgram118.PerClaim = when (e) {
        null, is JsonNull -> LawProgram118.PerClaim.None
        is JsonArray -> LawProgram118.PerClaim.Many(e.map { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content })
        else -> LawProgram118.PerClaim.One(e.jsonPrimitive.content)
    }

    private fun unsure(e: JsonElement?): LawProgram118.Unsure {
        val o = e as? JsonObject ?: return LawProgram118.Unsure()
        val cs = o["claims"]
        return LawProgram118.Unsure(o.keys.toList(), o.containsKey("claims"), (cs as? JsonArray)?.map { (it as? JsonObject)?.keys?.toList() })
    }

    private fun truthyJson(e: JsonElement?): Boolean = when {
        e == null || e is JsonNull -> false
        e is JsonPrimitive && e.isString -> e.content.isNotEmpty()
        e is JsonPrimitive -> e.booleanOrNull ?: (e.doubleOrNull?.let { it != 0.0 } ?: true)
        else -> true
    }

    private fun diff(a: JsonElement, b: JsonElement, path: String = ""): String = when {
        a is JsonObject && b is JsonObject -> (a.keys + b.keys).filter { a[it] != b[it] }.joinToString("; ") { k -> if (a[k] == null || b[k] == null) "$path.$k: ${a[k]} vs ${b[k]}" else diff(a[k]!!, b[k]!!, "$path.$k") }
        a is JsonArray && b is JsonArray && a.size == b.size -> a.indices.filter { a[it] != b[it] }.joinToString("; ") { diff(a[it], b[it], "$path[$it]") }
        else -> "$path: $a vs $b"
    }
}

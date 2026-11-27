package com.cognitivefirewall.android.freetier.law

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Parity of the Kotlin law program with the JS reference (law-program-1.6): the acceptance test of the port, once per enacted
 * law mode: v3.21 = law v1 (facts-schema.v2.0) and v3.22 = law v1.1 (facts-schema.v2.1).
 * Golden: scripts/ondevice/law-golden.mjs --law <mode> -> src/test/resources/freetier/law-golden.jsonl.gz (v3.21) and
 * law-golden-v3.22.jsonl.gz (every FRESH reference fact set, every call the JS tests make, a seeded fuzz; outputs and error
 * messages of the reference). Every line must give the same JSON tree (verdict, reasons, conditions, cites, flags, stakes,
 * trace, the version stamps, the doubt layer's record) or the same error. The full goldens (all of the JS tests' exhaustive
 * enumerations) are local only and run when present.
 */
class LawProgramParityTest {
    private fun load(mode: String) = LawProgram(LawPack.parse(File("src/main/assets/freetier/law-pack-$mode.json").readText()))
    private val v321 = load("v3.21")
    private val v322 = load("v3.22")

    private fun committed(program: LawProgram, resource: String) {
        val stream = javaClass.classLoader!!.getResourceAsStream(resource) ?: error("$resource missing")
        val r = replay(program, stream)
        println("law parity ${program.mode} (committed golden $resource): $r")
        assertTrue("golden too small: $r", r.total > 20_000)
        assertEquals("mismatches: ${r.examples.joinToString("\n")}", 0, r.mismatches)
        for (src in listOf("fresh", "test", "fuzz")) assertTrue("no $src lines", (r.bySource[src] ?: 0) > 0)
    }

    private fun full(program: LawProgram, path: String) {
        val f = File(path)
        assumeTrue("local full golden absent: $path", f.isFile)
        val r = replay(program, f.inputStream())
        println("law parity ${program.mode} (full golden $path): $r")
        assertEquals("mismatches: ${r.examples.joinToString("\n")}", 0, r.mismatches)
    }

    @Test fun committedGoldenIsIdentical() = committed(v321, "freetier/law-golden.jsonl.gz")
    @Test fun fullGoldenIsIdenticalWhenPresent() = full(v321, "src/test/resources/freetier/local/law-golden-full.jsonl.gz")
    @Test fun committedGoldenV322IsIdentical() = committed(v322, "freetier/law-golden-v3.22.jsonl.gz")
    @Test fun fullGoldenV322IsIdenticalWhenPresent() = full(v322, "src/test/resources/freetier/local/law-golden-full-v3.22.jsonl.gz")

    @Test fun packAndProgramAreStamped() {
        assertEquals("law-program-1.6", LawProgram.PROGRAM_VERSION)
        for ((program, schema) in listOf(v321 to "facts-schema.v2.0", v322 to "facts-schema.v2.1")) {
            val spec = LawProgram.MODES.getValue(program.mode)
            assertEquals(program.mode, program.pack.lawVersion)
            assertEquals(spec.lawSha256, program.pack.lawSha256)
            assertEquals(spec.referenceSha256, program.pack.programSourceSha256)
            assertEquals(DoubtLayer.VERSION, program.pack.doubtLayer)
            assertEquals(schema, program.pack.schema)
            assertEquals(schema, spec.schema)
        }
        assertEquals("8c9b031b31b9d20041730af5fb9122ed75d6db358bfe1fa237196909ffea31b1", v321.pack.lawSha256)
        assertEquals("35f8936f18da789b6b3324d3ce08aee6289365d7517acd2dba2f0504fe147572", v322.pack.lawSha256)
        // the two packs differ only in their version stamps: the same option tables (v2.1 changed definitions, not options)
        assertEquals(v321.pack.options.mapValues { (_, t) -> t.values.map { listOf(it.value, it.labelZh, it.level, it.levelDefined, it.items, it.grade) } },
            v322.pack.options.mapValues { (_, t) -> t.values.map { listOf(it.value, it.labelZh, it.level, it.levelDefined, it.items, it.grade) } })
    }

    @Test fun everyDecisionCarriesTheStampsOfItsMode() {
        val f = factsOf("F1" to "yes", "F2" to "asserts_own", "F3" to "fact", "F5" to "none", "F6a" to "med_drugs", "F7" to "L_none", "F8" to "not_specific", "F9" to "none", "F10" to "none")
        for ((program, schema) in listOf(v321 to "facts-schema.v2.0", v322 to "facts-schema.v2.1")) {
            val d = program.decide(f).toJson()
            assertEquals(program.mode, d["law"]!!.jsonPrimitive.content)
            assertEquals(program.mode, d["law_base"]!!.jsonPrimitive.content)
            assertEquals(schema, d["schema"]!!.jsonPrimitive.content)
            val runs = program.decideRuns(listOf(f, f, f), f).toJson()
            assertEquals(program.mode, runs["law"]!!.jsonPrimitive.content)
        }
        assertEquals(v321.decide(f).verdict, v322.decide(f).verdict)
    }

    @Test fun aPackOfAnUnknownModeOrTheWrongGuideIsRefused() {
        val text = File("src/main/assets/freetier/law-pack-v3.22.json").readText()
        val wrongGuide = text.replace("\"schema\": \"facts-schema.v2.1\"", "\"schema\": \"facts-schema.v2.0\"")
        assertTrue(wrongGuide != text)
        val e = assertThrows(IllegalArgumentException::class.java) { LawProgram(LawPack.parse(wrongGuide)) }
        assertTrue(e.message, e.message!!.contains("facts-schema.v2.1"))
        val unknown = text.replace("\"mode\": \"v3.22\"", "\"mode\": \"v3.23\"")
        assertTrue(unknown != text)
        assertThrows(IllegalArgumentException::class.java) { LawProgram(LawPack.parse(unknown)) }
    }

    data class Report(val total: Int, val mismatches: Int, val bySource: Map<String, Int>, val byFn: Map<String, Int>, val errors: Int, val examples: List<String>) {
        override fun toString() = "total=$total mismatches=$mismatches errors(expected)=$errors bySource=$bySource byFn=$byFn"
    }

    private fun replay(program: LawProgram, input: InputStream): Report {
        var total = 0; var bad = 0; var errs = 0
        val bySource = sortedMapOf<String, Int>(); val byFn = sortedMapOf<String, Int>(); val examples = mutableListOf<String>()
        GZIPInputStream(input).bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val rec = Json.parseToJsonElement(line).jsonObject
                val src = rec["src"]!!.jsonPrimitive.content; val fn = rec["fn"]!!.jsonPrimitive.content
                val args = rec["args"] as JsonArray
                total++; bySource.merge(src, 1, Int::plus); byFn.merge(fn, 1, Int::plus)
                val expected: JsonElement? = rec["out"]; val expectedErr = rec["err"]?.jsonPrimitive?.content
                if (expectedErr != null) errs++
                val (actual, actualErr) = try { Pair(call(program, fn, args), null) } catch (e: RuntimeException) { Pair(null, e.message ?: e.toString()) }
                val same = if (expectedErr != null) actualErr == expectedErr else actualErr == null && actual == expected
                if (!same) {
                    bad++
                    if (examples.size < 8) examples.add("[$src $fn] args=${args.toString().take(400)}\n  expected=${(expectedErr ?: expected.toString()).take(1500)}\n  actual=  ${(actualErr ?: actual.toString()).take(1500)}${if (actual is JsonObject && expected is JsonObject) "\n  diff=" + diff(expected, actual).take(800) else ""}")
                }
            }
        }
        return Report(total, bad, bySource, byFn, errs, examples)
    }

    private fun call(program: LawProgram, fn: String, args: JsonArray): JsonElement {
        val opts = args.getOrNull(1)?.let { if (it is JsonObject) it else null }
        val law = (opts?.get("law") as? JsonPrimitive)?.content
        if (law != null && law != program.mode) error("unexpected law mode $law in the ${program.mode} golden")
        val trace = opts?.get("trace")?.let { if (it is JsonNull) null else it.jsonPrimitive.content }
        val rules = opts?.get("rules")?.let { r -> if (r !is JsonObject) LawProgram.Rules() else LawProgram.Rules(truthyJson(r["doubting_forward"]), truthyJson(r["doubting_forward_doubt"])) } ?: LawProgram.Rules()
        return when (fn) {
            "decide" -> program.decide(facts(args[0]), trace, rules).toJson()
            "decideUnsure" -> program.decideUnsure(facts(args[0]), (opts?.get("unsure") as? JsonObject)?.keys?.toList() ?: emptyList(), trace, rules).toJson()
            "decideRuns" -> {
                val runs = (args[0] as JsonArray).map { if (it is JsonNull) null else facts(it) }
                val maj = opts?.get("majority")?.let { if (it is JsonNull) null else facts(it) }
                val rule109 = opts?.get("rule109")?.let { truthyJson(it) } ?: true
                val maxB = opts?.get("maxBranches")?.let { it.jsonPrimitive.doubleOrNull ?: 0.0 } ?: 20000.0
                program.decideRuns(runs, maj, trace, maxB, rule109, rules).toJson()
            }
            "projection" -> sn(program.projection(args[0].jsonPrimitive.content, args[1].let { if (it is JsonNull) null else it.jsonPrimitive.content }))
            else -> error("fn $fn")
        }
    }

    private fun truthyJson(e: JsonElement?): Boolean = when {
        e == null || e is JsonNull -> false
        e is JsonPrimitive && e.isString -> e.content.isNotEmpty()
        e is JsonPrimitive -> e.booleanOrNull ?: (e.doubleOrNull?.let { it != 0.0 } ?: true)
        else -> true
    }

    private fun facts(e: JsonElement): Facts? {
        if (e is JsonNull) return null
        val o = e.jsonObject
        return LinkedHashMap<String, String?>().apply { for ((k, v) in o) put(k, if (v is JsonNull) null else (v as? JsonPrimitive)?.content ?: v.toString()) }
    }

    private fun diff(a: JsonElement, b: JsonElement, path: String = ""): String = when {
        a is JsonObject && b is JsonObject -> (a.keys + b.keys).filter { a[it] != b[it] }.joinToString("; ") { k -> if (a[k] == null || b[k] == null) "$path.$k: ${a[k]} vs ${b[k]}" else diff(a[k]!!, b[k]!!, "$path.$k") }
        a is JsonArray && b is JsonArray && a.size == b.size -> a.indices.filter { a[it] != b[it] }.joinToString("; ") { diff(a[it], b[it], "$path[$it]") }
        else -> "$path: $a vs $b"
    }
}

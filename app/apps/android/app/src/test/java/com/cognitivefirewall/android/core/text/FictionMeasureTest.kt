package com.cognitivefirewall.android.core.text

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * MEASUREMENT, not a regular test: skipped unless CF_FICTION_OUT is set. Runs the literature score (fiction + poetry + marked
 * prose; the field names still say "fiction") on local real-post files and
 * writes AGGREGATES ONLY (counts, cue families, sources; never text, ids or titles) to CF_FICTION_OUT:
 *  - CF_FICTION_DEV_DIR: a directory with the FT-05 export's dev.jsonl / dev-supp.jsonl (false positives; teacher levels);
 *  - CF_FICTION_SAMPLE: optional JSONL of {group, title, text} (e.g. forum boards) for hit rates per group;
 *  - CF_FICTION_HIT_IDS: optional file for the ids (never text) of the dev rows judged fiction.
 * Lines naming the sealed exam-2 set are dropped before parsing. Run: CF_FICTION_OUT=… gradle :app:testDebugUnitTest
 * --tests '*FictionMeasureTest' --rerun.
 */
class FictionMeasureTest {
    private val seal = Regex("exam[-_ ]?2", RegexOption.IGNORE_CASE)

    private class Tally {
        var rows = 0; var fiction = 0; var fictionL4 = 0; var fictionNudge = 0; var rowsL4 = 0; var score50 = 0; var score50L4 = 0
        val cues = HashMap<String, Int>(); val bySource = HashMap<String, Int>(); val byLang = HashMap<String, Int>(); val byVerdict = HashMap<String, Int>()
        val sole = HashMap<String, Int>(); var lines6 = 0
        fun hit(r: LiteratureLikeness) {
            r.cues.forEach { c -> cues.merge(c.name, 1, Int::plus) }
            r.fictionCues.forEach { c -> cues.merge("fiction:" + c.name, 1, Int::plus) }
            if (r.cues.size == 1) sole.merge(r.cues[0].name, 1, Int::plus)
            r.marker?.let { cues.merge("marker:$it", 1, Int::plus) }
        }
        fun json(): JsonObject = JsonObject(mapOf(
            "rows" to JsonPrimitive(rows), "fiction" to JsonPrimitive(fiction),
            "fiction_rate" to JsonPrimitive(if (rows == 0) 0.0 else fiction.toDouble() / rows),
            "rows_level_ge4" to JsonPrimitive(rowsL4), "fiction_level_ge4" to JsonPrimitive(fictionL4), "fiction_teacher_nudge" to JsonPrimitive(fictionNudge),
            "score_ge50" to JsonPrimitive(score50), "score_ge50_level_ge4" to JsonPrimitive(score50L4),
            "fiction_cues" to JsonObject(cues.toSortedMap().mapValues { JsonPrimitive(it.value) }),
            "fiction_by_source" to JsonObject(bySource.toSortedMap().mapValues { JsonPrimitive(it.value) }),
            "fiction_by_lang" to JsonObject(byLang.toSortedMap().mapValues { JsonPrimitive(it.value) }),
            "fiction_by_teacher_verdict" to JsonObject(byVerdict.toSortedMap().mapValues { JsonPrimitive(it.value) }),
            "blocked_by_one_family_only" to JsonObject(sole.toSortedMap().mapValues { JsonPrimitive(it.value) }),
            "rows_with_6_or_more_lines" to JsonPrimitive(lines6),
        ))
    }

    private fun lines(f: File): Sequence<JsonObject> = f.bufferedReader().lineSequence()
        .filter { it.isNotBlank() && !seal.containsMatchIn(it) }.map { Json.parseToJsonElement(it).jsonObject }

    @Test fun measure() {
        val out = System.getenv("CF_FICTION_OUT")
        assumeTrue("measurement only (CF_FICTION_OUT not set)", !out.isNullOrBlank())
        require(!seal.containsMatchIn(out!!)) { "sealed path" }
        val result = LinkedHashMap<String, JsonObject>()
        // optional: the ids (never text) of the dev rows judged fiction, to look up their source board in local metadata
        val hitIds = System.getenv("CF_FICTION_HIT_IDS")?.takeIf { !seal.containsMatchIn(it) }?.let { StringBuilder() }
        System.getenv("CF_FICTION_DEV_DIR")?.let { dir ->
            require(!seal.containsMatchIn(dir)) { "sealed path" }
            for (name in listOf("dev.jsonl", "dev-supp.jsonl")) {
                val f = File(dir, name); if (!f.isFile) continue
                val t = Tally()
                for (row in lines(f)) {
                    val s = row["sentences"]!!.jsonArray.map { it.jsonPrimitive.content }
                    val title = s.firstOrNull()?.takeIf { it != "(no headline)" }
                    val body = s.drop(1).joinToString("\n")
                    val r = literatureLikeness(body, title)
                    if (s.size - 1 >= 6) t.lines6++
                    val teacher = row["teacher"] as? JsonObject
                    val level = (teacher?.get("level_max") as? JsonPrimitive)?.intOrNull ?: -1
                    t.rows++; if (level >= 4) t.rowsL4++; if (r.score >= 50) { t.score50++; if (level >= 4) t.score50L4++ }
                    if (r.literature) {
                        t.fiction++
                        t.hit(r)
                        hitIds?.appendLine(row["id"]?.jsonPrimitive?.content ?: "?")
                        if (level >= 4) t.fictionL4++
                        val verdict = teacher?.get("verdict")?.jsonPrimitive?.content ?: "?"
                        if (verdict == "nudge") t.fictionNudge++
                        t.byVerdict.merge(verdict, 1, Int::plus)
                        t.bySource.merge(row["source"]?.jsonPrimitive?.content ?: "?", 1, Int::plus)
                        t.byLang.merge(row["lang"]?.jsonPrimitive?.content ?: "?", 1, Int::plus)
                    }
                }
                result[name] = t.json()
            }
        }
        System.getenv("CF_FICTION_SAMPLE")?.let { path ->
            require(!seal.containsMatchIn(path)) { "sealed path" }
            val groups = LinkedHashMap<String, Tally>()
            for (row in lines(File(path))) {
                val g = row["group"]!!.jsonPrimitive.content
                val t = groups.getOrPut(g) { Tally() }
                val body = row["text"]?.jsonPrimitive?.content.orEmpty()
                val r = literatureLikeness(body, row["title"]?.jsonPrimitive?.content)
                t.rows++; if (r.score >= 50) t.score50++
                if (body.split('\n').count { it.isNotBlank() } >= 6) t.lines6++
                if (r.literature) { t.fiction++; t.hit(r) }
            }
            for ((g, t) in groups) result["sample:$g"] = t.json()
        }
        System.getenv("CF_FICTION_HIT_IDS")?.let { if (hitIds != null) File(it).writeText(hitIds.toString()) }
        File(out).writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), JsonObject(result + ("threshold" to JsonPrimitive(LITERATURE_THRESHOLD_POINTS)))))
        println("fiction measurement written (aggregates only): ${result.keys}")
    }
}

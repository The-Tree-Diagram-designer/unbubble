package com.cognitivefirewall.android.freetier.law

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The DATA half of the law program (free tier): the option tables of the labeling guide the program reads, the
 * law version and its sha256, and the program / doubt-layer versions it was generated for. Produced from the JS reference by
 * its golden generators (assets/freetier/law-pack-v3.21.json, law-pack-v3.22.json: law-program-1.6;
 * law-pack-v3.33.json, the launch law: law-program-1.18, levels of its level column, F7 grades of the reference's gradeOf). The
 * FLOW (which condition fails, the doubt layer's sides, the reasons and their
 * article cites) is code: [LawProgram] (1.6) and [LawProgram118] (1.18); [LawEngine.load] picks by mode. A later law
 * version that only moves G2.10 items between levels, renames labels or adds options is a new pack (plus its entry in
 * [LawProgram.MODES]); a law version with new flow rules is a new program mode.
 * Pure Kotlin (no Android types).
 */
class LawPack private constructor(root: JsonObject) {
    /** One option of a fact. [level]: the G2.10 level of an F6 item (null = not listed, below level 4); [levelDefined] false
     *  when the table has no level for it (the JS `undefined`). [items]: the F6 items of an F6a impact. [grade]: S | P | L of F7. */
    class Option(val value: String, val labelZh: String?, val level: Int?, val levelDefined: Boolean, val items: List<String>, val grade: String?)

    val packVersion: String = root.str("pack")
    val lawVersion: String = root.obj("law").str("version")
    val lawSha256: String = root.obj("law").str("sha256")
    val mode: String = root.str("mode")
    val program: String = root.str("program")
    val programSourceSha256: String = root.obj("program_source").str("sha256")
    val doubtLayer: String = root.str("doubt_layer")
    val schema: String = root.str("schema")
    val schemaSha256: String = root.str("schema_sha256")
    val nudgeLine: Int = root["nudge_line"]!!.jsonPrimitive.int
    val required: List<String> = root.strs("required")
    val exceptionItems: List<String> = root.strs("exception_items")
    val exceptionImpacts: List<String> = root.strs("exception_impacts")
    val l5Majority: Int = root["l5_majority"]!!.jsonPrimitive.int
    val traceResults: List<String> = root.strs("trace_results")
    /** law-program-1.18 packs: the D17(a) stakes (a general push to stop medicine or refuse care) and the level column read. */
    val d17aImpact: String? = (root["d17a"] as? JsonObject)?.get("impact")?.jsonPrimitive?.content
    val d17aItem: String? = (root["d17a"] as? JsonObject)?.get("item")?.jsonPrimitive?.content
    val levelColumn: String? = (root["level_column"] as? JsonPrimitive)?.content
    /** fact id -> option value -> option, in the guide's order. */
    val options: Map<String, Map<String, Option>> = tables(root.obj("options"))
    /** The tables decideRuns ranks the stakes of each run with (the v3.17 tables, facts-schema.v1.6). */
    val stakesRankOptions: Map<String, Map<String, Option>> = when (val t = root["stakes_rank_tables"]) {
        is JsonPrimitive -> { require(t.content == "same") { "stakes_rank_tables: ${t.content}" }; options }
        is JsonObject -> options + tables(t)
        else -> error("stakes_rank_tables missing")
    }

    init {
        require(packVersion == "law-pack-1") { "unsupported law pack $packVersion" }
        for (f in required + listOf("F6", "F6a", "F10")) require(options.containsKey(f)) { "law pack: no table for $f" }
    }

    companion object {
        fun parse(json: String): LawPack = LawPack(Json.parseToJsonElement(json).jsonObject)

        private fun JsonObject.str(k: String): String = this[k]!!.jsonPrimitive.content
        private fun JsonObject.obj(k: String): JsonObject = this[k]!!.jsonObject
        private fun JsonObject.strs(k: String): List<String> = this[k]!!.jsonArray.map { it.jsonPrimitive.content }

        private fun tables(o: JsonObject): Map<String, Map<String, Option>> = o.entries.associate { (fact, arr) ->
            fact to (arr as JsonArray).associateTo(LinkedHashMap()) { e ->
                val x = e.jsonObject
                val value = x.str("value")
                val lv = x["level"]
                val levelDefined = !(lv is JsonPrimitive && lv.isString && lv.content == "undefined") && lv != null
                val level = if (lv == null || lv is JsonNull || (lv is JsonPrimitive && lv.isString)) null else lv.jsonPrimitive.intOrNull
                value to Option(
                    value = value,
                    labelZh = (x["label_zh"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content,
                    level = level,
                    levelDefined = levelDefined,
                    items = (x["items"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList(),
                    grade = (x["grade"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content,
                )
            }
        }
    }
}

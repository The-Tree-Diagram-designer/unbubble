package com.cognitivefirewall.android.freetier.text

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Fixture paths and JSON helpers for the free-tier text parity tests (paths work from the module, apps/android or the repo). */
internal object FreeTierFixtures {
    private fun firstDir(vararg rel: String): File? =
        sequenceOf("", "app/", "apps/android/app/").flatMap { p -> rel.asSequence().map { File(p + it) } }.firstOrNull { it.isDirectory }

    val moduleRoot: File = firstDir("src/main/java")?.absoluteFile?.parentFile?.parentFile?.parentFile ?: error("module not found from ${File(".").absolutePath}")
    val resources: File = File(moduleRoot, "src/test/resources/freetier")
    val local: File = File(resources, "local")
    val tokenizerBin: File = File(moduleRoot, "src/debug/assets/freetier/mmbert-small-tokenizer.bin")
    val mainFreeTier: File = File(moduleRoot, "src/main/java/com/cognitivefirewall/android/freetier")

    val json = Json { ignoreUnknownKeys = true }

    fun read(name: String): JsonElement = json.parseToJsonElement(File(resources, name).readText())

    fun jsonl(f: File): Sequence<JsonObject> = f.bufferedReader().lineSequence().filter { it.isNotBlank() }.map { json.parseToJsonElement(it).jsonObject }

    fun JsonElement?.str(): String? = if (this == null || this is JsonNull) null else jsonPrimitive.content

    fun JsonElement.strings(): List<String> = jsonArray.map { it.jsonPrimitive.content }

    fun JsonElement.ints(): IntArray = jsonArray.map { it.jsonPrimitive.int }.toIntArray()

    fun post(o: JsonObject): Post = Post(o["id"].str() ?: "undefined", o["lang"].str(), o["headline"].str(), o["text"].str())

    /** Kotlin result in the golden's JSON shape (JS `pieceOut`). */
    fun presplitJson(r: PresplitResult): JsonObject = JsonObject(
        mapOf(
            "split" to JsonPrimitive(r.split),
            "why" to JsonPrimitive(r.why),
            "pieces" to JsonArray(
                r.pieces.map { p ->
                    JsonObject(
                        mapOf(
                            "id" to JsonPrimitive(p.id),
                            "headline" to (p.headline?.let { JsonPrimitive(it) } ?: JsonNull),
                            "text" to (p.text?.let { JsonPrimitive(it) } ?: JsonNull),
                            "piece" to (
                                p.piece?.let {
                                    JsonObject(
                                        mapOf(
                                            "k" to JsonPrimitive(it.k), "n" to JsonPrimitive(it.n), "of" to JsonPrimitive(it.of),
                                            "kind" to JsonPrimitive(it.kind), "intro_as_headline" to JsonPrimitive(it.introAsHeadline),
                                            "source_line_appended" to JsonPrimitive(it.sourceLineAppended),
                                        ),
                                    )
                                } ?: JsonNull
                                ),
                        ),
                    )
                },
            ),
        ),
    )

    @Suppress("unused")
    fun JsonElement.bool(): Boolean = jsonPrimitive.boolean
}

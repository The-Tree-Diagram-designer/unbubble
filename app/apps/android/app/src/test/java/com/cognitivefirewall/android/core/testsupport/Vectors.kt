package com.cognitivefirewall.android.core.testsupport

import com.cognitivefirewall.android.core.contracts.ContractJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.fail

/** Loads shared conformance vectors from the test classpath (packages/contracts/vectors, see app/build.gradle.kts). */
object Vectors {
    fun text(name: String): String {
        val stream = Vectors::class.java.classLoader?.getResourceAsStream(name)
            ?: error("$name is not on the test classpath (expected packages/contracts/vectors/$name)")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }.replace("\r\n", "\n")
    }

    fun tree(name: String): JsonElement = ContractJson.json.parseToJsonElement(text(name))
}

/** Compact JSON exactly as our protocol encoder writes it. */
fun <T> encode(serializer: KSerializer<T>, value: T): String = ContractJson.json.encodeToString(serializer, value)

fun <T> encodeTree(serializer: KSerializer<T>, value: T): JsonElement = ContractJson.json.encodeToJsonElement(serializer, value)

/**
 * Collects mismatches so one run reports every failing vector instead of stopping at the first.
 * Messages carry vector names and protocol literals only (vectors contain no personal data).
 */
class Mismatches(private val limit: Int = 40) {
    private val messages = mutableListOf<String>()
    var count: Int = 0
        private set

    fun expectEqual(where: String, what: String, expected: Any?, actual: Any?) {
        if (expected != actual) record("$where: $what\n    expected: $expected\n    actual:   $actual")
    }

    fun expect(where: String, condition: Boolean, message: String) {
        if (!condition) record("$where: $message")
    }

    private fun record(message: String) {
        count++
        if (messages.size < limit) messages += message
    }

    fun assertNone(summary: String) {
        if (count > 0) fail("$summary: $count mismatch(es)\n" + messages.joinToString("\n"))
    }
}

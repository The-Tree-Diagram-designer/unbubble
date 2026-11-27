package com.cognitivefirewall.android.core.text

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Drift detector: the Kotlin redaction vocabulary must equal packages/contracts/src/redaction.ts
 * (kinds, signals, weights, threshold, in canonical order). Reads the TS reference from the
 * checkout (read-only); skipped when it is not available.
 */
class RedactionVocabularyDriftTest {
    private fun findRedactionTs(): File? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "packages/contracts/src/redaction.ts")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        return null
    }

    private fun stringArray(source: String, name: String): List<String> {
        val body = Regex("""export const $name = \[([^\]]*)\]""").find(source)?.groupValues?.get(1) ?: error("$name not found")
        return Regex("""'([^']+)'""").findAll(body).map { it.groupValues[1] }.toList()
    }

    @Test
    fun vocabularyMatchesTheTypeScriptReference() {
        val file = findRedactionTs()
        assumeTrue("packages/contracts/src/redaction.ts not found", file != null)
        val source = file!!.readText()
        assertEquals(stringArray(source, "REDACTION_KINDS"), RedactionKind.entries.map { it.wire })
        assertEquals(stringArray(source, "SENSITIVE_SIGNALS"), SensitiveSignal.entries.map { it.wire })
        val weightsBody = Regex("""SENSITIVE_SIGNAL_WEIGHTS[^=]*=\s*\{([^}]*)\}""").find(source)?.groupValues?.get(1) ?: error("weights not found")
        val weights = Regex("""(\w+):\s*(\d+)""").findAll(weightsBody).associate { it.groupValues[1] to it.groupValues[2].toInt() }
        assertEquals(weights, SensitiveSignal.entries.associate { it.wire to it.weight })
        val threshold = Regex("""export const SENSITIVE_SCREEN_THRESHOLD = (\d+);""").find(source)?.groupValues?.get(1)?.toInt()
        assertEquals(threshold, SENSITIVE_SCREEN_THRESHOLD)
        assertEquals(true, source.contains("return `[\${kind.toUpperCase()}]`;"))
    }
}

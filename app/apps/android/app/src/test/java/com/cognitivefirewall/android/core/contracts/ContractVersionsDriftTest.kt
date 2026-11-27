package com.cognitivefirewall.android.core.contracts

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Drift detector: the Kotlin constants must equal packages/contracts/src/version.ts. Reads the TS
 * reference from the repository checkout (read-only); skipped when the checkout is not available
 * (e.g. the Android project built in isolation).
 */
class ContractVersionsDriftTest {
    private fun findVersionTs(): File? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "packages/contracts/src/version.ts")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        return null
    }

    @Test
    fun constantsMatchTheTypeScriptReference() {
        val file = findVersionTs()
        assumeTrue("packages/contracts/src/version.ts not found from ${System.getProperty("user.dir")}", file != null)
        val source = file!!.readText()
        val values = Regex("""export const (\w+)\s*=\s*([^;]+);""").findAll(source).associate { it.groupValues[1] to it.groupValues[2].trim() }
        fun str(name: String) = values.getValue(name).removeSurrounding("'").removeSurrounding("\"")
        fun num(name: String) = values.getValue(name).replace("_", "")

        assertEquals(str("CONTRACT_VERSION"), CONTRACT_VERSION)
        assertEquals(str("CONSENT_POLICY_VERSION"), CONSENT_POLICY_VERSION)
        assertEquals(str("RUBRIC_VERSION"), RUBRIC_VERSION)
        assertEquals(str("LEGACY_SUSPICION_RUBRIC_VERSION"), LEGACY_SUSPICION_RUBRIC_VERSION)
        assertEquals(num("DEFAULT_ALERT_THRESHOLD").toInt(), DEFAULT_ALERT_THRESHOLD)
        assertEquals(num("DEFAULT_NUDGE_THRESHOLD").toInt(), DEFAULT_NUDGE_THRESHOLD)
        assertEquals(values.getValue("DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY").toBooleanStrict(), DEFAULT_NUDGE_FACTUAL_CLAIMS_ONLY)
        assertEquals(num("DEFAULT_MIN_VISIBLE_FRACTION").toDouble(), DEFAULT_MIN_VISIBLE_FRACTION, 0.0)
        assertEquals(num("DEFAULT_MIN_DWELL_MS").toLong(), DEFAULT_MIN_DWELL_MS)
        assertEquals(num("MAX_ENVELOPE_TEXT_CHARS").toInt(), MAX_ENVELOPE_TEXT_CHARS)
        assertEquals(num("LEGACY_MAX_ENVELOPE_TEXT_CHARS").toInt(), LEGACY_MAX_ENVELOPE_TEXT_CHARS)
    }

    /**
     * The default nudge kinds (NUDGE_CONTENT_KINDS: factual and mixed) and the optional factual-claims-only
     * kinds (FACTUAL_ONLY_NUDGE_CONTENT_KINDS) in domain.ts must match the Kotlin sets.
     */
    @Test
    fun nudgeContentKindsMatchTheTypeScriptReference() {
        val file = findVersionTs()?.resolveSibling("domain.ts")
        assumeTrue("packages/contracts/src/domain.ts not found from ${System.getProperty("user.dir")}", file != null && file.isFile)
        val source = file!!.readText()
        for ((name, kotlin) in listOf("NUDGE_CONTENT_KINDS" to NUDGE_CONTENT_KINDS, "FACTUAL_ONLY_NUDGE_CONTENT_KINDS" to FACTUAL_ONLY_NUDGE_CONTENT_KINDS)) {
            val decl = Regex("""export const $name = \[([^\]]*)\]""").find(source)
            assertTrue("$name not found in domain.ts", decl != null)
            val ts = Regex("""'([a-z_]+)'""").findAll(decl!!.groupValues[1]).map { it.groupValues[1] }.toSet()
            assertEquals(name, ts, kotlin.map { it.wireName() }.toSet())
        }
    }
}

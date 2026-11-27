package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.wireName
import com.cognitivefirewall.android.core.scoring.scoringPreflightAbstain
import com.cognitivefirewall.android.core.testsupport.Vectors
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Test

@Serializable
internal data class CompletenessExpected(val cue: String?, val scamRouting: Boolean, val abstainIncomplete: Boolean, val preflight: String?)
@Serializable
internal data class CompletenessCase(val name: String, val input: String, val source: UnitCompleteness? = null, val quality: Double, val expected: CompletenessExpected)
@Serializable
internal data class CompletenessVectorFile(val format: String, val version: Int, val generatedBy: String, val regenerate: String, val cases: List<CompletenessCase>)

internal fun completenessCases(): List<CompletenessCase> = ContractJson.json.decodeFromString(
    CompletenessVectorFile.serializer(), Vectors.text("completeness.v1.json"),
).also {
    check(it.format == "cf-completeness-vectors" && it.version == 1)
}.cases

class CompletenessVectorsTest {
    @Test
    fun replaysEveryTypeScriptVector() {
        for (c in completenessCases()) {
            val actual = CompletenessExpected(incompleteUnitCue(c.input, c.source)?.wire, hasScamRoutingCue(c.input),
                shouldAbstainIncompleteUnit(c.input, c.source), scoringPreflightAbstain(c.input, c.quality, completeness = c.source)?.wireName())
            assertEquals(c.name, c.expected, actual)
        }
    }
}

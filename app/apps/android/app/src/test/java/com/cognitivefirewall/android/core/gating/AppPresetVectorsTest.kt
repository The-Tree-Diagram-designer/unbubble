package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.CONTRACT_VERSION
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.testsupport.Mismatches
import com.cognitivefirewall.android.core.testsupport.Vectors
import com.cognitivefirewall.android.core.testsupport.encode
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// AppPresetVectorFileSchema (packages/risk-core/src/gating/presets-vectors.ts), decoded strictly.

@Serializable
data class PresetSelectionInput(val installedPackages: List<String>, val configOverrides: SelectiveConfigOverrides? = null)

@Serializable
data class PresetSelectionCase(val name: String, val description: String, val input: PresetSelectionInput, val expect: List<String>)

@Serializable
data class AppPresetVectorFile(
    val format: String,
    val version: Int,
    val generatedBy: String,
    val contractVersion: String,
    val regenerate: String,
    val description: String,
    val groups: List<PresetGroup>,
    val selectionCases: List<PresetSelectionCase>,
)

/**
 * Replays packages/contracts/vectors/app-presets.v1.json: the Kotlin preset must be exactly the
 * published `groups` (ids, names, order) and buildPresetSelection must reproduce every `selectionCases` result.
 */
class AppPresetVectorsTest {
    private val fileName = "app-presets.v1.json"
    private val text = Vectors.text(fileName)
    private val file: AppPresetVectorFile = ContractJson.json.decodeFromString(AppPresetVectorFile.serializer(), text)
    private val raw = ContractJson.json.parseToJsonElement(text).jsonObject

    @Test
    fun headerAndGroupsAreTheKotlinPreset() {
        assertEquals("cf-app-presets", file.format)
        assertEquals(1, file.version)
        assertEquals(CONTRACT_VERSION, file.contractVersion)
        assertEquals(RECOMMENDED_PRESETS, file.groups)
        assertEquals(raw.getValue("groups").toString(), encode(ListSerializer(PresetGroup.serializer()), RECOMMENDED_PRESETS))
        assertEquals(PresetGroupId.entries, RECOMMENDED_PRESETS.map { it.group })
        assertEquals("preset ids are unique", RECOMMENDED_PRESET_PACKAGES.size, RECOMMENDED_PRESET_PACKAGES.toSet().size)
    }

    /** Pre-checked means NORMAL tier only: never a messenger, bank, payment, system surface or this app. */
    @Test
    fun everyPresetEntryIsNormalTier() {
        for (id in RECOMMENDED_PRESET_PACKAGES) {
            assertEquals(id, AppSensitivity(AppSensitivityTier.NORMAL, null), classifyAppSensitivity(id))
            assertTrue(id, isWellFormedPackageName(id))
        }
    }

    @Test
    fun replaysEverySelectionCase() {
        val m = Mismatches()
        for (c in file.selectionCases) {
            val config = c.input.configOverrides?.applyTo(DEFAULT_SELECTIVE_APPS_CONFIG) ?: DEFAULT_SELECTIVE_APPS_CONFIG
            m.expectEqual(c.name, "buildPresetSelection", c.expect, buildPresetSelection(c.input.installedPackages, config))
        }
        m.assertNone("$fileName selectionCases")
        println("$fileName: ${file.selectionCases.size} selection cases replayed, all equal")
    }

    @Test
    fun selectionGrantsNothingAndIgnoresNulls() {
        val all = buildPresetSelection(RECOMMENDED_PRESET_PACKAGES.reversed() + listOf(null, "com.whatsapp"))
        assertEquals(RECOMMENDED_PRESET_PACKAGES, all)
        // Pre-checked is not granted: with no stored rows every preset app still resolves UNKNOWN.
        for (id in all) assertEquals(id, com.cognitivefirewall.android.core.contracts.AppGrantStatus.UNKNOWN, resolveGrantStatus(id, emptyMap(), 0L).status)
    }
}

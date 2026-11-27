package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.CONTRACT_VERSION
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.wireName
import com.cognitivefirewall.android.core.testsupport.Mismatches
import com.cognitivefirewall.android.core.testsupport.Vectors
import com.cognitivefirewall.android.core.testsupport.encode
import com.cognitivefirewall.android.core.testsupport.encodeTree
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// ---------------------------------------------------------------------------
// Vector file schema (SelectiveVectorFileSchema in packages/risk-core/src/gating/vectors.ts).
// Decoded with the strict protocol Json: an unexpected key fails loudly (vector drift).
// ---------------------------------------------------------------------------

/** SelectiveAppsConfigSchema.partial(): shallow-merged onto defaultConfig. */
@Serializable
data class SelectiveConfigOverrides(
    val promptCooldownMs: Long? = null,
    val notNowCooldownMs: Long? = null,
    val globalPromptLimit: Int? = null,
    val globalPromptWindowMs: Long? = null,
    val promptsEnabled: Boolean? = null,
    val maxObservationAgeMs: Long? = null,
    val maxFutureSkewMs: Long? = null,
    val scanSources: List<ForegroundSource>? = null,
    val extraSensitivePackages: List<String>? = null,
    val extraNeverScanPackages: List<String>? = null,
    val ownPackageNames: List<String>? = null,
    val locale: UiLocale? = null,
) {
    fun applyTo(base: SelectiveAppsConfig): SelectiveAppsConfig = base.copy(
        promptCooldownMs = promptCooldownMs ?: base.promptCooldownMs,
        notNowCooldownMs = notNowCooldownMs ?: base.notNowCooldownMs,
        globalPromptLimit = globalPromptLimit ?: base.globalPromptLimit,
        globalPromptWindowMs = globalPromptWindowMs ?: base.globalPromptWindowMs,
        promptsEnabled = promptsEnabled ?: base.promptsEnabled,
        maxObservationAgeMs = maxObservationAgeMs ?: base.maxObservationAgeMs,
        maxFutureSkewMs = maxFutureSkewMs ?: base.maxFutureSkewMs,
        scanSources = scanSources ?: base.scanSources,
        extraSensitivePackages = extraSensitivePackages ?: base.extraSensitivePackages,
        extraNeverScanPackages = extraNeverScanPackages ?: base.extraNeverScanPackages,
        ownPackageNames = ownPackageNames ?: base.ownPackageNames,
        locale = locale ?: base.locale,
    )
}

@Serializable
data class DecisionInput(
    val observation: ForegroundObservation,
    val grants: Map<String, StoredAppGrant>,
    val promptHistory: List<PromptRecord>,
    val now: String,
    val configOverrides: SelectiveConfigOverrides? = null,
)

@Serializable
data class DecisionCase(val name: String, val description: String, val covers: List<String>, val input: DecisionInput, val expect: ForegroundDecision)

@Serializable
data class GrantActionInput(
    val grants: Map<String, StoredAppGrant>,
    val request: GrantActionRequest,
    val now: String,
    val configOverrides: SelectiveConfigOverrides? = null,
)

@Serializable
data class GrantActionExpect(val ok: Boolean, val error: GrantActionError?, val grants: Map<String, StoredAppGrant>)

@Serializable
data class GrantActionCase(val name: String, val description: String, val covers: List<String>, val input: GrantActionInput, val expect: GrantActionExpect)

@Serializable
data class TransitionCase(
    val name: String,
    val description: String,
    val covers: List<String>,
    val prev: ForegroundDecision?,
    val next: ForegroundDecision,
    val expect: Boolean,
)

@Serializable
data class ClassificationCase(
    val appId: String,
    val wellFormed: Boolean,
    val neverScan: Boolean,
    val status: String,
    val match: String,
    val detail: String?,
    /** classifyAppSensitivity(appId) with the default config. */
    val tier: AppSensitivityTier,
    val category: AppSensitivityCategory?,
)

@Serializable
data class CatalogPackage(val appId: String, val category: SensitiveCategory, val tier: AppSensitivityTier)

@Serializable
data class CatalogToken(val token: String, val category: SensitiveCategory, val tier: AppSensitivityTier)

@Serializable
data class Catalogs(
    val sensitivePackages: List<String>,
    val sensitiveCatalog: List<CatalogPackage>,
    val sensitiveTokens: List<String>,
    val tokenCatalog: List<CatalogToken>,
    val categoryTiers: Map<AppSensitivityCategory, AppSensitivityTier>,
    val neverScanPackages: List<String>,
)

@Serializable
data class SelectiveVectorFile(
    val format: String,
    val version: Int,
    val generatedBy: String,
    val contractVersion: String,
    val regenerate: String,
    val defaultConfig: SelectiveAppsConfig,
    val catalogs: Catalogs,
    val cases: List<DecisionCase>,
    val grantActionCases: List<GrantActionCase>,
    val transitionCases: List<TransitionCase>,
    val classificationCases: List<ClassificationCase>,
)

/**
 * Replays EVERY case in packages/contracts/vectors/selective-apps.v1.json (decisions, grant
 * actions, transitions, classifications) and compares as Kotlin objects, JSON trees and bytes.
 */
class SelectiveVectorsTest {
    private val fileName = "selective-apps.v1.json"
    private val text = Vectors.text(fileName)
    private val file: SelectiveVectorFile = ContractJson.json.decodeFromString(SelectiveVectorFile.serializer(), text)
    private val raw = ContractJson.json.parseToJsonElement(text).jsonObject
    private val grantMapSerializer = MapSerializer(String.serializer(), StoredAppGrant.serializer())

    private fun withoutNull(obj: JsonObject, key: String): JsonObject =
        if (obj[key] == JsonNull) JsonObject(obj.filterKeys { it != key }) else obj

    private fun configFor(overrides: SelectiveConfigOverrides?): SelectiveAppsConfig =
        overrides?.applyTo(DEFAULT_SELECTIVE_APPS_CONFIG) ?: DEFAULT_SELECTIVE_APPS_CONFIG

    @Test
    fun headerPinsDefaultConfigAndCatalogs() {
        assertEquals("cf-selective-vectors", file.format)
        assertEquals(1, file.version)
        assertEquals(CONTRACT_VERSION, file.contractVersion)
        assertTrue("expected >= 40 decision cases", file.cases.size >= 40)
        val names = file.cases.map { it.name } + file.grantActionCases.map { it.name } + file.transitionCases.map { it.name }
        assertEquals("case names must be unique", names.size, names.toSet().size)
        assertEquals(DEFAULT_SELECTIVE_APPS_CONFIG, file.defaultConfig)
        assertEquals(raw.getValue("defaultConfig").toString(), encode(SelectiveAppsConfig.serializer(), DEFAULT_SELECTIVE_APPS_CONFIG))
        assertEquals(file.catalogs.sensitivePackages, DEFAULT_SENSITIVE_PACKAGES)
        assertEquals(file.catalogs.sensitiveTokens, SENSITIVE_PACKAGE_TOKENS)
        assertEquals(file.catalogs.neverScanPackages, NEVER_SCAN_PACKAGES)
        // Categories, tiers and the normative token order, entry by entry (order included).
        assertEquals(file.catalogs.sensitiveCatalog, SENSITIVE_PACKAGE_CATALOG.map { CatalogPackage(it.appId, it.category, tierOf(it.category.appCategory)) })
        assertEquals(file.catalogs.tokenCatalog, SENSITIVE_TOKEN_CATALOG.map { CatalogToken(it.token, it.category, tierOf(it.category.appCategory)) })
        assertEquals(file.catalogs.categoryTiers.toList(), SENSITIVE_CATEGORY_TIERS.toList())
        assertEquals(AppSensitivityCategory.entries.toSet(), SENSITIVE_CATEGORY_TIERS.keys)
        assertTrue("categoryTiers never says normal", AppSensitivityTier.NORMAL !in SENSITIVE_CATEGORY_TIERS.values)
        // Every blocked-tier token precedes every warn-tier token (first match wins).
        val tiers = SENSITIVE_TOKEN_CATALOG.map { tierOf(it.category.appCategory) }
        assertEquals(tiers.sortedBy { it.ordinal }, tiers)
        assertEquals(raw.getValue("catalogs").toString(), encode(Catalogs.serializer(), file.catalogs))
        assertEquals(
            setOf(ForegroundAction.BLOCK, ForegroundAction.NOT_APPLICABLE, ForegroundAction.PROMPT, ForegroundAction.SCAN),
            file.cases.map { it.expect.action }.toSet(),
        )
    }

    @Test
    fun replaysEveryDecisionCase() {
        val m = Mismatches()
        val rawCases = raw.getValue("cases").jsonArray
        file.cases.forEachIndexed { i, c ->
            val config = configFor(c.input.configOverrides)
            val got = decideForeground(c.input.observation, c.input.grants, c.input.promptHistory, c.input.now, config)
            val expectedJson = rawCases[i].jsonObject.getValue("expect")
            m.expectEqual(c.name, "decision", c.expect, got)
            m.expectEqual(c.name, "decision JSON tree", expectedJson, encodeTree(ForegroundDecision.serializer(), got))
            m.expectEqual(c.name, "decision bytes", expectedJson.toString(), encode(ForegroundDecision.serializer(), got))
            m.expect(c.name, (got.promptText != null) == (got.action == ForegroundAction.PROMPT), "promptText present iff prompt")
            // The input observation must round-trip too (no field dropped or renamed). `appLabel` is
            // `.nullable().optional()` in TS, so `null` and absent are equivalent: compare without it when null.
            m.expectEqual(c.name, "observation round-trip",
                withoutNull(rawCases[i].jsonObject.getValue("input").jsonObject.getValue("observation").jsonObject, "appLabel"),
                withoutNull(encodeTree(ForegroundObservation.serializer(), c.input.observation).jsonObject, "appLabel"))
        }
        m.assertNone(fileName + " cases")
        println("$fileName: ${file.cases.size} decision cases replayed, all equal")
    }

    @Test
    fun replaysEveryGrantActionCase() {
        val m = Mismatches()
        val rawCases = raw.getValue("grantActionCases").jsonArray
        file.grantActionCases.forEachIndexed { i, c ->
            val config = configFor(c.input.configOverrides)
            val r = applyGrantAction(c.input.grants, c.input.request, c.input.now, config)
            val got = when (r) {
                is GrantActionResult.Ok -> GrantActionExpect(ok = true, error = null, grants = r.grants)
                is GrantActionResult.Err -> GrantActionExpect(ok = false, error = r.error, grants = r.grants)
            }
            val expectedJson = rawCases[i].jsonObject.getValue("expect")
            m.expectEqual(c.name, "result", c.expect, got)
            m.expectEqual(c.name, "result JSON tree", expectedJson, encodeTree(GrantActionExpect.serializer(), got))
            m.expectEqual(c.name, "result bytes (map order included)", expectedJson.toString(), encode(GrantActionExpect.serializer(), got))
            if (r is GrantActionResult.Err) m.expect(c.name, r.grants === c.input.grants, "error must return the input map unchanged")
        }
        m.assertNone(fileName + " grantActionCases")
        println("$fileName: ${file.grantActionCases.size} grant action cases replayed, all equal")
    }

    @Test
    fun replaysEveryTransitionCase() {
        val m = Mismatches()
        for (c in file.transitionCases) m.expectEqual(c.name, "transitionInvalidates", c.expect, transitionInvalidates(c.prev, c.next))
        m.assertNone(fileName + " transitionCases")
        println("$fileName: ${file.transitionCases.size} transition cases replayed, all equal")
    }

    @Test
    fun replaysEveryClassificationCase() {
        val m = Mismatches()
        for (c in file.classificationCases) {
            val match = matchSensitivePackage(c.appId)
            val (matchName, detail) = when (match) {
                is SensitiveMatch.Curated -> "curated" to match.category.wireName()
                SensitiveMatch.UserList -> "user_list" to null
                is SensitiveMatch.Token -> {
                    m.expectEqual(c.appId, "token category", match.category, SENSITIVE_TOKEN_CATALOG.first { it.token == match.token }.category)
                    "token" to match.token
                }
                SensitiveMatch.Malformed -> "malformed" to null
                SensitiveMatch.None -> "none" to null
            }
            m.expectEqual(c.appId, "status", c.status, if (match.isSensitive) "sensitive" else "unknown")
            m.expectEqual(c.appId, "match", c.match, matchName)
            m.expectEqual(c.appId, "detail", c.detail, detail)
            m.expectEqual(c.appId, "classifySensitivePackage", c.status, classifySensitivePackage(c.appId).wireName())
            m.expectEqual(c.appId, "wellFormed", c.wellFormed, isWellFormedPackageName(c.appId))
            m.expectEqual(c.appId, "neverScan", c.neverScan, isNeverScanPackage(c.appId))
            val sensitivity = classifyAppSensitivity(c.appId)
            m.expectEqual(c.appId, "tier", c.tier, sensitivity.tier)
            m.expectEqual(c.appId, "category", c.category, sensitivity.category)
        }
        m.assertNone(fileName + " classificationCases")
        println("$fileName: ${file.classificationCases.size} classification cases replayed, all equal")
    }

    @Test
    fun grantMapsRoundTripByteForByte() {
        val rawCases = raw.getValue("cases").jsonArray
        file.cases.forEachIndexed { i, c ->
            val expected: JsonElement = rawCases[i].jsonObject.getValue("input").jsonObject.getValue("grants")
            assertEquals(c.name, expected.toString(), encode(grantMapSerializer, c.input.grants))
        }
    }

    @Test
    fun corruptedPersistedGrantRowsAreDroppedNotWidened() {
        val tree = JsonObject(
            mapOf(
                "com.reddit.frontpage" to JsonObject(
                    mapOf(
                        "platform" to JsonPrimitive("android"),
                        "appId" to JsonPrimitive("com.reddit.frontpage"),
                        "status" to JsonPrimitive("allowed"),
                        "source" to JsonPrimitive("explicit_user_action"),
                        "updatedAt" to JsonPrimitive("not-a-date"),
                    ),
                ),
                "com.example.news" to JsonObject(mapOf("status" to JsonPrimitive("allowed"), "extra" to JsonNull)),
                "com.google.android.youtube" to JsonObject(
                    mapOf(
                        "platform" to JsonPrimitive("android"),
                        "appId" to JsonPrimitive("com.google.android.youtube"),
                        "status" to JsonPrimitive("denied"),
                        "source" to JsonPrimitive("explicit_user_action"),
                        "updatedAt" to JsonPrimitive("2026-10-15T12:00:00.000Z"),
                    ),
                ),
            ),
        )
        val map = decodeGrantMapLenient(tree)
        assertEquals(listOf("com.google.android.youtube"), map.keys.toList())
    }
}

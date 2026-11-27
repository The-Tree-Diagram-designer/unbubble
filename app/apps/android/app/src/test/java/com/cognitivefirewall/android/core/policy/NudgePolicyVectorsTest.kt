package com.cognitivefirewall.android.core.policy

import com.cognitivefirewall.android.core.contracts.CONTRACT_VERSION
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.NudgePreferences
import com.cognitivefirewall.android.core.contracts.NudgeTier
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PreliminaryRisk
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.SERIOUS_NEWS_TOPICS
import com.cognitivefirewall.android.core.contracts.TOPIC_DISPLAY_ORDER
import com.cognitivefirewall.android.core.contracts.Topic
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.effectiveTopicOfWire
import com.cognitivefirewall.android.core.contracts.isTopicEnabled
import com.cognitivefirewall.android.core.contracts.wireName
import com.cognitivefirewall.android.core.scoring.TOPIC_LABELS
import com.cognitivefirewall.android.core.testsupport.Mismatches
import com.cognitivefirewall.android.core.testsupport.Vectors
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays packages/contracts/vectors/nudge-policy.v1.json (NudgePolicyVectorFileSchema in
 * packages/risk-core/src/policy/nudge-policy-vectors.ts): the reason vocabularies and their order, the topic display
 * order / serious-news preset / names, NudgePreferences decoding (defaults, strictness), effectiveTopic /
 * isTopicEnabled, and every decision case through decideNudge / decideAlert / classifyNudgeTier / filteredByTopic.
 * Every case passes its thresholds and the factual-claims-only flag explicitly, so a change of the default nudge
 * threshold (75) or of the flag default (off) never touches this test.
 */
class NudgePolicyVectorsTest {
    private val fileName = "nudge-policy.v1.json"
    private val file: JsonObject = Vectors.tree(fileName).jsonObject

    private fun JsonElement.str(): String = jsonPrimitive.content

    private fun JsonElement?.strOrNull(): String? = if (this == null || this is JsonNull) null else jsonPrimitive.content

    private fun JsonElement.strings(): List<String> = jsonArray.map { it.str() }

    private fun topics(names: List<String>): List<Topic> = names.map { name -> Topic.entries.single { it.wireName() == name } }

    /** NudgePreferencesSchema.safeParse: defaults for missing keys, unknown keys / wrong types / unknown topics rejected. */
    private fun parsePreferences(raw: JsonElement): NudgePreferences? = try {
        ContractJson.json.decodeFromJsonElement(NudgePreferences.serializer(), raw).takeIf { it.validate().isEmpty() }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Every NudgePreferences key, in schema order (the decision input must carry all of them). */
    private val preferenceKeys: List<String> = NudgePreferences.serializer().descriptor.let { d -> (0 until d.elementsCount).map(d::getElementName) }

    /**
     * The typed decision input the TS `preferences` object becomes on the device: a missing key means the value was
     * never fully resolved, so it is unreadable (null → invalid_preferences), exactly like TS readPreferences; an
     * object that does not decode is unreadable too. Duplicate topics decode and are rejected by decideNudge itself.
     */
    private fun decisionPreferences(raw: JsonElement?): NudgePreferences? {
        if (raw == null || raw is JsonNull) return null
        val obj = raw.jsonObject
        if (preferenceKeys.any { it !in obj }) return null
        return try {
            ContractJson.json.decodeFromJsonElement(NudgePreferences.serializer(), obj)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    @Test
    fun headerReasonsAndTopicsAreTheKotlinVocabulary() {
        assertEquals("cf-nudge-policy", file.getValue("format").str())
        assertEquals(1, file.getValue("version").jsonPrimitive.int)
        assertEquals(CONTRACT_VERSION, file.getValue("contractVersion").str())
        val reasons = file.getValue("reasons").jsonObject
        assertEquals(NudgeDecisionReason.entries.map { it.wireName() }, reasons.getValue("nudge").strings())
        assertEquals(OverlayDecisionReason.entries.map { it.wireName() }, reasons.getValue("overlay").strings())
        val t = file.getValue("topics").jsonObject
        assertEquals(TOPIC_DISPLAY_ORDER.map { it.wireName() }, t.getValue("displayOrder").strings())
        assertEquals(Topic.entries.toSet(), TOPIC_DISPLAY_ORDER.toSet())
        assertEquals(SERIOUS_NEWS_TOPICS.map { it.wireName() }, t.getValue("seriousNewsPreset").strings())
        val labels = t.getValue("labels").jsonArray.map { it.jsonObject }
        assertEquals(TOPIC_DISPLAY_ORDER.map { it.wireName() }, labels.map { it.getValue("topic").str() })
        for (row in labels) {
            val topic = topics(listOf(row.getValue("topic").str())).single()
            val label = row.getValue("label").jsonObject
            assertEquals(topic.name, label.getValue("en-US").str(), TOPIC_LABELS.getValue(topic).en)
            assertEquals(topic.name, label.getValue("zh-CN").str(), TOPIC_LABELS.getValue(topic).zh)
        }
        val defaults = t.getValue("defaultsFromEmpty").jsonObject
        val empty = ContractJson.json.decodeFromString(NudgePreferences.serializer(), "{}")
        assertEquals(defaults.getValue("enabledTopics").strings(), empty.enabledTopics.map { it.wireName() })
        assertEquals(defaults.getValue("opinionLabels").jsonPrimitive.boolean, empty.opinionLabels)
        // The decision input has exactly the six NudgePreferences keys, in the TS schema order.
        val allOn = file.getValue("decisionCases").jsonArray.first().jsonObject.getValue("input").jsonObject.getValue("preferences").jsonObject
        assertEquals(allOn.keys.toList(), preferenceKeys)
    }

    @Test
    fun replaysEveryPreferenceCase() {
        val m = Mismatches()
        val cases = file.getValue("preferenceCases").jsonArray.map { it.jsonObject }
        for (c in cases) {
            val name = c.getValue("name").str()
            val expect = c.getValue("expect").jsonObject
            val parsed = parsePreferences(c.getValue("input"))
            m.expectEqual(name, "valid", expect.getValue("valid").jsonPrimitive.boolean, parsed != null)
            if (parsed != null) {
                m.expectEqual(name, "enabledTopics", expect.getValue("enabledTopics").strings(), parsed.enabledTopics.map { it.wireName() })
                m.expectEqual(name, "opinionLabels", expect.getValue("opinionLabels").jsonPrimitive.boolean, parsed.opinionLabels)
            }
        }
        m.assertNone("$fileName preferenceCases")
        println("$fileName: ${cases.size} preference cases replayed, all equal")
    }

    @Test
    fun replaysEveryTopicCase() {
        val m = Mismatches()
        val cases = file.getValue("topicCases").jsonArray.map { it.jsonObject }
        for ((i, c) in cases.withIndex()) {
            val raw = c["topic"].strOrNull()
            val prefs = NudgePreferences(enabledTopics = topics(c.getValue("enabledTopics").strings()))
            val expect = c.getValue("expect").jsonObject
            val effective = effectiveTopicOfWire(raw)
            m.expectEqual("topicCases[$i] ($raw)", "effectiveTopic", expect.getValue("effectiveTopic").str(), effective.wireName())
            m.expectEqual("topicCases[$i] ($raw)", "enabled", expect.getValue("enabled").jsonPrimitive.boolean, isTopicEnabled(prefs, effective))
        }
        m.assertNone("$fileName topicCases")
        println("$fileName: ${cases.size} topic cases replayed, all equal")
    }

    @Test
    fun replaysEveryDecisionCase() {
        val m = Mismatches()
        val cases = file.getValue("decisionCases").jsonArray.map { it.jsonObject }
        assertEquals("unique case names", cases.size, cases.map { it.getValue("name").str() }.toSet().size)
        for (c in cases) {
            val name = c.getValue("name").str()
            val input = c.getValue("input").jsonObject
            val expect = c.getValue("expect").jsonObject
            val risk = ContractJson.json.decodeFromJsonElement(PreliminaryRisk.serializer(), input.getValue("risk"))
            m.expect(name, risk.validate().isEmpty(), "risk is contract-valid")
            val g = input.getValue("gates").jsonObject
            val gates = ProtectionGates(
                isRecording = g.getValue("isRecording").jsonPrimitive.boolean,
                canAutoAnalyze = g.getValue("canAutoAnalyze").jsonPrimitive.boolean,
                canAutoAlert = g.getValue("canAutoAlert").jsonPrimitive.boolean,
                canManualAnalyze = g.getValue("canManualAnalyze").jsonPrimitive.boolean,
            )
            val selective = input["selectiveApps"]?.jsonObject?.let {
                SelectiveAppsAlertContext(
                    required = it.getValue("required").jsonPrimitive.boolean,
                    sourceAppAllowed = it.getValue("sourceAppAllowed").jsonPrimitive.boolean,
                    sourceAppStillForeground = it.getValue("sourceAppStillForeground").jsonPrimitive.boolean,
                )
            }
            val platform = Platform.entries.single { it.wireName() == input.getValue("platform").str() }
            val locale = UiLocale.entries.single { it.wireName() == input.getValue("locale").str() }
            val origin = if (input.getValue("origin").str() == "manual") AlertOrigin.MANUAL else AlertOrigin.AUTOMATIC
            val resultEpoch = input.getValue("resultEpoch").jsonPrimitive.long
            val currentEpoch = input.getValue("currentEpoch").jsonPrimitive.long
            val visible = input.getValue("contentStillVisible").jsonPrimitive.boolean
            val prefs = decisionPreferences(input["preferences"])
            // Optional factual-claims-only rule: explicit in every case (the device default is off).
            val factualClaimsOnly = input.getValue("factualClaimsOnly").jsonPrimitive.boolean

            val d = decideNudge(
                NudgeDecisionInput(
                    risk = risk,
                    preferences = prefs,
                    platform = platform,
                    locale = locale,
                    gates = gates,
                    resultEpoch = resultEpoch,
                    currentEpoch = currentEpoch,
                    contentStillVisible = visible,
                    selectiveApps = selective,
                    alreadyNudgedForKey = input.getValue("alreadyNudgedForKey").jsonPrimitive.boolean,
                    rateLimitAllows = input.getValue("rateLimitAllows").jsonPrimitive.boolean,
                    alreadyLabeledForKey = input.getValue("alreadyLabeledForKey").jsonPrimitive.boolean,
                    anchorContentId = input.getValue("anchorContentId").str(),
                    origin = origin,
                    factualClaimsOnly = factualClaimsOnly,
                ),
            )
            val alertIn = input.getValue("alert").jsonObject
            val a = decideAlert(
                AlertDecisionInput(
                    risk = risk,
                    threshold = alertIn.getValue("threshold").jsonPrimitive.int,
                    gates = gates,
                    resultEpoch = resultEpoch,
                    currentEpoch = currentEpoch,
                    contentStillVisible = visible,
                    alreadyWarnedForKey = alertIn.getValue("alreadyWarnedForKey").jsonPrimitive.boolean,
                    rateLimitAllows = alertIn.getValue("rateLimitAllows").jsonPrimitive.boolean,
                    selectiveApps = selective,
                    origin = origin,
                ),
            )
            val th = input.getValue("thresholds").jsonObject
            val storedTier = classifyNudgeTier(risk, TierThresholds(th.getValue("alertThreshold").jsonPrimitive.int, th.getValue("nudgeThreshold").jsonPrimitive.int, factualClaimsOnly))
            // TS strictPreferences: fully resolved AND schema-valid, else null.
            val strict = prefs?.takeIf { it.validate().isEmpty() }

            val en = expect.getValue("nudge").jsonObject
            m.expectEqual(name, "nudge.instant", en.getValue("instant").jsonPrimitive.boolean, d.instant)
            m.expectEqual(name, "nudge.showInApp", en.getValue("showInApp").jsonPrimitive.boolean, d.showInApp)
            m.expectEqual(name, "nudge.reason", en.getValue("reason").str(), d.reason.wireName())
            val eo = expect.getValue("overlay").jsonObject
            m.expectEqual(name, "overlay.show", eo.getValue("show").jsonPrimitive.boolean, d.overlay.show)
            m.expectEqual(name, "overlay.reason", eo.getValue("reason").str(), d.overlay.reason.wireName())
            val label = eo["label"]?.takeIf { it !is JsonNull }?.jsonObject
            m.expectEqual(name, "overlay.label.tier", label?.getValue("tier")?.str(), d.overlay.label?.tier?.wireName())
            m.expectEqual(name, "overlay.label.text", label?.getValue("text")?.str(), d.overlay.label?.text)
            m.expectEqual(name, "overlay.label.anchor", label?.getValue("anchorContentId")?.str(), d.overlay.label?.anchorContentId)
            val ea = expect.getValue("alert").jsonObject
            m.expectEqual(name, "alert.notify", ea.getValue("notify").jsonPrimitive.boolean, a.notify)
            m.expectEqual(name, "alert.showInApp", ea.getValue("showInApp").jsonPrimitive.boolean, a.showInApp)
            m.expectEqual(name, "alert.reason", ea.getValue("reason").str(), a.reason.wireName())
            m.expectEqual(name, "storedTier", expect.getValue("storedTier").str(), storedTier.wireName())
            m.expectEqual(name, "filteredByTopic", expect.getValue("filteredByTopic").jsonPrimitive.boolean, filteredByTopic(storedTier, risk, strict))
        }
        m.assertNone("$fileName decisionCases")
        println("$fileName: ${cases.size} decision cases replayed, all equal")
    }

    /** The file covers what the Kotlin port must honour: topic filter, opinion switch, scam independence, precedence. */
    @Test
    fun coverageAndScamIndependence() {
        val cases = file.getValue("decisionCases").jsonArray.map { it.jsonObject }
        val reasons = cases.flatMap { c ->
            val e = c.getValue("expect").jsonObject
            listOf(e.getValue("nudge").jsonObject.getValue("reason").str(), e.getValue("overlay").jsonObject.getValue("reason").str())
        }.toSet()
        for (r in listOf("topic_disabled", "opinion_labels_off", "nudge", "label", "invalid_preferences", "manual_in_app", "stale_epoch")) assertTrue(r, r in reasons)
        // Mixed results are nudged by default and refused only with the factual-claims-only flag on.
        val mixed = cases.filter { it.getValue("input").jsonObject.getValue("risk").jsonObject.getValue("contentKind").str() == "mixed" }
        assertTrue(mixed.any { !it.getValue("input").jsonObject.getValue("factualClaimsOnly").jsonPrimitive.boolean && it.getValue("expect").jsonObject.getValue("nudge").jsonObject.getValue("reason").str() == "nudge" })
        assertTrue(mixed.any { it.getValue("input").jsonObject.getValue("factualClaimsOnly").jsonPrimitive.boolean && it.getValue("expect").jsonObject.getValue("nudge").jsonObject.getValue("reason").str() == "not_nudge_tier" })
        val scams = cases.filter { it.getValue("expect").jsonObject.getValue("storedTier").str() == NudgeTier.SCAM_ALERT.wireName() }
        assertTrue(scams.isNotEmpty())
        for (c in scams) {
            val e = c.getValue("expect").jsonObject
            assertTrue(c.getValue("name").str(), e.getValue("alert").jsonObject.getValue("notify").jsonPrimitive.boolean)
            assertTrue(c.getValue("name").str(), !e.getValue("filteredByTopic").jsonPrimitive.boolean)
        }
        // Never dependent on the default nudge threshold: every non-null preferences object names its threshold.
        for (c in cases) {
            val p = c.getValue("input").jsonObject["preferences"]
            if (p != null && p !is JsonNull) assertTrue(c.getValue("name").str(), "nudgeThreshold" in p.jsonObject)
        }
    }
}

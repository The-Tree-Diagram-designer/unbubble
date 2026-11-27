package com.cognitivefirewall.android.core.session

import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.PersistedProtectionState
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ProtectionEffectType
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionEventType
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.ProtectionVectorFile
import com.cognitivefirewall.android.core.contracts.RejectionReason
import com.cognitivefirewall.android.core.contracts.WakeResult
import com.cognitivefirewall.android.core.testsupport.Mismatches
import com.cognitivefirewall.android.core.testsupport.Vectors
import com.cognitivefirewall.android.core.testsupport.encode
import com.cognitivefirewall.android.core.testsupport.encodeTree
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays EVERY step of packages/contracts/vectors/protection-machine.v1.json through the Kotlin
 * port and checks, per step: snapshot, ordered effects, wakeResult, rejected and gates —
 * (1) as decoded Kotlin objects (structural equality), (2) as JSON trees, and (3) byte-for-byte
 * against the compact re-serialization of the vector's own JSON (key order included).
 */
class ProtectionVectorsTest {
    private val fileName = "protection-machine.v1.json"
    private val text = Vectors.text(fileName)
    private val file: ProtectionVectorFile = ContractJson.json.decodeFromString(ProtectionVectorFile.serializer(), text)
    private val raw = ContractJson.json.parseToJsonElement(text).jsonObject

    private val effectsSerializer = ListSerializer(ProtectionEffect.serializer())
    private val wakeSerializer = WakeResult.serializer().nullable
    private val rejectedSerializer = RejectionReason.serializer().nullable

    @Test
    fun fileHeaderAndContractConstraints() {
        assertEquals("cf-protection-vectors", file.format)
        assertEquals(1, file.version)
        assertEquals("scripts/gen-protection-vectors.ts", file.generatedBy)
        assertEquals(emptyList<Any>(), file.validate())
        assertTrue("expected >= 30 vectors, got ${file.vectors.size}", file.vectors.size >= 30)
        assertEquals("vector names must be unique", file.vectors.size, file.vectors.map { it.name }.toSet().size)
        assertEquals(setOf(Platform.ANDROID, Platform.IOS), file.vectors.map { it.initial.platform }.toSet())
    }

    @Test
    fun replaysEveryStepExactly() {
        val m = Mismatches()
        val rawVectors = raw.getValue("vectors").jsonArray
        assertEquals(file.vectors.size, rawVectors.size)
        var steps = 0
        var restored = 0
        file.vectors.forEachIndexed { vi, vector ->
            val rawVector = rawVectors[vi].jsonObject
            // Replay starts from the vector's own `initial` (never rebuilt). It must be a boot snapshot:
            // initialProtectionSnapshot(platform, capability) with at most the persisted fields restored over it,
            // i.e. a fresh session, screen and epoch.
            val initial = vector.initial
            m.expectEqual(vector.name, "initial == restoreProtectionSnapshot(platform, capability, persisted(initial))",
                restoreProtectionSnapshot(initial.platform, initial.globalCapability, persistedProtectionState(initial)), initial)
            if (initial != initialProtectionSnapshot(initial.platform, initial.globalCapability)) restored++
            m.expectEqual(vector.name, "initial bytes", rawVector.getValue("initial").toString(), encode(ProtectionSnapshot.serializer(), initial))

            val rawSteps = rawVector.getValue("steps").jsonArray
            var snapshot = initial
            vector.steps.forEachIndexed { si, step ->
                val where = "${vector.name} step $si (${step.event.eventType})"
                val rawStep = rawSteps[si].jsonObject
                val rawExpect = rawStep.getValue("expect").jsonObject

                // The event itself must round-trip byte-for-byte (discriminator first, same keys).
                m.expectEqual(where, "event bytes", rawStep.getValue("event").toString(), encode(ProtectionEvent.serializer(), step.event))

                val t = reduceProtection(snapshot, step.event)
                val gates = protectionGates(t.snapshot)

                // (1) objects
                m.expectEqual(where, "snapshot", step.expect.snapshot, t.snapshot)
                m.expectEqual(where, "effects", step.expect.effects, t.effects)
                m.expectEqual(where, "wakeResult", step.expect.wakeResult, t.wakeResult)
                m.expectEqual(where, "rejected", step.expect.rejected, t.rejected)
                m.expectEqual(where, "gates", step.expect.gates, gates)

                // (2) JSON trees and (3) bytes
                checkJson(m, where, "snapshot", rawExpect.getValue("snapshot"), encodeTree(ProtectionSnapshot.serializer(), t.snapshot),
                    encode(ProtectionSnapshot.serializer(), t.snapshot))
                checkJson(m, where, "effects", rawExpect.getValue("effects"), encodeTree(effectsSerializer, t.effects),
                    encode(effectsSerializer, t.effects))
                checkJson(m, where, "wakeResult", rawExpect.getValue("wakeResult"), encodeTree(wakeSerializer, t.wakeResult),
                    encode(wakeSerializer, t.wakeResult))
                checkJson(m, where, "rejected", rawExpect.getValue("rejected"), encodeTree(rejectedSerializer, t.rejected),
                    encode(rejectedSerializer, t.rejected))
                checkJson(m, where, "gates", rawExpect.getValue("gates"), encodeTree(ProtectionGates.serializer(), gates),
                    encode(ProtectionGates.serializer(), gates))

                snapshot = t.snapshot
                steps++
            }
        }
        m.assertNone("protection-machine.v1.json")
        assertTrue("some vectors start from a restored (boot) snapshot", restored > 0)
        println("protection-machine.v1.json: ${file.vectors.size} vectors / $steps steps replayed ($restored from a restored snapshot), all equal")
    }

    /** PERSIST_SETTINGS stores exactly PersistedProtectionState; it round-trips through the boot overlay. */
    @Test
    fun persistedStateRoundTripsThroughTheBootOverlay() {
        val m = Mismatches()
        for (vector in file.vectors) {
            for ((si, step) in vector.steps.withIndex()) {
                val s = step.expect.snapshot
                val persisted = persistedProtectionState(s)
                val tree = encodeTree(PersistedProtectionState.serializer(), persisted)
                m.expectEqual("${vector.name} step $si", "persisted keys",
                    listOf("mode", "disclosureAcceptedVersion", "selectiveApps", "lastUserAction", "settings"), tree.jsonObject.keys.toList())
                val back = ContractJson.json.decodeFromJsonElement(PersistedProtectionState.serializer(), tree)
                val booted = restoreProtectionSnapshot(s.platform, s.globalCapability, back)
                m.expectEqual("${vector.name} step $si", "restored persisted fields", persisted, persistedProtectionState(booted))
                m.expectEqual("${vector.name} step $si", "restored session is fresh",
                    initialProtectionSnapshot(s.platform, s.globalCapability).session, booted.session)
            }
        }
        m.assertNone("persisted state round trip")
    }

    @Test
    fun exercisesEveryEventEffectWakeResultRejectionAndState() {
        val steps = file.vectors.flatMap { it.steps }
        assertEquals(ProtectionEventType.entries.toSet(), steps.map { it.event.eventType }.toSet())
        assertEquals(ProtectionEffectType.entries.toSet(), steps.flatMap { s -> s.expect.effects.map { it.effectType } }.toSet())
        assertEquals(WakeResult.entries.toSet(), steps.mapNotNull { it.expect.wakeResult }.toSet())
        assertEquals(RejectionReason.entries.toSet(), steps.mapNotNull { it.expect.rejected }.toSet())
        assertEquals(CaptureSessionState.entries.toSet(), steps.map { it.expect.snapshot.session.state }.toSet())
    }

    private fun checkJson(m: Mismatches, where: String, what: String, expected: JsonElement, actualTree: JsonElement, actualBytes: String) {
        m.expectEqual(where, "$what JSON tree", expected, actualTree)
        m.expectEqual(where, "$what bytes", expected.toString(), actualBytes)
        if (expected is JsonArray) m.expectEqual(where, "$what length", expected.size, (actualTree as? JsonArray)?.size)
    }
}

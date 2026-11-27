package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.runtime.FloatTensor
import com.cognitivefirewall.android.freetier.runtime.OnnxStudentModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * student-manifest-2 minor 1: the optional f10_pointer block. The *.f10*.json
 * fixtures were written by the REAL exporter functions (s05_export_onnx.py f10_block / f10_from_decision / finalize_manifest,
 * imported read-only, on the existing l1-base final fixture and a SYNTHETIC decision). Old kits keep working.
 */
class StudentManifest2F10Test {
    private val dir = File("src/test/resources/freetier/manifest2")
    private fun read(name: String) = File(dir, name).readText()
    private val pack = LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText())

    private fun edited(name: String, f: (MutableMap<String, JsonElement>) -> Unit): String {
        val m = Json.parseToJsonElement(read(name)).jsonObject.toMutableMap(); f(m); return JsonObject(m).toString()
    }
    private fun f10Edited(f: (MutableMap<String, JsonElement>) -> Unit) = edited("student-manifest-2.l1-base.f10.final.json") { m ->
        val b = m.getValue("f10_pointer").jsonObject.toMutableMap(); f(b); m["f10_pointer"] = JsonObject(b)
    }

    @Test fun aDecidedPointerIsReadAndJoinsTheOutputs() {
        val m = StudentManifest2.parse(read("student-manifest-2.l1-base.f10.final.json"))
        assertFalse(m.draft); assertEquals(1, m.manifestMinor)
        val f = m.f10Pointer!!
        assertEquals(StudentManifest2.F10_OUTPUT, f.output); assertEquals(0.9, f.threshold!!, 1e-12); assertTrue(f.decided)
        assertEquals(listOf(StudentManifest2.POINTER_OUTPUT, StudentManifest2.COUNT_OUTPUT, StudentManifest2.F10_OUTPUT), m.outputNames.takeLast(3))
        assertEquals(0.9, m.spec().f10!!.threshold!!, 1e-12)
        m.requireFinal(); m.requirePairsWith(pack)
    }

    @Test fun aDisabledPointerIsADecisionToo() {
        val m = StudentManifest2.parse(read("student-manifest-2.l1-base.f10off.final.json"))
        assertNull(m.f10Pointer!!.threshold); assertTrue(m.f10Pointer!!.decided)
        assertNotNull(m.spec().f10); assertNull(m.spec().f10!!.threshold)
        m.requireFinal()
    }

    @Test fun anUndecidedPointerKeepsTheKitADraft() {
        val d = StudentManifest2.parse(read("student-manifest-2.l1-base.f10.draft.json"))
        assertTrue(d.draft); assertFalse(d.f10Pointer!!.decided)
        assertThrows(IllegalArgumentException::class.java) { d.requireFinal() }
        // even a manifest labelled final is refused at run time while the threshold is undecided
        val forged = StudentManifest2.parse(f10Edited { it["decided"] = JsonPrimitive(false) })
        assertFalse(forged.draft); assertThrows(IllegalArgumentException::class.java) { forged.requireFinal() }
    }

    @Test fun oldKitsHaveNoPointerAndKeepWorking() {
        for (n in listOf("student-manifest-2.l1-base.final.json", "student-manifest-2.l2-merged.final.json")) {
            val m = StudentManifest2.parse(read(n))
            assertEquals(0, m.manifestMinor); assertNull(m.f10Pointer); assertNull(m.spec().f10)
            assertFalse(StudentManifest2.F10_OUTPUT in m.outputNames)
            m.requireFinal()
        }
    }

    @Test fun malformedPointerBlocksAreRefused() {
        val bad = listOf(
            edited("student-manifest-2.l1-base.f10.final.json") { it.remove("manifest_minor") },
            f10Edited { it["threshold"] = JsonPrimitive(1.2) },
            f10Edited { it["threshold"] = JsonPrimitive(0.0) },
            f10Edited { it["output"] = JsonPrimitive("ptr_logits") },
            f10Edited { it["none_index"] = JsonPrimitive(1) },
            f10Edited { it["fact"] = JsonPrimitive("F4") },
            edited("student-manifest-2.l1-base.f10.final.json") { m ->
                val o = m.getValue("onnx").jsonObject.toMutableMap(); val outs = o.getValue("outputs").jsonObject.toMutableMap()
                outs.remove(StudentManifest2.F10_OUTPUT); o["outputs"] = JsonObject(outs); m["onnx"] = JsonObject(o)
            },
        )
        bad.forEachIndexed { i, b -> assertThrows("malformed case $i", IllegalArgumentException::class.java) { StudentManifest2.parse(b) } }
        // null threshold is fine (disabled)
        assertNull(StudentManifest2.parse(f10Edited { it["threshold"] = JsonNull }).f10Pointer!!.threshold)
    }

    @Test fun theRunnerReadsTheF10OutputOnlyWhenTheManifestHasIt() {
        val t = 9
        fun tensors(m: StudentManifest2, withF10: Boolean): Map<String, FloatTensor> {
            val out = LinkedHashMap<String, FloatTensor>()
            for (h in m.postHeads) out["logits_" + h.fact] = FloatTensor(longArrayOf(1, h.classes.size.toLong()), FloatArray(h.classes.size))
            for (h in m.claimHeads) out["logits_" + h.fact] = FloatTensor(longArrayOf(1, 3, h.classes.size.toLong()), FloatArray(3 * h.classes.size))
            out[StudentManifest2.POINTER_OUTPUT] = FloatTensor(longArrayOf(1, 3, (t + 1).toLong()), FloatArray(3 * (t + 1)))
            out[StudentManifest2.COUNT_OUTPUT] = FloatTensor(longArrayOf(1, 3), FloatArray(3))
            if (withF10) out[StudentManifest2.F10_OUTPUT] = FloatTensor(longArrayOf(1, 3, (t + 1).toLong()), FloatArray(3 * (t + 1)) { it.toFloat() })
            return out
        }
        val m10 = StudentManifest2.parse(read("student-manifest-2.l1-base.f10.final.json"))
        val o = OnnxStudentModel.convert(tensors(m10, true), m10, t)
        assertEquals(3, o.f10Pointer!!.size); assertEquals((t + 1).toFloat(), o.f10Pointer!![1][0], 0f)
        assertThrows(IllegalStateException::class.java) { OnnxStudentModel.convert(tensors(m10, false), m10, t) }
        val old = StudentManifest2.parse(read("student-manifest-2.l1-base.final.json"))
        assertNull(OnnxStudentModel.convert(tensors(old, true), old, t).f10Pointer)
    }
}

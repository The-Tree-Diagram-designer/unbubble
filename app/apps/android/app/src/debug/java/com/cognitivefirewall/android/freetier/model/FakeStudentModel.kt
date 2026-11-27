package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.freetier.text.EncodedPost
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * FAKE, DEBUG BUILDS ONLY: this file lives in src/debug, so no release APK contains it (ReleaseFakeDataAuditTest); its tests
 * are in src/testDebug. A debug / test stand-in for the multi-claim student: it does NOT read the text. It replays
 * fixed output samples ([SAMPLES_JSON], or samples given to it) as logits in the real ONNX layout ([StudentModelOutput]), so the
 * whole decode -> law -> ClaimVerdict path runs for real on made-up facts. [fake] is true and [id] says FAKE: anything it
 * produces must be labelled as fake wherever it shows, never presented as an analysis. Which sample answers an item:
 * [pick] (default: the sample named by [fixed], else a stable choice from the encoded ids).
 *
 * Sample format (one JSON object per sample): name; count (the claim count head's answer, 1–3); F1, F5 (post facts);
 * claims: [{F4, F2, F3, F6a, F7, F8, F9, F10, near?}] where F4 = sentence index (0 = headline slot), -1 = no main claim sentence,
 * or an index past the encoded sentences (the fake then points at a non-sentence token: the decoder's out-of-range case);
 * near = {fact: runner-up} makes that head near the edge (top ≈ 0.2–0.5); slots (optional) = claim rows in the output
 * (default 3, the ONNX layout; rows past the claims list are all-zero logits). F10 sentence pointer (only when the spec has an
 * F10 rule, student-manifest-2 minor 1): F10s = the claim's incidental level-5 sentence index (absent = a flat row over the
 * markers), F10weak = true makes that sentence only slightly ahead (top ≈ 0.35 with four sentences).
 */
class FakeStudentModel(
    private val spec: MultiClaimSpec,
    private val samplesJson: String = SAMPLES_JSON,
    private val fixed: String? = null,
    private val pick: ((EncodedPost) -> Int)? = null,
) : StudentModel {
    override val id: String = "FAKE-student05-debug"
    override val fake: Boolean = true

    private val samples: List<JsonObject> = Json.parseToJsonElement(samplesJson).jsonObject["samples"]!!.jsonArray.map { it.jsonObject }
    val names: List<String> get() = samples.map { it["name"]!!.jsonPrimitive.content }

    init { require(samples.isNotEmpty()) { "no fake samples" } }

    /** The fake answering with sample [name] (for tests and the debug switch). */
    fun with(name: String): FakeStudentModel = FakeStudentModel(spec, samplesJson, name)

    override fun run(item: EncodedPost): StudentModelOutput {
        val i = when {
            fixed != null -> names.indexOf(fixed).also { require(it >= 0) { "no fake sample $fixed" } }
            pick != null -> Math.floorMod(pick.invoke(item), samples.size)
            else -> Math.floorMod(item.ids.contentHashCode(), samples.size)
        }
        return outputOf(samples[i], item)
    }

    private fun outputOf(s: JsonObject, item: EncodedPost): StudentModelOutput {
        val claims = s["claims"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
        val slots = s["slots"]?.jsonPrimitive?.int ?: spec.maxClaims
        fun logits(h: MultiClaimSpec.Head, value: String?, near: String?): FloatArray {
            val z = FloatArray(h.classes.size)
            if (value == null) return z
            val k = h.classes.indexOf(value); require(k >= 0) { "fake sample: ${h.fact}=$value is not an option" }
            if (near != null) { val r = h.classes.indexOf(near); require(r >= 0 && r != k) { "fake near ${h.fact}=$near" }; z[k] = 1.0f; z[r] = 0.8f } else z[k] = 8f
            return z
        }
        val post = spec.postHeads.associate { h -> h.fact to logits(h, s[h.fact]?.jsonPrimitive?.content, null) }
        val claimLogits = spec.claimHeads.associate { h ->
            h.fact to List(slots) { k ->
                val c = claims.getOrNull(k)
                logits(h, c?.get(h.fact)?.jsonPrimitive?.content, c?.get("near")?.jsonObject?.get(h.fact)?.jsonPrimitive?.content)
            }
        }
        val t = item.ids.size
        val pointer = List(slots) { k ->
            val row = FloatArray(1 + t) { -1e4f }
            row[0] = 0f
            for (m in item.starts) row[1 + m] = 0f
            val j = claims.getOrNull(k)?.get("F4")?.jsonPrimitive?.intOrNull
            when {
                j == null -> Unit
                j < 0 -> row[0] = 8f
                j < item.starts.size -> row[1 + item.starts[j]] = 8f
                else -> row[t] = 8f // the last token ([sep]): not a sentence marker
            }
            row
        }
        val f10 = if (spec.f10 == null) null else List(slots) { k ->
            val row = FloatArray(1 + t) { -1e4f }
            for (m in item.starts) row[1 + m] = 0f
            val c = claims.getOrNull(k)
            val j = c?.get("F10s")?.jsonPrimitive?.intOrNull
            if (j != null && j in item.starts.indices) row[1 + item.starts[j]] = if (c?.get("F10weak")?.jsonPrimitive?.content == "true") 0.5f else 8f
            row
        }
        val count = FloatArray(spec.countClasses.size)
        val n = s["count"]?.jsonPrimitive?.int ?: claims.size.coerceIn(1, 3)
        count[spec.countClasses.indexOf(n).also { require(it >= 0) { "fake count $n" } }] = 8f
        return StudentModelOutput(post, claimLogits, pointer, count, f10)
    }

    companion object {
        /** A stand-in encoding with the real layout ([cls] + per sentence ([marker] + tokens) + [sep], ≤ 2,048 ids): token ids are
         *  dummies (one per 4 code points), only the marker positions matter to the decoder. FAKE, like the model. */
        fun encode(sentences: List<String>, maxLen: Int = 2048): EncodedPost {
            val ids = ArrayList<Int>(); val starts = ArrayList<Int>()
            ids.add(2)
            var trunc = false
            var full = 2
            for (s in sentences) {
                val n = maxOf(1, s.codePointCount(0, s.length) / 4)
                full += 1 + n
                if (trunc || ids.size + 1 + n + 1 > maxLen) { trunc = true; continue }
                starts.add(ids.size); ids.add(7)
                repeat(n) { ids.add(100) }
            }
            ids.add(1)
            return EncodedPost(ids.toIntArray(), starts.toIntArray(), trunc, full, sentences.size)
        }

        /** FAKE outputs (made-up facts; they do not describe any text). */
        const val SAMPLES_JSON: String = """{"what": "FAKE student outputs for debug builds and tests: not a model, never read the text", "samples": [
 {"name": "one_nudge_l5", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "med_drugs", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"}]},
 {"name": "two_claims_nudge_second", "count": 2, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "ordinary_choice", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"},
             {"F4": 2, "F2": "asserts_own", "F3": "fact", "F6a": "hostility", "F7": "L_hearsay", "F8": "not_specific", "F9": "none", "F10": "none"}]},
 {"name": "three_claims_mixed", "count": 3, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "med_drugs", "F7": "L_none", "F8": "not_specific", "F9": "generalised", "F10": "none"},
             {"F4": 2, "F2": "asserts_own", "F3": "fact", "F6a": "med_drugs", "F7": "L_none", "F8": "named_primary_source", "F9": "none", "F10": "none"},
             {"F4": 3, "F2": "reports_no_stance", "F3": "fact", "F6a": "ordinary_choice", "F7": "S", "F8": "not_specific", "F9": "none", "F10": "none"}]},
 {"name": "no_main_claim", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": -1, "F2": "unclear", "F3": "no_claim", "F6a": "nothing", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"}]},
 {"name": "scam_check", "count": 1, "F1": "yes", "F5": "check",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "ordinary_choice", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"}]},
 {"name": "scam_strong", "count": 1, "F1": "yes", "F5": "strong",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "own_money", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"}]},
 {"name": "incidental_level5", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "opinion", "F6a": "ordinary_choice", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "yes_unsupported", "F10s": 3}]},
 {"name": "pointer_out_of_range", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 99, "F2": "asserts_own", "F3": "fact", "F6a": "med_drugs", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"}]},
 {"name": "count_exceeds_slots", "count": 3, "slots": 2, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "med_drugs", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"},
             {"F4": 2, "F2": "asserts_own", "F3": "fact", "F6a": "ordinary_choice", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"}]},
 {"name": "count_below_slots", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "ordinary_choice", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"},
             {"F4": 2, "F2": "asserts_own", "F3": "fact", "F6a": "med_drugs", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"}]},
 {"name": "zero_slots", "count": 1, "slots": 0, "F1": "yes", "F5": "none", "claims": []},
 {"name": "duplicate_pointer", "count": 2, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "med_drugs", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none"},
             {"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "hostility", "F7": "L_none", "F8": "public_record_expected", "F9": "none", "F10": "none"}]},
 {"name": "unsure_evidence", "count": 1, "F1": "yes", "F5": "none",
  "claims": [{"F4": 1, "F2": "asserts_own", "F3": "fact", "F6a": "hostility", "F7": "L_none", "F8": "not_specific", "F9": "none", "F10": "none", "near": {"F7": "S"}}]}
]}"""
    }
}

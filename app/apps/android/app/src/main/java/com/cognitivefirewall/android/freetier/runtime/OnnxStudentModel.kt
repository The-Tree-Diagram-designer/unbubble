package com.cognitivefirewall.android.freetier.runtime

import com.cognitivefirewall.android.freetier.model.StudentManifest2
import com.cognitivefirewall.android.freetier.model.StudentModel
import com.cognitivefirewall.android.freetier.model.StudentModelOutput
import com.cognitivefirewall.android.freetier.text.EncodedPost

/**
 * A STUDENT-05 layer on an ONNX session (batch 1, no padding): feeds exactly what the export takes (input_ids int64 [1,T],
 * attention_mask int64 [1,T] all ones, start_mask [1,T] true / 1 at [EncodedPost.starts], bool or int64 as the manifest says) and
 * reads the outputs by name into [StudentModelOutput]: logits_F1 [1,4], logits_F5 [1,3], logits_<claim fact> [1,3,K],
 * ptr_logits [1,3,1+T], count_logits [1,3], and f10_ptr_logits [1,3,1+T] when the manifest has the F10 pointer. A claim output of rank 2 ([1,K], [1,1+T]: single-claim graphs such as the A3 kit)
 * reads as one slot. A wrong shape is an exception (the analyzer turns it into a quiet failure). [fake] marks stand-ins (tiny
 * random kits): their results must be labelled as fake. Not thread-safe (one session, one caller at a time).
 */
class OnnxStudentModel(
    val manifest: StudentManifest2,
    private val session: ModelSession,
    override val fake: Boolean = manifest.student.contains("FAKE", ignoreCase = true),
) : StudentModel, AutoCloseable {
    override val id: String = manifest.student
    private val boolMask = manifest.inputs.getValue("start_mask").dtype == "bool"
    private val outputs = manifest.outputNames

    override fun run(item: EncodedPost): StudentModelOutput {
        val t = item.ids.size
        require(t > 0) { "empty input" }
        val shape = longArrayOf(1, t.toLong())
        val ids = LongArray(t) { item.ids[it].toLong() }
        val att = LongArray(t) { 1L }
        val feeds = LinkedHashMap<String, Feed>()
        feeds["input_ids"] = Feed.Int64(ids, shape)
        feeds["attention_mask"] = Feed.Int64(att, shape)
        feeds["start_mask"] = if (boolMask) Feed.Bool(BooleanArray(t).also { m -> for (s in item.starts) m[s] = true }, shape)
            else Feed.Int64(LongArray(t).also { m -> for (s in item.starts) m[s] = 1L }, shape)
        val out = session.run(feeds, outputs)
        return convert(out, manifest, t)
    }

    override fun close() = session.close()

    override fun toString(): String = "OnnxStudentModel($id, layer ${manifest.layer}, fake=$fake)"

    companion object {
        /** The session's outputs -> [StudentModelOutput] (batch 1). [t] = the input length (pointer rows are 1 + t). */
        fun convert(out: Map<String, FloatTensor>, m: StudentManifest2, t: Int): StudentModelOutput {
            fun get(n: String) = out[n] ?: throw IllegalStateException("model output $n missing")
            val post = m.postHeads.associate { h ->
                val x = get("logits_" + h.fact)
                require(x.shape.size == 2 && x.shape[0] == 1L && x.shape[1] == h.classes.size.toLong()) { "logits_${h.fact} shape ${x.shape.contentToString()}" }
                h.fact to x.data
            }
            val claims = m.claimHeads.associate { h -> h.fact to rows(get("logits_" + h.fact), h.classes.size, "logits_${h.fact}") }
            val pointer = rows(get(StudentManifest2.POINTER_OUTPUT), t + 1, StudentManifest2.POINTER_OUTPUT)
            val c = get(StudentManifest2.COUNT_OUTPUT)
            require(c.shape.size == 2 && c.shape[0] == 1L && c.shape[1] == m.countClasses.size.toLong()) { "count_logits shape ${c.shape.contentToString()}" }
            val f10 = if (m.f10Pointer != null) rows(get(StudentManifest2.F10_OUTPUT), t + 1, StudentManifest2.F10_OUTPUT) else null
            return StudentModelOutput(post, claims, pointer, c.data, f10)
        }

        /** [1,S,K] -> S rows of K; [1,K] -> one row. */
        private fun rows(x: FloatTensor, k: Int, name: String): List<FloatArray> = when {
            x.shape.size == 3 && x.shape[0] == 1L && x.shape[2] == k.toLong() -> List(x.shape[1].toInt()) { s -> x.data.copyOfRange(s * k, (s + 1) * k) }
            x.shape.size == 2 && x.shape[0] == 1L && x.shape[1] == k.toLong() -> listOf(x.data)
            else -> throw IllegalStateException("$name shape ${x.shape.contentToString()} (want [1,S,$k])")
        }
    }
}

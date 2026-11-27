package com.cognitivefirewall.android.freetier.runtime

import com.cognitivefirewall.android.freetier.model.StudentModel
import com.cognitivefirewall.android.freetier.model.StudentModelOutput
import com.cognitivefirewall.android.freetier.text.EncodedPost

/**
 * Test stand-ins for the ONNX seam (no ORT native library for the JVM unit tests): a [ModelSession] that rebuilds the encoded
 * item from the feeds (input_ids, start_mask) and answers with a FAKE student's outputs as ORT would return them (batch 1, the
 * job-959a output names and shapes). FAKE: never reads text, outputs mean nothing.
 */
class ScriptedSession(
    private val student: StudentModel,
    override val outputNames: List<String> = OUTPUTS + F10_OUTPUT,   // like the job-959a ONNX of a student with the F10 pointer (a superset is harmless)
    override val inputNames: List<String> = listOf("input_ids", "attention_mask", "start_mask"),
) : ModelSession {
    var runs = 0; private set
    var closed = false; private set
    val seenFeeds = ArrayList<Map<String, Feed>>()

    override fun run(feeds: Map<String, Feed>, outputs: List<String>): Map<String, FloatTensor> {
        check(!closed) { "session closed" }
        runs++; seenFeeds.add(feeds)
        val ids = (feeds.getValue("input_ids") as Feed.Int64).data.map { it.toInt() }.toIntArray()
        val starts = when (val m = feeds.getValue("start_mask")) {
            is Feed.Bool -> m.data.indices.filter { m.data[it] }
            is Feed.Int64 -> m.data.indices.filter { m.data[it] != 0L }
        }.toIntArray()
        val out = student.run(EncodedPost(ids, starts, false, ids.size, starts.size))
        return tensorsOf(out, ids.size).filterKeys { it in outputs }
    }

    override fun close() { closed = true }

    companion object {
        val OUTPUTS = listOf("logits_F1", "logits_F5", "logits_F2", "logits_F3", "logits_F6a", "logits_F7", "logits_F8", "logits_F9", "logits_F10", "ptr_logits", "count_logits")
        const val F10_OUTPUT = "f10_ptr_logits"

        /** [StudentModelOutput] -> the ONNX tensors (claims [1,S,K], pointer [1,S,1+T], count [1,3]). */
        fun tensorsOf(o: StudentModelOutput, t: Int): Map<String, FloatTensor> {
            val m = LinkedHashMap<String, FloatTensor>()
            for ((f, z) in o.post) m["logits_$f"] = FloatTensor(longArrayOf(1, z.size.toLong()), z)
            for ((f, rows) in o.claims) {
                val k = rows.firstOrNull()?.size ?: 0
                m["logits_$f"] = FloatTensor(longArrayOf(1, rows.size.toLong(), k.toLong()), rows.flatMap { it.toList() }.toFloatArray())
            }
            m["ptr_logits"] = FloatTensor(longArrayOf(1, o.pointer.size.toLong(), (t + 1).toLong()), o.pointer.flatMap { it.toList() }.toFloatArray())
            m["count_logits"] = FloatTensor(longArrayOf(1, o.count.size.toLong()), o.count)
            o.f10Pointer?.let { r -> m[F10_OUTPUT] = FloatTensor(longArrayOf(1, r.size.toLong(), (t + 1).toLong()), r.flatMap { it.toList() }.toFloatArray()) }
            return m
        }
    }
}

/** A session factory over [ScriptedSession]s, one student per model file name; counts opens. */
class ScriptedSessions(private val students: Map<String, StudentModel>) : ModelSessionFactory {
    val opened = ArrayList<ScriptedSession>()
    var failNext = false
    override fun open(model: java.io.File, options: SessionOptions): ModelSession {
        if (failNext) { failNext = false; throw IllegalStateException("scripted load failure") }
        return ScriptedSession(students[model.name] ?: error("no scripted student for ${model.name}")).also { opened.add(it) }
    }
}

/** Fixed memory numbers. */
class FixedMemory(var mem: DeviceMemory?) : DeviceMemoryProbe { override fun read(): DeviceMemory? = mem }

object Mem {
    const val GB = 1_000_000_000L
    /** An 8 GB-class phone with [freeGb] available. */
    fun phone(totalGb: Double, freeGb: Double, lowRam: Boolean = false, low: Boolean = false) =
        DeviceMemory((totalGb * GB).toLong(), (freeGb * GB).toLong(), 300_000_000L, low, lowRam, 256)
}

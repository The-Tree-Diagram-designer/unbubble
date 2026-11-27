package com.cognitivefirewall.android.debug.freetier

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.cognitivefirewall.android.freetier.StudentRunner
import com.cognitivefirewall.android.freetier.model.FactDecoder
import com.cognitivefirewall.android.freetier.model.StudentManifest
import com.cognitivefirewall.android.freetier.text.EncodedPost
import java.io.File
import java.nio.LongBuffer

/**
 * Debug builds only (free tier): the mmBERT fact student on ONNX Runtime for Android (CPU, XNNPACK not used),
 * batch 1, no padding. The model file comes from app-private storage (pushed by the developer; models are never bundled in
 * an APK, see ExperimentGatingTest), verified against the manifest's sha256 by the caller.
 */
/** ONNX Runtime session settings (memory work: arena, optimizer level, weight pre-packing). */
data class OrtConfig(
    val threads: Int = 4,
    val cpuArena: Boolean = false,
    val memoryPattern: Boolean = false,
    /** all | extended | basic | none */
    val optLevel: String = "all",
    /** Extra session config entries, e.g. session.disable_prepacking=1. */
    val entries: Map<String, String> = emptyMap(),
)

class OrtStudentRunner(modelFile: File, private val manifest: StudentManifest, val config: OrtConfig = OrtConfig()) : StudentRunner, AutoCloseable {
    // No telemetry: the free tier sends nothing (the AAR's TelemetryInitializer provider is removed in the debug manifest).
    private val env = OrtEnvironment.getEnvironment().also { it.setTelemetry(false) }
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(config.threads)
        setInterOpNumThreads(1)
        setCPUArenaAllocator(config.cpuArena)
        setMemoryPatternOptimization(config.memoryPattern)
        setOptimizationLevel(when (config.optLevel) {
            "none" -> OrtSession.SessionOptions.OptLevel.NO_OPT
            "basic" -> OrtSession.SessionOptions.OptLevel.BASIC_OPT
            "extended" -> OrtSession.SessionOptions.OptLevel.EXTENDED_OPT
            else -> OrtSession.SessionOptions.OptLevel.ALL_OPT
        })
        for ((k, v) in config.entries) addConfigEntry(k, v)
    }
    private val session: OrtSession = env.createSession(modelFile.absolutePath, options)
    val inputNames: Set<String> get() = session.inputNames
    val outputNames: Set<String> get() = session.outputNames

    @Synchronized
    override fun run(item: EncodedPost): FactDecoder.RawOutput {
        val t = item.ids.size.toLong(); val shape = longArrayOf(1, t)
        val ids = LongBuffer.allocate(item.ids.size).apply { for (v in item.ids) put(v.toLong()); flip() }
        val att = LongBuffer.allocate(item.ids.size).apply { repeat(item.ids.size) { put(1L) }; flip() }
        val start = BooleanArray(item.ids.size).also { m -> for (s in item.starts) m[s] = true }
        OnnxTensor.createTensor(env, ids, shape).use { tIds ->
            OnnxTensor.createTensor(env, att, shape).use { tAtt ->
                OnnxTensor.createTensor(env, arrayOf(start)).use { tStart ->
                    session.run(mapOf(manifest.inputIds to tIds, manifest.attentionMask to tAtt, manifest.startMask to tStart)).use { out ->
                        val logits = manifest.heads.associate { h -> h.fact to floatsOf(out.get(h.output).orElseThrow { IllegalStateException("no output ${h.output}") } as OnnxTensor) }
                        val ptr = floatsOf(out.get(manifest.pointerOutput).orElseThrow { IllegalStateException("no output ${manifest.pointerOutput}") } as OnnxTensor)
                        return FactDecoder.RawOutput(logits, ptr)
                    }
                }
            }
        }
    }

    private fun floatsOf(t: OnnxTensor): FloatArray { val b = t.floatBuffer; return FloatArray(b.remaining()).also { b.get(it) } }

    override fun close() { session.close(); options.close() }
}

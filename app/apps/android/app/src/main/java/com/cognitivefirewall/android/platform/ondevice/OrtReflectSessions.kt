package com.cognitivefirewall.android.platform.ondevice

import com.cognitivefirewall.android.freetier.runtime.Feed
import com.cognitivefirewall.android.freetier.runtime.FloatTensor
import com.cognitivefirewall.android.freetier.runtime.ModelSession
import com.cognitivefirewall.android.freetier.runtime.ModelSessionFactory
import com.cognitivefirewall.android.freetier.runtime.SessionOptions
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * The free tier's ONNX sessions on ONNX Runtime 1.31.1 (the app's one ORT), reached by REFLECTION like the OCR engine's
 * OrtBridge: main / release code never imports ai.onnxruntime (ExperimentGatingTest), and without the runtime (or its native
 * library on this CPU) [open] throws and the caller falls back (layer 2 off / no analysis). CPU provider only, telemetry off
 * before any session, int64 and bool inputs, float outputs, any number of them. Models come from app-private files (an external
 * -data file next to the .onnx is found by ORT from the model path); nothing is downloaded.
 */
class OrtReflectSessionFactory : ModelSessionFactory {
    private val envClass = Class.forName("ai.onnxruntime.OrtEnvironment")
    private val tensorClass = Class.forName("ai.onnxruntime.OnnxTensor")
    private val optionsClass = Class.forName("ai.onnxruntime.OrtSession\$SessionOptions")
    private val optLevelClass = Class.forName("ai.onnxruntime.OrtSession\$SessionOptions\$OptLevel")
    private val env: Any = envClass.getMethod("getEnvironment").invoke(null)!!.also {
        envClass.getMethod("setTelemetry", Boolean::class.javaPrimitiveType).invoke(it, false)
    }

    override fun open(model: File, options: SessionOptions): ModelSession {
        val opts = optionsClass.getConstructor().newInstance()
        try {
            optionsClass.getMethod("setIntraOpNumThreads", Int::class.javaPrimitiveType).invoke(opts, options.threads)
            optionsClass.getMethod("setInterOpNumThreads", Int::class.javaPrimitiveType).invoke(opts, 1)
            optionsClass.getMethod("setCPUArenaAllocator", Boolean::class.javaPrimitiveType).invoke(opts, options.cpuArena)
            optionsClass.getMethod("setMemoryPatternOptimization", Boolean::class.javaPrimitiveType).invoke(opts, options.memoryPattern)
            val level = when (options.optLevel) { "none" -> "NO_OPT"; "basic" -> "BASIC_OPT"; "extended" -> "EXTENDED_OPT"; else -> "ALL_OPT" }
            @Suppress("UNCHECKED_CAST")
            val lv = java.lang.Enum.valueOf(optLevelClass as Class<out Enum<*>>, level)
            optionsClass.getMethod("setOptimizationLevel", optLevelClass).invoke(opts, lv)
            for ((k, v) in options.configEntries) optionsClass.getMethod("addConfigEntry", String::class.java, String::class.java).invoke(opts, k, v)
            val session = envClass.getMethod("createSession", String::class.java, optionsClass).invoke(env, model.absolutePath, opts)!!
            return Session(session, opts)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            (opts as AutoCloseable).close(); throw IllegalStateException("ONNX Runtime: ${e.targetException?.javaClass?.simpleName}: ${e.targetException?.message}", e.targetException)
        } catch (e: Exception) { (opts as AutoCloseable).close(); throw e }
    }

    private inner class Session(private val session: Any, private val opts: Any) : ModelSession {
        @Suppress("UNCHECKED_CAST")
        override val inputNames: List<String> = (session.javaClass.getMethod("getInputNames").invoke(session) as Set<String>).toList()
        @Suppress("UNCHECKED_CAST")
        override val outputNames: List<String> = (session.javaClass.getMethod("getOutputNames").invoke(session) as Set<String>).toList()
        private val createLong = tensorClass.getMethod("createTensor", envClass, LongBuffer::class.java, LongArray::class.java)
        private val createObj = tensorClass.getMethod("createTensor", envClass, Any::class.java)
        private val runWith = session.javaClass.getMethod("run", Map::class.java, Set::class.java)

        override fun run(feeds: Map<String, Feed>, outputs: List<String>): Map<String, FloatTensor> {
            val tensors = LinkedHashMap<String, Any>()
            try {
                for ((name, f) in feeds) tensors[name] = when (f) {
                    is Feed.Int64 -> createLong.invoke(null, env, LongBuffer.wrap(f.data), f.shape)!!
                    is Feed.Bool -> {
                        require(f.shape.size == 2) { "bool feed $name: rank ${f.shape.size}" }
                        val rows = f.shape[0].toInt(); val cols = f.shape[1].toInt()
                        createObj.invoke(null, env, Array(rows) { r -> f.data.copyOfRange(r * cols, (r + 1) * cols) })!!
                    }
                }
                val result = try { runWith.invoke(session, tensors, LinkedHashSet(outputs))!! } catch (e: java.lang.reflect.InvocationTargetException) {
                    throw IllegalStateException("ONNX Runtime run: ${e.targetException?.message}", e.targetException)
                }
                try {
                    val get = result.javaClass.getMethod("get", String::class.java)
                    val out = LinkedHashMap<String, FloatTensor>()
                    for (n in outputs) {
                        val opt = get.invoke(result, n) as java.util.Optional<*>
                        val v = opt.orElseThrow { IllegalStateException("no output $n") }!!
                        val info = v.javaClass.getMethod("getInfo").invoke(v)!!
                        val shape = info.javaClass.getMethod("getShape").invoke(info) as LongArray
                        val buf = v.javaClass.getMethod("getFloatBuffer").invoke(v) as FloatBuffer
                        out[n] = FloatTensor(shape, FloatArray(buf.remaining()).also { buf.get(it) })
                    }
                    return out
                } finally { (result as AutoCloseable).close() }
            } finally { for (t in tensors.values) (t as AutoCloseable).close() }
        }

        override fun close() { try { (session as AutoCloseable).close() } finally { (opts as AutoCloseable).close() } }
    }
}

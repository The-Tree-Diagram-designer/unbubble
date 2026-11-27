package com.cognitivefirewall.android.platform.subtitle

import java.nio.FloatBuffer

/** Reflection adapter for ONNX Runtime (onnxruntime-android 1.31.1, every build type). No compile-time ORT import in
 * main code: without the runtime (or its native library on this CPU) loading fails and the OCR engine reports itself
 * unavailable. The API is deliberately small: CPU provider, one float NCHW input, one float output. No downloads; models are
 * bundled assets.
 */
internal class OrtBridge : AutoCloseable {
    private val environmentClass = Class.forName("ai.onnxruntime.OrtEnvironment")
    private val tensorClass = Class.forName("ai.onnxruntime.OnnxTensor")
    private val optionsClass = Class.forName("ai.onnxruntime.OrtSession\$SessionOptions")
    private val environment = environmentClass.getMethod("getEnvironment").invoke(null)
    private val options = optionsClass.getConstructor().newInstance()

    init {
        try {
            // Disable ORT telemetry before opening any model or running inference.
            environmentClass.getMethod("setTelemetry", Boolean::class.javaPrimitiveType).invoke(environment, false)
            optionsClass.getMethod("setIntraOpNumThreads", Int::class.javaPrimitiveType).invoke(options, 1)
            optionsClass.getMethod("setInterOpNumThreads", Int::class.javaPrimitiveType).invoke(options, 1)
        } catch (e: Exception) { (options as AutoCloseable).close(); throw e }
    }

    inner class Session(path: String) : AutoCloseable {
        private val session = environmentClass.getMethod("createSession", String::class.java, optionsClass).invoke(environment, path, options)
        private val inputName: String
        init {
            try {
                val names = session.javaClass.getMethod("getInputNames").invoke(session) as Set<*>
                require(names.size == 1) { "expected one model input" }
                inputName = names.single() as String
            } catch (e: Exception) { (session as AutoCloseable).close(); throw e }
        }

        fun run(input: FloatArray, shape: LongArray): Tensor {
            val tensor = tensorClass.getMethod("createTensor", environmentClass, FloatBuffer::class.java, LongArray::class.java)
                .invoke(null, environment, FloatBuffer.wrap(input), shape)
            try {
                val output = session.javaClass.getMethod("run", Map::class.java).invoke(session, mapOf(inputName to tensor))
                try {
                    val first = output.javaClass.getMethod("get", Int::class.javaPrimitiveType).invoke(output, 0)
                    val info = first.javaClass.getMethod("getInfo").invoke(first)
                    val dims = info.javaClass.getMethod("getShape").invoke(info) as LongArray
                    val buffer = first.javaClass.getMethod("getFloatBuffer").invoke(first) as FloatBuffer
                    val data = FloatArray(buffer.remaining()); buffer.get(data)
                    return Tensor(dims, data)
                } finally { (output as AutoCloseable).close() }
            } finally { (tensor as AutoCloseable).close() }
        }

        override fun close() = (session as AutoCloseable).close()
    }

    data class Tensor(val shape: LongArray, val data: FloatArray)
    // getEnvironment() is shared process-wide; it must not be closed by an individual engine.
    override fun close() = (options as AutoCloseable).close()
}

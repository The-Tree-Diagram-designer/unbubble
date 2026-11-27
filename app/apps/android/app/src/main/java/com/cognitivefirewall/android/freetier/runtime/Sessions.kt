package com.cognitivefirewall.android.freetier.runtime

import java.io.File

/**
 * The ONNX seam of the free tier (pure Kotlin): the runtime builds feeds and reads outputs through these types; the phone's
 * implementation is ONNX Runtime 1.31.1 reached by reflection (platform/ondevice/OrtReflectSessions.kt: main code never imports
 * ai.onnxruntime, ExperimentGatingTest); JVM tests plug in a stand-in session (the Mac has no ORT native library for the JVM).
 */
sealed class Feed(val shape: LongArray) {
    class Int64(val data: LongArray, shape: LongArray) : Feed(shape)
    class Bool(val data: BooleanArray, shape: LongArray) : Feed(shape)
    override fun toString(): String = "${javaClass.simpleName}${shape.contentToString()}"
}

/** A float output, row-major, with its shape (batch first). */
class FloatTensor(val shape: LongArray, val data: FloatArray) {
    init { require(shape.fold(1L) { a, b -> a * b } == data.size.toLong()) { "tensor ${shape.contentToString()} holds ${data.size} values" } }
    override fun toString(): String = "FloatTensor${shape.contentToString()}"
}

/** One open model (one ORT session). Not thread-safe: the runtime calls it from one thread at a time. */
interface ModelSession : AutoCloseable {
    val inputNames: List<String>
    val outputNames: List<String>
    /** Runs the graph; returns the requested outputs (all float). */
    fun run(feeds: Map<String, Feed>, outputs: List<String>): Map<String, FloatTensor>
}

/** ORT session settings (the memory work of STUDENT-02: arena and memory pattern off by default). */
data class SessionOptions(
    val threads: Int = 4,
    val cpuArena: Boolean = false,
    val memoryPattern: Boolean = false,
    /** all | extended | basic | none */
    val optLevel: String = "all",
    val configEntries: Map<String, String> = emptyMap(),
)

fun interface ModelSessionFactory {
    /** Opens [model] (an .onnx file; its external-data file, if any, next to it). Throws when the runtime is unavailable. */
    fun open(model: File, options: SessionOptions): ModelSession
}

package com.cognitivefirewall.android.platform.subtitle

/** Shared local OCR contract (every OCR path; the debug subtitle arm too). Lines are in INPUT pixels. Caller owns input until
 * exactly one completion, including failures.
 * Completions run on the arm executor. close() releases resources after any outstanding inference finishes.
 * Generic input permits testing the contract on the JVM without Android bitmap stubs.
 */
internal interface SubtitleOcrEngine<I> : AutoCloseable {
    fun recognize(input: I, done: (Result<List<OcrLine>>) -> Unit)

    /** Whole-image text (window screenshots, recording frames, manual images): like [recognize], but a line the engine
     * cannot read (e.g. longer than its input bound) is skipped instead of failing the whole image. */
    fun recognizeAll(input: I, done: (Result<List<OcrLine>>) -> Unit) = recognize(input, done)
}

/** One timing boundary for every engine, including preprocessing and decoding. Process CPU includes native workers. */
internal data class OcrTiming(val ms: Double, val procCpuMs: Long, val callbackThreadCpuMs: Long)

internal fun <I> measureOcr(
    engine: SubtitleOcrEngine<I>, input: I,
    nanoTime: () -> Long, processCpuMs: () -> Long, threadCpuNs: () -> Long,
    done: (Result<List<OcrLine>>, OcrTiming) -> Unit,
) {
    val start = nanoTime()
    val cpu = processCpuMs()
    val thread = threadCpuNs()
    engine.recognize(input) { result ->
        done(result, OcrTiming((nanoTime() - start) / 1e6, processCpuMs() - cpu, (threadCpuNs() - thread) / 1_000_000))
    }
}

package com.cognitivefirewall.android.platform.ocr

import com.cognitivefirewall.android.platform.subtitle.OcrLine
import com.cognitivefirewall.android.platform.subtitle.SubtitleOcrEngine
import java.util.concurrent.atomic.AtomicBoolean

/** Delayed, cancellable action (the holder's idle unload). Production: one daemon scheduler thread; tests: a fake. */
internal fun interface IdleTimer {
    fun schedule(delayMs: Long, action: () -> Unit): () -> Unit
}

/** The engine is not available (no runtime, failed to load, or closed). Never carries content. */
internal class OcrUnavailableException : IllegalStateException("local OCR engine unavailable")

/**
 * The ONE local OCR engine of the process, shared by every OCR path: created on first use, unloaded after [idleMs]
 * without work or on [unload] (it loads again on the next request), never again after [close]. A load failure (no
 * runtime, missing model, native library that does not load on this CPU) marks the holder unavailable for the rest of the
 * process, so a 1 s caller never retries a failing load. Every request completes exactly once, also when the engine fails or
 * is unloaded meanwhile (the engine itself queues its close behind inference already running). Pure; JVM-tested
 * (OcrEngineHolderTest). Callbacks are never invoked while the holder's lock is held.
 */
internal class OcrEngineHolder<I>(
    private val runtimePresent: () -> Boolean,
    private val factory: () -> SubtitleOcrEngine<I>,
    private val idleMs: Long,
    private val timer: IdleTimer,
) : AutoCloseable {
    private val lock = Any()
    private var engine: SubtitleOcrEngine<I>? = null
    private var inFlight = 0
    private var cancelIdle: (() -> Unit)? = null

    @Volatile private var failed = false
    @Volatile private var closed = false

    /** False once a load failed, after [close], or without the runtime. Cheap; never loads anything. */
    val available: Boolean get() = !closed && !failed && runtimePresent()

    /** True while models are loaded (for tests and diagnostics). */
    val loaded: Boolean get() = synchronized(lock) { engine != null }

    /**
     * Recognizes [input] (owned by the caller until [done]). [wholeImage] = whole-image text: a line the engine cannot read is
     * skipped instead of failing the image (subtitles keep the strict contract).
     */
    fun recognize(input: I, wholeImage: Boolean, done: (Result<List<OcrLine>>) -> Unit) {
        val e = acquire() ?: return done(Result.failure(OcrUnavailableException()))
        val once = AtomicBoolean(false)
        val finish: (Result<List<OcrLine>>) -> Unit = { result ->
            if (once.compareAndSet(false, true)) {
                release()
                done(result)
            }
        }
        try {
            if (wholeImage) e.recognizeAll(input, finish) else e.recognize(input, finish)
        } catch (x: Exception) {
            finish(Result.failure(x))
        } catch (x: LinkageError) {
            finish(Result.failure(x))
        }
    }

    private fun acquire(): SubtitleOcrEngine<I>? = synchronized(lock) {
        if (closed || failed) return null
        val e = engine ?: try {
            if (!runtimePresent()) {
                failed = true
                return null
            }
            factory().also { engine = it }
        } catch (_: Exception) {
            failed = true
            return null
        } catch (_: LinkageError) {
            failed = true
            return null
        }
        inFlight++
        cancelIdle?.invoke()
        cancelIdle = null
        e
    }

    private fun release() {
        synchronized(lock) {
            inFlight--
            if (inFlight == 0 && engine != null && !closed) {
                var token: (() -> Unit)? = null
                token = timer.schedule(idleMs) { idleUnload(token) }
                cancelIdle = token
            }
        }
    }

    private fun idleUnload(token: (() -> Unit)?) {
        val e = synchronized(lock) {
            if (cancelIdle !== token || inFlight > 0) return
            cancelIdle = null
            engine.also { engine = null }
        }
        e?.close()
    }

    /** Frees the native engine now (queued behind inference in flight); the next request loads it again. */
    fun unload() {
        val e = synchronized(lock) {
            cancelIdle?.invoke()
            cancelIdle = null
            engine.also { engine = null }
        }
        e?.close()
    }

    override fun close() {
        closed = true
        unload()
    }
}

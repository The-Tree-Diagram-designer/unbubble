package com.cognitivefirewall.android.core.pipeline

import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.selects.select

/*
 * Port of the TypeScript reference abort.ts: abort signals, "race the work against the abort" and timers.
 * The work runs DETACHED from the caller (like a JS promise), so an aborted call settles immediately even if the
 * transport / OCR ignores cancellation; a late result after abort is swallowed and can never surface.
 */

/** Abort reasons the pipeline itself uses (finite; never content). */
const val TIMEOUT_REASON: String = "cf_timeout"
const val INVALIDATED_REASON: String = "invalidated"

/** AbortController + AbortSignal in one. Thread-safe. */
class AbortSignal {
    private val done = CompletableDeferred<Unit>()

    @Volatile
    var reason: String? = null
        private set

    val aborted: Boolean get() = done.isCompleted

    fun abort(reason: String = "aborted") {
        synchronized(this) {
            if (done.isCompleted) return
            this.reason = reason
        }
        done.complete(Unit)
    }

    internal val completion: CompletableDeferred<Unit> get() = done

    /** Runs [block] once when aborted (immediately if already aborted); returns a disposer. */
    fun invokeOnAbort(block: () -> Unit): () -> Unit {
        val handle = done.invokeOnCompletion { block() }
        return { handle.dispose() }
    }
}

/** Thrown by [raceAbort] when the signal aborted first. Not a CancellationException: the caller handles it. */
class PipelineAbortException(val reason: String?) : Exception("aborted")

/**
 * Settles with [work], or throws [PipelineAbortException] as soon as [signal] aborts. The work is cancelled on
 * abort but not awaited.
 */
suspend fun <T> raceAbort(signal: AbortSignal, work: suspend () -> T): T {
    if (signal.aborted) throw PipelineAbortException(signal.reason)
    val context = currentCoroutineContext()
    val detached = CoroutineScope(context.minusKey(Job) + Job())
    val job = detached.async { work() }
    return try {
        select {
            job.onAwait { it }
            signal.completion.onAwait { throw PipelineAbortException(signal.reason) }
        }
    } finally {
        if (!job.isCompleted) job.cancel()
    }
}

/** Injected timers (TS PipelineTimers). [setTimeout] returns a handle for [clearTimeout]. */
interface PipelineTimers {
    fun setTimeout(ms: Long, fn: () -> Unit): Any

    fun clearTimeout(handle: Any)
}

/** Default timers: one daemon scheduler thread; callbacks only abort signals (thread-safe). */
object DefaultPipelineTimers : PipelineTimers {
    private val executor by lazy {
        ScheduledThreadPoolExecutor(1) { r -> Thread(r, "cf-pipeline-timers").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }
    }

    override fun setTimeout(ms: Long, fn: () -> Unit): Any = executor.schedule({ fn() }, ms, TimeUnit.MILLISECONDS)

    override fun clearTimeout(handle: Any) {
        (handle as? ScheduledFuture<*>)?.cancel(false)
    }
}

/** Aborts [signal] with [TIMEOUT_REASON] after [ms]; returns a disposer. */
fun armTimeout(timers: PipelineTimers, signal: AbortSignal, ms: Long): () -> Unit {
    val handle = timers.setTimeout(ms) { signal.abort(TIMEOUT_REASON) }
    return { timers.clearTimeout(handle) }
}

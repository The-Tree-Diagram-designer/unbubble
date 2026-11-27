package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The platform-facing [ScanPipeline] over the [ScanCoordinator] port. Every call may come from any thread (the
 * accessibility main thread, the frame thread, the controller's effect application, the UI); the coordinator is
 * CONFINED to [dispatcher] (single-threaded in production), so it interleaves exactly like the TS reference at
 * its suspension points. Nothing here reads content: observations are forwarded unread, frames are released when
 * an observation is dropped here.
 */
class CoordinatorPipeline(
    private val coordinator: ScanCoordinator,
    private val dispatcher: CoroutineDispatcher,
    /** Whether an analysis engine exists; false ⇒ the platform reads nothing at all. */
    private val transportAvailable: () -> Boolean,
    /** Observations being processed at most at once; more are dropped (released, never read). */
    private val maxInFlightObservations: Int = 8,
    /** Caption silence-gap tick period. */
    private val captionTickMs: Long = 1_000,
    /** Diagnostics: every outcome. A host may record only its closed status/reason, never ids or risk content. */
    private val onOutcome: ((AutomaticOutcome) -> Unit)? = null,
) : ScanPipeline {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    init { coordinator.attachReadingScope(scope) }
    private val running = AtomicInteger(0)

    @Volatile
    private var closedLocally: Boolean = coordinator.closedLocally
    private var tickJob: Job? = null

    /** The coordinator's reading digest (local-only). */
    val digest get() = coordinator.digest

    override val automaticAnalysisAvailable: Boolean
        get() = try {
            transportAvailable()
        } catch (_: RuntimeException) {
            false
        }

    override fun applyEffect(effect: ProtectionEffect) {
        if (effect is ProtectionEffect.InvalidatePending || effect == ProtectionEffect.DiscardQueuedContent) videoQueue.clear()
        scope.launch {
            coordinator.applyEffects(listOf(effect))
            closedLocally = coordinator.closedLocally
        }
    }

    override fun wantsFrames(): Boolean = automaticAnalysisAvailable && !closedLocally

    /** Observations currently inside the coordinator (qualifying, extracting, awaiting the engine). */
    override val processingAutomatic: Boolean get() = running.get() > 0 || coordinator.hasReadingWork

    override fun submitAutomatic(observation: AutomaticObservation) {
        val holdsFrame = observation.frame != null
        if (!automaticAnalysisAvailable || !acquire(holdsFrame)) {
            releaseQuietly(observation)
            return
        }
        val started = try {
            scope.launch {
                try {
                    val outcome = coordinator.observeAutomatic(observation)
                    closedLocally = coordinator.closedLocally
                    onOutcome?.invoke(outcome)
                    if (observation.kind == ObservationKind.CAPTION_FRAGMENT) ensureCaptionTicks()
                } finally {
                    releaseSlot(holdsFrame)
                }
            }
            true
        } catch (_: RuntimeException) {
            false
        }
        if (!started) {
            releaseSlot(holdsFrame)
            releaseQuietly(observation)
        }
    }

    private val videoQueue = VideoSubtitleQueue { input ->
        scope.launch { coordinator.observeVideoSubtitle(input) { videoQueueFinished(input.key) } }
    }
    fun clearVideoResults() { scope.launch { coordinator.clearVideoResults() } }

    private fun videoQueueFinished(key: String) { videoQueue.finish(key) }

    override fun submitVideoSubtitle(input: VideoSubtitleInput): Boolean =
        automaticAnalysisAvailable && videoQueue.offer(input)

    override fun stopVideoSubtitles() {
        videoQueue.clear()
        scope.launch { coordinator.stopVideoSubtitles() }
    }

    private val framesRunning = AtomicInteger(0)

    private fun acquire(holdsFrame: Boolean): Boolean {
        if (running.incrementAndGet() > maxInFlightObservations) {
            running.decrementAndGet()
            return false
        }
        if (holdsFrame && framesRunning.incrementAndGet() > MAX_FRAMES_IN_FLIGHT) {
            framesRunning.decrementAndGet()
            running.decrementAndGet()
            return false
        }
        return true
    }

    private fun releaseSlot(holdsFrame: Boolean) {
        running.decrementAndGet()
        if (holdsFrame) framesRunning.decrementAndGet()
    }

    /** Runs on [dispatcher]. */
    private fun ensureCaptionTicks() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            var idle = 0
            while (isActive && idle < 5) {
                delay(captionTickMs)
                val outcome = coordinator.tick()
                if (outcome == null) {
                    idle++
                } else {
                    idle = 0
                    onOutcome?.invoke(outcome)
                }
            }
        }
    }

    private companion object {
        /** Frame-carrying observations (recording-mode bitmaps) waiting at most at once; more are released unread. */
        const val MAX_FRAMES_IN_FLIGHT = 2
    }

    /** A scroll / window / leave event for the reading flow (any thread; queued behind earlier observations). */
    fun onReadingEvent(event: ReadingEvent, at: Long) {
        coordinator.noteReadingEvent(event, at)
        try {
            scope.launch { coordinator.onReadingEvent(event, at) }
        } catch (_: RuntimeException) {
        }
    }

    /** "Delete all local data" / consent withdrawn: the reading flow's memory (session, seen digests, sentence keys). */
    fun clearReading() {
        scope.launch { coordinator.clearReading() }
    }

    override fun onForegroundChanged() {
        scope.launch { coordinator.onAppChanged() }
    }

    override fun onFrameSourceChanged() {
        scope.launch { coordinator.onFrameSourceChanged() }
    }

    override suspend fun analyzeManual(input: ManualAnalysisInput): ManualAnalysisResult = withContext(dispatcher) { coordinator.analyzeManual(input) }

    override fun counters(): Map<String, Long> = coordinator.counters()

    /** Settings › "Delete reading digest". */
    fun deleteDigest() {
        scope.launch { coordinator.digest.deleteAll() }
    }

    private fun releaseQuietly(o: AutomaticObservation) {
        try {
            o.frame?.release()
        } catch (_: RuntimeException) {
        }
    }
}

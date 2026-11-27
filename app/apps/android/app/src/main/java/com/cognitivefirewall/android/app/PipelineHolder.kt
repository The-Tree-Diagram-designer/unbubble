package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.digest.DigestRecorder
import com.cognitivefirewall.android.core.pipeline.AutomaticObservation
import com.cognitivefirewall.android.core.pipeline.CoordinatorPipeline
import com.cognitivefirewall.android.core.pipeline.ManualAnalysisInput
import com.cognitivefirewall.android.core.pipeline.ManualAnalysisResult
import com.cognitivefirewall.android.core.pipeline.ScanPipeline
import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.pipeline.DEVICE_LOCAL_MODEL_ID
import com.cognitivefirewall.android.core.pipeline.ManualStatus
import com.cognitivefirewall.android.core.policy.formatAlert
import com.cognitivefirewall.android.core.scoring.abstainedPreliminaryRisk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The process-wide [ScanPipeline] seen by the controller and the platform. The real pipeline (ScanCoordinator over
 * the on-device engine) needs the install salt, which is read asynchronously at start; until [install] ran, this holder is
 * fail-closed: nothing automatic is analyzed (observations are released unread, no frames are wanted) and manual
 * analysis waits for the pipeline.
 */
class PipelineHolder : ScanPipeline {
    private val ready = CompletableDeferred<CoordinatorPipeline>()

    @Volatile
    private var delegate: CoordinatorPipeline? = null

    fun install(pipeline: CoordinatorPipeline) {
        if (delegate != null) return
        delegate = pipeline
        ready.complete(pipeline)
    }

    fun clearVideoResults() { delegate?.clearVideoResults() }

    val installed: Boolean get() = delegate != null

    /** The on-device reading digest, once the pipeline exists. */
    val digest: DigestRecorder? get() = delegate?.digest

    /** Settings › "Delete reading digest" (and turning the digest off). */
    fun deleteDigest() {
        delegate?.deleteDigest()
    }

    override val automaticAnalysisAvailable: Boolean get() = delegate?.automaticAnalysisAvailable ?: false

    override val processingAutomatic: Boolean get() = delegate?.processingAutomatic ?: false

    override fun applyEffect(effect: ProtectionEffect) {
        delegate?.applyEffect(effect)
    }

    override fun wantsFrames(): Boolean = delegate?.wantsFrames() ?: false

    override fun submitAutomatic(observation: AutomaticObservation) {
        val d = delegate
        if (d != null) {
            d.submitAutomatic(observation)
        } else {
            try {
                observation.frame?.release()
            } catch (_: RuntimeException) {
            }
        }
    }

    override fun submitVideoSubtitle(input: com.cognitivefirewall.android.core.pipeline.VideoSubtitleInput): Boolean =
        delegate?.submitVideoSubtitle(input) ?: false

    override fun stopVideoSubtitles() { delegate?.stopVideoSubtitles() }

    override fun onForegroundChanged() {
        delegate?.onForegroundChanged()
    }

    override fun onFrameSourceChanged() {
        delegate?.onFrameSourceChanged()
    }

    /** Waits for the pipeline; if it never starts (unreadable install store), an honest local "unavailable". */
    override suspend fun analyzeManual(input: ManualAnalysisInput): ManualAnalysisResult {
        val pipeline = withTimeoutOrNull(START_TIMEOUT_MS) { ready.await() } ?: return unavailable(input.locale ?: UiLocale.EN_US)
        return pipeline.analyzeManual(input)
    }

    private companion object {
        const val START_TIMEOUT_MS = 10_000L

        fun unavailable(locale: UiLocale): ManualAnalysisResult {
            val risk = abstainedPreliminaryRisk(AbstainReason.MODEL_UNAVAILABLE, locale, DEVICE_LOCAL_MODEL_ID, 0)
            return ManualAnalysisResult(ManualStatus.UNAVAILABLE, risk, formatAlert(risk, locale), null, null, null)
        }
    }

    override fun counters(): Map<String, Long> = delegate?.counters() ?: emptyMap()
}

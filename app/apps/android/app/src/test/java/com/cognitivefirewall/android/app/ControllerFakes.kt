package com.cognitivefirewall.android.app

import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.ProtectionEffect
import com.cognitivefirewall.android.core.contracts.ScreenState
import com.cognitivefirewall.android.core.contracts.AbstainReason
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.pipeline.AutomaticObservation
import com.cognitivefirewall.android.core.pipeline.DEVICE_LOCAL_MODEL_ID
import com.cognitivefirewall.android.core.pipeline.ManualAnalysisInput
import com.cognitivefirewall.android.core.pipeline.ManualAnalysisResult
import com.cognitivefirewall.android.core.pipeline.ManualStatus
import com.cognitivefirewall.android.core.pipeline.ScanPipeline
import com.cognitivefirewall.android.core.policy.formatAlert
import com.cognitivefirewall.android.core.scoring.abstainedPreliminaryRisk

/** Fake platform ports for JVM tests. Mocks only: nothing here says anything about device behavior. */

object FakeGrant : ProjectionGrant

class FakeCapture : CapturePort {
    val starts = mutableListOf<String>()
    var stops = 0
    var clears = 0
    var failStart = false

    /** Simulates an OS callback that fires synchronously inside stopAll(). */
    var onStopAll: (() -> Unit)? = null

    override fun startProjection(sessionId: String, grant: ProjectionGrant) {
        if (failStart) throw IllegalStateException("fake start failure")
        starts += sessionId
    }

    override fun stopAll() {
        stops++
        onStopAll?.invoke()
    }

    override fun clearFrameBuffers() {
        clears++
    }
}

class FakeNotifier : StatusNotifier {
    val statuses = mutableListOf<StatusModel?>()
    var ctaShown = 0
    var resumeShown = 0
    var ctaCancelled = 0

    val lastStatus: StatusModel? get() = statuses.lastOrNull()

    override fun renderStatus(model: StatusModel?) {
        statuses += model
    }

    override fun showStartProtectionAction() {
        ctaShown++
    }

    override fun showResumeProtectionAction() {
        resumeShown++
    }

    override fun cancelStartProtectionAction() {
        ctaCancelled++
    }

    var reconsentShown = 0
    var reconsentCancelled = 0

    override fun showReconsentPrompt() {
        reconsentShown++
    }

    override fun cancelReconsentPrompt() {
        reconsentCancelled++
    }
}

class FakeConsentUi(var accept: Boolean = true) : ConsentUi {
    var projectionLaunches = 0
    var settingsOpens = 0

    override fun launchMediaProjectionConsent(): Boolean {
        projectionLaunches++
        return accept
    }

    override fun openAccessibilitySettings(): Boolean {
        settingsOpens++
        return accept
    }
}

class InMemoryProtectionStore(var value: PersistedProtection? = null) : ProtectionStore {
    val saves = mutableListOf<PersistedProtection>()

    override suspend fun load(): PersistedProtection? = value

    override suspend fun save(value: PersistedProtection) {
        saves += value
        this.value = value
    }
}

/**
 * A recording ScanPipeline fake (MOCK): records every effect and observation, reads nothing. Manual analysis
 * answers an honest local "unavailable" abstention unless [manualResult] is set.
 */
class RecordingPipeline(var available: Boolean = false, var acceptFrames: Boolean = false) : ScanPipeline {
    val effects = mutableListOf<ProtectionEffect>()
    val submitted = mutableListOf<AutomaticObservation>()
    var foregroundChanges = 0
    var frameSourceChanges = 0
    var manualResult: ManualAnalysisResult? = null

    override val automaticAnalysisAvailable: Boolean get() = available

    override fun applyEffect(effect: ProtectionEffect) {
        effects += effect
    }

    override fun wantsFrames(): Boolean = acceptFrames

    override fun submitAutomatic(observation: AutomaticObservation) {
        submitted += observation
    }

    override fun onForegroundChanged() {
        foregroundChanges++
    }

    override fun onFrameSourceChanged() {
        frameSourceChanges++
    }

    override suspend fun analyzeManual(input: ManualAnalysisInput): ManualAnalysisResult = manualResult ?: unavailableResult(input.locale ?: UiLocale.EN_US)

    override fun counters(): Map<String, Long> = emptyMap()

    companion object {
        fun unavailableResult(locale: UiLocale): ManualAnalysisResult {
            val risk = abstainedPreliminaryRisk(AbstainReason.MODEL_UNAVAILABLE, locale, DEVICE_LOCAL_MODEL_ID, 0)
            return ManualAnalysisResult(ManualStatus.UNAVAILABLE, risk, formatAlert(risk, locale), null, null, null)
        }
    }
}

class MutableA11y(var connected: Boolean = false) : AccessibilityConnection {
    override fun isServiceConnected(): Boolean = connected
}

class Harness(
    val controller: ProtectionController,
    val store: InMemoryProtectionStore,
    val capture: FakeCapture,
    val notifier: FakeNotifier,
    val pipeline: RecordingPipeline,
    val a11y: MutableA11y,
    val ui: FakeConsentUi,
)

fun newHarness(
    scope: kotlinx.coroutines.CoroutineScope,
    persisted: PersistedProtection? = null,
    capability: GlobalCaptureCapability = GlobalCaptureCapability.EXPERIMENTAL,
    screen: ScreenState = ScreenState(interactive = true, locked = false),
    monoNowMs: () -> Long = { System.nanoTime() / 1_000_000 },
): Harness {
    val store = InMemoryProtectionStore(persisted)
    val capture = FakeCapture()
    val notifier = FakeNotifier()
    val pipeline = RecordingPipeline()
    val a11y = MutableA11y()
    var n = 0
    val controller = ProtectionController(
        store = store,
        pipeline = pipeline,
        capture = capture,
        notifier = notifier,
        accessibility = a11y,
        screen = { screen },
        capability = { capability },
        ids = { "fake-session-${++n}" },
        scope = scope,
        monoNowMs = monoNowMs,
    )
    return Harness(controller, store, capture, notifier, pipeline, a11y, FakeConsentUi())
}

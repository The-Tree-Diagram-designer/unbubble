package com.cognitivefirewall.android.ui

import com.cognitivefirewall.android.app.DispatchOutcome
import com.cognitivefirewall.android.app.Harness
import com.cognitivefirewall.android.app.PersistedProtection
import com.cognitivefirewall.android.app.ProtectionController
import com.cognitivefirewall.android.app.ProtectionUiState
import com.cognitivefirewall.android.app.newHarness
import com.cognitivefirewall.android.core.contracts.CONSENT_POLICY_VERSION
import com.cognitivefirewall.android.core.contracts.GlobalCaptureCapability
import com.cognitivefirewall.android.core.contracts.LaunchReason
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionSettings
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.PromptRecord
import com.cognitivefirewall.android.core.gating.StoredAppGrant
import com.cognitivefirewall.android.core.pipeline.AutomaticObservation
import com.cognitivefirewall.android.core.pipeline.AutomaticOutcome
import com.cognitivefirewall.android.core.pipeline.ManualAnalysisInput
import com.cognitivefirewall.android.core.pipeline.ManualAnalysisResult
import com.cognitivefirewall.android.core.pipeline.ScanPipeline
import com.cognitivefirewall.android.data.GrantPersistence
import com.cognitivefirewall.android.data.HistoryPersistence
import com.cognitivefirewall.android.data.HistoryRow
import com.cognitivefirewall.android.ui.model.ImageExtraction
import com.cognitivefirewall.android.ui.model.ImageRef
import com.cognitivefirewall.android.ui.model.ImageTextExtractor
import com.cognitivefirewall.android.ui.model.PlatformStatus
import com.cognitivefirewall.android.ui.model.ProtectionPort
import com.cognitivefirewall.android.app.CaptureFeatures
import com.cognitivefirewall.android.app.CaptureFeaturesPort
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.ui.model.WakeAppsPort
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * JVM test support for the ViewModels. The protection port wraps the REAL ProtectionController (real
 * reducer, fake platform ports from ControllerFakes.kt), so every UI test also exercises the state
 * machine. Mocks only: nothing here says anything about device behavior.
 */

val GLOBAL_READY = PersistedProtection(
    mode = PrivacyMode.GLOBAL_PROTECTION,
    disclosureAcceptedVersion = CONSENT_POLICY_VERSION,
    selectiveApps = false,
    settings = ProtectionSettings(autoScan = true, automaticAlerts = true, alertThreshold = 80, alwaysOn = false),
)

val PRIVATE_READY = GLOBAL_READY.copy(mode = PrivacyMode.PRIVATE_MANUAL)

/** Records every UI event and Start call, then forwards to the real controller. */
class RecordingProtectionPort(private val controller: ProtectionController) : ProtectionPort {
    val events = mutableListOf<ProtectionEvent>()
    var startCalls = 0
    val startAuthorizations = mutableListOf<SessionAuthorization?>()

    override val state: StateFlow<ProtectionUiState> get() = controller.state

    override fun dispatch(event: ProtectionEvent): DispatchOutcome {
        events += event
        return controller.dispatch(event)
    }

    override fun startFromUserTap(authorization: SessionAuthorization?): DispatchOutcome {
        startCalls++
        startAuthorizations += authorization
        return controller.startFromUserTap(authorization)
    }
}

/** Counts every pipeline entry point (MOCK); delegates to the recording fake. */
class CountingPipeline(private val inner: com.cognitivefirewall.android.app.RecordingPipeline = com.cognitivefirewall.android.app.RecordingPipeline()) : ScanPipeline by inner {
    val manualInputs = mutableListOf<ManualAnalysisInput>()
    var automaticSubmissions = 0
    var resultOverride: ManualAnalysisResult? = null

    override fun submitAutomatic(observation: AutomaticObservation) {
        automaticSubmissions++
        inner.submitAutomatic(observation)
    }

    override suspend fun analyzeManual(input: ManualAnalysisInput): ManualAnalysisResult {
        manualInputs += input
        return resultOverride ?: inner.analyzeManual(input)
    }
}

class MemoryGrantPersistence(var stored: Pair<GrantMap, List<PromptRecord>> = emptyMap<String, StoredAppGrant>() to emptyList()) : GrantPersistence {
    override suspend fun load(): Pair<GrantMap, List<PromptRecord>> = stored

    override suspend fun save(grants: GrantMap, history: List<PromptRecord>) {
        stored = grants to history
    }
}

class MemoryHistoryPersistence(var rows: List<HistoryRow> = emptyList()) : HistoryPersistence {
    override suspend fun load(): List<HistoryRow> = rows

    override suspend fun save(rows: List<HistoryRow>) {
        this.rows = rows
    }
}

class FakeWakeApps : WakeAppsPort {
    private val flow = MutableStateFlow<Set<String>>(emptySet())
    override val wakeApps: StateFlow<Set<String>> = flow

    override suspend fun setWakeApp(packageName: String, enabled: Boolean): Boolean {
        if (!isWellFormedPackageName(packageName)) return false
        flow.value = if (enabled) flow.value + packageName else flow.value - packageName
        return true
    }
}

class FakeCaptureFeatures(initial: CaptureFeatures = CaptureFeatures()) : CaptureFeaturesPort {
    private val flow = MutableStateFlow(initial)
    override val features: StateFlow<CaptureFeatures> = flow
    val writes = mutableListOf<CaptureFeatures>()

    override suspend fun set(features: CaptureFeatures) {
        writes += features
        flow.value = features
    }
}

class FakeImage : ImageRef

class FakeImageExtractor(var result: ImageExtraction) : ImageTextExtractor {
    var calls = 0

    override suspend fun extract(image: ImageRef): ImageExtraction {
        calls++
        return result
    }
}

/** Boots a real controller with fake ports; optionally attaches the consent UI (visible Activity). */
suspend fun bootedHarness(
    scope: CoroutineScope,
    persisted: PersistedProtection? = GLOBAL_READY,
    capability: GlobalCaptureCapability = GlobalCaptureCapability.EXPERIMENTAL,
    attachUi: Boolean = true,
): Harness {
    val h = newHarness(scope, persisted, capability)
    h.controller.boot(LaunchReason.COLD_START)
    if (attachUi) h.controller.attachConsentUi(h.ui)
    return h
}

fun platform(notifications: Boolean = true, a11yConnected: Boolean = false, sdkInt: Int = 34): MutableStateFlow<PlatformStatus> =
    MutableStateFlow(PlatformStatus(notificationsGranted = notifications, accessibilityConnected = a11yConnected, sdkInt = sdkInt))

/** Installed launcher apps (MOCK): a fixed list, published on [refresh] (or immediately when [eager]). */
class FakeInstalledApps(
    private val list: List<com.cognitivefirewall.android.ui.model.InstalledApp>,
    eager: Boolean = true,
) : com.cognitivefirewall.android.ui.model.InstalledAppsPort {
    private val flow = MutableStateFlow(if (eager) list else null)
    override val apps: StateFlow<List<com.cognitivefirewall.android.ui.model.InstalledApp>?> = flow
    var refreshes = 0

    override fun refresh() {
        refreshes++
        flow.value = list
    }
}

/** A typical phone (MOCK): preset apps, an ordinary app, messengers (warn), a bank + password manager + Settings (blocked). */
val SAMPLE_APPS: List<com.cognitivefirewall.android.ui.model.InstalledApp> = listOf(
    "com.android.chrome" to "Chrome",
    "com.chase.sig.android" to "Chase",
    "com.example.notes" to "Notes",
    "com.google.android.youtube" to "YouTube",
    "com.sina.weibo" to "Weibo",
    "com.tencent.mm" to "WeChat",
    "com.whatsapp" to "WhatsApp",
    "com.x8bit.bitwarden" to "Bitwarden",
    "com.android.settings" to "Settings",
    "com.zhihu.android" to "Zhihu",
).map { (id, label) -> com.cognitivefirewall.android.ui.model.InstalledApp(id, label) }

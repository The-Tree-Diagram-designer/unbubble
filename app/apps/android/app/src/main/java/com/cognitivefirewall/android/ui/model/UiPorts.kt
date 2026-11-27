package com.cognitivefirewall.android.ui.model

import com.cognitivefirewall.android.app.DispatchOutcome
import com.cognitivefirewall.android.app.ProtectionController
import com.cognitivefirewall.android.app.ProtectionUiState
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import kotlinx.coroutines.flow.StateFlow

/*
 * Seams between the JVM-testable ViewModels and the Android platform. Every implementation outside
 * tests is thin (AppGraph); every UI rule lives in the ViewModels / StatusLogic and is unit-tested.
 * Nothing that crosses these interfaces is screen content except the user's own manual submission
 * (ImageTextExtractor output), which stays in memory and is never logged.
 */

/** The protection state machine as the UI sees it (ProtectionController in production). */
interface ProtectionPort {
    val state: StateFlow<ProtectionUiState>

    /** UI events (mode, settings, pause/resume/stop). The controller refuses consent/OS events here. */
    fun dispatch(event: ProtectionEvent): DispatchOutcome

    /**
     * START_SESSION_REQUESTED{user_action, authorization}. MUST be called only synchronously from the click
     * handler of a visible button the user tapped: the OS consent UI is launched from inside this call.
     */
    fun startFromUserTap(authorization: SessionAuthorization?): DispatchOutcome
}

class ControllerProtectionPort(private val controller: ProtectionController) : ProtectionPort {
    override val state: StateFlow<ProtectionUiState> get() = controller.state

    override fun dispatch(event: ProtectionEvent): DispatchOutcome = controller.dispatch(event)

    override fun startFromUserTap(authorization: SessionAuthorization?): DispatchOutcome = controller.startFromUserTap(authorization)
}

/** Packages that may act as wake triggers (metadata only; ProtectionSettingsStore in production). */
interface WakeAppsPort {
    val wakeApps: StateFlow<Set<String>>

    /** False (nothing stored) for a malformed package name. */
    suspend fun setWakeApp(packageName: String, enabled: Boolean): Boolean
}

/**
 * One installed launcher app (for the app picker): the OS package id and the OS label. App names only, never
 * screen content; never logged or uploaded.
 */
data class InstalledApp(val packageName: String, val label: String)

/**
 * Installed launcher apps, resolved through the narrow `<queries>` MAIN/LAUNCHER intent (no QUERY_ALL_PACKAGES).
 * [apps] is null until the first [refresh] finished; an empty list means nothing could be listed.
 */
interface InstalledAppsPort {
    val apps: StateFlow<List<InstalledApp>?>

    /** Re-reads the launcher apps off the main thread. */
    fun refresh()
}

/**
 * Where an interrupted first-run setup continues (the steps after the mode choice). Stored locally so a process
 * death mid-setup resumes at the same step; null = no pending setup. Holds only a step name.
 */
interface SetupProgressPort {
    val setupStep: StateFlow<String?>

    /** Updates [setupStep] immediately; persistence follows asynchronously. */
    fun setSetupStep(step: String?)
}

/** The on-device reading digest (local-only, counts-only, deletable). */
interface DigestPort {
    /** Summary of [start, end) (ISO instants); null when not available yet. */
    fun summary(start: String, end: String): com.cognitivefirewall.android.core.contracts.DigestSummary?

    /**
     * The summary counting only nudge rows on topics enabled in [preferences] (core digest
     * `digestRowCounted`; scam / label rows always count). Default: unfiltered [summary].
     */
    fun summaryFor(
        start: String,
        end: String,
        preferences: com.cognitivefirewall.android.core.contracts.NudgePreferences,
    ): com.cognitivefirewall.android.core.contracts.DigestSummary? = summary(start, end)

    fun deleteAll()
}

/** An image the user chose or shared (a content Uri on device). Opaque; never logged or persisted. */
interface ImageRef

/** Result of on-device OCR of ONE user-chosen image. */
sealed interface ImageExtraction {
    class Text(val text: String, val quality: Double) : ImageExtraction {
        /** Never print user content. */
        override fun toString(): String = "ImageExtraction.Text(length=${text.length}, quality=$quality)"
    }

    data class Failed(val reason: ImageFailure) : ImageExtraction
}

enum class ImageFailure {
    /** The image could not be opened or decoded. */
    UNREADABLE,

    /** The shared item is not an image. */
    NOT_AN_IMAGE,

    /** Not a content:// Uri (file:// and others are refused). */
    UNSUPPORTED_SOURCE,

    /** The on-device recognizer failed. */
    OCR_FAILED,

    /** No usable on-device recognizer on this device (e.g. no ARM native library); nothing was read. */
    OCR_UNAVAILABLE,
}

/** On-device OCR (PP-OCR v6-tiny) of a single user-chosen image. The image is never stored or uploaded. */
fun interface ImageTextExtractor {
    suspend fun extract(image: ImageRef): ImageExtraction
}

/** Platform permission/service state shown in the UI (refreshed by the Activity on resume). */
data class PlatformStatus(
    val notificationsGranted: Boolean = false,
    val accessibilityEnabledInSettings: Boolean = false,
    val accessibilityConnected: Boolean = false,
    /** Android 13+ sideloaded build: "Allow restricted settings" may be needed first. */
    val showRestrictedSettingsHelp: Boolean = false,
    val sdkInt: Int = 0,
    /** Build.MANUFACTURER / BRAND, for the per-brand autostart / battery guide (display only). */
    val brand: com.cognitivefirewall.android.ui.setup.DeviceBrand = com.cognitivefirewall.android.ui.setup.DeviceBrand.OTHER,
    /** The on-device model (StudentRuntime.status: layers shown truthfully). */
    val model: ModelState = ModelState.NOT_READY,
)

/** What Settings says about the on-device model: not ready (nothing is read), layer 1 only, or both layers. */
enum class ModelState { NOT_READY, LAYER1_ONLY, TWO_LAYERS }

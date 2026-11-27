package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.WindowType

/*
 * EXPERIMENT, OFF by default ("Read system live captions (experimental)"): when the
 * user has turned on Android Live Caption (or a vendor AI-subtitle feature), read ONLY the caption
 * window's text, and only while the app underneath is permitted (decideForegroundInScope == scan for it).
 * This app never records or receives audio; the OS feature does the speech recognition on device.
 *
 * Pure policy, JVM-tested. Everything about real caption windows is UNVERIFIED (no device): their window
 * type, owner package, node structure and update cadence must be checked per device.
 */

/** A system/vendor package whose window shows live captions. */
data class CaptionSource(
    val packageName: String,
    val feature: String,
    /** Only active sources are ever read. */
    val active: Boolean,
    val evidence: String,
)

object CaptionSources {
    /**
     * - `com.google.android.as` — Android System Intelligence (formerly Device Personalization Services),
     *   which Google uses to deliver Live Caption on Pixel and other GMS devices (reported by 9to5Google in 2021).
     *   The package id is from APK listings, not an official doc: UNVERIFIED that the caption window's
     *   root belongs to it on every device.
     * - `com.xiaomi.aiasst.vision` — Xiaomi "AI subtitles" (AI字幕; the feature is documented on mi.com
     *   support pages, e.g. KA-565514). The package id is NOT confirmed by any official source, so it is a
     *   candidate only (inactive) until a device check confirms it; reading a wrong package's overlay
     *   could read unrelated system text.
     * Other vendors (Samsung, Huawei/Honor, OPPO/vivo AI subtitles) are not listed: no package id could be
     * justified.
     */
    val ALL: List<CaptionSource> = listOf(
        CaptionSource("com.google.android.as", "Android Live Caption (Android System Intelligence)", active = true, evidence = "feature documented; package id from APK listings; UNVERIFIED on device"),
        CaptionSource("com.xiaomi.aiasst.vision", "Xiaomi AI subtitles", active = false, evidence = "feature documented on mi.com; package id unconfirmed; inactive candidate"),
    )

    val ACTIVE_PACKAGES: Set<String> = ALL.filter { it.active }.map { it.packageName }.toSet()
}

/**
 * Below API 33 a window's owner package can only be learned by fetching its root WITH prefetching
 * ([RootFetchPolicy]), which would pull the overlay's content before any decision: unsupported there.
 */
object CaptionSupport {
    fun supported(sdkInt: Int): Boolean = RootFetchPolicy.mayFetchRoot(sdkInt)
}

enum class CaptionRefusal {
    EXPERIMENT_OFF,
    API_UNSUPPORTED,
    NOT_ACCESSIBILITY_SESSION,
    GATES_CLOSED,

    /** A phone or voice/video call is in progress (or the audio mode is unknown): captions may be call audio. */
    IN_CALL,
    NO_CAPTION_WINDOW,
    UNDERLYING_NOT_SCAN,
}

sealed interface CaptionPlan {
    /** Read the caption window [captionWindowId]; the caption is attributed to the permitted app [appId]. */
    data class Read(val captionWindowId: Int, val captionPackage: String, val appId: String, val underlying: ForegroundObservation) : CaptionPlan

    data class Refused(val why: CaptionRefusal) : CaptionPlan
}

object LiveCaptionPolicy {
    /** Caption windows are non-application, non-keyboard, non-divider windows owned by an active source. */
    private val CAPTION_WINDOW_TYPES = setOf(WindowType.SYSTEM, WindowType.ACCESSIBILITY_OVERLAY, WindowType.UNKNOWN)

    fun findCaptionWindow(windows: List<WindowSample>, active: Set<String> = CaptionSources.ACTIVE_PACKAGES): WindowSample? =
        windows.firstOrNull { it.type in CAPTION_WINDOW_TYPES && !it.systemBar && it.ownerPackage != null && it.ownerPackage in active }

    /**
     * [inCall]: AudioManager mode is anything but MODE_NORMAL (phone call, VoIP/video call, call screening,
     * ringing, or unknown). Play policy (no call audio capture): Live Caption also captions calls
     * ("Live Caption for calls"), and it captions whatever audio plays — so during a call the caption window
     * may show the other party's words over any app. Never read then.
     */
    fun preconditionRefusal(enabled: Boolean, sdkInt: Int, s: ProtectionSnapshot, g: ProtectionGates, inCall: Boolean): CaptionRefusal? = when {
        !enabled -> CaptionRefusal.EXPERIMENT_OFF
        !CaptionSupport.supported(sdkInt) -> CaptionRefusal.API_UNSUPPORTED
        s.mode != PrivacyMode.GLOBAL_PROTECTION || s.session.authorization != SessionAuthorization.ANDROID_ACCESSIBILITY ||
            s.session.state != CaptureSessionState.ACTIVE -> CaptionRefusal.NOT_ACCESSIBILITY_SESSION
        !g.canAutoAnalyze -> CaptionRefusal.GATES_CLOSED
        inCall -> CaptionRefusal.IN_CALL
        else -> null
    }

    /**
     * [windows] is one fresh getWindows() sample; [eventPackage] as for ForegroundObservationBuilder. The
     * underlying observation is built WITHOUT the caption window (so it does not count as a covering
     * system window for this read only); every other window — keyboard, other overlays, dialogs — still
     * blocks. The app underneath must be `scan` for the current scope.
     *
     * Residual risk (UNVERIFIED, disclosed): Live Caption captions any audio playing on the device, so audio
     * from a background app (not a call) can be captioned over a permitted app; Android gives a third-party
     * app no way to attribute the audio source (AudioPlaybackConfiguration hides the client package).
     */
    fun plan(
        enabled: Boolean,
        sdkInt: Int,
        snapshot: ProtectionSnapshot,
        gates: ProtectionGates,
        eventPackage: String?,
        windows: List<WindowSample>,
        observedAt: String,
        decide: (ForegroundObservation) -> ForegroundDecision,
        inCall: Boolean,
    ): CaptionPlan {
        preconditionRefusal(enabled, sdkInt, snapshot, gates, inCall)?.let { return CaptionPlan.Refused(it) }
        val caption = findCaptionWindow(windows) ?: return CaptionPlan.Refused(CaptionRefusal.NO_CAPTION_WINDOW)
        val underlying = ForegroundObservationBuilder.build(eventPackage, windows.filter { it !== caption }, observedAt)
        val d = decide(underlying)
        val appId = d.appId
        if (d.action != ForegroundAction.SCAN || appId == null) return CaptionPlan.Refused(CaptionRefusal.UNDERLYING_NOT_SCAN)
        return CaptionPlan.Read(caption.windowId, caption.ownerPackage!!, appId, underlying)
    }

    /** Caption text is short-lived; cap what one read may return (UTF-16 units). */
    const val MAX_CAPTION_CHARS: Int = 600
}

/**
 * Feeds caption fragments to the pipeline input. Thread-confined to the service's main thread. Each
 * submission carries a LAZY TextSupplier: the caption window is read (through [CaptionReadGuard]) only if
 * and when the ScanCoordinator invokes it after its own gates and dwell (its CaptionAssembler merges the
 * fragments of one caption surface). At most one submission per [minIntervalMs].
 */
class LiveCaptionCoordinator(
    private val sdkInt: Int,
    private val enabled: () -> Boolean,
    private val snapshot: () -> ProtectionSnapshot,
    private val gates: () -> ProtectionGates,
    private val pipeline: com.cognitivefirewall.android.core.pipeline.ScanPipeline,
    private val decide: (ForegroundObservation) -> ForegroundDecision,
    /** Guarded read of the caption window's text for the expected app; null when refused. */
    private val readCaption: (captionWindowId: Int, expectedApp: String) -> String?,
    private val monoNowMs: () -> Long,
    /** A call is in progress or the audio mode is unknown (CallState in production). */
    private val inCall: () -> Boolean,
    private val minIntervalMs: Long = 1_000L,
    /** Opaque caption-surface identity (salted hash of the app underneath + caption window id); null = never eligible. */
    private val itemKeyFor: (appId: String, captionWindowId: Int) -> String? = { _, _ -> null },
    /** Whether an engine takes caption fragments (the legacy engine only; default: the pipeline's availability). */
    private val engineAvailable: () -> Boolean = { pipeline.automaticAnalysisAvailable },
) {
    private var lastSubmitAt: Long? = null

    /** Keep ticking (1 s) only while a caption window is readable now AND the pipeline can analyze. */
    var wantsTicks: Boolean = false
        private set

    fun clear() {
        lastSubmitAt = null
        wantsTicks = false
    }

    fun planFor(ws: WindowsSample, eventPackage: String?): CaptionPlan =
        LiveCaptionPolicy.plan(enabled(), sdkInt, snapshot(), gates(), eventPackage, ws.windows, ws.observation.observedAt, decide, inCallNow())

    private fun inCallNow(): Boolean = try {
        inCall()
    } catch (_: RuntimeException) {
        true // unknown: fail closed
    }

    fun onSample(ws: WindowsSample, eventPackage: String?): CaptionPlan {
        val plan = planFor(ws, eventPackage)
        wantsTicks = plan is CaptionPlan.Read && engineAvailable()
        if (plan !is CaptionPlan.Read) return plan
        val now = monoNowMs()
        val last = lastSubmitAt
        if (last != null && now >= last && now - last < minIntervalMs) return plan
        lastSubmitAt = now
        val s = snapshot()
        val captionWindowId = plan.captionWindowId
        val appId = plan.appId
        pipeline.submitAutomatic(
            com.cognitivefirewall.android.core.pipeline.AutomaticObservation(
                kind = com.cognitivefirewall.android.core.pipeline.ObservationKind.CAPTION_FRAGMENT,
                source = com.cognitivefirewall.android.core.contracts.ContentSource.ANDROID_ACCESSIBILITY,
                appIdVerified = appId,
                windowInfo = plan.underlying,
                itemKey = itemKeyFor(appId, captionWindowId),
                visibleFraction = 1.0,
                screen = com.cognitivefirewall.android.core.pipeline.ScreenFlags(
                    interactive = s.screen.interactive,
                    locked = s.screen.locked,
                    foregroundStable = true,
                    offscreenPreload = false,
                    secureOrBlackFrame = false,
                    overlayOrShadeVisible = !plan.underlying.otherWindowTypes.isNullOrEmpty(),
                ),
                text = com.cognitivefirewall.android.core.pipeline.TextSupplier { readCaption(captionWindowId, appId) },
                frame = null,
                epoch = s.session.epoch,
                at = now,
            ),
        )
        return plan
    }
}

/**
 * Pure mapping of AudioManager.getMode() for the caption experiment: only MODE_NORMAL (0) counts as "no
 * call". MODE_RINGTONE (1), MODE_IN_CALL (2), MODE_IN_COMMUNICATION (3, VoIP/video calls), MODE_CALL_SCREENING
 * (4), the redirect modes (5, 6), MODE_INVALID / MODE_CURRENT and anything newer are treated as a call.
 */
object CallModes {
    const val MODE_NORMAL: Int = 0

    fun inCall(audioMode: Int): Boolean = audioMode != MODE_NORMAL
}

package com.cognitivefirewall.android.platform.accessibility

import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot
import com.cognitivefirewall.android.core.contracts.WakeIntent
import com.cognitivefirewall.android.core.contracts.WakeSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.gating.FictionBlocklist
import com.cognitivefirewall.android.core.gating.ForegroundAction
import com.cognitivefirewall.android.core.gating.ForegroundReason
import com.cognitivefirewall.android.core.gating.ForegroundDecision
import com.cognitivefirewall.android.core.gating.ForegroundObservation
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.PromptRecord
import com.cognitivefirewall.android.core.gating.SelectiveAppsConfig
import com.cognitivefirewall.android.core.gating.WindowType
import com.cognitivefirewall.android.core.gating.AppSensitivityTier
import com.cognitivefirewall.android.core.gating.classifyAppSensitivity
import com.cognitivefirewall.android.core.gating.sanitizeAppLabel
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.gating.CaptureScope
import com.cognitivefirewall.android.core.gating.captureScopeOf
import com.cognitivefirewall.android.core.gating.decideForegroundInScope
import com.cognitivefirewall.android.core.gating.transitionInvalidates
import com.cognitivefirewall.android.core.pipeline.ScanPipeline
import com.cognitivefirewall.android.platform.wake.WakeRateLimiter

/** Read-only view of Selective Apps state plus "prompt was shown" recording. */
interface GrantSource {
    val isLoaded: Boolean

    fun grants(): GrantMap

    fun promptHistory(): List<PromptRecord>

    fun recordPromptShown(appId: String, now: String)
}

/**
 * Posts the discreet "Allow Unbubble to scan visible content in X?" notification. It gets the app's sanitized label, not
 * a prebuilt PromptText: the title and buttons are built at post time in the app's language, from the same
 * resources as the body (ProtectionNotifications.showAppPrompt).
 */
fun interface PromptPresenter {
    /** Returns true only if the prompt was actually displayed. */
    fun show(appId: String, appLabel: String, sensitiveNow: Boolean): Boolean
}

data class MonitorOutcome(
    val decision: ForegroundDecision?,
    val wakeDispatched: Boolean,
    val promptShown: Boolean,
)

/**
 * Turns foreground-window METADATA into wake triggers, Selective Apps prompts and pipeline invalidations. It
 * never reads content and never submits observations: [ReadingCompanion] does, with lazy guarded accessors.
 *
 * - Private B / unselected: ignored entirely.
 * - Global A: a verified application window of a user-marked wake app → WAKE_TRIGGER{android_foreground_app,
 *   prepare} (throttled). The reducer decides: resume an automation pause, show a "Start Protection"
 *   CTA, or nothing. It can never open OS consent.
 * - Global A outside recording mode: decideForegroundInScope (Selective Apps or All apps except sensitive);
 *   `prompt` (Selective Apps only) → notification (only while analysis is allowed, like the TS pipeline),
 *   leaving `scan` (or switching apps) → pipeline.onForegroundChanged().
 */
class ForegroundMonitor(
    private val snapshot: () -> ProtectionSnapshot,
    private val gates: () -> ProtectionGates,
    private val dispatch: (ProtectionEvent) -> Unit,
    private val grants: GrantSource,
    private val wakeApps: () -> Set<String>,
    private val prompts: PromptPresenter,
    private val pipeline: ScanPipeline,
    private val config: () -> SelectiveAppsConfig,
    private val wallNowMs: () -> Long,
    private val monoNowMs: () -> Long,
    private val wakeLimiter: WakeRateLimiter = WakeRateLimiter(),
) {
    private var lastDecision: ForegroundDecision? = null

    /**
     * The config every decision here reads: the app's config plus every blocked reading / novel app as a never-scan surface
     * (novels are never analysed; core/gating FictionBlocklist). The node-read guard, window screenshots,
     * live captions and the recording-mode frame gate all decide through [decide], so such an app is never read at all.
     * If the bundled list cannot be read, every decision blocks (fail closed).
     */
    private fun effectiveConfig(): SelectiveAppsConfig? = try { FictionBlocklist.bundled.applyTo(config()) } catch (_: RuntimeException) { null }

    /**
     * The scope-aware decision for a fresh observation with the CURRENT scope/grants/history/config (also used
     * by the node-read guard, window screenshots, live captions and the recording-mode frame gate). Outside
     * Global A the narrowest scope is used (every consumer refuses outside Global A anyway).
     */
    fun decide(observation: ForegroundObservation): ForegroundDecision {
        val scope = captureScopeOf(snapshot()) ?: CaptureScope.SELECTIVE_APPS
        val cfg = effectiveConfig() ?: return ForegroundDecision(ForegroundAction.BLOCK, AppGrantStatus.UNIDENTIFIED, ForegroundReason.PACKAGE_UNVERIFIED, null)
        // A listed reading / literature app whose package id is unknown is recognised by its OS label.
        val byLabel = try { FictionBlocklist.bundled.listedByLabel(observation.appLabel) != null } catch (_: RuntimeException) { true }
        if (byLabel) return ForegroundDecision(ForegroundAction.BLOCK, AppGrantStatus.UNIDENTIFIED, ForegroundReason.SYSTEM_SURFACE, observation.packageName)
        return decideForegroundInScope(scope, observation, grants.grants(), grants.promptHistory(), IsoTime.formatMillis(wallNowMs()), cfg)
    }

    @Synchronized
    fun onObservation(observation: ForegroundObservation): MonitorOutcome {
        val s = snapshot()
        if (s.mode != PrivacyMode.GLOBAL_PROTECTION) {
            resetDecision()
            return MonitorOutcome(null, wakeDispatched = false, promptShown = false)
        }

        var woke = false
        val pkg = observation.packageName
        if (observation.verified && observation.windowType == WindowType.APPLICATION && pkg != null &&
            pkg in wakeApps() && wakeLimiter.tryAcquire(pkg, monoNowMs())
        ) {
            dispatch(ProtectionEvent.WakeTrigger(WakeSource.ANDROID_FOREGROUND_APP, WakeIntent.PREPARE))
            woke = true
        }

        // Recording mode (MediaProjection): frames are gated by the frame sampler's own fresh decision; the
        // event path stays metadata-only (no prompts, no text observations).
        if (snapshot().session.authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION || !grants.isLoaded) {
            resetDecision()
            return MonitorOutcome(null, woke, promptShown = false)
        }

        val decision = decide(observation)
        val previous = lastDecision
        if (transitionInvalidates(previous, decision)) pipeline.onForegroundChanged()
        lastDecision = decision

        val g = gates()
        val appId = decision.appId
        var promptShown = false
        when (decision.action) {
            ForegroundAction.PROMPT -> {
                if (g.canAutoAnalyze && appId != null && decision.promptText != null) {
                    val sensitiveNow = classifyAppSensitivity(appId, effectiveConfig() ?: config()).tier != AppSensitivityTier.NORMAL
                    // The same label decision.promptText was built with (core/gating Foreground.kt); the notification's
                    // title and buttons come from it in the app's language at post time.
                    if (prompts.show(appId, sanitizeAppLabel(observation.appLabel, appId), sensitiveNow)) {
                        grants.recordPromptShown(appId, IsoTime.formatMillis(wallNowMs()))
                        promptShown = true
                    }
                }
            }
            // Content observations come from the ReadingCompanion (salted item keys, dwell ticks); the monitor
            // only tracks decisions, wakes and prompts and never touches content.
            ForegroundAction.SCAN -> Unit
            ForegroundAction.BLOCK, ForegroundAction.NOT_APPLICABLE -> Unit
        }
        return MonitorOutcome(decision, woke, promptShown)
    }

    /** Called when foreground metadata is not sampled at all ([ForegroundMetadataPolicy] said no). */
    @Synchronized
    fun reset() = resetDecision()

    private fun resetDecision() {
        if (lastDecision?.action == ForegroundAction.SCAN) pipeline.onForegroundChanged()
        lastDecision = null
    }
}

/**
 * Whether a window event may be turned into foreground METADATA at all (getWindows() + the window-root
 * package lookup). Prompts and scans happen only while `canAutoAnalyze`, so windows are sampled only
 * when something can actually use it:
 * - Global A with at least one wake app (wake triggers are evaluated with or without a live session:
 *   they can only resume an automation pause or surface the Start Protection CTA, never consent), or
 * - Global A with an accessibility ("Reading companion") session while the protection gates allow
 *   automatic analysis right now (either scope). A recording-mode session samples windows only from the
 *   frame sampler, after its own gates.
 * Private B / no mode: never.
 */
object ForegroundMetadataPolicy {
    fun shouldSample(snapshot: ProtectionSnapshot, gates: ProtectionGates, wakeAppsConfigured: Boolean): Boolean {
        if (snapshot.mode != PrivacyMode.GLOBAL_PROTECTION) return false
        if (wakeAppsConfigured) return true
        return snapshot.session.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY && gates.canAutoAnalyze
    }
}

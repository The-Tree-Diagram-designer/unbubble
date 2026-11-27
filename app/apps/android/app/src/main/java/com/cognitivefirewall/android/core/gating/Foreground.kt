package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.Platform

/*
 * Port of the TypeScript reference foreground gate.
 *
 * Foreground-app gate for Android Selective Apps. Must run on a
 * fresh observation immediately before any accessibility node read or frame use, and again before
 * network send / alert display. Everything not provably an allowed, verified application window
 * owned by exactly one app is blocked: ambiguity always fails closed. A PROMPT decision never reads content.
 */

private val WINDOW_REASONS: Map<WindowType, ForegroundReason> = mapOf(
    WindowType.INPUT_METHOD to ForegroundReason.WINDOW_INPUT_METHOD,
    WindowType.ACCESSIBILITY_OVERLAY to ForegroundReason.WINDOW_ACCESSIBILITY_OVERLAY,
    WindowType.SYSTEM to ForegroundReason.WINDOW_SYSTEM,
    WindowType.SPLIT_SCREEN_DIVIDER to ForegroundReason.WINDOW_SPLIT_SCREEN_DIVIDER,
    WindowType.UNKNOWN to ForegroundReason.WINDOW_UNKNOWN,
)

private val BLOCKING_STATUS_REASONS: Map<AppGrantStatus, ForegroundReason> = mapOf(
    AppGrantStatus.SENSITIVE to ForegroundReason.APP_SENSITIVE,
    AppGrantStatus.DENIED to ForegroundReason.APP_DENIED,
    AppGrantStatus.NEVER_ASK to ForegroundReason.APP_NEVER_ASK,
    AppGrantStatus.NOT_NOW to ForegroundReason.APP_NOT_NOW,
    AppGrantStatus.UNIDENTIFIED to ForegroundReason.APP_UNIDENTIFIED,
)

private fun block(status: AppGrantStatus, reason: ForegroundReason, appId: String?): ForegroundDecision =
    ForegroundDecision(action = ForegroundAction.BLOCK, status = status, reason = reason, appId = appId)

/**
 * Decision algorithm, first matching rule wins.
 *
 * @param now wall-clock ISO-8601 instant (compared against persisted grants and prompt history).
 */
fun decideForeground(
    observation: ForegroundObservation,
    grants: GrantMap,
    promptHistory: List<PromptRecord>,
    now: String,
    config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG,
): ForegroundDecision {
    // Observations cross a native bridge; anything off-schema fails closed instead of throwing.
    if (observation.validate().isNotEmpty()) return block(AppGrantStatus.UNIDENTIFIED, ForegroundReason.OBSERVATION_INVALID, null)

    // iOS exposes no third-party foreground identity; never fabricate one or pretend to gate per app.
    if (observation.platform != Platform.ANDROID) {
        return ForegroundDecision(
            action = ForegroundAction.NOT_APPLICABLE,
            status = AppGrantStatus.UNIDENTIFIED,
            reason = ForegroundReason.PLATFORM_NOT_APPLICABLE,
            appId = null,
        )
    }

    val pkg = observation.packageName
    if (!observation.verified || pkg.isNullOrEmpty()) return block(AppGrantStatus.UNIDENTIFIED, ForegroundReason.PACKAGE_UNVERIFIED, null)

    val nowMs = IsoTime.parseMillis(now)
    val observedMs = IsoTime.parseMillis(observation.observedAt)
    if (nowMs == null || observedMs == null) return block(AppGrantStatus.UNIDENTIFIED, ForegroundReason.OBSERVATION_INVALID, null)
    val age = nowMs - observedMs
    if (age > config.maxObservationAgeMs || -age > config.maxFutureSkewMs) {
        return block(AppGrantStatus.UNIDENTIFIED, ForegroundReason.OBSERVATION_STALE, null)
    }

    if (observation.windowType != WindowType.APPLICATION) {
        return block(AppGrantStatus.UNIDENTIFIED, WINDOW_REASONS.getValue(observation.windowType), null)
    }
    // A keyboard, overlay or system window over the app: the user may be typing or looking elsewhere.
    for (type in observation.otherWindowTypes.orEmpty()) {
        if (type == WindowType.SPLIT_SCREEN_DIVIDER && observation.multiWindow) continue
        // APPLICATION never reaches here (rejected by validate()); fail closed regardless.
        return block(AppGrantStatus.UNIDENTIFIED, WINDOW_REASONS[type] ?: ForegroundReason.WINDOW_UNKNOWN, null)
    }

    if (isNeverScanPackage(pkg, config.extraNeverScanPackages)) return block(AppGrantStatus.UNIDENTIFIED, ForegroundReason.SYSTEM_SURFACE, pkg)
    if (pkg in config.ownPackageNames) return block(AppGrantStatus.UNIDENTIFIED, ForegroundReason.OWN_APP, pkg)
    if (!isWellFormedPackageName(pkg)) return block(AppGrantStatus.UNIDENTIFIED, ForegroundReason.PACKAGE_MALFORMED, null)

    val resolved = resolveGrantStatus(pkg, grants, nowMs, config)
    val status = resolved.status

    if (status == AppGrantStatus.ALLOWED) {
        if (observation.source !in config.scanSources) return block(status, ForegroundReason.SOURCE_CANNOT_AUTHORIZE_SCAN, pkg)
        val others = observation.otherVisiblePackages
        if (observation.multiWindow && others.isEmpty()) return block(status, ForegroundReason.MULTI_WINDOW_UNVERIFIED, pkg)
        // Any other visible window must itself be allowed, even when multiWindow is (inconsistently) false.
        val allOthersAllowed = others.all { resolveGrantStatus(it, grants, nowMs, config).status == AppGrantStatus.ALLOWED }
        if (!allOthersAllowed) return block(status, ForegroundReason.MULTI_WINDOW_NOT_ALL_ALLOWED, pkg)
        return ForegroundDecision(action = ForegroundAction.SCAN, status = status, reason = ForegroundReason.SCAN_ALLOWED, appId = pkg)
    }

    if (status == AppGrantStatus.UNKNOWN) {
        when (checkPromptBudget(pkg, promptHistory, nowMs, config)) {
            PromptBudget.DISABLED -> return block(status, ForegroundReason.PROMPT_DISABLED, pkg)
            PromptBudget.APP_COOLDOWN -> return block(status, ForegroundReason.PROMPT_APP_COOLDOWN, pkg)
            PromptBudget.GLOBAL_CAP -> return block(status, ForegroundReason.PROMPT_GLOBAL_CAP, pkg)
            PromptBudget.OK -> Unit
        }
        return ForegroundDecision(
            action = ForegroundAction.PROMPT,
            status = status,
            reason = if (resolved.notNowExpired) ForegroundReason.PROMPT_NOT_NOW_EXPIRED else ForegroundReason.PROMPT_NEW_APP,
            appId = pkg,
            promptText = buildPromptText(config.locale, sanitizeAppLabel(observation.appLabel, pkg)),
        )
    }

    return block(status, BLOCKING_STATUS_REASONS[status] ?: ForegroundReason.APP_UNIDENTIFIED, pkg)
}

/**
 * True when pending quick scans and alerts produced under `prev` must be discarded:
 * leaving a scannable state, or switching to a different app, even if that app is
 * allowed too. On true the device cancels pending quick scans, clears frame buffers and drops
 * pending alerts, so a quick switch from an approved app to a bank yields no read and no API call.
 */
fun transitionInvalidates(prev: ForegroundDecision?, next: ForegroundDecision): Boolean {
    if (prev == null || prev.action != ForegroundAction.SCAN) return false
    return next.action != ForegroundAction.SCAN || next.appId != prev.appId
}

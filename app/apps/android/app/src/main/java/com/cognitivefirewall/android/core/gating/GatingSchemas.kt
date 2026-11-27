package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.AppGrant
import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.ContractIssue
import com.cognitivefirewall.android.core.contracts.IssueCollector
import com.cognitivefirewall.android.core.contracts.Platform
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Port of the TypeScript reference schemas.ts. Literal values are protocol: the shared
 * vectors (packages/contracts/vectors/selective-apps.v1.json) use exactly these strings.
 */

@Serializable
enum class WindowType {
    @SerialName("application") APPLICATION,
    @SerialName("input_method") INPUT_METHOD,
    @SerialName("system") SYSTEM,
    @SerialName("accessibility_overlay") ACCESSIBILITY_OVERLAY,
    @SerialName("split_screen_divider") SPLIT_SCREEN_DIVIDER,
    @SerialName("unknown") UNKNOWN,
}

/** Where the OS-verified package identity came from. Metadata only; neither carries content. */
@Serializable
enum class ForegroundSource {
    @SerialName("accessibility_event") ACCESSIBILITY_EVENT,
    @SerialName("usage_stats") USAGE_STATS,
}

/**
 * A foreground-app metadata observation. Never contains screen content.
 *
 * - `packageName`: from AccessibilityEvent.getPackageName / the active window root, or
 *   UsageStatsManager. Never from window titles or OCR.
 * - `otherVisiblePackages`: packages owning other visible application windows (split screen,
 *   freeform, PiP); status/nav bars excluded.
 * - `otherWindowTypes`: types of the other visible NON-application windows from getWindows()
 *   (keyboard, overlays, system dialogs / heads-up, divider), status/nav bars excluded. The Android
 *   layer MUST fill it whenever it can see windows; null = none reported. Never contains APPLICATION.
 * - `appLabel`: OS-provided label (PackageManager.getApplicationLabel), used only for prompt text.
 */
@Serializable
data class ForegroundObservation(
    val platform: Platform,
    val packageName: String?,
    val verified: Boolean,
    val windowType: WindowType,
    val multiWindow: Boolean,
    val otherVisiblePackages: List<String>,
    val otherWindowTypes: List<WindowType>? = null,
    val source: ForegroundSource,
    val observedAt: String,
    val appLabel: String? = null,
) {
    /**
     * ForegroundObservationSchema constraints. [decideForeground] blocks (`observation_invalid`) on
     * any issue instead of throwing: observations cross the native bridge.
     */
    fun validate(): List<ContractIssue> = IssueCollector().apply {
        stringLength(packageName, "packageName", max = 256)
        check(otherVisiblePackages.size <= 16, "otherVisiblePackages", "too many (max 16)")
        otherVisiblePackages.forEachIndexed { i, p -> stringLength(p, "otherVisiblePackages[$i]", max = 256) }
        otherWindowTypes?.let { types ->
            check(types.size <= 16, "otherWindowTypes", "too many (max 16)")
            types.forEachIndexed { i, t -> check(t != WindowType.APPLICATION, "otherWindowTypes[$i]", "application is not allowed here") }
        }
        isoDateTime(observedAt, "observedAt")
        stringLength(appLabel, "appLabel", max = 256)
    }.result()
}

@Serializable
enum class ForegroundAction {
    @SerialName("scan") SCAN,
    @SerialName("prompt") PROMPT,
    @SerialName("block") BLOCK,
    @SerialName("not_applicable") NOT_APPLICABLE,
}

@Serializable
enum class ForegroundReason {
    @SerialName("scan_allowed") SCAN_ALLOWED,
    @SerialName("platform_not_applicable") PLATFORM_NOT_APPLICABLE,
    @SerialName("package_unverified") PACKAGE_UNVERIFIED,
    @SerialName("package_malformed") PACKAGE_MALFORMED,
    @SerialName("observation_invalid") OBSERVATION_INVALID,
    @SerialName("observation_stale") OBSERVATION_STALE,
    @SerialName("window_input_method") WINDOW_INPUT_METHOD,
    @SerialName("window_accessibility_overlay") WINDOW_ACCESSIBILITY_OVERLAY,
    @SerialName("window_system") WINDOW_SYSTEM,
    @SerialName("window_split_screen_divider") WINDOW_SPLIT_SCREEN_DIVIDER,
    @SerialName("window_unknown") WINDOW_UNKNOWN,
    @SerialName("system_surface") SYSTEM_SURFACE,
    @SerialName("own_app") OWN_APP,
    @SerialName("source_cannot_authorize_scan") SOURCE_CANNOT_AUTHORIZE_SCAN,
    @SerialName("multi_window_unverified") MULTI_WINDOW_UNVERIFIED,
    @SerialName("multi_window_not_all_allowed") MULTI_WINDOW_NOT_ALL_ALLOWED,
    @SerialName("app_sensitive") APP_SENSITIVE,
    @SerialName("app_denied") APP_DENIED,
    @SerialName("app_never_ask") APP_NEVER_ASK,
    @SerialName("app_not_now") APP_NOT_NOW,
    @SerialName("app_unidentified") APP_UNIDENTIFIED,
    @SerialName("prompt_new_app") PROMPT_NEW_APP,
    @SerialName("prompt_not_now_expired") PROMPT_NOT_NOW_EXPIRED,
    @SerialName("prompt_disabled") PROMPT_DISABLED,
    @SerialName("prompt_app_cooldown") PROMPT_APP_COOLDOWN,
    @SerialName("prompt_global_cap") PROMPT_GLOBAL_CAP,
}

@Serializable
data class PromptText(val title: String, val allow: String, val notNow: String, val neverAsk: String)

@Serializable
data class ForegroundDecision(
    val action: ForegroundAction,
    val status: AppGrantStatus,
    val reason: ForegroundReason,
    /** The verified, well-formed foreground package, else null. Never fabricated (always null on iOS). */
    val appId: String?,
    /** Present only when action == PROMPT. A prompt never implies reading content. */
    val promptText: PromptText? = null,
)

/** A prompt that was actually shown. Local-only app-usage metadata; pruned by [recordPromptShown]. */
@Serializable
data class PromptRecord(val appId: String, val at: String)

/**
 * A stored grant row. Since contract 2.5.0 `sensitiveConfirmed` lives in the contract [AppGrant] itself
 * (written only when the user allowed a package that was sensitive at that moment through the "Allow
 * Anyway" sheet; an allow given while it was ordinary does not survive reclassification), so this is a
 * plain alias kept for source compatibility (TS `StoredAppGrantSchema = AppGrantSchema`).
 */
typealias StoredAppGrant = AppGrant

/** Grants keyed by appId. Only well-formed package names are ever written as keys. */
typealias GrantMap = Map<String, StoredAppGrant>

@Serializable
enum class GrantAction {
    @SerialName("allow") ALLOW,
    @SerialName("not_now") NOT_NOW,
    @SerialName("never_ask") NEVER_ASK,
    @SerialName("deny") DENY,
    @SerialName("reset") RESET,
}

@Serializable
enum class GrantActionError {
    @SerialName("invalid_app_id") INVALID_APP_ID,
    @SerialName("invalid_timestamp") INVALID_TIMESTAMP,
    @SerialName("never_scan_surface") NEVER_SCAN_SURFACE,
    @SerialName("policy_cannot_allow") POLICY_CANNOT_ALLOW,
    @SerialName("policy_action_not_permitted") POLICY_ACTION_NOT_PERMITTED,
    @SerialName("sensitive_requires_confirmation") SENSITIVE_REQUIRES_CONFIRMATION,

    /** Allow of a BLOCKED-tier package (banking, payments, brokerage/crypto, passwords, 2FA). */
    @SerialName("app_not_selectable") APP_NOT_SELECTABLE,
}

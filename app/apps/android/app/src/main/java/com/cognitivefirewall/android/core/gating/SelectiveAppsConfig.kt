package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.ContractIssue
import com.cognitivefirewall.android.core.contracts.IssueCollector
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.contracts.requireValid
import kotlinx.serialization.Serializable

/*
 * Port of SelectiveAppsConfigSchema (gating/schemas.ts) and config.ts. Like
 * `resolveSelectiveAppsConfig`, an invalid configuration is a programming error: construction throws.
 */

private const val HOUR_MS = 60L * 60L * 1000L
private const val DAY_MS = 24L * HOUR_MS

@Serializable
data class SelectiveAppsConfig(
    /** At most one prompt per package per this window (default 24 h). */
    val promptCooldownMs: Long,
    /** 'not_now' becomes re-promptable after this long (default 7 days). */
    val notNowCooldownMs: Long,
    /** Global cap: at most `globalPromptLimit` prompts per `globalPromptWindowMs` (default 3 / hour). */
    val globalPromptLimit: Int,
    val globalPromptWindowMs: Long,
    val promptsEnabled: Boolean,
    /** The observation must be this fresh: decide right before reading, never from an old event. */
    val maxObservationAgeMs: Long,
    val maxFutureSkewMs: Long,
    /** Identity sources trusted to authorize a scan. UsageStats lags and cannot see window types. */
    val scanSources: List<ForegroundSource>,
    val extraSensitivePackages: List<String>,
    val extraNeverScanPackages: List<String>,
    val ownPackageNames: List<String>,
    val locale: UiLocale,
) {
    init {
        requireValid(validate())
    }

    fun validate(): List<ContractIssue> = IssueCollector().apply {
        intRange(promptCooldownMs, "promptCooldownMs", min = 0)
        intRange(notNowCooldownMs, "notNowCooldownMs", min = 0)
        intRange(globalPromptLimit.toLong(), "globalPromptLimit", min = 0)
        intRange(globalPromptWindowMs, "globalPromptWindowMs", min = 1)
        intRange(maxObservationAgeMs, "maxObservationAgeMs", min = 0)
        intRange(maxFutureSkewMs, "maxFutureSkewMs", min = 0)
        check(scanSources.size <= 2, "scanSources", "too many (max 2)")
        packageList(extraSensitivePackages, "extraSensitivePackages")
        packageList(extraNeverScanPackages, "extraNeverScanPackages")
        packageList(ownPackageNames, "ownPackageNames")
    }.result()

    private fun IssueCollector.packageList(list: List<String>, path: String) {
        check(list.size <= 512, path, "too many (max 512)")
        list.forEachIndexed { i, p -> stringLength(p, "$path[$i]", min = 1, max = 256) }
    }

    /**
     * Runtime overlay required on device: our real applicationId (and debug
     * variant) as `ownPackageNames`, plus the default HOME package and enabled IMEs as extra
     * never-scan surfaces. Only ever narrows what may be scanned.
     */
    fun withRuntimeSurfaces(ownPackageNames: List<String>, extraNeverScanPackages: List<String> = emptyList()): SelectiveAppsConfig =
        copy(
            ownPackageNames = (this.ownPackageNames + ownPackageNames).distinct(),
            extraNeverScanPackages = (this.extraNeverScanPackages + extraNeverScanPackages).distinct(),
        )
}

/** Mirrors DEFAULT_SELECTIVE_APPS_CONFIG; pinned in selective-apps.v1.json `defaultConfig`. */
val DEFAULT_SELECTIVE_APPS_CONFIG: SelectiveAppsConfig = SelectiveAppsConfig(
    promptCooldownMs = DAY_MS,
    notNowCooldownMs = 7 * DAY_MS,
    globalPromptLimit = 3,
    globalPromptWindowMs = HOUR_MS,
    promptsEnabled = true,
    maxObservationAgeMs = 2000,
    maxFutureSkewMs = 1000,
    scanSources = listOf(ForegroundSource.ACCESSIBILITY_EVENT),
    extraSensitivePackages = emptyList(),
    extraNeverScanPackages = emptyList(),
    ownPackageNames = OWN_PACKAGE_PLACEHOLDERS,
    locale = UiLocale.EN_US,
)

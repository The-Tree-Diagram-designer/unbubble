package com.cognitivefirewall.android.core.gating

import kotlinx.serialization.Serializable

/*
 * Port of the TypeScript reference sensitivity tiers.
 *
 * BLOCKED apps are not selectable: they are never read in any scope (Selective Apps or all-except-sensitive)
 * and no grant, confirmation or policy can change that. WARN apps (messengers, SMS, email, the user's own
 * sensitive list) are read only after an explicit, confirmed user allow. NORMAL apps may be selected (and are
 * the only ones a preset may pre-check).
 */

/** Tier and the reason for it; [category] is null for NORMAL. */
@Serializable
data class AppSensitivity(val tier: AppSensitivityTier, val category: AppSensitivityCategory?)

private fun of(category: AppSensitivityCategory): AppSensitivity = AppSensitivity(tierOf(category), category)

private val NORMAL: AppSensitivity = AppSensitivity(AppSensitivityTier.NORMAL, null)

/**
 * Classifies an Android package id (first match wins; same precedence as [decideForeground] rules 6-8):
 * 1. never-scan surface (catalog or `extraNeverScanPackages`) -> BLOCKED / SYSTEM
 * 2. our own package (`ownPackageNames`) -> BLOCKED / OWN_APP
 * 3. malformed id -> BLOCKED / UNIDENTIFIED
 * 4. curated catalog -> its category's tier
 * 5. a BLOCKED-tier token ([SENSITIVE_TOKEN_CATALOG], first match) -> BLOCKED / the token's category
 * 6. user-extended sensitive list -> WARN / USER_LISTED (it can only narrow: never softens rules 1-5)
 * 7. a WARN-tier token -> WARN / the token's category
 * 8. otherwise -> NORMAL / null
 * Pure; the picker UI uses it to disable (BLOCKED) or warn (WARN) entries, the gate to enforce them. Only
 * `extraSensitivePackages`, `extraNeverScanPackages` and `ownPackageNames` of [config] are read.
 */
fun classifyAppSensitivity(appId: String, config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG): AppSensitivity {
    if (isNeverScanPackage(appId, config.extraNeverScanPackages)) return of(AppSensitivityCategory.SYSTEM)
    if (appId in config.ownPackageNames) return of(AppSensitivityCategory.OWN_APP)
    if (!isWellFormedPackageName(appId)) return of(AppSensitivityCategory.UNIDENTIFIED)
    // Without the user list first, so that listing a package can never soften a blocked classification.
    val m = matchSensitivePackage(appId)
    if (m is SensitiveMatch.Curated) return of(m.category.appCategory)
    val token = (m as? SensitiveMatch.Token)?.let { of(it.category.appCategory) }
    if (token?.tier == AppSensitivityTier.BLOCKED) return token
    if (appId in config.extraSensitivePackages) return of(AppSensitivityCategory.USER_LISTED)
    return token ?: if (m is SensitiveMatch.Malformed) of(AppSensitivityCategory.UNIDENTIFIED) else NORMAL
}

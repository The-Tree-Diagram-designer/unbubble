package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.Platform
import com.cognitivefirewall.android.core.contracts.PrivacyMode
import com.cognitivefirewall.android.core.contracts.ProtectionSnapshot

/*
 * Capture scope inside Global A on Android: Selective Apps (explicit allowlist,
 * the default) or All apps except sensitive (the user's explicit choice). The protection snapshot's
 * `selectiveApps` flag selects it.
 *
 * Port of the TS reference rule (`decideForegroundIn` / `scopeGrants`): the all-except-sensitive scope runs the very
 * same [decideForeground] with an implicit ALLOWED grant (source ONBOARDING, updatedAt = now) for every
 * well-formed visible package that would otherwise resolve UNKNOWN, with no prompt history, and turns a
 * (then impossible) PROMPT into a BLOCK. Every other rule applies unchanged: OS-verified identity, window
 * types / IME / overlays / split screen, never-scan surfaces, our own app, denied / never-ask / unexpired
 * not-now packages, BLOCKED-tier packages (never) and WARN-tier packages unless the user individually
 * confirmed them (`sensitiveConfirmed`). No Selective Apps prompts in this scope.
 *
 * One KOTLIN-LOCAL narrowing on top (it can only narrow): [ALL_APPS_EXCLUDED_PACKAGES] /
 * [ALL_APPS_EXCLUDED_TOKENS] get no implicit grant, so in this scope they are read ONLY after an explicit,
 * stored user allow. Selective Apps behaviour is exactly the vector-tested [decideForeground].
 */

enum class CaptureScope {
    /** Only packages the user explicitly allowed (WARN-tier ones only with "Allow Anyway"). */
    SELECTIVE_APPS,

    /** Every ordinary app; BLOCKED-tier, unconfirmed WARN-tier, denied / never-ask / not-now and never-scan packages stay excluded. */
    ALL_EXCEPT_SENSITIVE,
}

/** The scope of the current Global A configuration (`selectiveApps` true = allowlist). Null outside Global A. */
fun captureScopeOf(snapshot: ProtectionSnapshot): CaptureScope? = when {
    snapshot.mode != PrivacyMode.GLOBAL_PROTECTION -> null
    snapshot.selectiveApps -> CaptureScope.SELECTIVE_APPS
    else -> CaptureScope.ALL_EXCEPT_SENSITIVE
}

/**
 * KOTLIN-LOCAL narrowing of the all-apps scope (can only narrow). Packages the shared catalogs
 * treat as ordinary but that show call content, other people's contact data or OEM permission/security UI
 * ("system settings and permission UI" are not selectable; Play policy forbids capturing call
 * audio, and the in-call / call-screening UI shows transcripts of it). In the all-apps scope they are read
 * ONLY after the user explicitly allowed them (a stored user `allowed` grant); never by default. Package ids
 * are the well-known AOSP / Google / Samsung / Xiaomi / OPPO / Huawei ids; UNVERIFIED per device.
 */
val ALL_APPS_EXCLUDED_PACKAGES: List<String> = listOf(
    // Phone / in-call / call screening
    "com.google.android.dialer",
    "com.android.dialer",
    "com.samsung.android.dialer",
    "com.android.incallui",
    "com.samsung.android.incallui",
    "com.android.server.telecom",
    // Contacts (third parties' personal data)
    "com.google.android.contacts",
    "com.android.contacts",
    "com.samsung.android.app.contacts",
    // OEM permission / security centres (permission UI)
    "com.miui.securitycenter",
    "com.coloros.safecenter",
    "com.huawei.systemmanager",
)

/** Lower-case substrings with the same effect for unknown packages (fail closed: narrowing only). */
val ALL_APPS_EXCLUDED_TOKENS: List<String> = listOf("dialer", "incallui", "telecom", "contacts", "securitycenter", "safecenter", "systemmanager", "permission")

private val ALL_APPS_EXCLUDED: Set<String> = ALL_APPS_EXCLUDED_PACKAGES.toHashSet()

/** Excluded by default from the all-apps scope (see [ALL_APPS_EXCLUDED_PACKAGES]). */
fun isExcludedFromAllAppsByDefault(appId: String): Boolean {
    if (appId in ALL_APPS_EXCLUDED) return true
    val lower = appId.lowercase()
    return ALL_APPS_EXCLUDED_TOKENS.any { lower.contains(it) }
}

/**
 * Grants as the all-except-sensitive scope sees them (TS `scopeGrants`): the stored rows plus an implicit
 * ALLOWED row (source ONBOARDING, updatedAt [now]) for the foreground and every other visible package that is
 * well-formed and resolves UNKNOWN against the stored rows — except the Kotlin-local default exclusions.
 * Never written anywhere: it exists only for one decision.
 */
fun allExceptSensitiveGrants(
    observation: ForegroundObservation,
    stored: GrantMap,
    now: String,
    config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG,
): GrantMap {
    val nowMs = IsoTime.parseMillis(now) ?: return stored // decideForeground blocks an unparsable `now` anyway
    val view = LinkedHashMap(stored)
    for (pkg in listOf(observation.packageName) + observation.otherVisiblePackages) {
        if (pkg == null || !isWellFormedPackageName(pkg)) continue
        if (resolveGrantStatus(pkg, stored, nowMs, config).status != AppGrantStatus.UNKNOWN) continue
        if (isExcludedFromAllAppsByDefault(pkg)) continue
        view[pkg] = StoredAppGrant(Platform.ANDROID, pkg, AppGrantStatus.ALLOWED, AppGrantSource.ONBOARDING, now)
    }
    return view
}

/**
 * [decideForeground] for [scope]. SELECTIVE_APPS: the stored grants and prompt history as they are
 * (vector-tested). ALL_EXCEPT_SENSITIVE: the TS rule above (implicit allows, no prompt history, PROMPT ->
 * BLOCK keeping status, reason and appId), then the Kotlin-local narrowing: a still-UNKNOWN default-excluded
 * foreground package is reported as BLOCK / SENSITIVE / app_sensitive.
 */
fun decideForegroundInScope(
    scope: CaptureScope,
    observation: ForegroundObservation,
    grants: GrantMap,
    promptHistory: List<PromptRecord>,
    now: String,
    config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG,
): ForegroundDecision {
    if (scope == CaptureScope.SELECTIVE_APPS) return decideForeground(observation, grants, promptHistory, now, config)
    val d = decideForeground(observation, allExceptSensitiveGrants(observation, grants, now, config), emptyList(), now, config)
    val blocked = if (d.action == ForegroundAction.PROMPT) ForegroundDecision(ForegroundAction.BLOCK, d.status, d.reason, d.appId) else d
    val pkg = blocked.appId
    if (blocked.action == ForegroundAction.BLOCK && blocked.status == AppGrantStatus.UNKNOWN && pkg != null && isExcludedFromAllAppsByDefault(pkg)) {
        return ForegroundDecision(ForegroundAction.BLOCK, AppGrantStatus.SENSITIVE, ForegroundReason.APP_SENSITIVE, pkg)
    }
    return blocked
}

package com.cognitivefirewall.android.core.gating

import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.ContractJson
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.contracts.Platform
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * Port of the TypeScript reference Selective Apps rules.
 *
 * Android Selective Apps allowlist. No app is pre-approved: a package is scannable
 * only through a user-sourced 'allowed' grant (a pre-checked preset counts only once the user confirms it).
 * WARN-tier packages additionally need an explicit, confirmed user action; BLOCKED-tier packages can never
 * be allowed. Policy can only narrow. All maps are immutable; results are new maps.
 */

/** Never-scan surfaces, our own app and malformed IDs: no grant can make these scannable. */
fun isUngrantable(appId: String, config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG): Boolean =
    !isWellFormedPackageName(appId) ||
        isNeverScanPackage(appId, config.extraNeverScanPackages) ||
        appId in config.ownPackageNames

/** Returns the stored grant only if it is internally consistent; corrupted rows are ignored (fail closed). */
fun lookupGrant(grants: GrantMap, appId: String): StoredAppGrant? {
    val g = grants[appId] ?: return null
    if (!g.isValid()) return null
    return if (g.platform == Platform.ANDROID && g.appId == appId) g else null
}

data class ResolvedGrant(
    val status: AppGrantStatus,
    /** True when a stored 'not_now' has aged out and the package is re-promptable. */
    val notNowExpired: Boolean,
)

/**
 * Effective status of a package. A BLOCKED-tier package (banking, payments, brokerage/crypto,
 * password managers, authenticators) is SENSITIVE whatever is stored — no row, flag or source can unlock it.
 * Otherwise a stored grant can narrow the default classification but only a user-sourced 'allowed' widens
 * it; a WARN-tier package (messenger, SMS, email, user-listed) needs an EXPLICIT_USER_ACTION row carrying
 * `sensitiveConfirmed` (an allow given while it was ordinary does not carry over).
 */
fun resolveGrantStatus(
    appId: String,
    grants: GrantMap,
    nowMs: Long,
    config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG,
): ResolvedGrant {
    if (isUngrantable(appId, config)) return ResolvedGrant(AppGrantStatus.UNIDENTIFIED, false)
    val tier = classifyAppSensitivity(appId, config).tier
    if (tier == AppSensitivityTier.BLOCKED) return ResolvedGrant(AppGrantStatus.SENSITIVE, false)
    val base = if (tier == AppSensitivityTier.WARN) AppGrantStatus.SENSITIVE else AppGrantStatus.UNKNOWN
    val grant = lookupGrant(grants, appId) ?: return ResolvedGrant(base, false)
    return when (grant.status) {
        AppGrantStatus.ALLOWED -> when {
            grant.source == AppGrantSource.POLICY -> ResolvedGrant(base, false)
            base == AppGrantStatus.SENSITIVE &&
                !(grant.source == AppGrantSource.EXPLICIT_USER_ACTION && grant.sensitiveConfirmed == true) ->
                ResolvedGrant(AppGrantStatus.SENSITIVE, false)
            else -> ResolvedGrant(AppGrantStatus.ALLOWED, false)
        }
        AppGrantStatus.NOT_NOW -> {
            val since = IsoTime.parseMillis(grant.updatedAt)
            // Unparsable or future timestamps never expire early.
            val expired = since != null && nowMs - since >= config.notNowCooldownMs
            if (expired) ResolvedGrant(base, base == AppGrantStatus.UNKNOWN) else ResolvedGrant(AppGrantStatus.NOT_NOW, false)
        }
        AppGrantStatus.UNKNOWN -> ResolvedGrant(base, false)
        else -> ResolvedGrant(grant.status, false)
    }
}

@Serializable
data class GrantActionRequest(
    val appId: String,
    val action: GrantAction,
    val source: AppGrantSource,
    /** Required (with source EXPLICIT_USER_ACTION) to allow a WARN-tier package. Never enough for BLOCKED. */
    val confirmSensitive: Boolean = false,
)

sealed interface GrantActionResult {
    /** The map to keep using: the new map on success, the unchanged input map on error. */
    val grants: GrantMap

    data class Ok(override val grants: GrantMap, val grant: StoredAppGrant?) : GrantActionResult

    data class Err(val error: GrantActionError, override val grants: GrantMap) : GrantActionResult
}

private fun actionStatus(action: GrantAction): AppGrantStatus = when (action) {
    GrantAction.ALLOW -> AppGrantStatus.ALLOWED
    GrantAction.NOT_NOW -> AppGrantStatus.NOT_NOW
    GrantAction.NEVER_ASK -> AppGrantStatus.NEVER_ASK
    GrantAction.DENY -> AppGrantStatus.DENIED
    GrantAction.RESET -> error("reset has no status")
}

/** Policy may only narrow: reset/not_now could re-enable prompts the user turned off. */
private val POLICY_ACTIONS: Set<GrantAction> = setOf(GrantAction.DENY, GrantAction.NEVER_ASK)

/** Applies a user/policy grant action immutably. On error the input map is returned unchanged. */
fun applyGrantAction(
    grants: GrantMap,
    request: GrantActionRequest,
    now: String,
    config: SelectiveAppsConfig = DEFAULT_SELECTIVE_APPS_CONFIG,
): GrantActionResult {
    val appId = request.appId
    val action = request.action
    val source = request.source
    fun fail(error: GrantActionError): GrantActionResult = GrantActionResult.Err(error, grants)

    if (!isWellFormedPackageName(appId)) return fail(GrantActionError.INVALID_APP_ID)
    if (action != GrantAction.RESET && isUngrantable(appId, config)) return fail(GrantActionError.NEVER_SCAN_SURFACE)
    if (source == AppGrantSource.POLICY) {
        if (action == GrantAction.ALLOW) return fail(GrantActionError.POLICY_CANNOT_ALLOW)
        if (action !in POLICY_ACTIONS) return fail(GrantActionError.POLICY_ACTION_NOT_PERMITTED)
    }

    if (action == GrantAction.RESET) {
        return GrantActionResult.Ok(grants.filterKeys { it != appId }, null) // LinkedHashMap: order kept
    }

    var sensitiveConfirmed = false
    if (action == GrantAction.ALLOW) {
        val tier = classifyAppSensitivity(appId, config).tier
        // Not selectable, whoever asks and whatever is confirmed.
        if (tier == AppSensitivityTier.BLOCKED) return fail(GrantActionError.APP_NOT_SELECTABLE)
        val sensitive = tier == AppSensitivityTier.WARN || lookupGrant(grants, appId)?.status == AppGrantStatus.SENSITIVE
        if (sensitive && !(source == AppGrantSource.EXPLICIT_USER_ACTION && request.confirmSensitive)) {
            return fail(GrantActionError.SENSITIVE_REQUIRES_CONFIRMATION)
        }
        sensitiveConfirmed = sensitive
    }

    val grant = StoredAppGrant(
        platform = Platform.ANDROID,
        appId = appId,
        status = actionStatus(action),
        source = source,
        updatedAt = now,
        sensitiveConfirmed = if (sensitiveConfirmed) true else null,
    )
    if (!grant.isValid() || IsoTime.parseMillis(now) == null) return fail(GrantActionError.INVALID_TIMESTAMP)
    // Like `{ ...grants, [appId]: grant }`: an existing key keeps its position, a new key is appended.
    val next = LinkedHashMap(grants)
    next[appId] = grant
    return GrantActionResult.Ok(next.toMap(), grant)
}

/**
 * Decodes a persisted grant map leniently: rows that do not decode or fail validation are dropped
 * (they would be ignored by [lookupGrant] anyway), so one corrupted row can never widen access or
 * discard the rest of the user's choices. Throws only if the top level is not a JSON object.
 */
fun decodeGrantMapLenient(element: JsonElement): GrantMap {
    val obj = element as? JsonObject ?: throw IllegalArgumentException("grant map must be a JSON object")
    val out = LinkedHashMap<String, StoredAppGrant>()
    for ((key, value) in obj) {
        val row = try {
            ContractJson.json.decodeFromJsonElement(StoredAppGrant.serializer(), value)
        } catch (_: IllegalArgumentException) {
            null // SerializationException is an IllegalArgumentException
        }
        if (row != null && row.isValid()) out[key] = row
    }
    return out.toMap()
}

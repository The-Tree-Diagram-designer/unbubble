package com.cognitivefirewall.android.ui.apps

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.AppGrantStatus
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.core.gating.AppSensitivityCategory
import com.cognitivefirewall.android.core.gating.AppSensitivityTier
import com.cognitivefirewall.android.core.gating.GrantAction
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.core.gating.GrantActionResult
import com.cognitivefirewall.android.core.gating.GrantMap
import com.cognitivefirewall.android.core.gating.RECOMMENDED_PRESET_PACKAGES
import com.cognitivefirewall.android.core.gating.SelectiveAppsConfig
import com.cognitivefirewall.android.core.gating.buildPresetSelection
import com.cognitivefirewall.android.core.gating.classifyAppSensitivity
import com.cognitivefirewall.android.core.gating.resolveGrantStatus
import com.cognitivefirewall.android.data.GrantStore
import com.cognitivefirewall.android.platform.apps.ReadingApps
import com.cognitivefirewall.android.ui.model.InstalledApp
import com.cognitivefirewall.android.ui.model.InstalledAppsPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/*
 * The app picker. Rules, all unit-tested:
 * - Lists installed launcher apps only (InstalledAppsPort: `<queries>` MAIN/LAUNCHER, never QUERY_ALL_PACKAGES).
 * - ONBOARDING pre-checks the recommended preset (buildPresetSelection: installed ∩ preset, NORMAL tier only) plus
 *   apps that are already allowed; SETTINGS pre-checks only what is allowed now. Pre-checking grants NOTHING: no
 *   grant action runs before [AppPickerViewModel.confirm].
 * - BLOCKED-tier apps (banking, payments, brokerage/crypto, passwords, authenticators, system, this app) are shown
 *   disabled with the reason and can never be checked; the gate refuses them anyway (`app_not_selectable`).
 * - WARN-tier apps (messengers, SMS, email, the user's own list) are checked only after the confirm dialog that says
 *   private conversations will be read and redacted best-effort; confirming allows them with EXPLICIT_USER_ACTION +
 *   confirmSensitive (the only grant that unlocks them).
 * - Confirm allows each newly checked app (source ONBOARDING in onboarding for NORMAL apps, else EXPLICIT_USER_ACTION)
 *   and denies each app the user unchecked that was allowed when the picker opened.
 * - Reading and literature apps (platform/apps ReadingApps over the bundled fiction-blocklist): a listed one is
 *   shown disabled with its own reason and can never be checked (the never-scan list in AppGraph and the foreground gates
 *   block it as well); one that only LOOKS like a reading / literature app stays selectable with a "not recommended" hint.
 * Only package ids and OS labels pass through here; never app content.
 */

enum class PickerContext { ONBOARDING, SETTINGS }

/** Display groups, in order. */
enum class PickerSection { RECOMMENDED, OTHER_APPS, PRIVATE_CONVERSATIONS, NOT_AVAILABLE }

/** Why a BLOCKED row is not available. */
enum class BlockedReason {
    /** Banking, payments/wallets, brokerage/crypto, password managers, authenticators. */
    FINANCE_OR_SECURITY,

    /** System surfaces (settings, launcher, keyboard, permission UI), this app, or an unidentifiable id. */
    SYSTEM_OR_THIS_APP,

    /**
     * Listed reading, novel, comic, poetry and literature apps are never selectable (same mechanism as banking
     * and payments): ReadingApps.Status.BLOCKED_READING_APP.
     */
    READING_APP,
}

/** A selectable app that looks like a reading / literature app (ReadingApps hint statuses): "not recommended", never enforced. */
enum class ReadingHint { READING, LITERATURE }

data class PickerRowUi(
    val packageName: String,
    val label: String,
    val section: PickerSection,
    val tier: AppSensitivityTier,
    val category: AppSensitivityCategory?,
    val checked: Boolean,
    /** A listed reading / literature app (ReadingApps BLOCKED_READING_APP); never selectable. */
    val readingApp: Boolean = false,
    /** Not listed but looks like a reading / literature app: selectable, with a "not recommended" hint. */
    val readingHint: ReadingHint? = null,
) {
    val selectable: Boolean get() = tier != AppSensitivityTier.BLOCKED && !readingApp
    val needsConfirm: Boolean get() = tier == AppSensitivityTier.WARN
    val blockedReason: BlockedReason?
        get() = when {
            readingApp -> BlockedReason.READING_APP
            tier != AppSensitivityTier.BLOCKED -> null
            category in FINANCE_OR_SECURITY_CATEGORIES -> BlockedReason.FINANCE_OR_SECURITY
            else -> BlockedReason.SYSTEM_OR_THIS_APP
        }
}

private val FINANCE_OR_SECURITY_CATEGORIES = setOf(
    AppSensitivityCategory.BANKING,
    AppSensitivityCategory.PAYMENTS_WALLET,
    AppSensitivityCategory.BROKERAGE_CRYPTO,
    AppSensitivityCategory.PASSWORD_MANAGER,
    AppSensitivityCategory.AUTHENTICATOR,
)

data class PickerGroupUi(val section: PickerSection, val rows: List<PickerRowUi>)

enum class PickerMessage {
    /** A blocked app was tapped. */
    NOT_SELECTABLE,

    /** Stored app decisions are still loading: nothing was changed. */
    GRANTS_NOT_LOADED,

    /** Some changes were refused by the gate (nothing unsafe was stored). */
    SOME_NOT_APPLIED,
}

data class AppPickerUiState(
    val context: PickerContext?,
    /** Installed apps or stored decisions are not loaded yet. */
    val loading: Boolean,
    val query: String,
    /** Rows matching [query], grouped; empty groups are left out. */
    val groups: List<PickerGroupUi>,
    val checkedCount: Int,
    val totalApps: Int,
    /** A WARN-tier app waiting for the confirm dialog (not checked yet). */
    val pendingWarn: PickerRowUi?,
    val message: PickerMessage?,
    /** The selection differs from what is in effect. */
    val hasChanges: Boolean,
    /** The last [AppPickerViewModel.confirm] stored the selection. */
    val applied: Boolean,
)

class AppPickerViewModel(
    private val installedApps: InstalledAppsPort,
    private val grantStore: GrantStore,
    private val selectiveConfig: () -> SelectiveAppsConfig,
    private val nowMs: () -> Long,
    scope: CoroutineScope,
    /** Runs at every [open] before anything is listed (production: refresh the runtime never-scan surfaces). */
    private val onOpen: () -> Unit = {},
    /** Reading / literature app status by (package id, OS label); production: ReadingApps over the bundled list. */
    private val readingApps: (String, String) -> ReadingApps.Status = { id, label -> ReadingApps.classify(id, label).status },
) : ViewModel(scope) {
    private data class Local(
        val context: PickerContext? = null,
        val query: String = "",
        /** The selection the picker opened with (null until apps and decisions are loaded). */
        val initial: Set<String>? = null,
        val checked: Set<String> = emptySet(),
        /** WARN-tier apps whose confirm dialog the user accepted (or that were already confirmed-allowed). */
        val warnConfirmed: Set<String> = emptySet(),
        val pendingWarn: String? = null,
        val message: PickerMessage? = null,
        val applied: Boolean = false,
    )

    private val local = MutableStateFlow(Local())

    val state: StateFlow<AppPickerUiState> = combine(local, installedApps.apps, grantStore.grants, grantStore.loaded, ::compose)
        .stateIn(viewModelScope, SharingStarted.Eagerly, compose(local.value, installedApps.apps.value, grantStore.grants.value, grantStore.loaded.value))

    init {
        viewModelScope.launch {
            combine(installedApps.apps, grantStore.loaded, local) { apps, loaded, l -> Triple(apps, loaded, l) }.collect { (apps, loaded, l) ->
                if (l.context != null && l.initial == null && apps != null && loaded) seed(l.context, apps)
            }
        }
    }

    /** Opens the picker fresh for [context] (discarding any unconfirmed selection). Grants nothing. */
    fun open(context: PickerContext) {
        try {
            onOpen()
        } catch (_: RuntimeException) {
            // The previous config stays in use (it can only be narrower or equal).
        }
        local.value = Local(context = context)
        installedApps.refresh()
        val apps = installedApps.apps.value
        if (apps != null && grantStore.loaded.value) seed(context, apps)
    }

    /**
     * The reading-app status of an installed app. A failure to read the bundled list answers NONE here (the picker only
     * shows rows): the foreground gates fail closed on their own and then read nothing at all.
     */
    private fun readingStatus(app: InstalledApp): ReadingApps.Status = try {
        readingApps(app.packageName, app.label)
    } catch (_: RuntimeException) {
        ReadingApps.Status.NONE
    }

    private fun readingBlocked(apps: List<InstalledApp>): Set<String> =
        apps.filter { readingStatus(it) == ReadingApps.Status.BLOCKED_READING_APP }.map { it.packageName }.toSet()

    private fun seed(context: PickerContext, apps: List<InstalledApp>) {
        val config = selectiveConfig()
        val grants = grantStore.grants.value
        val blockedReading = readingBlocked(apps)
        val installed = apps.map { it.packageName }.filter { it !in blockedReading }
        val allowedNow = installed.filter { effectivelyAllowed(it, grants, config) }.toSet()
        val preset = if (context == PickerContext.ONBOARDING) buildPresetSelection(installed, config).toSet() else emptySet()
        val initial = allowedNow + preset
        local.update {
            if (it.context != context || it.initial != null) {
                it
            } else {
                it.copy(
                    initial = initial,
                    checked = initial,
                    warnConfirmed = allowedNow.filter { id -> classifyAppSensitivity(id, config).tier == AppSensitivityTier.WARN }.toSet(),
                )
            }
        }
    }

    private fun effectivelyAllowed(appId: String, grants: GrantMap, config: SelectiveAppsConfig): Boolean =
        resolveGrantStatus(appId, grants, nowMs(), config).status == AppGrantStatus.ALLOWED

    private fun section(appId: String, tier: AppSensitivityTier): PickerSection = when (tier) {
        AppSensitivityTier.BLOCKED -> PickerSection.NOT_AVAILABLE
        AppSensitivityTier.WARN -> PickerSection.PRIVATE_CONVERSATIONS
        AppSensitivityTier.NORMAL -> if (appId in PRESET_SET) PickerSection.RECOMMENDED else PickerSection.OTHER_APPS
    }

    private fun compose(l: Local, apps: List<InstalledApp>?, grants: GrantMap, loaded: Boolean): AppPickerUiState {
        val config = selectiveConfig()
        val all = apps.orEmpty().map { app ->
            val c = classifyAppSensitivity(app.packageName, config)
            val reading = readingStatus(app)
            val readingApp = reading == ReadingApps.Status.BLOCKED_READING_APP
            PickerRowUi(
                packageName = app.packageName,
                label = app.label,
                section = if (readingApp) PickerSection.NOT_AVAILABLE else section(app.packageName, c.tier),
                tier = c.tier,
                category = c.category,
                checked = app.packageName in l.checked && c.tier != AppSensitivityTier.BLOCKED && !readingApp,
                readingApp = readingApp,
                readingHint = when (reading) {
                    ReadingApps.Status.LOOKS_LIKE_READING_APP -> ReadingHint.READING
                    ReadingApps.Status.LOOKS_LIKE_LITERATURE_APP -> ReadingHint.LITERATURE
                    else -> null
                },
            )
        }
        val q = l.query.trim().lowercase()
        val matching = if (q.isEmpty()) all else all.filter { it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
        val groups = PickerSection.entries.mapNotNull { s ->
            val rows = matching.filter { it.section == s }
            val ordered = if (s == PickerSection.RECOMMENDED) rows.sortedBy { PRESET_ORDER[it.packageName] ?: Int.MAX_VALUE } else rows
            if (ordered.isEmpty()) null else PickerGroupUi(s, ordered)
        }
        val checked = all.count { it.checked }
        return AppPickerUiState(
            context = l.context,
            loading = l.context != null && (apps == null || !loaded || l.initial == null),
            query = l.query,
            groups = groups,
            checkedCount = checked,
            totalApps = all.size,
            pendingWarn = l.pendingWarn?.let { id -> all.firstOrNull { it.packageName == id } },
            message = l.message,
            hasChanges = l.initial != null && l.checked != l.initial,
            applied = l.applied,
        )
    }

    fun setQuery(query: String) {
        local.update { it.copy(query = query.take(MAX_QUERY)) }
    }

    /**
     * Tap on a row. BLOCKED: refused with the reason. WARN, not yet confirmed: opens the confirm dialog (still
     * unchecked). Otherwise toggles. Nothing is stored until [confirm].
     */
    fun toggle(appId: String) {
        val l = local.value
        if (l.initial == null) return
        val tier = tierOf(appId) ?: return
        when {
            tier == AppSensitivityTier.BLOCKED || isReadingBlocked(appId) -> local.update { it.copy(message = PickerMessage.NOT_SELECTABLE) }
            appId in l.checked -> local.update { it.copy(checked = it.checked - appId, warnConfirmed = it.warnConfirmed - appId, applied = false) }
            tier == AppSensitivityTier.WARN && appId !in l.warnConfirmed -> local.update { it.copy(pendingWarn = appId) }
            else -> local.update { it.copy(checked = it.checked + appId, applied = false) }
        }
    }

    /** "Read this app" in the WARN confirm dialog: checks it (still not stored until [confirm]). */
    fun confirmWarn() {
        val id = local.value.pendingWarn ?: return
        if (tierOf(id) != AppSensitivityTier.WARN) return local.update { it.copy(pendingWarn = null) }
        local.update { it.copy(pendingWarn = null, checked = it.checked + id, warnConfirmed = it.warnConfirmed + id, applied = false) }
    }

    fun dismissWarn() {
        local.update { it.copy(pendingWarn = null) }
    }

    fun dismissMessage() {
        local.update { it.copy(message = null) }
    }

    /** Checks every installed recommended app again (NORMAL tier only). Grants nothing. */
    fun selectRecommended() {
        val apps = installedApps.apps.value ?: return
        if (local.value.initial == null) return
        val blockedReading = readingBlocked(apps)
        val preset = buildPresetSelection(apps.map { it.packageName }.filter { it !in blockedReading }, selectiveConfig())
        local.update { it.copy(checked = it.checked + preset, applied = false) }
    }

    /** Unchecks everything. Grants nothing. */
    fun clearSelection() {
        if (local.value.initial == null) return
        local.update { it.copy(checked = emptySet(), applied = false) }
    }

    /**
     * Stores the selection — the ONLY place the picker grants anything. Returns true when every change was stored.
     * Fails closed (nothing changed) while decisions are not loaded.
     */
    fun confirm(): Boolean {
        val l = local.value
        val context = l.context ?: return false
        val initial = l.initial ?: return false
        if (!grantStore.loaded.value) {
            local.update { it.copy(message = PickerMessage.GRANTS_NOT_LOADED) }
            return false
        }
        val apps = installedApps.apps.value ?: return false
        val config = selectiveConfig()
        val now = IsoTime.formatMillis(nowMs())
        val blockedReading = readingBlocked(apps)
        var failed = 0
        for (app in apps) {
            val id = app.packageName
            val tier = classifyAppSensitivity(id, config).tier
            val wanted = id in l.checked && tier != AppSensitivityTier.BLOCKED && id !in blockedReading
            val allowed = effectivelyAllowed(id, grantStore.grants.value, config)
            val request = when {
                wanted && !allowed && tier == AppSensitivityTier.WARN ->
                    if (id in l.warnConfirmed) GrantActionRequest(id, GrantAction.ALLOW, AppGrantSource.EXPLICIT_USER_ACTION, confirmSensitive = true) else null
                wanted && !allowed -> GrantActionRequest(
                    id,
                    GrantAction.ALLOW,
                    if (context == PickerContext.ONBOARDING) AppGrantSource.ONBOARDING else AppGrantSource.EXPLICIT_USER_ACTION,
                )
                // Only what the user unchecked: an app allowed elsewhere meanwhile (e.g. from a prompt) is kept.
                !wanted && allowed && id in initial -> GrantActionRequest(id, GrantAction.DENY, AppGrantSource.EXPLICIT_USER_ACTION)
                else -> null
            }
            if (wanted && !allowed && tier == AppSensitivityTier.WARN && request == null) failed++
            if (request != null && grantStore.applyAction(request, now) !is GrantActionResult.Ok) failed++
        }
        // Show what is really in effect now (a refused change stays unchecked).
        val grants = grantStore.grants.value
        val allowedAfter = apps.map { it.packageName }.filter { effectivelyAllowed(it, grants, config) }.toSet()
        local.update {
            it.copy(
                initial = allowedAfter,
                checked = allowedAfter,
                warnConfirmed = allowedAfter.filter { id -> classifyAppSensitivity(id, config).tier == AppSensitivityTier.WARN }.toSet(),
                applied = failed == 0,
                message = if (failed == 0) null else PickerMessage.SOME_NOT_APPLIED,
            )
        }
        return failed == 0
    }

    private fun isReadingBlocked(appId: String): Boolean =
        installedApps.apps.value?.firstOrNull { it.packageName == appId }?.let { readingStatus(it) == ReadingApps.Status.BLOCKED_READING_APP } ?: false

    private fun tierOf(appId: String): AppSensitivityTier? {
        if (installedApps.apps.value?.none { it.packageName == appId } != false) return null
        return classifyAppSensitivity(appId, selectiveConfig()).tier
    }

    private companion object {
        const val MAX_QUERY = 64
        val PRESET_SET: Set<String> = RECOMMENDED_PRESET_PACKAGES.toSet()
        val PRESET_ORDER: Map<String, Int> = RECOMMENDED_PRESET_PACKAGES.withIndex().associate { it.value to it.index }
    }
}

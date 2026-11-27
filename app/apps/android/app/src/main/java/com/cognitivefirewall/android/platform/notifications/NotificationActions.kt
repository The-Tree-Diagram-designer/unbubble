package com.cognitivefirewall.android.platform.notifications

import com.cognitivefirewall.android.core.contracts.ActionSource
import com.cognitivefirewall.android.core.contracts.AppGrantSource
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.gating.GrantAction
import com.cognitivefirewall.android.core.gating.GrantActionError
import com.cognitivefirewall.android.core.gating.GrantActionRequest
import com.cognitivefirewall.android.core.gating.GrantActionResult
import com.cognitivefirewall.android.core.gating.StoredAppGrant
import com.cognitivefirewall.android.core.gating.isWellFormedPackageName

/*
 * Pure mapping of notification actions (unit-tested). The receiver is not exported and every
 * PendingIntent is explicit + immutable, so only our own notifications can trigger these.
 */
object NotificationActions {
    const val ACTION_PAUSE = "com.cognitivefirewall.android.action.PAUSE"
    const val ACTION_RESUME = "com.cognitivefirewall.android.action.RESUME"
    const val ACTION_STOP = "com.cognitivefirewall.android.action.STOP"
    const val ACTION_PROMPT_ALLOW = "com.cognitivefirewall.android.action.PROMPT_ALLOW"
    const val ACTION_PROMPT_NOT_NOW = "com.cognitivefirewall.android.action.PROMPT_NOT_NOW"
    const val ACTION_PROMPT_NEVER_ASK = "com.cognitivefirewall.android.action.PROMPT_NEVER_ASK"
    const val EXTRA_APP_ID = "com.cognitivefirewall.android.extra.APP_ID"

    /** A nudge's delete intent (LockScreenNudgeGuard.dismissed): the user swiped it away or cleared all. */
    const val ACTION_NUDGE_DISMISSED = "com.cognitivefirewall.android.action.NUDGE_DISMISSED"
    const val EXTRA_NUDGE_SERIAL = "com.cognitivefirewall.android.extra.NUDGE_SERIAL"

    /** A scam alert's delete intent (LockScreenAlertGuard.dismissed): the user swiped it away or cleared all. */
    const val ACTION_ALERT_DISMISSED = "com.cognitivefirewall.android.action.ALERT_DISMISSED"
    const val EXTRA_ALERT_SERIAL = "com.cognitivefirewall.android.extra.ALERT_SERIAL"

    /** Session controls: always `notification_action` (a direct user tap, owner `user`). */
    fun protectionEventFor(action: String?): ProtectionEvent? = when (action) {
        ACTION_PAUSE -> ProtectionEvent.PauseRequested(ActionSource.NOTIFICATION_ACTION)
        ACTION_RESUME -> ProtectionEvent.ResumeRequested(ActionSource.NOTIFICATION_ACTION)
        ACTION_STOP -> ProtectionEvent.StopRequested(ActionSource.NOTIFICATION_ACTION)
        else -> null
    }

    fun grantActionFor(action: String?): GrantAction? = when (action) {
        ACTION_PROMPT_ALLOW -> GrantAction.ALLOW
        ACTION_PROMPT_NOT_NOW -> GrantAction.NOT_NOW
        ACTION_PROMPT_NEVER_ASK -> GrantAction.NEVER_ASK
        else -> null
    }
}

sealed interface PromptActionOutcome {
    data class Applied(val grant: StoredAppGrant?) : PromptActionOutcome

    /** Allow of a sensitive app: never applied from a notification; the user must confirm in the app. */
    data class NeedsInAppConfirmation(val appId: String) : PromptActionOutcome

    data class Rejected(val error: GrantActionError) : PromptActionOutcome

    /** Unknown action, malformed app id, or grants not loaded yet: nothing changed. */
    data object Ignored : PromptActionOutcome
}

/**
 * Selective Apps prompt buttons → applyGrantAction with source `explicit_user_action` and
 * `confirmSensitive = false`: a notification button can never confirm a sensitive app.
 */
fun handlePromptAction(
    action: String?,
    appId: String?,
    now: String,
    apply: (GrantActionRequest, String) -> GrantActionResult?,
): PromptActionOutcome {
    val grantAction = NotificationActions.grantActionFor(action) ?: return PromptActionOutcome.Ignored
    if (appId == null || !isWellFormedPackageName(appId)) return PromptActionOutcome.Ignored
    val request = GrantActionRequest(appId, grantAction, AppGrantSource.EXPLICIT_USER_ACTION, confirmSensitive = false)
    return when (val result = apply(request, now)) {
        null -> PromptActionOutcome.Ignored
        is GrantActionResult.Ok -> PromptActionOutcome.Applied(result.grant)
        is GrantActionResult.Err ->
            if (result.error == GrantActionError.SENSITIVE_REQUIRES_CONFIRMATION) {
                PromptActionOutcome.NeedsInAppConfirmation(appId)
            } else {
                PromptActionOutcome.Rejected(result.error)
            }
    }
}

/**
 * One-time tokens that let a notification open the in-app "Allow Anyway" sheet for one package. The
 * launcher Activity is exported, so the sheet is shown only for a token we issued (in memory only;
 * lost on process death, in which case the user can still confirm from the Selective Apps settings).
 */
class SensitiveConfirmTokens(private val ttlMs: Long = 10 * 60 * 1000L, private val maxTokens: Int = 16) {
    private class Entry(val appId: String, val expiresAt: Long)

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()

    fun issue(appId: String, nowMs: Long, token: String): String = synchronized(lock) {
        require(isWellFormedPackageName(appId))
        entries.entries.removeAll { it.value.expiresAt <= nowMs }
        while (entries.size >= maxTokens) entries.remove(entries.keys.first())
        entries[token] = Entry(appId, nowMs + ttlMs)
        token
    }

    /** Returns the package for a valid, unexpired token and invalidates it. */
    fun consume(token: String?, nowMs: Long): String? = synchronized(lock) {
        if (token == null) return null
        val e = entries.remove(token) ?: return null
        if (e.expiresAt <= nowMs) null else e.appId
    }
}

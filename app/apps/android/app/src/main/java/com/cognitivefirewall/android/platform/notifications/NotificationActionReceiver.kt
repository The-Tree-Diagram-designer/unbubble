package com.cognitivefirewall.android.platform.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.cognitivefirewall.android.CfApplication
import com.cognitivefirewall.android.core.contracts.IsoTime
import com.cognitivefirewall.android.data.SecureIds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Non-exported receiver for our own notification actions (explicit, immutable PendingIntents only).
 * - Pause / Resume / Stop → PAUSE/RESUME/STOP_REQUESTED{notification_action}.
 * - Selective Apps prompt Allow / Not Now / Never Ask Again → applyGrantAction(explicit_user_action).
 * - A nudge's delete intent → ProtectionNotifications.onNudgeDismissed(serial) (a dismissed nudge is forgotten and
 *   never shown in full again); a scam alert's → onAlertDismissed(serial) (the same).
 *   An Allow that turns out to need sensitive confirmation is NOT applied: the user is sent to the
 *   in-app confirmation sheet (an Activity cannot be started from here: trampoline rules, Android 12+).
 * Never starts an Activity, never requests consent.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val graph = (context.applicationContext as? CfApplication)?.graph ?: return
        val action = intent.action
        if (action == NotificationActions.ACTION_NUDGE_DISMISSED) {
            if (intent.hasExtra(NotificationActions.EXTRA_NUDGE_SERIAL)) {
                graph.notifications.onNudgeDismissed(intent.getLongExtra(NotificationActions.EXTRA_NUDGE_SERIAL, 0L))
            }
            return
        }
        if (action == NotificationActions.ACTION_ALERT_DISMISSED) {
            if (intent.hasExtra(NotificationActions.EXTRA_ALERT_SERIAL)) {
                graph.notifications.onAlertDismissed(intent.getLongExtra(NotificationActions.EXTRA_ALERT_SERIAL, 0L))
            }
            return
        }
        NotificationActions.protectionEventFor(action)?.let { event ->
            graph.controller.dispatch(event)
            return
        }
        if (NotificationActions.grantActionFor(action) == null) return
        val appId = intent.getStringExtra(NotificationActions.EXTRA_APP_ID)
        val pending = goAsync()
        graph.appScope.launch {
            try {
                // A cold-started process must load stored grants first; never overwrite them blindly.
                withTimeoutOrNull(LOAD_TIMEOUT_MS) { graph.grantStore.loaded.first { it } } ?: return@launch
                val now = System.currentTimeMillis()
                when (val outcome = handlePromptAction(action, appId, IsoTime.formatMillis(now), graph.grantStore::applyAction)) {
                    is PromptActionOutcome.NeedsInAppConfirmation -> {
                        val token = graph.confirmTokens.issue(outcome.appId, now, SecureIds.opaqueId())
                        graph.notifications.showSensitiveConfirmationNeeded(token)
                    }
                    else -> Unit
                }
                if (appId != null) graph.notifications.cancelAppPrompt(appId)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 5_000L
    }
}

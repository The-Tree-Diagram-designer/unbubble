package com.cognitivefirewall.android.platform.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.cognitivefirewall.android.MainActivity
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.app.ScreenProbe
import com.cognitivefirewall.android.app.StatusModel
import com.cognitivefirewall.android.app.StatusNotifier
import com.cognitivefirewall.android.core.contracts.CaptureSessionState
import com.cognitivefirewall.android.core.contracts.ProtectionGates
import com.cognitivefirewall.android.core.contracts.SessionAuthorization
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.gating.buildPromptText
import com.cognitivefirewall.android.core.pipeline.NotifierAlert
import com.cognitivefirewall.android.core.pipeline.NudgeEvent
import com.cognitivefirewall.android.data.HISTORY_EXCERPT_TTL_MS
import com.cognitivefirewall.android.data.SecureIds
import com.cognitivefirewall.android.platform.apps.AppLabels
import com.cognitivefirewall.android.platform.locale.AppLanguageContext
import com.cognitivefirewall.android.platform.wake.AndroidScreenProbe
import com.cognitivefirewall.android.platform.wake.HandlerOneShotTimer
import com.cognitivefirewall.android.platform.wake.ScreenTransition
import com.cognitivefirewall.android.ui.uiLocaleOf

/** Channel and notification ids. */
object NotificationIds {
    const val CHANNEL_STATUS = "cf_protection_status"
    const val CHANNEL_START = "cf_start_protection"
    /** Scam alerts are normal (default-importance) notifications; the older high-importance channel is deleted. */
    const val CHANNEL_ALERTS = "cf_scam_alerts"
    const val LEGACY_CHANNEL_ALERTS = "cf_risk_alerts"
    const val CHANNEL_PROMPTS = "cf_app_prompts"

    /**
     * Instant nudges pop up (heads-up, IMPORTANCE_HIGH) without sound or vibration by default; the
     * "Pop-up nudges" setting off routes them to the quiet channel. See [NudgeChannels] for the ids and the upgrade path.
     */
    const val CHANNEL_NUDGES_POP_UP = NudgeChannels.POP_UP

    /** Quiet delivery: the original silent low-importance channel (no sound, vibration, lights or heads-up), kept. */
    const val CHANNEL_NUDGES_QUIET = NudgeChannels.QUIET

    const val STATUS = 1001
    const val START_PROTECTION = 1002
    const val SENSITIVE_CONFIRM = 1003

    /** SHOW_RECONSENT_PROMPT: ONE fixed id, replaced rather than stacked. */
    const val RECONSENT = 1004

    /** The latest instant nudge (one at a time: a new nudge replaces the previous one). */
    const val NUDGE = 1005

    /**
     * "Chosen apps only" prompts: 6000..7023. Older builds used base 3000 (3000..4023), which overlaps the scam alert ids
     * 4000..4023, so a prompt could replace a scam alert and its cancel remove one. [LEGACY_PROMPT_BASE] stays only
     * to clean up an older build's prompts ([isLegacyPromptId]).
     */
    private const val PROMPT_BASE = 6000
    private const val LEGACY_PROMPT_BASE = 3000
    private const val ALERT_BASE = 4000
    private const val SLOT_MASK = 0x3FF

    fun promptId(appId: String): Int = PROMPT_BASE + (appId.hashCode() and SLOT_MASK)

    /** Whether [id] is one of the prompt ids ([promptId]). */
    fun isPromptId(id: Int): Boolean = id in PROMPT_BASE..PROMPT_BASE + SLOT_MASK

    /** An older build's prompt id (3000..4023); only meaningful together with the prompts channel. */
    fun isLegacyPromptId(id: Int): Boolean = id in LEGACY_PROMPT_BASE..LEGACY_PROMPT_BASE + SLOT_MASK

    fun alertId(slot: Int): Int = ALERT_BASE + (slot and SLOT_MASK)

    /** Whether [id] is one of the scam alert ids ([alertId]). */
    fun isAlertId(id: Int): Boolean = id in ALERT_BASE..ALERT_BASE + SLOT_MASK

    /**
     * The alert id for [slot], or the next slot's whose id is not [inUse] (the slot counter starts again in every process,
     * so without this the first alert after a restart would take id 4001 and silently replace an earlier process's alert
     * still in the shade). [alertId] of [slot] itself when all 1,024 ids are in use (Android keeps at most 50 per app).
     */
    fun freeAlertId(slot: Int, inUse: Set<Int>): Int {
        for (k in 0..SLOT_MASK) {
            val id = alertId(slot + k)
            if (id !in inUse) return id
        }
        return alertId(slot)
    }
}

/**
 * What keeps the app's process active ([ProtectionNotifications.onKeepAliveGained] /
 * [ProtectionNotifications.onKeepAliveLost]): without either the process may become cached and miss SCREEN_OFF.
 */
enum class KeepAlive {
    /** The accessibility service's binding (reading companion). */
    ACCESSIBILITY,

    /** Screen recording mode's foreground service. */
    CAPTURE,
}

/** POST_NOTIFICATIONS (API 33+) runtime permission state. */
object NotificationPermission {
    fun isGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Whether a notification on [channelId] would actually be visible. */
    fun canPost(context: Context, channelId: String): Boolean {
        if (!isGranted(context)) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        val channel = nm.getNotificationChannel(channelId) ?: return false
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }
}

/**
 * All notification UI. Texts are fixed templates; the ONE exception is a reading nudge or scam alert, which also
 * names its item: the app and the device-built excerpt of the REDACTED text that was analyzed (core/text itemExcerptOf).
 * Where that excerpt can appear:
 * - the notification in the shade while the phone is unlocked;
 * - the LOCK SCREEN: never, whatever the system "show sensitive content" setting. A NUDGE: while the screen is off or
 *   the keyguard is up it is re-rendered as "1 条阅读提醒" / "1 reading nudge" only, and shown in full again after unlock
 *   ([LockScreenNudgeGuard]; a full or unmarked nudge this process did not post is removed at process start while locked
 *   and at screen-off, [onProcessStart]). A SCAM ALERT: the same, as "戳泡泡" / "Unbubble" (the app name stays its
 *   lock-screen title) with the text "诈骗风险提醒" / "Scam risk alert" ([LockScreenAlertGuard]; one id per alert; a full
 *   alert this process did not post is adopted or re-rendered minimal, a minimal one is kept; without a keep-alive every
 *   alert stays minimal). Both full forms are VISIBILITY_SECRET, the fail-safe for a secure lock screen;
 * - never on a paired watch (setLocalOnly) and never in system-generated contextual actions; apps the user granted
 *   notification access, and the OS notification history (when the user turned it on), can still read it;
 * - a nudge times out after 10 minutes and a scam alert after 24 hours (the excerpt's own lifetime); "Delete all local
 *   data" and "Delete local history" cancel both ([cancelReadingNotifications]).
 * Nothing here logs it. Session controls are immutable broadcast PendingIntents to the non-exported receiver; the CTA and
 * confirmation notifications open MainActivity directly (no trampoline), and the
 * Activity never launches consent by itself — the user taps Start there.
 */
class ProtectionNotifications(
    base: Context,
    private val appLabels: AppLabels = AppLabels(base),
    private val screen: ScreenProbe = AndroidScreenProbe(base),
) : StatusNotifier {
    /**
     * Every text in the APP's language ([AppLanguageContext]): a process that Android started for the
     * accessibility service, a receiver, an alarm or the tile has the phone's language until an Activity runs. Each
     * notification or channel set is built from ONE [AppLanguageContext.snapshot] (the stored per-app language read
     * again first, so a refresh on another thread cannot change the language in the middle of a build).
     * System services, Intents and PendingIntents use [context] itself.
     */
    private val context = AppLanguageContext(base)

    private val nm: NotificationManager? = context.getSystemService(NotificationManager::class.java)

    private val mainHandler = Handler(Looper.getMainLooper())

    /** The nudge's lock-screen form; see [LockScreenNudgeGuard]. */
    private val nudgeGuard = LockScreenNudgeGuard(
        object : NudgeNotificationPort<PostedNudge> {
            override fun lockedNow(): Boolean = screenOffOrLocked()

            override fun post(payload: PostedNudge, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean =
                postNudge(payload, form, deadlineMonoMs, update, serial)

            override fun shown(): ShownNudge = shownNudge()

            override fun cancel() {
                try {
                    nm?.cancel(NotificationIds.NUDGE)
                } catch (_: RuntimeException) {
                }
            }

            // The excerpt store expires by wall clock (24 h): a wall-clock jump while locked may have purged the item's
            // excerpt although the nudge's own (monotonic) deadline has not passed. Then it is not shown in full again.
            // The wall clock must AGREE with the nudge's monotonic age (within a minute for NTP corrections); merely
            // bounding the wall age by the lifetime would let a set-back of up to that much pass unnoticed.
            override fun stillValid(payload: PostedNudge): Boolean =
                wallClockAgrees(System.currentTimeMillis(), payload.postedWallMs, SystemClock.elapsedRealtime(), payload.postedMonoMs, WALL_CLOCK_SLACK_MS)
        },
        monoNowMs = SystemClock::elapsedRealtime,
        // Serials of an earlier process (its nudges' delete intents) never match one of this process.
        firstSerial = SystemClock.elapsedRealtime(),
    )

    /**
     * What keeps this process active: the accessibility service's binding and screen recording mode's
     * foreground service. Without either the process may become cached and miss SCREEN_OFF, so the scam alerts stay in
     * their minimal form ([LockScreenAlertGuard]). Main thread writes; any thread reads.
     */
    @Volatile
    private var keepAliveAccessibility = false

    @Volatile
    private var keepAliveCapture = false

    private fun keepAliveNow(): Boolean = keepAliveAccessibility || keepAliveCapture

    /**
     * A per-process secret in the scam alerts' content intents: MainActivity is exported, so a tap report
     * ([onAlertOpened]) counts only with it. Memory only.
     */
    private val alertOpenNonce: String = SecureIds.opaqueId()

    /** The scam alerts' lock-screen form; see [LockScreenAlertGuard]. */
    private val alertGuard = LockScreenAlertGuard(
        object : AlertNotificationPort<AlertPayload> {
            override fun lockedNow(): Boolean = screenOffOrLocked()

            override fun keepAlive(): Boolean = keepAliveNow()

            override fun post(id: Int, payload: AlertPayload, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean =
                postAlert(id, payload, form, deadlineMonoMs, update, serial)

            override fun postLocked(id: Int, deadlineMonoMs: Long): Boolean = postAlertLocked(id, deadlineMonoMs)

            override fun shown(): List<ShownAlert<AlertPayload>>? = shownAlerts()

            override fun cancel(id: Int) {
                try {
                    nm?.cancel(id)
                } catch (_: RuntimeException) {
                }
            }

            // As for the nudge: the excerpt store expires by wall clock (24 h), so the wall clock must still agree with the
            // alert's monotonic age (within a minute) for the full form to come back.
            override fun stillValid(payload: AlertPayload): Boolean =
                wallClockAgrees(System.currentTimeMillis(), payload.postedWallMs, SystemClock.elapsedRealtime(), payload.postedMonoMs, WALL_CLOCK_SLACK_MS)
        },
        monoNowMs = SystemClock::elapsedRealtime,
        lifetimeMs = HISTORY_EXCERPT_TTL_MS,
        // Serials of an earlier process (its alerts' delete intents) never match one of this process.
        firstSerial = SystemClock.elapsedRealtime(),
    )

    /**
     * Screen broadcasts → both guards (the nudge and the scam alerts): hide at once, restore after the settle
     * delay and the unlock re-checks.
     */
    private val screenTransitions = NudgeScreenTransitions(
        LockScreenFormsGroup(listOf(nudgeGuard, alertGuard)),
        lockedNow = ::screenOffOrLocked,
        timer = HandlerOneShotTimer(mainHandler),
    )

    private val expireNudge = Runnable { nudgeGuard.expire() }
    private val expireNudgeAlarm = AlarmManager.OnAlarmListener { nudgeGuard.expire() }
    private val expireAlerts = Runnable { expireAlertsNow() }
    private val expireAlertsAlarm = AlarmManager.OnAlarmListener { expireAlertsNow() }

    /**
     * The language of [texts] (a snapshot of the app's language, [context]). The self-question, the scam reasons and the
     * "Chosen apps only" prompt's title and buttons are rendered in it ([nudgeQuestionIn], [alertReasonsIn],
     * buildPromptText), and the reading copy comes from the same snapshot ([ResourceNotificationCopy] over it), so one
     * notification never mixes two languages after a language change while the process lives (the coordinator's locale
     * is fixed at process start).
     */
    private fun copyLocale(texts: Context): UiLocale = uiLocaleOf(texts.resources.configuration.locales[0])

    /**
     * Upgrade input: the importance of the existing quiet (original) nudge channel, null when it does not exist (fresh
     * install) or cannot be read. Read BEFORE [createChannels] at process start ([NudgeChannels.quietBlocked]).
     */
    fun quietNudgeImportance(): Int? = try {
        nm?.getNotificationChannel(NudgeChannels.QUIET)?.importance
    } catch (_: RuntimeException) {
        null
    }

    /** Creates (or renames) every channel. */
    fun createChannels() {
        val manager = nm ?: return
        val texts = context.snapshot()
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(NotificationIds.CHANNEL_STATUS, texts.getString(R.string.channel_status_name), NotificationManager.IMPORTANCE_LOW)
                    .apply { description = texts.getString(R.string.channel_status_desc) },
                NotificationChannel(NotificationIds.CHANNEL_START, texts.getString(R.string.channel_start_name), NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = texts.getString(R.string.channel_start_desc) },
                NotificationChannel(NotificationIds.CHANNEL_ALERTS, texts.getString(R.string.channel_alerts_name), NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = texts.getString(R.string.channel_alerts_desc) },
                // Heads-up needs IMPORTANCE_HIGH; sound and vibration are switched off on the channel itself (on API 26+
                // the channel, not the notification, decides them). Only name and description of an existing channel
                // can change later; the user's own system settings for it always win. The lock-screen form is the
                // notification's own (LockScreenNudgeGuard): a channel's lock-screen visibility is not app-settable
                // (Android keeps VISIBILITY_NO_OVERRIDE when it is set).
                NotificationChannel(NotificationIds.CHANNEL_NUDGES_POP_UP, texts.getString(R.string.channel_nudges_name), NotificationManager.IMPORTANCE_HIGH)
                    .apply {
                        description = texts.getString(R.string.channel_nudges_desc)
                        setSound(null, null)
                        enableVibration(false)
                        enableLights(false)
                        setShowBadge(false)
                    },
                // CH2, the quiet nudge channel, is not created: level-4 nudges in "level 5 only" get no notification. A channel
                // an older build created stays until the app is reinstalled (deleting it would leave a "deleted categories"
                // count); nothing new is posted to a missing one.
                NotificationChannel(NotificationIds.CHANNEL_PROMPTS, texts.getString(R.string.channel_prompts_name), NotificationManager.IMPORTANCE_LOW)
                    .apply { description = texts.getString(R.string.channel_prompts_desc) },
            ),
        )
        try {
            manager.deleteNotificationChannel(NotificationIds.LEGACY_CHANNEL_ALERTS)
        } catch (_: RuntimeException) {
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Ongoing status (also the mediaProjection FGS notification: same id)
    // ---------------------------------------------------------------------------------------------

    fun buildStatus(model: StatusModel?): Notification {
        val texts = context.snapshot()
        val recording = model?.recording == true
        val line = when (model?.state) {
            CaptureSessionState.AWAITING_OS_CONSENT -> texts.getString(R.string.status_waiting_consent)
            CaptureSessionState.INTERRUPTED -> texts.getString(R.string.status_interrupted)
            else -> texts.getString(
                R.string.status_line,
                texts.getString(if (recording) R.string.status_recording_on else R.string.status_recording_off),
                // "Analysis: on" only if the gates allow it AND this build has an automatic engine.
                texts.getString(
                    when (model?.analysisLine) {
                        StatusModel.AnalysisLine.ON -> R.string.status_analysis_on
                        StatusModel.AnalysisLine.NOT_IN_THIS_BUILD -> R.string.status_analysis_unavailable
                        StatusModel.AnalysisLine.PAUSED, null -> R.string.status_analysis_off
                    },
                ),
            )
        }
        val scope = if (model?.authorization == SessionAuthorization.ANDROID_ACCESSIBILITY) {
            texts.getString(R.string.status_scope_reading)
        } else {
            texts.getString(R.string.status_scope_global)
        }
        val builder = NotificationCompat.Builder(texts, NotificationIds.CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_protection)
            // The title is Home's status line ("Unbubble: On (screen recording mode)" / "戳泡泡：开启（屏幕录制模式）" …).
            .setContentTitle(texts.getString(R.string.strip_status, texts.getString(StatusNotificationPolicy.titleStateRes(model))))
            .setContentText(line)
            .setSubText(scope)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(REQUEST_OPEN_APP, null, null))
        if (model?.canPause == true) builder.addAction(0, texts.getString(R.string.action_pause), broadcast(NotificationActions.ACTION_PAUSE, null, REQUEST_PAUSE))
        if (model?.canResume == true) builder.addAction(0, texts.getString(R.string.action_resume), broadcast(NotificationActions.ACTION_RESUME, null, REQUEST_RESUME))
        if (model != null) builder.addAction(0, texts.getString(R.string.action_stop), broadcast(NotificationActions.ACTION_STOP, null, REQUEST_STOP))
        return builder.build()
    }

    /**
     * An accessibility (reading companion) session has NO ongoing notification and no status-bar element;
     * status, Pause and Stop live in the app. Only screen recording mode keeps the OS-mandated FGS notification.
     */
    override fun renderStatus(model: StatusModel?) {
        val manager = nm ?: return
        if (model == null || !StatusNotificationPolicy.postsOngoing(model)) {
            manager.cancel(NotificationIds.STATUS)
            return
        }
        // Without POST_NOTIFICATIONS the in-app Stop remains the control (the OS chip on Android 15+ too).
        if (NotificationPermission.isGranted(context)) manager.notify(NotificationIds.STATUS, buildStatus(model))
    }

    // ---------------------------------------------------------------------------------------------
    // "Start Protection" CTA (SHOW_START_PROTECTION_ACTION) — opens the app only
    // ---------------------------------------------------------------------------------------------

    override fun showStartProtectionAction() = postStartCta(R.string.start_title, R.string.start_text)

    /** Same channel, id and target as the Start CTA (so a live session cancels it); resume wording. */
    override fun showResumeProtectionAction() = postStartCta(R.string.resume_title, R.string.resume_text)

    private fun postStartCta(title: Int, text: Int) {
        val manager = nm ?: return
        if (!NotificationPermission.canPost(context, NotificationIds.CHANNEL_START)) return
        val texts = context.snapshot()
        val n = NotificationCompat.Builder(texts, NotificationIds.CHANNEL_START)
            .setSmallIcon(R.drawable.ic_stat_protection)
            .setContentTitle(texts.getString(title))
            .setContentText(texts.getString(text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(texts.getString(text)))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openApp(REQUEST_START_CTA, MainActivity.OPEN_START_PROTECTION, null))
            .build()
        manager.notify(NotificationIds.START_PROTECTION, n)
    }

    /** SHOW_RECONSENT_PROMPT: one fixed-id notification; its tap opens the app, which shows the new disclosure. */
    override fun showReconsentPrompt() {
        val manager = nm ?: return
        if (!NotificationPermission.canPost(context, NotificationIds.CHANNEL_START)) return
        val texts = context.snapshot()
        val text = texts.getString(R.string.reconsent_text)
        val n = NotificationCompat.Builder(texts, NotificationIds.CHANNEL_START)
            .setSmallIcon(R.drawable.ic_stat_protection)
            .setContentTitle(texts.getString(R.string.reconsent_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openApp(REQUEST_RECONSENT, MainActivity.OPEN_REVIEW_DISCLOSURE, null))
            .build()
        manager.notify(NotificationIds.RECONSENT, n)
    }

    override fun cancelReconsentPrompt() {
        nm?.cancel(NotificationIds.RECONSENT)
    }

    override fun cancelStartProtectionAction() {
        nm?.cancel(NotificationIds.START_PROTECTION)
    }

    // ---------------------------------------------------------------------------------------------
    // Selective Apps prompt (metadata only: nothing was read)
    // ---------------------------------------------------------------------------------------------

    /**
     * Returns true only if the prompt was actually posted (then the caller records it). For a package
     * that is sensitive right now, Allow opens the in-app confirmation sheet instead of a broadcast.
     * [appLabel] is the sanitized OS label of the app (core/gating sanitizeAppLabel). The title and the Allow /
     * Not Now / Never Ask Again buttons are built HERE, from the same snapshot as the body, in the app's language at post
     * time (the selective config's locale is captured only at service connect and when the app picker opens, so a
     * language changed while the service stays connected would give the prompt two languages).
     */
    fun showAppPrompt(appId: String, appLabel: String, sensitiveNow: Boolean, confirmToken: () -> String): Boolean {
        val manager = nm ?: return false
        if (!NotificationPermission.canPost(context, NotificationIds.CHANNEL_PROMPTS)) return false
        val texts = context.snapshot()
        val text = buildPromptText(copyLocale(texts), appLabel)
        val id = NotificationIds.promptId(appId)
        val allow = if (sensitiveNow) {
            openApp(id, null, confirmToken())
        } else {
            broadcast(NotificationActions.ACTION_PROMPT_ALLOW, appId, id * 4 + 1)
        }
        // The title names the app the user just opened (app-usage metadata): on a secure lock screen
        // only a generic public version is shown.
        val publicVersion = NotificationCompat.Builder(texts, NotificationIds.CHANNEL_PROMPTS)
            .setSmallIcon(R.drawable.ic_stat_protection)
            .setContentTitle(texts.getString(R.string.prompt_public_title))
            .setContentText(texts.getString(R.string.prompt_public_text))
            .build()
        val n = NotificationCompat.Builder(texts, NotificationIds.CHANNEL_PROMPTS)
            .setSmallIcon(R.drawable.ic_stat_protection)
            .setContentTitle(text.title)
            .setContentText(texts.getString(R.string.prompt_body))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, text.allow, allow)
            .addAction(0, text.notNow, broadcast(NotificationActions.ACTION_PROMPT_NOT_NOW, appId, id * 4 + 2))
            .addAction(0, text.neverAsk, broadcast(NotificationActions.ACTION_PROMPT_NEVER_ASK, appId, id * 4 + 3))
            .build()
        manager.notify(id, n)
        return true
    }

    fun cancelAppPrompt(appId: String) {
        nm?.cancel(NotificationIds.promptId(appId))
    }

    /** Allow was tapped for an app that is sensitive: the user must confirm inside the app. */
    fun showSensitiveConfirmationNeeded(token: String) {
        val manager = nm ?: return
        if (!NotificationPermission.canPost(context, NotificationIds.CHANNEL_PROMPTS)) return
        val texts = context.snapshot()
        val n = NotificationCompat.Builder(texts, NotificationIds.CHANNEL_PROMPTS)
            .setSmallIcon(R.drawable.ic_stat_protection)
            .setContentTitle(texts.getString(R.string.confirm_needed_title))
            .setContentText(texts.getString(R.string.confirm_needed_text))
            .setAutoCancel(true)
            .setContentIntent(openApp(REQUEST_CONFIRM, null, token))
            .build()
        manager.notify(NotificationIds.SENSITIVE_CONFIRM, n)
    }

    // ---------------------------------------------------------------------------------------------
    // Scam alerts and instant nudges: only ever called by the ScanCoordinator after decideAlert /
    // decideNudge said so with state read immediately before. Template copy plus the item's
    // app name and redacted excerpt, shown in the private notification only.
    // ---------------------------------------------------------------------------------------------

    /**
     * Posts a scam alert as a NORMAL notification (reading layout: which item, "疑似诈骗" + its OWN scam score, the template
     * reasons; standard title / text fallback) at once, on its own channel (default importance: the channel's sound and
     * vibration). Re-checks the CURRENT gates at display time as defense in depth, and once more inside the guard's lock.
     * It times out after 24 hours, like its excerpt. Returns false when nothing was posted.
     *
     * [LockScreenAlertGuard] posts it in full only while the phone is unlocked; with the screen off or the keyguard
     * up it shows only "戳泡泡" / "Unbubble" and "诈骗风险提醒" / "Scam risk alert" until unlock ([postAlert]).
     * Its id is the slot's, or the next one the shade does not list ([NotificationIds.freeAlertId]: never an id an
     * earlier process's alert still shows).
     */
    fun showRiskAlert(alert: NotifierAlert, slot: Int, currentGates: () -> ProtectionGates): Boolean {
        if (nm == null) return false
        if (!currentGates().canAutoAlert) return false
        if (!NotificationPermission.canPost(context, NotificationIds.CHANNEL_ALERTS)) return false
        val payload = PostedAlert(alert, System.currentTimeMillis(), SystemClock.elapsedRealtime())
        val id = NotificationIds.freeAlertId(slot, alertIdsInUse())
        if (!alertGuard.show(id, payload) { currentGates().canAutoAlert }) return false
        scheduleAlertExpiry()
        return true
    }

    /**
     * The reading flow's scam warning (scam_warning, a POST-level verdict, no sentence) on the same scam alert channel
     * and lock-screen guard as [showRiskAlert]. Template copy only (title, "seen in {app}", what to do); no score is shown
     * or carried. [sample]: from the debug FAKE model, labelled as such.
     */
    fun showScamWarning(appId: String?, slot: Int, sample: Boolean, currentGates: () -> ProtectionGates): Boolean {
        val texts = context.snapshot()
        val title = (if (sample) texts.getString(R.string.scam_warning_sample_prefix) else "") + texts.getString(R.string.scam_warning_title)
        val label = appLabels.label(appId)
        val body = listOfNotNull(label?.let { texts.getString(R.string.scam_warning_seen_in, it) }, texts.getString(R.string.scam_warning_body))
            .joinToString("\n")
        return showRiskAlert(NotifierAlert(title, body, contentId = "reading-scam-$slot", risk = SCAM_WARNING_CARRIER, appId = appId), slot, currentGates)
    }

    /** The scam alert ids the shade lists now (any form); empty when it cannot be read. */
    private fun alertIdsInUse(): Set<Int> = try {
        nm?.activeNotifications
            ?.filter { it.tag == null && NotificationIds.isAlertId(it.id) && it.notification.channelId == NotificationIds.CHANNEL_ALERTS }
            ?.map { it.id }
            ?.toSet()
            .orEmpty()
    } catch (_: RuntimeException) {
        emptySet()
    }

    /**
     * Posts the instant light nudge on [channelId] ([NudgeChannels.channelFor] of the "Pop-up nudges" setting): reading
     * content ([nudgeNotificationContent]: which item, up to 3 problem categories, "存疑" + the evidence-gap score, the ONE
     * self-question of policy formatInstantNudge) in the custom layout ([applyReadingLayout]). It replaces the previous
     * nudge and times out by itself. Returns false when nothing was posted.
     *
     * [LockScreenNudgeGuard] posts it in full only while the phone is unlocked; with the
     * screen off or the keyguard up it shows only "1 条阅读提醒" / "1 reading nudge" until unlock ([postNudge]).
     */
    fun showNudge(nudge: NudgeEvent, channelId: String, currentGates: () -> ProtectionGates): Boolean {
        if (nm == null) return false
        if (!currentGates().canAutoAlert) return false
        if (channelId != NudgeChannels.POP_UP && channelId != NudgeChannels.QUIET) return false
        if (!NotificationPermission.canPost(context, channelId)) return false
        val texts = context.snapshot()
        // Which item, up to 3 problems, "存疑" + the evidence-gap score, the self-question. No score: nothing posted.
        nudgeContent(texts, nudge) ?: return false
        // The gates once more INSIDE the guard's lock: the binder calls above take time, and the accessibility
        // service may have been switched off meanwhile (gates closed, then onKeepAliveLost cleared the guard). Posted after
        // that clear, the full nudge would stay held in a process that may be cached and miss the next SCREEN_OFF.
        if (!nudgeGuard.show(PostedNudge(nudge, channelId, System.currentTimeMillis(), SystemClock.elapsedRealtime())) { currentGates().canAutoAlert }) return false
        scheduleNudgeExpiry()
        return true
    }

    /**
     * The payload leaves memory once the nudge's lifetime is over, even when no lock or unlock happens: a Handler timer
     * (uptime: it pauses while the phone sleeps) and a non-wakeup ELAPSED_REALTIME alarm (it counts sleep time; inexact:
     * Android 12+ gives it a window of at least 10 minutes after the deadline, and a sleeping phone gets it at its next
     * wake-up), whichever comes first; every screen event checks the deadline too. Called on the pipeline thread (Handler
     * and AlarmManager calls are thread-safe).
     */
    private fun scheduleNudgeExpiry() {
        val delay = NUDGE_TIMEOUT_MS + LockScreenNudgeGuard.MIN_REMAINING_MS
        mainHandler.removeCallbacks(expireNudge)
        mainHandler.postDelayed(expireNudge, delay)
        try {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            alarms.cancel(expireNudgeAlarm)
            alarms.setWindow(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + delay, EXPIRY_WINDOW_MS, EXPIRY_ALARM_TAG, expireNudgeAlarm, mainHandler)
        } catch (_: RuntimeException) {
            // The Handler timer and the screen events still drop it.
        }
    }

    /**
     * Cancels both expiry timers (hygiene: they hold only the guard, never the payload, and expire() on an empty
     * guard does nothing). Called BEFORE the guard forgets, so a nudge posted in between schedules its own timers again.
     */
    private fun cancelNudgeExpiry() {
        mainHandler.removeCallbacks(expireNudge)
        try {
            context.getSystemService(AlarmManager::class.java)?.cancel(expireNudgeAlarm)
        } catch (_: RuntimeException) {
        }
    }

    /**
     * The scam alerts' payloads leave memory at their deadline (24 hours), like the nudge's ([scheduleNudgeExpiry]): a
     * Handler timer and a non-wakeup inexact ELAPSED_REALTIME alarm for the EARLIEST deadline held, re-armed after each
     * expiry; every screen event checks the deadlines too. Re-armed only when the earliest deadline changed (a screen event
     * with nothing new arms nothing). Any thread (lock order: this, then the guard; the guard never calls back into it).
     */
    @Synchronized
    private fun scheduleAlertExpiry() {
        val next = alertGuard.nextDeadlineMs()
        if (next == alertExpiryArmedFor) return
        cancelAlertExpiry()
        if (next == null) return
        alertExpiryArmedFor = next
        val delay = (next - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + LockScreenAlertGuard.MIN_REMAINING_MS
        mainHandler.postDelayed(expireAlerts, delay)
        try {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            alarms.setWindow(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + delay, EXPIRY_WINDOW_MS, ALERT_EXPIRY_ALARM_TAG, expireAlertsAlarm, mainHandler)
        } catch (_: RuntimeException) {
            // The Handler timer and the screen events still drop them.
        }
    }

    /** The deadline the alert expiry timers are armed for; null when none is armed. */
    private var alertExpiryArmedFor: Long? = null

    @Synchronized
    private fun expireAlertsNow() {
        alertGuard.expire()
        cancelAlertExpiry()
        scheduleAlertExpiry()
    }

    /** Cancels both alert expiry timers (they hold only the guard, never a payload); nothing to do when none is armed. */
    @Synchronized
    private fun cancelAlertExpiry() {
        if (alertExpiryArmedFor == null) return
        alertExpiryArmedFor = null
        mainHandler.removeCallbacks(expireAlerts)
        try {
            context.getSystemService(AlarmManager::class.java)?.cancel(expireAlertsAlarm)
        } catch (_: RuntimeException) {
        }
    }

    /**
     * The process's keep-alive is gone: the accessibility service was unbound
     * (switched off) or screen recording mode ended (its foreground service destroyed). The process may now become CACHED,
     * and Android 14+ delivers SCREEN_OFF / SCREEN_ON to a cached app only once it becomes active again, so a later lock
     * would be missed and a full nudge could stay readable on a swipe-only keyguard (per the platform documentation; a
     * secure one hides it: VISIBILITY_SECRET). So the current nudge is forgotten
     * and removed now. Visible effect: the nudge disappears when the service is switched off or screen recording mode
     * ends. The gates are closed before this runs, so a nudge whose post races it is refused inside the guard's lock
     * ([showNudge]). The scam alerts are not removed (they are safety warnings) but re-rendered in their minimal
     * form ([LockScreenAlertGuard.sync] without a keep-alive; paced, the follow-up passes run on the main Handler) and
     * kept: they show only "戳泡泡 · 诈骗风险提醒" until a keep-alive is back ([onKeepAliveGained]) and the phone is
     * unlocked (in screen recording mode Android 15 QPR1+ ends the projection at every lock, so forgetting them here
     * would mean that no alert ever comes back in full); an alert whose post races this is refused the same way
     * ([showRiskAlert]). Main thread (service callbacks).
     */
    fun onKeepAliveLost(source: KeepAlive) {
        when (source) {
            KeepAlive.ACCESSIBILITY -> keepAliveAccessibility = false
            KeepAlive.CAPTURE -> keepAliveCapture = false
        }
        if (keepAliveNow()) return
        cancelNudgeExpiry()
        nudgeGuard.clearAndCancel()
        alertGuard.sync()
        screenTransitions.followUpIfPending()
        scheduleAlertExpiry()
    }

    /**
     * A keep-alive started (the accessibility service connected, screen recording mode's foreground service started; main
     * thread): the scam alerts held in their minimal form come back in full if the phone is unlocked.
     */
    fun onKeepAliveGained(source: KeepAlive) {
        when (source) {
            KeepAlive.ACCESSIBILITY -> keepAliveAccessibility = true
            KeepAlive.CAPTURE -> keepAliveCapture = true
        }
        alertGuard.sync()
        screenTransitions.followUpIfPending()
        scheduleAlertExpiry()
    }

    /**
     * SCREEN_OFF / SCREEN_ON / USER_PRESENT from the process-lifetime ScreenStateReceiver (main thread), handed to
     * [NudgeScreenTransitions]: screen off re-renders the nudge in its locked form at once (and cancels a pending
     * restore); after an unlock the full form comes back after [NudgeScreenTransitions.UNLOCK_SETTLE_MS], so that a tap on
     * the lock-screen notification, which asks for the unlock and then removes it, is not undone; a keyguard still
     * reported up after USER_PRESENT is re-checked for up to 30 seconds. The scam alerts follow the same
     * transitions; an alert adopted at a screen-off gets its expiry timers.
     */
    fun onScreenTransition(transition: ScreenTransition) {
        screenTransitions.onTransition(transition)
        scheduleAlertExpiry()
    }

    /**
     * Process start (CfApplication, after the screen receiver is registered): while the screen is off or locked, a full or
     * unmarked nudge left in the shade by an earlier process or an older build (this process holds nothing to re-render)
     * is removed ([LockScreenNudgeGuard.hide]), and a full or unmarked scam alert is adopted (shown in full again after
     * unlock, once a keep-alive runs) or re-rendered minimal ([LockScreenAlertGuard.hide]). At every start, a
     * "Chosen apps only" prompt an older build posted under the old ids (3000..4023, which overlapped the alert ids) is
     * removed: its buttons would cancel the new id only ([cancelLegacyPrompts]).
     */
    fun onProcessStart() {
        cancelLegacyPrompts()
        if (screenOffOrLocked()) {
            nudgeGuard.hide()
            alertGuard.hide()
            screenTransitions.followUpIfPending()
            scheduleAlertExpiry()
        }
    }

    /** Removes prompts an older build posted under [NotificationIds.isLegacyPromptId] (prompts channel only). */
    private fun cancelLegacyPrompts() {
        val manager = nm ?: return
        try {
            for (sbn in manager.activeNotifications) {
                if (sbn.tag == null && NotificationIds.isLegacyPromptId(sbn.id) && sbn.notification.channelId == NotificationIds.CHANNEL_PROMPTS) {
                    manager.cancel(sbn.id)
                }
            }
        } catch (_: RuntimeException) {
        }
    }

    /** The nudge with [serial] was dismissed by the user (its delete intent, [NotificationActionReceiver]). */
    fun onNudgeDismissed(serial: Long) = nudgeGuard.dismissed(serial)

    /** The scam alert with [serial] was dismissed by the user (its delete intent, [NotificationActionReceiver]). */
    fun onAlertDismissed(serial: Long) = alertGuard.dismissed(serial)

    /**
     * The FULL scam alert with [serial] was tapped (its content intent opened MainActivity): forgotten, so a
     * locked re-render that raced the tap is removed and never restored. Counts only with this process's [nonce]
     * (MainActivity is exported); anything else changes nothing.
     */
    fun onAlertOpened(serial: Long, nonce: String?) {
        if (nonce == null || nonce != alertOpenNonce) return
        alertGuard.opened(serial)
    }

    /** The notification content of [nudge] in the language of [texts]; null when there is nothing to show. */
    private fun nudgeContent(texts: Context, nudge: NudgeEvent): ReadingNotificationContent? {
        val locale = copyLocale(texts)
        val question = nudgeQuestionIn(nudge.risk, locale, nudge.selfQuestion)
        return nudgeNotificationContent(ResourceNotificationCopy(texts), locale, nudge.risk.evidenceGapScore, nudge.signals, question, appLabels.label(nudge.appId), nudge.excerpt)
    }

    /** Screen off or keyguard showing (secure, swipe, Smart Lock alike); unknown → locked. */
    private fun screenOffOrLocked(): Boolean = try {
        val s = screen.current()
        !s.interactive || s.locked
    } catch (_: RuntimeException) {
        true
    }

    /** The form of the nudge in the shade now, from the marker [postNudge] puts into its extras. */
    private fun shownNudge(): ShownNudge {
        val manager = nm ?: return ShownNudge.UNKNOWN
        return try {
            val sbn = manager.activeNotifications.firstOrNull { it.id == NotificationIds.NUDGE && it.tag == null } ?: return ShownNudge.NONE
            when (sbn.notification.extras?.getString(EXTRA_NUDGE_FORM)) {
                NudgeForm.LOCKED.name -> ShownNudge.LOCKED
                NudgeForm.FULL.name -> ShownNudge.FULL
                else -> ShownNudge.UNKNOWN
            }
        } catch (_: RuntimeException) {
            ShownNudge.UNKNOWN
        }
    }

    /**
     * The nudge notification in one of its two forms ([LockScreenNudgeGuard]); [update] = a re-render of the nudge already
     * in the shade (lock or unlock): setOnlyAlertOnce, so it never makes a sound or vibrates and a form that already popped
     * up does not pop up again; System UI may pop the restored full form up once, silently, when the earlier form never
     * popped up. Every form keeps the nudge's own time ([PostedNudge.postedWallMs]), not the time
     * of the re-render, and a delete intent with its [serial] ([LockScreenNudgeGuard.dismissed]).
     *
     * FULL: the reading layout, VISIBILITY_SECRET: a secure lock screen hides it completely should a lock ever be missed
     * (process frozen or killed). LOCKED: only the fixed title "1 条阅读提醒" / "1 reading nudge", VISIBILITY_PUBLIC (it
     * holds nothing private): no excerpt, score, problems, question, sub text or custom view.
     *
     * Pop-up ([NudgeChannels.POP_UP]): the channel (IMPORTANCE_HIGH, no sound, no vibration) makes a NEW nudge peek. A new
     * nudge must NOT use the flags that suppress peeking: NotificationCompat `setSilent(true)` puts it in the "silent"
     * group with GROUP_ALERT_SUMMARY (a muted group child never peeks, androidx core 1.19 NotificationCompatBuilder), and
     * `setOnlyAlertOnce(true)` would keep a nudge that replaces a still-visible one (same id) from peeking again. Neither
     * is needed: sound and vibration are off on the channel, and the pacing (once per item) is the policy's job. Only a
     * re-render ([update]) sets `setOnlyAlertOnce(true)`. No category on a pop-up: CATEGORY_RECOMMENDATION describes
     * content recommendations, which newer Android versions may bundle and silence (unverified), so the pop-up does not
     * claim it.
     * Quiet ([NudgeChannels.QUIET]): a plain silent, low-priority notification.
     */
    private fun postNudge(p: PostedNudge, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean {
        val manager = nm ?: return false
        val channelId = p.channelId
        // Also a re-render at a lock or unlock: in the app's language then.
        val texts = context.snapshot()
        val builder = NotificationCompat.Builder(texts, channelId)
            .setSmallIcon(R.drawable.ic_stat_protection)
            .setLocalOnly(true)
            .setAllowSystemGeneratedContextualActions(false)
            .setAutoCancel(true)
            .setContentIntent(openApp(REQUEST_OPEN_APP, null, null))
            .setWhen(p.postedWallMs)
            .setShowWhen(true)
            .setDeleteIntent(nudgeDismissed(serial))
            .addExtras(Bundle().apply { putString(EXTRA_NUDGE_FORM, form.name) })
        when (form) {
            NudgeForm.FULL -> {
                val content = nudgeContent(texts, p.event) ?: return false
                builder.setVisibility(NotificationCompat.VISIBILITY_SECRET)
                applyReadingLayout(texts, builder, content)
            }
            NudgeForm.LOCKED -> builder
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentTitle(texts.getString(R.string.nudge_public_title))
        }
        if (channelId == NudgeChannels.POP_UP) {
            builder.setPriority(NotificationCompat.PRIORITY_HIGH)
        } else {
            builder
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
        }
        if (update) builder.setOnlyAlertOnce(true)
        // The timeout LAST, right before the post: NotificationManager counts it from the enqueue, so the time
        // spent building the content never makes the full form outlive the nudge's deadline.
        val timeoutMs = deadlineMonoMs - SystemClock.elapsedRealtime()
        if (timeoutMs < LockScreenNudgeGuard.MIN_REMAINING_MS) return false
        builder.setTimeoutAfter(timeoutMs)
        return try {
            manager.notify(NotificationIds.NUDGE, builder.build())
            if (!update) p.event.onPosted?.invoke(SystemClock.elapsedRealtime())
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    /**
     * The scam alerts in the shade now ([LockScreenAlertGuard]): id, the form marker [postAlert] puts into the
     * extras, the deadline (from the marker; for an alert without one, an older build's, estimated from its post time and
     * the 24-hour lifetime) and, for a full or unmarked alert, the posted notification itself as an [AdoptedAlert] (in
     * memory only; the guard adopts it only when this process does not hold that alert). Never reads or logs its text.
     */
    private fun shownAlerts(): List<ShownAlert<AlertPayload>>? {
        val manager = nm ?: return null
        return try {
            val mono = SystemClock.elapsedRealtime()
            val wall = System.currentTimeMillis()
            manager.activeNotifications
                .filter { it.tag == null && NotificationIds.isAlertId(it.id) && it.notification.channelId == NotificationIds.CHANNEL_ALERTS }
                .map { sbn ->
                    val n = sbn.notification
                    val extras = n.extras
                    val form = when (extras?.getString(EXTRA_ALERT_FORM)) {
                        NudgeForm.LOCKED.name -> ShownNudge.LOCKED
                        NudgeForm.FULL.name -> ShownNudge.FULL
                        else -> ShownNudge.UNKNOWN
                    }
                    val marked = extras != null && extras.containsKey(EXTRA_ALERT_DEADLINE)
                    val deadline = if (marked) {
                        extras.getLong(EXTRA_ALERT_DEADLINE)
                    } else {
                        // An older build's alert: posted at sbn.postTime (wall clock), with 24 hours of lifetime.
                        (sbn.postTime + HISTORY_EXCERPT_TTL_MS - wall).takeIf { it in 0..HISTORY_EXCERPT_TTL_MS }?.let { mono + it }
                    }
                    val postedWall = if (marked) extras.getLong(EXTRA_ALERT_POSTED_WALL) else sbn.postTime
                    val postedMono = if (marked) extras.getLong(EXTRA_ALERT_POSTED_MONO) else mono - (wall - sbn.postTime)
                    // Its serial: an adopted alert keeps it, so its delete intent still matches. No serial
                    // marker (an older build, which had no delete intent): never adopted, only re-rendered minimal.
                    val serial = if (extras != null && extras.containsKey(EXTRA_ALERT_SERIAL_MARK)) extras.getLong(EXTRA_ALERT_SERIAL_MARK) else null
                    val adoptable = if (form != ShownNudge.LOCKED && deadline != null && serial != null) AdoptedAlert(n, postedWall, postedMono) else null
                    ShownAlert<AlertPayload>(sbn.id, form, deadline, adoptable, serial)
                }
        } catch (_: RuntimeException) {
            null
        }
    }

    /**
     * A scam alert in one of its two forms ([LockScreenAlertGuard]). [update] = a re-render of the alert already in the
     * shade (lock or unlock): setOnlyAlertOnce, so it never makes its sound or vibrates again; a NEW alert ([update] false)
     * alerts as its channel says, in whichever form. Every form keeps the alert's own time ([AlertPayload.postedWallMs]),
     * its delete intent with its [serial] ([LockScreenAlertGuard.dismissed]), its markers (form, deadline, post times) and
     * times out at the alert's own deadline (the remaining timeout computed right before the post).
     *
     * FULL: the reading layout (or the template title / text when there is no score), VISIBILITY_SECRET: a secure lock screen
     * hides it completely should a lock ever be missed; a tap opens the app and reports its [serial] ([alertOpened]). An
     * [AdoptedAlert] (posted by an earlier process) is the captured notification itself, re-posted through
     * Notification.Builder.recoverBuilder with the same changes. LOCKED: only the app name as title and "诈骗风险提醒" /
     * "Scam risk alert" ([notifyLockedAlert]); not auto-cancelled (a tap on the lock screen opens the app and keeps it, so
     * it comes back in full after the unlock).
     */
    private fun postAlert(id: Int, p: AlertPayload, form: NudgeForm, deadlineMonoMs: Long, update: Boolean, serial: Long): Boolean {
        val manager = nm ?: return false
        if (form == NudgeForm.LOCKED) return notifyLockedAlert(manager, id, p.postedWallMs, deadlineMonoMs, p.postedMonoMs, update, serial, autoCancel = false)
        val notification = when (p) {
            is PostedAlert -> {
                // Also a re-render at an unlock: in the app's language then.
                val texts = context.snapshot()
                val alert = p.alert
                val locale = copyLocale(texts)
                val reasons = alertReasonsIn(alert.risk, locale)
                val content = alertNotificationContent(ResourceNotificationCopy(texts), locale, alert.risk.alertKind, alert.risk.suspicionScore, reasons, appLabels.label(alert.appId), alert.excerpt)
                val builder = alertBuilder(texts, p.postedWallMs, serial, alertExtras(NudgeForm.FULL, deadlineMonoMs, p.postedWallMs, p.postedMonoMs, serial), alertOpened(serial), autoCancel = true)
                    .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                if (content != null) {
                    applyReadingLayout(texts, builder, content)
                } else {
                    builder.setContentTitle(alert.title).setContentText(alert.body).setStyle(NotificationCompat.BigTextStyle().bigText(alert.body))
                }
                if (update) builder.setOnlyAlertOnce(true)
                // The timeout LAST, right before the post: building the content never extends the alert's lifetime.
                val timeoutMs = deadlineMonoMs - SystemClock.elapsedRealtime()
                if (timeoutMs < LockScreenAlertGuard.MIN_REMAINING_MS) return false
                builder.setTimeoutAfter(timeoutMs)
                builder.build()
            }
            is AdoptedAlert -> try {
                // A copy: recoverBuilder adopts (and build() changes) the Notification it is given.
                val builder = Notification.Builder.recoverBuilder(context, p.notification.clone())
                    .setVisibility(Notification.VISIBILITY_SECRET)
                    .setPublicVersion(null)
                    .setLocalOnly(true)
                    .setAllowSystemGeneratedContextualActions(false)
                    .setAutoCancel(true)
                    .setShowWhen(true)
                    .setContentIntent(alertOpened(serial))
                    .setDeleteIntent(alertDismissed(serial))
                    .addExtras(alertExtras(NudgeForm.FULL, deadlineMonoMs, p.postedWallMs, p.postedMonoMs, serial))
                if (update) builder.setOnlyAlertOnce(true)
                val timeoutMs = deadlineMonoMs - SystemClock.elapsedRealtime()
                if (timeoutMs < LockScreenAlertGuard.MIN_REMAINING_MS) return false
                builder.setTimeoutAfter(timeoutMs)
                builder.build()
            } catch (_: RuntimeException) {
                return false
            }
        }
        return try {
            manager.notify(id, notification)
            if (!update && p is PostedAlert) p.alert.onPosted?.invoke(SystemClock.elapsedRealtime())
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    /**
     * The minimal form of alert [id] when this process holds nothing to show it in full (an alert of an earlier process or
     * an older build that could not be adopted): its own time, post times and serial are read back from the shade.
     * Auto-cancelled (it can never come back in full).
     */
    private fun postAlertLocked(id: Int, deadlineMonoMs: Long): Boolean {
        val manager = nm ?: return false
        val sbn = try {
            manager.activeNotifications.firstOrNull { it.id == id && it.tag == null }
        } catch (_: RuntimeException) {
            null
        } ?: return false
        val n = sbn.notification
        val extras = n.extras
        val postedMono = if (extras != null && extras.containsKey(EXTRA_ALERT_POSTED_MONO)) {
            extras.getLong(EXTRA_ALERT_POSTED_MONO)
        } else {
            SystemClock.elapsedRealtime() - (System.currentTimeMillis() - n.`when`)
        }
        // Its own serial when it has one, else 0: either way its delete intent matches nothing this process holds.
        val serial = if (extras != null && extras.containsKey(EXTRA_ALERT_SERIAL_MARK)) extras.getLong(EXTRA_ALERT_SERIAL_MARK) else 0L
        return notifyLockedAlert(manager, id, n.`when`, deadlineMonoMs, postedMono, update = true, serial = serial, autoCancel = true)
    }

    /**
     * LOCKED: only the app name ("戳泡泡" / "Unbubble") as title and "诈骗风险提醒" / "Scam risk alert" as
     * text, VISIBILITY_PUBLIC (it holds nothing private): no excerpt, score, source app, reasons, sub text or custom view.
     * [postedWallMs] is the alert's own time (setWhen), kept in every form. Its tap only opens the app (no serial: a tap on
     * the lock screen is not a "read"); [autoCancel] false for a held alert, so that tap keeps it for the full form after
     * the unlock.
     */
    private fun notifyLockedAlert(manager: NotificationManager, id: Int, postedWallMs: Long, deadlineMonoMs: Long, postedMonoMs: Long, update: Boolean, serial: Long, autoCancel: Boolean): Boolean {
        val texts = context.snapshot()
        val builder = alertBuilder(texts, postedWallMs, serial, alertExtras(NudgeForm.LOCKED, deadlineMonoMs, postedWallMs, postedMonoMs, serial), openApp(REQUEST_OPEN_APP, null, null), autoCancel)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentTitle(texts.getString(R.string.app_name))
            .setContentText(texts.getString(R.string.alert_public_text))
        if (update) builder.setOnlyAlertOnce(true)
        val timeoutMs = deadlineMonoMs - SystemClock.elapsedRealtime()
        if (timeoutMs < LockScreenAlertGuard.MIN_REMAINING_MS) return false
        builder.setTimeoutAfter(timeoutMs)
        return try {
            manager.notify(id, builder.build())
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    /** What both alert forms share: the alerts channel, default priority, no watch, no system actions. */
    private fun alertBuilder(texts: Context, postedWallMs: Long, serial: Long, extras: Bundle, contentIntent: PendingIntent, autoCancel: Boolean): NotificationCompat.Builder =
        NotificationCompat.Builder(texts, NotificationIds.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_protection)
            .setLocalOnly(true)
            .setAllowSystemGeneratedContextualActions(false)
            .setAutoCancel(autoCancel)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(contentIntent)
            .setWhen(postedWallMs)
            .setShowWhen(true)
            .setDeleteIntent(alertDismissed(serial))
            .addExtras(extras)

    /**
     * The alert's markers, read back by [shownAlerts] / [postAlertLocked]: form, deadline (elapsedRealtime), post times and
     * serial (an adopted alert keeps it). No content.
     */
    private fun alertExtras(form: NudgeForm, deadlineMonoMs: Long, postedWallMs: Long, postedMonoMs: Long, serial: Long): Bundle = Bundle().apply {
        putString(EXTRA_ALERT_FORM, form.name)
        putLong(EXTRA_ALERT_DEADLINE, deadlineMonoMs)
        putLong(EXTRA_ALERT_POSTED_WALL, postedWallMs)
        putLong(EXTRA_ALERT_POSTED_MONO, postedMonoMs)
        putLong(EXTRA_ALERT_SERIAL_MARK, serial)
    }

    /**
     * "Delete all local data" / "Delete local history": removes every posted nudge and scam alert, so no copy
     * of a deleted excerpt stays in the shade or on the lock screen. Best effort; never throws.
     */
    fun cancelReadingNotifications() {
        cancelNudgeExpiry()
        cancelAlertExpiry()
        val manager = nm
        if (manager == null) {
            alertGuard.clear()
            nudgeGuard.clear()
            return
        }
        val reading = setOf(NotificationIds.CHANNEL_ALERTS, NudgeChannels.POP_UP, NudgeChannels.QUIET)
        try {
            for (sbn in manager.activeNotifications) {
                // The one nudge is left to the guard below, which forgets and cancels it in one step.
                if (sbn.id == NotificationIds.NUDGE && sbn.tag == null) continue
                if (sbn.notification.channelId in reading) manager.cancel(sbn.tag, sbn.id)
            }
        } catch (_: RuntimeException) {
        }
        // Last, in one step under each guard's lock: a scam alert or nudge posted meanwhile (pipeline thread) is removed and
        // forgotten together, so a pending unlock can never bring a deleted or cancelled one back in full.
        alertGuard.clearAndCancel()
        nudgeGuard.clearAndCancel()
    }

    /**
     * Reading layout: custom content inside the system's DecoratedCustomViewStyle (collapsed about 48 dp, expanded at most
     * 252 dp on Android 12+; the heads-up shows the collapsed form), system notification text styles only, plus the
     * standard title / text ("存疑 82 · 微博", excerpt — self-question) for surfaces that ignore custom views. The system
     * header's sub text says "初步估计" / "Preliminary estimate" in every form. The score block's accessibility description
     * is "存疑 82 分，满分 100". No ticker: AOSP adds a ticker to the accessibility event even while the device
     * is locked, where only the public version may be announced; accessibility services read the notification itself.
     */
    private fun applyReadingLayout(texts: Context, builder: NotificationCompat.Builder, content: ReadingNotificationContent) {
        builder
            .setContentTitle(content.fallbackTitle)
            .setContentText(content.fallbackText)
            .setSubText(content.subText)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(readingViews(collapsedLayout(texts), content, expanded = false))
            .setCustomHeadsUpContentView(readingViews(collapsedLayout(texts), content, expanded = false))
            .setCustomBigContentView(readingViews(R.layout.notification_reading_expanded, content, expanded = true))
    }

    /**
     * The collapsed / pop-up form. Above [LARGE_FONT_SCALE] the score moves under the item, so the item line keeps its
     * excerpt instead of only the app name.
     */
    @LayoutRes
    private fun collapsedLayout(texts: Context): Int =
        if (texts.resources.configuration.fontScale > LARGE_FONT_SCALE) R.layout.notification_reading_collapsed_large else R.layout.notification_reading_collapsed

    private fun readingViews(@LayoutRes layout: Int, c: ReadingNotificationContent, expanded: Boolean): RemoteViews {
        val v = RemoteViews(context.packageName, layout)
        v.setTextViewText(R.id.cf_item, c.itemLine ?: c.fallbackTitle)
        v.setTextViewText(R.id.cf_score_label, c.scoreLabel)
        v.setTextViewText(R.id.cf_score, c.score.toString())
        v.setContentDescription(R.id.cf_score_block, c.scoreDescription)
        if (expanded) {
            v.setTextViewText(R.id.cf_note, c.note)
            setOrHide(v, R.id.cf_details, c.details)
            setOrHide(v, R.id.cf_question, c.question)
        } else {
            v.setTextViewText(R.id.cf_summary, c.summary ?: c.question ?: c.note)
        }
        return v
    }

    private fun setOrHide(v: RemoteViews, id: Int, text: String?) {
        if (text.isNullOrEmpty()) {
            v.setViewVisibility(id, View.GONE)
        } else {
            v.setTextViewText(id, text)
            v.setViewVisibility(id, View.VISIBLE)
        }
    }

    // ---------------------------------------------------------------------------------------------

    private fun openApp(requestCode: Int, openReason: String?, confirmToken: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (openReason != null) putExtra(MainActivity.EXTRA_OPEN_REASON, openReason)
            if (confirmToken != null) putExtra(MainActivity.EXTRA_CONFIRM_TOKEN, confirmToken)
        }
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * The nudge's delete intent (swiped away, "Clear all"): one PendingIntent per nudge (the serial is in the data, so a
     * later nudge never rewrites an earlier one's extras), to the non-exported receiver.
     */
    private fun nudgeDismissed(serial: Long): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(NotificationActions.ACTION_NUDGE_DISMISSED)
            .setData(Uri.fromParts(NUDGE_URI_SCHEME, serial.toString(), null))
            .putExtra(NotificationActions.EXTRA_NUDGE_SERIAL, serial)
        return PendingIntent.getBroadcast(context, REQUEST_NUDGE_DISMISSED, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * A scam alert's delete intent (swiped away, "Clear all"): one PendingIntent per alert (the serial is in the
     * data), to the non-exported receiver.
     */
    private fun alertDismissed(serial: Long): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(NotificationActions.ACTION_ALERT_DISMISSED)
            .setData(Uri.fromParts(ALERT_URI_SCHEME, serial.toString(), null))
            .putExtra(NotificationActions.EXTRA_ALERT_SERIAL, serial)
        return PendingIntent.getBroadcast(context, REQUEST_ALERT_DISMISSED, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * A FULL scam alert's content intent: opens MainActivity like every notification and reports the alert's
     * serial with this process's nonce ([onAlertOpened]); one PendingIntent per alert (the serial is in the data).
     */
    private fun alertOpened(serial: Long): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            data = Uri.fromParts(ALERT_OPEN_URI_SCHEME, serial.toString(), null)
            putExtra(MainActivity.EXTRA_ALERT_OPENED_SERIAL, serial)
            putExtra(MainActivity.EXTRA_ALERT_OPENED_NONCE, alertOpenNonce)
        }
        return PendingIntent.getActivity(context, REQUEST_ALERT_OPENED, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun broadcast(action: String, appId: String?, requestCode: Int): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).setAction(action)
        if (appId != null) intent.putExtra(NotificationActions.EXTRA_APP_ID, appId)
        return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private companion object {
        const val REQUEST_OPEN_APP = 10
        const val REQUEST_START_CTA = 11
        const val REQUEST_CONFIRM = 12
        const val REQUEST_RECONSENT = 13
        const val REQUEST_NUDGE_DISMISSED = 14
        const val REQUEST_ALERT_DISMISSED = 15
        const val REQUEST_ALERT_OPENED = 16

        /** Data scheme of a nudge's delete intent (one PendingIntent per nudge serial). */
        const val NUDGE_URI_SCHEME = "unbubble-nudge"

        /** Data scheme of a scam alert's delete intent (one PendingIntent per alert serial). */
        const val ALERT_URI_SCHEME = "unbubble-alert"

        /** The data scheme of a scam alert's content intent (one PendingIntent per alert, [alertOpened]). */
        const val ALERT_OPEN_URI_SCHEME = "unbubble-alert-open"

        /** Small wall-clock corrections (NTP) never count as a jump ([NudgeNotificationPort.stillValid]). */
        const val WALL_CLOCK_SLACK_MS = 60_000L

        /** The nudge-expiry alarm: non-wakeup, inexact (Android 12+ enforces at least 10 minutes), and its tag. */
        const val EXPIRY_WINDOW_MS = 10 * 60_000L
        const val EXPIRY_ALARM_TAG = "unbubble:nudge-expire"
        const val ALERT_EXPIRY_ALARM_TAG = "unbubble:alert-expire"

        /** Extras key of the nudge's form ([NudgeForm] name), read back by [shownNudge]. */
        const val EXTRA_NUDGE_FORM = "app.unbubble.nudge_form"

        /**
         * Extras keys of a scam alert ([alertExtras], read back by [shownAlerts]): its form ([NudgeForm] name), its deadline
         * (elapsedRealtime; a notification never outlives the boot) and its post time on both clocks.
         */
        const val EXTRA_ALERT_FORM = "app.unbubble.alert_form"
        const val EXTRA_ALERT_DEADLINE = "app.unbubble.alert_deadline"
        const val EXTRA_ALERT_POSTED_WALL = "app.unbubble.alert_posted_wall"
        const val EXTRA_ALERT_POSTED_MONO = "app.unbubble.alert_posted_mono"
        const val EXTRA_ALERT_SERIAL_MARK = "app.unbubble.alert_serial"

        /** Font scale above which the collapsed form puts the score under the item ([collapsedLayout]). */
        const val LARGE_FONT_SCALE = 1.15f
        const val REQUEST_PAUSE = 20
        const val REQUEST_RESUME = 21
        const val REQUEST_STOP = 22
    }
}

/**
 * The nudge [LockScreenNudgeGuard] may re-render (locked ↔ full) until its deadline: in memory only, never persisted and
 * never logged ([toString] prints no content). The content is rebuilt at each post, in the resources' language then;
 * [postedWallMs] is its time in every form (setWhen); with [postedMonoMs] (elapsedRealtime at the same moment) it is the
 * base of the wall-clock validity check (the two clocks must still agree).
 */
private class PostedNudge(val event: NudgeEvent, val channelId: String, val postedWallMs: Long, val postedMonoMs: Long) {
    override fun toString(): String = "PostedNudge(channel=$channelId)"
}

/**
 * A scam alert [LockScreenAlertGuard] may re-render (locked ↔ full) until its deadline: in memory only, never
 * persisted and never logged ([toString] prints no content). [postedWallMs] is its time in every form (setWhen); with
 * [postedMonoMs] (elapsedRealtime at the same moment) it is the base of the wall-clock validity check.
 */
private sealed class AlertPayload {
    abstract val postedWallMs: Long
    abstract val postedMonoMs: Long
}

/** An alert this process posted ([ProtectionNotifications.showRiskAlert]): its content is rebuilt at each post. */
/**
 * The alert channel's carrier for a reading-flow scam warning: alertKind possible_scam and NO score (so the notification uses
 * the template title / body, never the score layout). Not a model result and never validated or stored as one.
 */
private val SCAM_WARNING_CARRIER = com.cognitivefirewall.android.core.contracts.PreliminaryRisk(
    suspicionScore = null, categories = emptyList(), reasonCodes = emptyList(), reasons = emptyList(), abstained = false,
    abstainReason = null, alertKind = com.cognitivefirewall.android.core.contracts.AlertKind.POSSIBLE_SCAM, modelId = "on-device-student",
    rubricVersion = "law-v3.33", modelConfidence = null, levelProbabilities = null, elapsedMs = 0, contentKind = null,
    evidenceGapScore = null, signals = emptyList(), selfQuestions = emptyList(), topic = null,
    nudgeTier = com.cognitivefirewall.android.core.contracts.NudgeTier.SCAM_ALERT,
)

private class PostedAlert(val alert: NotifierAlert, override val postedWallMs: Long, override val postedMonoMs: Long) : AlertPayload() {
    override fun toString(): String = "PostedAlert"
}

/**
 * A full alert an earlier process (or an older build) posted, captured from the shade as it was posted, so that it can
 * be shown in full again after unlock. Nothing is rebuilt; the copy in memory is the one the shade already held.
 */
private class AdoptedAlert(val notification: Notification, override val postedWallMs: Long, override val postedMonoMs: Long) : AlertPayload() {
    override fun toString(): String = "AdoptedAlert"
}

/** NotificationCopyKey to this app's string resource (ReadingNotificationContentTest checks every name exists). */
fun notificationCopyRes(key: NotificationCopyKey): Int = when (key) {
    NotificationCopyKey.UNVERIFIED_LABEL -> R.string.notif_unverified_label
    NotificationCopyKey.SCAM_LABEL -> R.string.notif_scam_label
    NotificationCopyKey.ALERT_LABEL -> R.string.notif_alert_label
    NotificationCopyKey.SCORE_DESCRIPTION -> R.string.notif_score_description
    NotificationCopyKey.FALLBACK_TITLE -> R.string.notif_fallback_title
    NotificationCopyKey.FALLBACK_TITLE_NO_APP -> R.string.notif_fallback_title_no_app
    NotificationCopyKey.ITEM_LINE -> R.string.notif_item_line
    NotificationCopyKey.PROBLEMS_FOUND -> R.string.notif_problems_found
    NotificationCopyKey.PRELIMINARY -> R.string.notif_preliminary
    NotificationCopyKey.PRELIMINARY_SHORT -> R.string.notif_preliminary_short
    NotificationCopyKey.NUDGE_PUBLIC_TITLE -> R.string.nudge_public_title
    NotificationCopyKey.PROBLEM_SOURCE -> R.string.problem_source
    NotificationCopyKey.PROBLEM_NUMBERS -> R.string.problem_numbers
    NotificationCopyKey.PROBLEM_REASONING -> R.string.problem_reasoning
    NotificationCopyKey.PROBLEM_EMOTION -> R.string.problem_emotion
    NotificationCopyKey.PROBLEM_CERTAINTY -> R.string.problem_certainty
    NotificationCopyKey.PROBLEM_EXTRAORDINARY -> R.string.problem_extraordinary
    NotificationCopyKey.PROBLEM_CONTEXT -> R.string.problem_context
}

/** Reading notification copy from the app's own resources (the notifications and the onboarding preview). */
class ResourceNotificationCopy(private val context: Context) : NotificationCopy {
    override fun text(key: NotificationCopyKey): String = context.getString(notificationCopyRes(key))

    override fun format(key: NotificationCopyKey, vararg args: Any): String = context.getString(notificationCopyRes(key), *args)
}

/** Pure (JVM-tested): which sessions get the ongoing status notification. */
object StatusNotificationPolicy {
    /** Only a live screen recording (MediaProjection) session; never the accessibility reading companion. */
    fun postsOngoing(model: StatusModel?): Boolean = model != null && model.authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION

    /**
     * The state word of the ongoing notification's title, formatted with `strip_status` ("Unbubble: %1$s"), the
     * same as Home's status line (`companionStatusOf` + `companionLabel`, HomeCardTest): while the screen projection is
     * open the title is "On (screen recording mode)", also when the user paused analysis (Android still shows its
     * recording indicator; the notification's text then says "Analysis: paused" and it offers Resume); waiting for
     * Android's consent (or no model yet) and an interruption say so.
     */
    @StringRes
    fun titleStateRes(model: StatusModel?): Int = when {
        model == null -> R.string.companion_starting
        model.recording && model.authorization == SessionAuthorization.ANDROID_MEDIA_PROJECTION -> R.string.companion_recording
        else -> when (model.state) {
            CaptureSessionState.ACTIVE -> R.string.companion_on
            CaptureSessionState.PAUSED -> R.string.companion_paused
            CaptureSessionState.AWAITING_OS_CONSENT -> R.string.companion_starting
            CaptureSessionState.INTERRUPTED -> R.string.companion_interrupted
            CaptureSessionState.INACTIVE, CaptureSessionState.ENDED -> R.string.companion_off
            CaptureSessionState.UNSUPPORTED -> R.string.companion_unavailable
        }
    }
}

package com.cognitivefirewall.android.platform.wake

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.cognitivefirewall.android.app.ProtectionController
import com.cognitivefirewall.android.app.ScreenProbe
import com.cognitivefirewall.android.core.contracts.ProtectionEvent
import com.cognitivefirewall.android.core.contracts.ScreenState

/** PowerManager.isInteractive + KeyguardManager.isKeyguardLocked. Unknown → off/locked (fail closed). */
class AndroidScreenProbe(private val context: Context) : ScreenProbe {
    override fun current(): ScreenState {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val interactive = power?.isInteractive ?: false
        val locked = keyguard?.isKeyguardLocked ?: true
        return ScreenState(interactive = interactive, locked = locked)
    }
}

/** The screen broadcasts the receiver forwards to the notifications (the nudge's lock-screen form). */
enum class ScreenTransition {
    SCREEN_OFF,
    SCREEN_ON,

    /** The keyguard was dismissed (also a swipe-only or Smart Lock keyguard). */
    USER_PRESENT,
    ;

    companion object {
        fun of(action: String?): ScreenTransition? = when (action) {
            Intent.ACTION_SCREEN_OFF -> SCREEN_OFF
            Intent.ACTION_SCREEN_ON -> SCREEN_ON
            Intent.ACTION_USER_PRESENT -> USER_PRESENT
            else -> null
        }
    }
}

/**
 * SCREEN_ON / SCREEN_OFF / USER_PRESENT → SCREEN_CHANGED. These broadcasts are only delivered to
 * context-registered receivers, so this is registered for the process lifetime from CfApplication.
 * The reported values are re-read from the system services (the action alone is not trusted), so a USER_PRESENT while
 * the keyguard is still up changes nothing — except that [KeyguardLagRecheck] then re-reads the state for a while and
 * reports it once the keyguard is gone (KeyguardManager can lag System UI).
 * [onTransition] (the nudge's lock-screen form) runs FIRST, so a screen-off hides the full nudge before anything else;
 * a failure in one never skips the other.
 */
class ScreenStateReceiver(
    private val controller: ProtectionController,
    private val probe: ScreenProbe,
    private val onTransition: (ScreenTransition) -> Unit = {},
) : BroadcastReceiver() {
    /** Created at the first broadcast (main thread: receivers registered without a handler run there). */
    private var lagRecheck: KeyguardLagRecheck? = null

    override fun onReceive(context: Context, intent: Intent) {
        val transition = ScreenTransition.of(intent.action) ?: return
        try {
            onTransition(transition)
        } catch (_: RuntimeException) {
        }
        val s = probe.current()
        // SCREEN_OFF can race the PowerManager update: an "off" broadcast always reports off.
        val interactive = s.interactive && transition != ScreenTransition.SCREEN_OFF
        controller.dispatch(ProtectionEvent.ScreenChanged(interactive = interactive, locked = s.locked))
        try {
            val recheck = lagRecheck ?: KeyguardLagRecheck(HandlerOneShotTimer(Handler(Looper.getMainLooper())), probe) { now ->
                controller.dispatch(ProtectionEvent.ScreenChanged(interactive = now.interactive, locked = now.locked))
            }.also { lagRecheck = it }
            recheck.onTransition(transition, locked = s.locked)
        } catch (_: RuntimeException) {
        }
    }

    fun register(context: Context) {
        val screen = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        // SCREEN_ON / SCREEN_OFF come from system_server, which reaches a not-exported receiver; nothing else can.
        ContextCompat.registerReceiver(context, this, screen, ContextCompat.RECEIVER_NOT_EXPORTED)
        // USER_PRESENT is sent by System UI under ITS OWN uid, which Android skips for a not-exported receiver: it would
        // never arrive, so after a secure unlock the session would stay "paused: screen locked" and a locked nudge would
        // never be shown in full. It is a protected broadcast (no app can send it), and the
        // state is re-read from PowerManager / KeyguardManager anyway, so this one action is registered exported.
        ContextCompat.registerReceiver(context, this, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_EXPORTED)
    }
}

/** One pending delayed task at a time (a new [schedule] replaces it); the Android side is a main-thread Handler. */
interface OneShotTimer {
    fun schedule(delayMs: Long, task: () -> Unit)

    fun cancel()
}

/** [OneShotTimer] on a Handler (the main looper here). Use from that handler's thread only. */
class HandlerOneShotTimer(private val handler: Handler) : OneShotTimer {
    private var pending: Runnable? = null

    override fun schedule(delayMs: Long, task: () -> Unit) {
        cancel()
        val r = Runnable {
            pending = null
            task()
        }
        pending = r
        handler.postDelayed(r, delayMs)
    }

    override fun cancel() {
        pending?.let { handler.removeCallbacks(it) }
        pending = null
    }
}

/**
 * After a USER_PRESENT whose keyguard KeyguardManager still reported up (it can lag System UI), re-reads the screen
 * state every [intervalMs], up to [maxChecks] times, and reports it once the keyguard is gone, so the session does not
 * stay "paused: screen locked" until the next screen event. Any other screen broadcast cancels it; a USER_PRESENT that
 * already read "unlocked" needs none. Main thread only; pure (JVM-tested with a fake timer).
 */
class KeyguardLagRecheck(
    private val timer: OneShotTimer,
    private val probe: ScreenProbe,
    private val maxChecks: Int = MAX_CHECKS,
    private val intervalMs: Long = CHECK_INTERVAL_MS,
    private val report: (ScreenState) -> Unit,
) {
    private var left = 0

    fun onTransition(transition: ScreenTransition, locked: Boolean) {
        timer.cancel()
        left = 0
        if (transition != ScreenTransition.USER_PRESENT || !locked) return
        left = maxChecks
        timer.schedule(intervalMs, ::check)
    }

    private fun check() {
        val s = try {
            probe.current()
        } catch (_: RuntimeException) {
            null
        }
        if (s != null && !s.locked) {
            left = 0
            report(s)
            return
        }
        left--
        if (left > 0) timer.schedule(intervalMs, ::check)
    }

    companion object {
        const val MAX_CHECKS: Int = 30
        const val CHECK_INTERVAL_MS: Long = 1_000L
    }
}

/**
 * Throttle for foreground-app wake triggers (throttles app transitions): at most one wake per
 * package per [perAppIntervalMs] and one overall per [globalIntervalMs]. Monotonic clock, pure.
 */
class WakeRateLimiter(private val perAppIntervalMs: Long = 30_000, private val globalIntervalMs: Long = 5_000) {
    private val lastByApp = HashMap<String, Long>()
    private var lastAny: Long? = null

    @Synchronized
    fun tryAcquire(appId: String, nowMonoMs: Long): Boolean {
        val any = lastAny
        if (any != null && nowMonoMs >= any && nowMonoMs - any < globalIntervalMs) return false
        val app = lastByApp[appId]
        if (app != null && nowMonoMs >= app && nowMonoMs - app < perAppIntervalMs) return false
        lastAny = nowMonoMs
        lastByApp[appId] = nowMonoMs
        if (lastByApp.size > 256) lastByApp.entries.removeAll { nowMonoMs - it.value >= perAppIntervalMs }
        return true
    }
}

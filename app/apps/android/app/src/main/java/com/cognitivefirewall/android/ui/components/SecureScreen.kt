package com.cognitivefirewall.android.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext

/**
 * The flagged sentences are stored unencrypted (90 days), so every screen that shows them keeps them
 * out of screenshots, screen recordings and the Recents thumbnail: while this is composed, the hosting window has
 * `WindowManager.LayoutParams.FLAG_SECURE`. Used on the reminder detail page, the reminder record (both of its pages: nudges and
 * "To check") and today's digest (ReminderSecureScreensTest guards the list). Several screens may hold it at once (one is
 * composed before the previous one is disposed); the flag is cleared when the last one leaves.
 *
 * [SecureScreens.screenshotsForReview] is a DEBUG-ONLY switch (set only by the shell-only debug receiver, so the wording can be
 * reviewed from screenshots); release code never sets it (ReminderSecureScreensTest).
 */
@Composable
fun SecureScreen() {
    val window = LocalContext.current.findActivity()?.window
    DisposableEffect(window) {
        if (window != null) SecureScreens.acquire(WindowFlags(window))
        onDispose { if (window != null) SecureScreens.release(WindowFlags(window)) }
    }
}

/** The hold count per window (main thread only). Pure apart from [WindowFlags], so the counting is unit-tested. */
object SecureScreens {
    /** DEBUG ONLY (see [SecureScreen]): when true, screens are not marked secure. Never set by main or release code. */
    @Volatile var screenshotsForReview: Boolean = false

    private val holds = HashMap<Any, Int>()

    /** The window as the counter sees it (identity + set / clear of the flag). */
    interface Flags {
        val key: Any
        fun set()
        fun clear()
    }

    fun acquire(w: Flags) {
        val n = holds.getOrDefault(w.key, 0) + 1
        holds[w.key] = n
        if (screenshotsForReview) return
        if (n == 1) w.set()
    }

    fun release(w: Flags) {
        val n = holds.getOrDefault(w.key, 0) - 1
        if (n <= 0) {
            holds.remove(w.key)
            w.clear()
        } else {
            holds[w.key] = n
        }
    }

    /** Held windows (tests). */
    fun held(key: Any): Int = holds.getOrDefault(key, 0)
}

private class WindowFlags(private val window: Window) : SecureScreens.Flags {
    override val key: Any get() = window
    override fun set() = window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    override fun clear() = window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

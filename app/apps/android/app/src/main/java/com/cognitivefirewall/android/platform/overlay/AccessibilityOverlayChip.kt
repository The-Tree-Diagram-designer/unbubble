package com.cognitivefirewall.android.platform.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.cognitivefirewall.android.R
import com.cognitivefirewall.android.core.contracts.UiLocale
import com.cognitivefirewall.android.core.pipeline.OverlayLabelEvent
import com.cognitivefirewall.android.platform.accessibility.ItemAnchor
import com.cognitivefirewall.android.platform.capture.IntRect
import com.cognitivefirewall.android.platform.locale.resourcesIn

/**
 * The overlay chip (Android only, EXPERIMENTAL, OFF by default, behind its own
 * disclosure; needs a Google Play policy review before any store release). A TYPE_ACCESSIBILITY_OVERLAY window of
 * the accessibility service (no SYSTEM_ALERT_WINDOW): template text only ("<label> · Not fact-checked", prefixed with
 * our app name so it never looks like the other app's UI or a system dialog), NOT touchable and NOT focusable (it
 * cannot intercept the app's controls), never placed over an input field ([OverlayPlacement]), dismissed after
 * [OverlayPlacement.AUTO_DISMISS_MS], when its item leaves the screen and on every pipeline clear (Stop / Pause /
 * epoch / app change). It is excluded from our own window sampling by its bounds ([shownBounds]). Main thread only.
 * UNVERIFIED on device: coordinates vs. status-bar insets, OEM overlay behaviour.
 */
internal class AccessibilityOverlayChip(
    private val service: AccessibilityService,
    private val anchors: (String) -> ItemAnchor?,
    /** The user still has overlay labels on and the gates still allow presenting (re-checked on the main thread). */
    private val stillAllowed: () -> Boolean,
    /** MAIN THREAD: the reading companion's current item key right now (null = nothing scannable on screen). */
    private val currentItem: () -> String?,
    /** The scan coordinator's language (AppGraph.textLocale, fixed at process start): the language of every chip label. */
    textLocale: UiLocale,
) {
    private val main = Handler(Looper.getMainLooper())

    /**
     * The app name in the language of the chip's label: the label comes from the scan coordinator, whose
     * language is fixed at process start, so the name is resolved in that same language ([resourcesIn]) rather than from
     * the process's or the stored per-app language now. A language changed while the process lives, a later phone-language
     * change or a service reconnect in the same process never gives one chip two languages ("戳泡泡 · <English label>").
     */
    private val appName: String = resourcesIn(service.applicationContext, textLocale).getString(R.string.app_name)
    private var view: View? = null
    private var anchorKey: String? = null
    private val dismiss = Runnable { removeNow() }

    /** Screen bounds of the chip window while shown (so the window sampler can skip our own overlay). */
    @Volatile
    var shownBounds: IntRect? = null
        private set

    fun show(event: OverlayLabelEvent) {
        main.post { showNow(event) }
    }

    fun clear() {
        main.post { removeNow() }
    }

    /** MAIN THREAD: the reading companion's current item; a chip for any other item is removed. */
    fun onCurrentItem(itemKey: String?) {
        if (anchorKey != null && itemKey != anchorKey) removeNow()
    }

    private fun showNow(event: OverlayLabelEvent) {
        removeNow()
        if (!safe { stillAllowed() }) return
        // Only the item on screen NOW (its stored anchor and input-field list describe exactly that item).
        if (!OverlayPlacement.labelsCurrentItem(event.anchorItemKey, currentItem())) return
        val anchor = anchors(event.anchorItemKey) ?: return
        val wm = service.getSystemService(WindowManager::class.java) ?: return
        val chip = TextView(service).apply {
            text = listOf(appName, event.label.text).joinToString(" · ")
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 2
            val pad = (8 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
            background = GradientDrawable().apply {
                cornerRadius = 12 * resources.displayMetrics.density
                setColor(Color.argb(230, 32, 33, 36))
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val maxWidth = (anchor.window.width - 2 * OverlayPlacement.MARGIN_PX).coerceAtLeast(1)
        chip.measure(View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val rect = OverlayPlacement.place(anchor, chip.measuredWidth, chip.measuredHeight) ?: return
        val params = WindowManager.LayoutParams(
            rect.width,
            rect.height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = rect.left
            y = rect.top
        }
        try {
            wm.addView(chip, params)
        } catch (_: RuntimeException) {
            return
        }
        view = chip
        anchorKey = event.anchorItemKey
        shownBounds = rect
        main.postDelayed(dismiss, OverlayPlacement.AUTO_DISMISS_MS)
    }

    fun removeNow() {
        main.removeCallbacks(dismiss)
        val v = view ?: return
        view = null
        anchorKey = null
        shownBounds = null
        try {
            service.getSystemService(WindowManager::class.java)?.removeViewImmediate(v)
        } catch (_: RuntimeException) {
        }
    }

    private inline fun safe(block: () -> Boolean): Boolean = try {
        block()
    } catch (_: RuntimeException) {
        false
    }
}

package com.cognitivefirewall.android.platform.overlay

import com.cognitivefirewall.android.platform.accessibility.ItemAnchor
import com.cognitivefirewall.android.platform.capture.IntRect

/*
 * Overlay labels (Android only, EXPERIMENTAL, off by default; needs a Google
 * Play policy review before any store release). Pure placement rules, JVM-tested:
 *   - the chip sits next to the content it labels (just above it, else just below it, else inside its top edge);
 *   - it stays inside the app window and NEVER overlaps an input field (editable node) — if no position is free,
 *     no chip is shown;
 *   - it never intercepts touches (FLAG_NOT_TOUCHABLE in the Android controller) and dismisses itself.
 */
object OverlayPlacement {
    /** Gap between the chip and the content, px. */
    const val MARGIN_PX: Int = 8

    /** Auto-dismiss (starting parameter). */
    const val AUTO_DISMISS_MS: Long = 8_000L

    /**
     * A result arrives asynchronously (network + a main-thread hop), so the anchor stored when the
     * item was submitted may be stale by then (the user scrolled, a field or the keyboard appeared, the app changed,
     * the session was paused). A chip is shown ONLY for the item the reading companion reports as current at that
     * instant; the anchor's input-field list was read for exactly that item. Null current item (nothing scannable on
     * screen now) ⇒ no chip.
     */
    fun labelsCurrentItem(anchorItemKey: String, currentItemKey: String?): Boolean = currentItemKey != null && currentItemKey == anchorItemKey

    fun place(anchor: ItemAnchor, chipWidth: Int, chipHeight: Int, margin: Int = MARGIN_PX): IntRect? {
        if (chipWidth <= 0 || chipHeight <= 0) return null
        val c = anchor.content
        val w = anchor.window
        val left = c.left.coerceIn(w.left, maxOf(w.left, w.right - chipWidth))
        val candidates = listOf(
            IntRect(left, c.top - margin - chipHeight, left + chipWidth, c.top - margin),
            IntRect(left, c.bottom + margin, left + chipWidth, c.bottom + margin + chipHeight),
            IntRect(left, c.top + margin, left + chipWidth, c.top + margin + chipHeight),
        )
        return candidates.firstOrNull { r -> w.contains(r) && anchor.avoid.none { it.intersects(r) } }
    }
}

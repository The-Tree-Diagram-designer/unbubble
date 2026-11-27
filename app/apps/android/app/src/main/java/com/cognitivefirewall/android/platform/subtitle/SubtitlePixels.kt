package com.cognitivefirewall.android.platform.subtitle

import android.graphics.Bitmap
import com.cognitivefirewall.android.platform.capture.IntRect

internal object SubtitlePixels {
    /** Blacks out the UI text rectangles in a thumbnail of [area] (ARGB, row-major) so a changing timecode is no change. */
    fun maskPixels(px: IntArray, w: Int, h: Int, area: IntRect, ui: List<IntRect>) {
        if (area.isEmpty) return
        for (u in ui) {
            val b = u.intersect(area) ?: continue
            val x0 = ((b.left - area.left).toLong() * w / area.width).toInt().coerceIn(0, w)
            val x1 = ((b.right - area.left).toLong() * w / area.width + 1).toInt().coerceIn(0, w)
            val y0 = ((b.top - area.top).toLong() * h / area.height).toInt().coerceIn(0, h)
            val y1 = ((b.bottom - area.top).toLong() * h / area.height + 1).toInt().coerceIn(0, h)
            for (y in y0 until y1) for (x in x0 until x1) px[y * w + x] = 0xFF000000.toInt()
        }
    }

    /**
     * Blacks out every accessible UI text rectangle inside the crop BEFORE recognition: that text is already in the tree,
     * so its pixels are never recognized at all (and recognition has less to do). Returns a mutable bitmap (the input is
     * recycled when it had to be copied), or null.
     */
    fun maskUi(src: Bitmap, crop: IntRect, ui: List<IntRect>): Bitmap? {
        val local = ui.mapNotNull { it.intersect(crop) }
        if (local.isEmpty()) return src
        val bmp = if (src.isMutable) src else (src.copy(Bitmap.Config.ARGB_8888, true).also { src.recycle() } ?: return null)
        val sx = bmp.width.toFloat() / crop.width
        val sy = bmp.height.toFloat() / crop.height
        val canvas = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.BLACK }
        for (u in local) canvas.drawRect((u.left - crop.left) * sx, (u.top - crop.top) * sy, (u.right - crop.left) * sx, (u.bottom - crop.top) * sy, paint)
        return bmp
    }

}

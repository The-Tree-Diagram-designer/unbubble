package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.platform.capture.IntRect
import kotlin.math.ceil

internal object PpOcrGeometry {
    /** Horizontal-only DB map components + axis-aligned unclip. No temporal region selection or learned subtitle band.
     * Deliberately limited to horizontal testbed text; rotated / perspective text requires polygon postprocessing.
     */
    fun boxes(map: FloatArray, w: Int, h: Int, threshold: Float, boxThreshold: Float, unclip: Float, maxCandidates: Int): List<IntRect> {
        require(w > 0 && h > 0 && map.size == w * h)
        val seen = BooleanArray(map.size)
        val queue = IntArray(map.size)
        val boxes = mutableListOf<IntRect>()
        var candidates = 0
        for (i in map.indices) {
            if (seen[i] || map[i] < threshold) continue
            require(++candidates <= maxCandidates) { "too many DB components" }
            var head = 0
            var tail = 1
            queue[0] = i; seen[i] = true
            var left = i % w; var right = left
            var top = i / w; var bottom = top
            while (head < tail) {
                val at = queue[head++]
                val x = at % w; val y = at / w
                left = minOf(left, x); right = maxOf(right, x); top = minOf(top, y); bottom = maxOf(bottom, y)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val n = ny * w + nx
                    if (!seen[n] && map[n] >= threshold) { seen[n] = true; queue[tail++] = n }
                }
            }
            val bw = right - left + 1; val bh = bottom - top + 1
            if (bw < 3 || bh < 3) continue
            var sum = 0.0
            for (y in top..bottom) for (x in left..right) sum += map[y * w + x]
            if (sum / (bw * bh) < boxThreshold) continue
            val pad = ceil(bw.toDouble() * bh * unclip / (2 * (bw + bh))).toInt()
            boxes += IntRect(maxOf(0, left - pad), maxOf(0, top - pad), minOf(w, right + 1 + pad), minOf(h, bottom + 1 + pad))
        }
        return boxes.sortedWith(compareBy<IntRect> { it.top }.thenBy { it.left })
    }

    /** Fixed bottom 40%; per-frame bright horizontal-edge projection splits rows. No detector model, temporal state,
     * repetition, duration, or adaptive region selection. Dark / low-contrast text may be missed and must be measured.
     */
    fun strips(pixels: IntArray, w: Int, h: Int): List<IntRect> {
        require(w > 0 && h > 0 && pixels.size == w * h)
        fun luma(p: Int) = (((p ushr 16) and 255) * 77 + ((p ushr 8) and 255) * 150 + (p and 255) * 29) ushr 8
        val active = BooleanArray(h)
        val xMin = IntArray(h) { w }; val xMax = IntArray(h)
        val bottomStart = h * 3 / 5
        for (y in bottomStart until h) {
            var edges = 0
            for (x in 1 until w) {
                val a = luma(pixels[y * w + x - 1]); val b = luma(pixels[y * w + x])
                if (maxOf(a, b) >= 140 && kotlin.math.abs(a - b) >= 40) {
                    edges++; xMin[y] = minOf(xMin[y], x - 1); xMax[y] = maxOf(xMax[y], x + 1)
                }
            }
            active[y] = edges >= maxOf(2, w / 200)
        }
        val result = mutableListOf<IntRect>()
        val gap = maxOf(2, h / 200)
        var y = bottomStart
        while (y < h) {
            if (!active[y]) { y++; continue }
            val start = y
            var end = y
            var left = w; var right = 0
            while (y < h && y - end <= gap) {
                if (active[y]) { end = y; left = minOf(left, xMin[y]); right = maxOf(right, xMax[y]) }
                y++
            }
            if (end - start >= 3 && right > left) {
                val pad = maxOf(2, (end - start) / 8)
                result += IntRect(maxOf(0, left - pad), maxOf(bottomStart, start - pad), minOf(w, right + pad), minOf(h, end + 1 + pad))
            }
        }
        return result
    }
}

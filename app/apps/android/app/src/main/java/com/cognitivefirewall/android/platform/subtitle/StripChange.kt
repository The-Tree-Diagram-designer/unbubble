package com.cognitivefirewall.android.platform.subtitle

import kotlin.math.abs
import kotlin.math.max

/*
 * Shared subtitle capture: cheap change detection on a picture. Pure, JVM-tested. It is applied to the WHOLE video area
 * (a 1/4-scale GPU thumbnail, UI text blacked out) to skip OCR when nothing changed. The comments below say "strip" for
 * the compared picture.
 *
 * The strip is box-filtered to a tiny grayscale thumbnail (about 24 rows); its EDGE map (|Δx| + |Δy| above a threshold)
 * keeps glyph outlines and drops smooth or noisy video backgrounds (box filtering averages noise away). Two strips show
 * the same subtitle when their edge maps overlap (Jaccard distance below [ChangeConfig.changedAbove]); a strip with almost
 * no edges holds no subtitle ("blank": nothing to recognize). Ideas: VideoSubFinder's edge images of neighbouring frames
 * and overlay-translator's luma-grid change policy (ideas only, no code).
 */

class Thumb(val width: Int, val height: Int, val luma: IntArray) {
    init {
        require(width >= 0 && height >= 0 && luma.size == width * height)
    }

    override fun toString(): String = "Thumb(${width}x$height)"
}

data class ChangeConfig(
    val targetHeight: Int = 32,
    val edgeThreshold: Int = 28,
    /** Fewer edge pixels than this: no subtitle in the strip. */
    val minEdges: Int = 80,
    val changedAbove: Double = 0.35,
    /**
     * Second test: small text in a background box keeps the box's edges, so two different lines
     * can share most edge pixels. Among the pixels that are an edge in either thumbnail, the share whose luma changed by
     * more than [lumaDelta] is compared with [textChangedAbove].
     */
    val lumaDelta: Int = 40,
    val textChangedAbove: Double = 0.3,
)

data class ChangeVerdict(
    /** The strip must be recognized again. */
    val changed: Boolean,
    /** The strip holds no subtitle-like ink: no OCR needed, the current line ended. */
    val blank: Boolean,
    /** Jaccard distance of the edge maps (1.0 when there is no reference). */
    val distance: Double,
    /** Share of edge pixels (either thumbnail) whose luma changed by more than [ChangeConfig.lumaDelta]. */
    val textChange: Double = distance,
    val edges: Int,
)

object StripChange {
    /** Box-filtered luma thumbnail of an ARGB pixel array (row-major, [width] × [height]). */
    fun thumbOf(argb: IntArray, width: Int, height: Int, targetHeight: Int = ChangeConfig().targetHeight): Thumb {
        require(argb.size >= width * height)
        if (width <= 0 || height <= 0) return Thumb(0, 0, IntArray(0))
        val f = max(1, (height + targetHeight - 1) / targetHeight)
        val tw = max(1, width / f)
        val th = max(1, height / f)
        val out = IntArray(tw * th)
        for (ty in 0 until th) {
            for (tx in 0 until tw) {
                var sum = 0
                var n = 0
                val y0 = ty * f
                val x0 = tx * f
                for (y in y0 until minOf(height, y0 + f)) {
                    val row = y * width
                    for (x in x0 until minOf(width, x0 + f)) {
                        val c = argb[row + x]
                        sum += (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
                        n++
                    }
                }
                out[ty * tw + tx] = if (n == 0) 0 else sum / n
            }
        }
        return Thumb(tw, th, out)
    }

    fun edgeMap(t: Thumb, threshold: Int = ChangeConfig().edgeThreshold): BooleanArray {
        val e = BooleanArray(t.width * t.height)
        for (y in 0 until t.height) {
            for (x in 0 until t.width) {
                val i = y * t.width + x
                val v = t.luma[i]
                val dx = if (x + 1 < t.width) abs(t.luma[i + 1] - v) else 0
                val dy = if (y + 1 < t.height) abs(t.luma[i + t.width] - v) else 0
                e[i] = dx + dy > threshold
            }
        }
        return e
    }

    /** Compares the strip now ([current]) with the strip at the last recognition ([reference]). */
    fun compare(reference: Thumb?, current: Thumb, c: ChangeConfig = ChangeConfig()): ChangeVerdict {
        val b = edgeMap(current, c.edgeThreshold)
        val edges = b.count { it }
        val blankNow = edges < c.minEdges
        if (reference == null || reference.width != current.width || reference.height != current.height) {
            return ChangeVerdict(changed = !blankNow, blank = blankNow, distance = 1.0, edges = edges)
        }
        val a = edgeMap(reference, c.edgeThreshold)
        val refEdges = a.count { it }
        val blankRef = refEdges < c.minEdges
        if (blankNow) return ChangeVerdict(changed = !blankRef, blank = true, distance = if (blankRef) 0.0 else 1.0, edges = edges)
        if (blankRef) return ChangeVerdict(changed = true, blank = false, distance = 1.0, edges = edges)
        var inter = 0
        var union = 0
        var moved = 0
        for (i in a.indices) {
            if (a[i] || b[i]) {
                union++
                if (abs(reference.luma[i] - current.luma[i]) > c.lumaDelta) moved++
            }
            if (a[i] && b[i]) inter++
        }
        val d = if (union == 0) 0.0 else 1.0 - inter.toDouble() / union
        val tc = if (union == 0) 0.0 else moved.toDouble() / union
        return ChangeVerdict(changed = d > c.changedAbove || tc > c.textChangedAbove, blank = false, distance = d, edges = edges, textChange = tc)
    }
}

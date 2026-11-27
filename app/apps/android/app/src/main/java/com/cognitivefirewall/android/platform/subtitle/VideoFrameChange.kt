package com.cognitivefirewall.android.platform.subtitle

import kotlin.math.abs

/** Whole-video comparison, including smooth backgrounds. No text or subtitle-region inference. */
object VideoFrameChange {
    data class Verdict(val changed: Boolean, val distance: Double)

    fun compare(reference: Thumb?, current: Thumb): Verdict {
        if (reference == null || reference.width != current.width || reference.height != current.height || current.luma.isEmpty()) {
            return Verdict(true, 1.0)
        }
        val changedPixels = current.luma.indices.count { abs(reference.luma[it] - current.luma[it]) > 20 }
        val share = changedPixels.toDouble() / current.luma.size
        return Verdict(share >= 0.005, share)
    }
}

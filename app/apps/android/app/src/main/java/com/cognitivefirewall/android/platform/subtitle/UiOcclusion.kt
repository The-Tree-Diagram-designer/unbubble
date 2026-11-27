package com.cognitivefirewall.android.platform.subtitle

import com.cognitivefirewall.android.platform.capture.IntRect

/** Transient guarded node data; never serialized. Only exact character bounds are painted over pixels. */
data class UiText(val bounds: IntRect, val text: String)
data class UiOcclusion(val masks: List<IntRect> = emptyList(), val fallback: List<UiText> = emptyList(), val sensitive: Boolean = false, val title: String? = null) {
    fun keep(lines: List<OcrLine>): List<OcrLine> = lines.filter { line ->
        val text = normalize(line.text)
        fallback.none { node ->
            val overlap = node.bounds.intersect(line.box)?.area ?: 0L
            text.isNotEmpty() && overlap >= line.box.area * 0.6 && normalize(node.text).let { it == text || (text.length >= 3 && it.contains(text)) ||
                (text.length >= 4 && SubtitleText.similarity(it, text) >= 0.8) }
        }
    }

    companion object {
        private fun normalize(text: String): String = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
            .lowercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() }

        /** Union, rather than summed rectangle area (character boxes may overlap). */
        fun fraction(masks: List<IntRect>, crop: IntRect): Double {
            if (crop.isEmpty) return 0.0
            val clipped = masks.mapNotNull { it.intersect(crop) }
            val xs = clipped.flatMap { listOf(it.left, it.right) }.distinct().sorted()
            var area = 0L
            for (i in 0 until xs.size - 1) {
                val intervals = clipped.filter { it.left < xs[i + 1] && it.right > xs[i] }.sortedBy { it.top }
                var bottom = Int.MIN_VALUE
                var height = 0L
                for (r in intervals) {
                    height += (r.bottom.toLong() - maxOf(r.top, bottom)).coerceAtLeast(0)
                    bottom = maxOf(bottom, r.bottom)
                }
                area += (xs[i + 1] - xs[i]).toLong() * height
            }
            return area.toDouble() / crop.area
        }
    }
}

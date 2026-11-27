package com.cognitivefirewall.android.debug.subtitle

import com.cognitivefirewall.android.platform.subtitle.*
import com.cognitivefirewall.android.platform.capture.IntRect
import org.junit.Assert.*
import org.junit.Test

class PpOcrGeometryTest {
    @Test fun detectorComponentsUnclipAndStayInsideMap() {
        val map = FloatArray(20 * 10)
        for (y in 3..5) for (x in 5..13) map[y * 20 + x] = 0.9f
        val box = PpOcrGeometry.boxes(map, 20, 10, 0.2f, 0.4f, 1.4f, 100).single()
        assertTrue(box.left < 5 && box.top < 3 && box.right > 13 && box.bottom > 5)
        assertEquals(emptyList<IntRect>(), PpOcrGeometry.boxes(FloatArray(200), 20, 10, 0.2f, 0.4f, 1.4f, 100))
    }

    @Test fun recognitionOnlySplitsRowsAndIgnoresTextAboveFixedBottomFortyPercent() {
        val w = 200; val h = 100
        val pixels = IntArray(w * h) { 0xFF000000.toInt() }
        for (top in listOf(10, 65, 85)) for (y in top until top + 7) for (x in 30..170) {
            if (x % 8 < 4) pixels[y * w + x] = 0xFFFFFFFF.toInt()
        }
        val strips = PpOcrGeometry.strips(pixels, w, h)
        assertEquals(2, strips.size)
        assertTrue(strips.all { it.top >= 60 && it.bottom <= 100 && it.left >= 0 && it.right <= w })
        assertTrue(strips[0].bottom < strips[1].top)
        assertEquals(emptyList<IntRect>(), PpOcrGeometry.strips(IntArray(w * h) { -1 }, w, h))
    }
}

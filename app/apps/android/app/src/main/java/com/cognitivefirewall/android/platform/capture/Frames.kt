package com.cognitivefirewall.android.platform.capture

import android.graphics.Bitmap
import android.media.Image
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import com.cognitivefirewall.android.core.pipeline.FrameHandle

/** In-memory frame. Never written to disk; recycled on [release]. */
class BitmapFrame(override val frameId: String, bitmap: Bitmap) : FrameHandle {
    @Volatile
    private var pixels: Bitmap? = bitmap

    /** Null after release. */
    val bitmap: Bitmap? get() = pixels

    @Synchronized
    override fun release() {
        pixels?.recycle()
        pixels = null
    }

    override fun toString(): String = "BitmapFrame($frameId)"
}

/** RGBA_8888 Image → Bitmap (row-stride aware) and a cheap blank/secure-frame check. */
internal object ImageFrames {
    fun toBitmap(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || image.width <= 0 || image.height <= 0) return null
        val rowPadding = rowStride - pixelStride * image.width
        val padded = createBitmap(image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888)
        return try {
            padded.copyPixelsFromBuffer(plane.buffer)
            if (rowPadding == 0) {
                padded
            } else {
                Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { if (it !== padded) padded.recycle() }
            }
        } catch (e: RuntimeException) {
            padded.recycle()
            null
        }
    }

    /**
     * FLAG_SECURE windows are expected to appear black in projection frames ([UNVERIFIED] per OEM). A
     * sparse luminance probe marks near-uniform black frames so they are never OCR'd.
     */
    fun looksBlank(bitmap: Bitmap, grid: Int = 8): Boolean {
        if (bitmap.width <= 0 || bitmap.height <= 0) return true
        for (gx in 0 until grid) for (gy in 0 until grid) {
            val x = (bitmap.width - 1) * gx / (grid - 1).coerceAtLeast(1)
            val y = (bitmap.height - 1) * gy / (grid - 1).coerceAtLeast(1)
            val c = bitmap[x, y]
            val luma = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
            if (luma > 8) return false
        }
        return true
    }
}

/**
 * Recording-mode frame identity ("frame-region hash"): a salted hash of a coarse, quantized
 * luminance grid of the frame (16 x 16 cells, 8 levels), computed only AFTER the frame gates allowed the read.
 * Scrolling or new content yields a new key, so the coordinator's dwell restarts. Never text; memory only. Pure.
 */
object FrameKeys {
    const val GRID: Int = 16

    fun keyOf(lumas: IntArray, salt: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        md.update(salt.toByteArray(Charsets.UTF_8))
        md.update(0)
        for (l in lumas) md.update((l.coerceIn(0, 255) shr 5).toByte())
        return "rf_" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(md.digest().copyOf(16))
    }

    /** GRID x GRID luminance samples of [bitmap] (cell centres). */
    fun lumas(bitmap: Bitmap): IntArray {
        val out = IntArray(GRID * GRID)
        if (bitmap.width <= 0 || bitmap.height <= 0) return out
        for (gy in 0 until GRID) for (gx in 0 until GRID) {
            val x = ((2 * gx + 1) * bitmap.width / (2 * GRID)).coerceIn(0, bitmap.width - 1)
            val y = ((2 * gy + 1) * bitmap.height / (2 * GRID)).coerceIn(0, bitmap.height - 1)
            val c = bitmap[x, y]
            out[gy * GRID + gx] = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
        }
        return out
    }
}

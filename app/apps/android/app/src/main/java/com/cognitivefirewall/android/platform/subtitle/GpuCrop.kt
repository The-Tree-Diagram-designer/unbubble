package com.cognitivefirewall.android.platform.subtitle

import android.graphics.Bitmap
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.SystemClock
import com.cognitivefirewall.android.platform.capture.ImageFrames
import com.cognitivefirewall.android.platform.capture.IntRect

/*
 * Shared subtitle capture: copy ONLY a region of the screenshot's HardwareBuffer to memory.
 *
 * The product (WindowScreenshotter) copies the whole window to a software bitmap and then crops it (about 10 MB per
 * 1080x2400 shot). Here the GPU draws just the region of the wrapped hardware bitmap into a small ImageReader surface
 * (HardwareRenderer + RenderNode, API 29+), and only those pixels are read back. Falls back to the whole-buffer copy when
 * the GPU path fails (counted). Arm thread only; memory only; nothing is stored.
 */
internal class GpuCrop {
    private val node = RenderNode("cf-subtitle-crop")
    private var reader: ImageReader? = null
    private var renderer: HardwareRenderer? = null
    private var w = 0
    private var h = 0

    /** [hardware] = Bitmap.wrapHardwareBuffer(screenshot); [r] in buffer pixels. Null when the GPU path failed. */
    fun crop(hardware: Bitmap, r: IntRect): Bitmap? = render(hardware, r, r.width, r.height)

    /** Region [r] scaled to [outW] x [outH] (a cheap thumbnail when smaller), read back. */
    fun render(hardware: Bitmap, r: IntRect, outW: Int, outH: Int): Bitmap? {
        if (r.isEmpty || outW <= 0 || outH <= 0) return null
        return try {
            ensure(outW, outH)
            val rd = reader ?: return null
            val ren = renderer ?: return null
            node.setPosition(0, 0, outW, outH)
            val canvas = node.beginRecording(outW, outH)
            try {
                canvas.scale(outW.toFloat() / r.width, outH.toFloat() / r.height)
                canvas.drawBitmap(hardware, -r.left.toFloat(), -r.top.toFloat(), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            } finally {
                node.endRecording()
            }
            ren.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            var image = rd.acquireLatestImage()
            val deadline = SystemClock.uptimeMillis() + 250
            while (image == null && SystemClock.uptimeMillis() < deadline) {
                Thread.sleep(2)
                image = rd.acquireLatestImage()
            }
            if (image == null) return null
            try {
                ImageFrames.toBitmap(image)
            } finally {
                image.close()
            }
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun ensure(width: Int, height: Int) {
        if (width == w && height == h && reader != null) return
        close()
        val rd = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2, HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
        val ren = HardwareRenderer()
        ren.setSurface(rd.surface)
        ren.setContentRoot(node)
        reader = rd
        renderer = ren
        w = width
        h = height
    }

    fun close() {
        try {
            renderer?.destroy()
        } catch (_: RuntimeException) {
        }
        try {
            reader?.close()
        } catch (_: RuntimeException) {
        }
        renderer = null
        reader = null
        w = 0
        h = 0
    }

    companion object {
        /** The product's way: copy the whole hardware bitmap, then cut the region (CPU fallback). */
        fun cpuCrop(hardware: Bitmap, r: IntRect): Bitmap? {
            val soft = hardware.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            return try {
                val c = Bitmap.createBitmap(soft, r.left, r.top, r.width, r.height)
                if (c !== soft) soft.recycle()
                c
            } catch (_: RuntimeException) {
                soft.recycle()
                null
            }
        }
    }
}

package com.cognitivefirewall.android.platform.manual

import android.content.ContentResolver
import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import com.cognitivefirewall.android.core.pipeline.OcrEngine
import com.cognitivefirewall.android.platform.capture.BitmapFrame
import com.cognitivefirewall.android.ui.model.ImageExtraction
import com.cognitivefirewall.android.ui.model.ImageFailure
import com.cognitivefirewall.android.ui.model.ImageRef
import com.cognitivefirewall.android.ui.model.ImageTextExtractor
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Which image Uris may be opened. Only `content://`, and never one served by a provider of THIS app:
 * the share target is exported, so another app could otherwise make us open (and later OCR and send)
 * content only we can read — a confused-deputy attack (our own providers are library init providers that
 * serve no files, so this is defense in depth).
 */
object ImageSourcePolicy {
    fun refusal(scheme: String?, providerOwnerPackage: String?, ownPackage: String): ImageFailure? = when {
        scheme != ContentResolver.SCHEME_CONTENT -> ImageFailure.UNSUPPORTED_SOURCE
        providerOwnerPackage != null && providerOwnerPackage == ownPackage -> ImageFailure.UNSUPPORTED_SOURCE
        else -> null
    }
}

/** A user-chosen (photo picker) or shared (ACTION_SEND EXTRA_STREAM) content Uri. Never logged. */
class UriImageRef(val uri: Uri) : ImageRef {
    override fun toString(): String = "UriImageRef(<opaque>)"
}

/**
 * Manual-image OCR: decodes ONE user-chosen image in memory (downsampled), runs the
 * app's on-device PP-OCR engine (platform/ocr/SharedOcr) on it, and recycles the pixels. Nothing is written to disk or
 * uploaded; only the recognized text is returned to the caller (the manual pipeline). Only content:// Uris are
 * accepted (a file:// Uri from another app is refused). Without a usable engine nothing is decoded: OCR_UNAVAILABLE.
 *
 * UNVERIFIED on a device: ImageDecoder behavior for every picker/provider, PP-OCR latency and dense-text quality.
 */
class AndroidImageTextExtractor(
    private val context: Context,
    private val ocr: () -> OcrEngine,
    private val ocrAvailable: () -> Boolean = { true },
    private val maxLongSide: Int = MAX_LONG_SIDE,
) : ImageTextExtractor {
    override suspend fun extract(image: ImageRef): ImageExtraction = withContext(Dispatchers.Default) {
        if (!ocrAvailable()) return@withContext ImageExtraction.Failed(ImageFailure.OCR_UNAVAILABLE)
        val uri = (image as? UriImageRef)?.uri ?: return@withContext ImageExtraction.Failed(ImageFailure.UNREADABLE)
        val owner = uri.authority?.let { authority ->
            try {
                context.packageManager.resolveContentProvider(authority, 0)?.packageName
            } catch (_: RuntimeException) {
                null
            }
        }
        ImageSourcePolicy.refusal(uri.scheme, owner, context.packageName)?.let { return@withContext ImageExtraction.Failed(it) }
        val resolver = context.contentResolver
        val type = try {
            resolver.getType(uri)
        } catch (_: RuntimeException) {
            null
        }
        if (type != null && !type.startsWith("image/")) return@withContext ImageExtraction.Failed(ImageFailure.NOT_AN_IMAGE)
        val bitmap = try {
            withContext(Dispatchers.IO) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                    // Software bitmap (readable by the recognizer), downsampled so a huge image cannot OOM.
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width
                    val h = info.size.height
                    val longSide = maxOf(w, h)
                    if (longSide > maxLongSide && w > 0 && h > 0) {
                        val scale = maxLongSide.toDouble() / longSide
                        decoder.setTargetSize(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            return@withContext ImageExtraction.Failed(ImageFailure.UNREADABLE)
        } catch (_: RuntimeException) {
            return@withContext ImageExtraction.Failed(ImageFailure.UNREADABLE)
        } catch (_: OutOfMemoryError) {
            return@withContext ImageExtraction.Failed(ImageFailure.UNREADABLE)
        }
        val frame = BitmapFrame("manual-image", bitmap)
        try {
            val result = ocr().recognize(frame)
                ?: return@withContext ImageExtraction.Failed(if (ocrAvailable()) ImageFailure.OCR_FAILED else ImageFailure.OCR_UNAVAILABLE)
            ImageExtraction.Text(result.text, result.quality)
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            ImageExtraction.Failed(ImageFailure.OCR_FAILED)
        } finally {
            frame.release()
        }
    }

    companion object {
        /** Long-side cap for decoding (2048 keeps memory bounded; the PP-OCR detector itself works at <= 960 px). */
        const val MAX_LONG_SIDE: Int = 2048
    }
}

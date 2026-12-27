package com.redisense.rediscan.feature.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.IOException

/** One page's native region decoder. All opening/decoding/closing runs off the UI thread. */
internal class ViewerRegionDecoder private constructor(private val decoder: BitmapRegionDecoder) {
    val width: Int = decoder.width
    val height: Int = decoder.height

    @Synchronized
    fun decode(region: ViewerRegion): Bitmap? {
        if (decoder.isRecycled || region.sampleSize < 1 || region.left < 0 || region.top < 0 ||
            region.right > width || region.bottom > height ||
            region.right <= region.left || region.bottom <= region.top) return null
        return try {
            // WebP/HEIF codecs round crop origins down to even pixels. Decode that exact
            // origin, then remove the extra row/column for caller-requested native crops.
            val left = region.left and -2
            val top = region.top and -2
            val decoded = decoder.decodeRegion(Rect(left, top, region.right, region.bottom),
                BitmapFactory.Options().apply {
                    inSampleSize = region.sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }) ?: return null
            if (left == region.left && top == region.top) decoded else {
                val x = (region.left - left) / region.sampleSize
                val y = (region.top - top) / region.sampleSize
                val w = ((region.right - region.left + region.sampleSize - 1L) / region.sampleSize).toInt()
                val h = ((region.bottom - region.top + region.sampleSize - 1L) / region.sampleSize).toInt()
                try {
                    Bitmap.createBitmap(decoded, x, y, minOf(w, decoded.width - x),
                        minOf(h, decoded.height - y)).also { if (it !== decoded) decoded.recycle() }
                } catch (error: Throwable) {
                    decoded.recycle()
                    throw error
                }
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    @Synchronized
    fun close() {
        if (!decoder.isRecycled) decoder.recycle()
    }

    companion object {
        @Suppress("DEPRECATION") // Boolean overload supports every app-supported Android version.
        fun open(context: Context, uri: Uri): ViewerRegionDecoder? {
            return try {
                // Coil applies EXIF transforms. Region coordinates must match those upright pixels;
                // transformed imports keep the bounded Coil path rather than overlaying wrong pixels.
                val orientation = context.contentResolver.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL)
                } ?: return null
                if (orientation != ExifInterface.ORIENTATION_NORMAL &&
                    orientation != ExifInterface.ORIENTATION_UNDEFINED) return null
                context.contentResolver.openFileDescriptor(uri, "r")?.use {
                    BitmapRegionDecoder.newInstance(it.fileDescriptor, false)?.let(::ViewerRegionDecoder)
                }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }
}

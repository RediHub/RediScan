package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import com.redisense.rediscan.core.imaging.NativeImaging
import java.nio.FloatBuffer
import kotlin.math.floor

/** Training-compatible warpPerspective sampling, including neutral127 border interpolation. */
internal object V2ModelPreprocessing {
    private const val SIZE = V2ModelGeometry.SIZE
    private const val MASK = V2ModelGeometry.MASK

    fun preprocess(bitmap: Bitmap, size: Int = SIZE): FloatBuffer =
        preprocess(bitmap, size, size)

    fun preprocess(bitmap: Bitmap, outWidth: Int, outHeight: Int): FloatBuffer {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return fromPixels(pixels, bitmap.width, bitmap.height, outWidth, outHeight)
    }

    /** Writes preprocessed NCHW RGB [0..1] floats directly into [target] without intermediate buffer allocation. */
    fun preprocessInto(bitmap: Bitmap, outWidth: Int, outHeight: Int, target: FloatBuffer) {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        fromPixelsInto(pixels, bitmap.width, bitmap.height, outWidth, outHeight, target)
    }

    /** Writes preprocessed NCHW RGB [0..1] floats directly into a flat [FloatArray] for LiteRT 2.x TensorBuffer. */
    fun preprocessIntoArray(bitmap: Bitmap, outWidth: Int, outHeight: Int, target: FloatArray) {
        val t = V2ModelGeometry.transform(bitmap.width, bitmap.height, outWidth, outHeight)
        val nativeOk = try {
            NativeImaging.preprocessV2Letterbox(
                bitmap, outWidth, outHeight, t.left.toFloat(), t.top.toFloat(), t.sx.toFloat(), t.sy.toFloat(), target,
            )
        } catch (_: UnsatisfiedLinkError) {
            false
        }
        if (nativeOk) return
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        fromPixelsIntoArray(pixels, bitmap.width, bitmap.height, outWidth, outHeight, target)
    }

    internal fun fromPixels(pixels: IntArray, width: Int, height: Int, size: Int = SIZE): FloatBuffer =
        fromPixels(pixels, width, height, size, size)

    internal fun fromPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        outWidth: Int,
        outHeight: Int,
    ): FloatBuffer {
        val result = FloatBuffer.allocate(3 * outWidth * outHeight)
        fromPixelsInto(pixels, width, height, outWidth, outHeight, result)
        return result
    }

    internal fun fromPixelsInto(
        pixels: IntArray,
        width: Int,
        height: Int,
        outWidth: Int,
        outHeight: Int,
        result: FloatBuffer,
    ) {
        require(width > 0 && height > 0 && outWidth > 0 && outHeight > 0 && pixels.size.toLong() == width.toLong() * height)
        val plane = outWidth * outHeight
        require(result.capacity() >= 3 * plane)
        val t = V2ModelGeometry.transform(width, height, outWidth, outHeight)
        fun pixel(x: Int, y: Int): Int = if (x in 0 until width && y in 0 until height)
            pixels[y * width + x] else 0xFF7F7F7F.toInt()
        for (y in 0 until outHeight) for (x in 0 until outWidth) {
            val sx = (x - t.left) / t.sx
            val sy = (y - t.top) / t.sy
            val x0 = floor(sx).toInt(); val y0 = floor(sy).toInt()
            val fx = sx - x0; val fy = sy - y0
            val c00 = pixel(x0, y0); val c10 = pixel(x0 + 1, y0)
            val c01 = pixel(x0, y0 + 1); val c11 = pixel(x0 + 1, y0 + 1)
            val index = y * outWidth + x
            for (channel in 0..2) {
                val shift = 16 - channel * 8
                val top = ((c00 shr shift) and 255) * (1 - fx) + ((c10 shr shift) and 255) * fx
                val bottom = ((c01 shr shift) and 255) * (1 - fx) + ((c11 shr shift) and 255) * fx
                val value = Math.rint(top * (1 - fy) + bottom * fy).toInt().coerceIn(0, 255)
                result.put(channel * plane + index, value / 255f)
            }
        }
    }

    internal fun fromPixelsIntoArray(
        pixels: IntArray,
        width: Int,
        height: Int,
        outWidth: Int,
        outHeight: Int,
        result: FloatArray,
    ) {
        require(width > 0 && height > 0 && outWidth > 0 && outHeight > 0 && pixels.size.toLong() == width.toLong() * height)
        val plane = outWidth * outHeight
        require(result.size >= 3 * plane)
        val t = V2ModelGeometry.transform(width, height, outWidth, outHeight)
        fun pixel(x: Int, y: Int): Int = if (x in 0 until width && y in 0 until height)
            pixels[y * width + x] else 0xFF7F7F7F.toInt()
        for (y in 0 until outHeight) for (x in 0 until outWidth) {
            val sx = (x - t.left) / t.sx
            val sy = (y - t.top) / t.sy
            val x0 = floor(sx).toInt(); val y0 = floor(sy).toInt()
            val fx = sx - x0; val fy = sy - y0
            val c00 = pixel(x0, y0); val c10 = pixel(x0 + 1, y0)
            val c01 = pixel(x0, y0 + 1); val c11 = pixel(x0 + 1, y0 + 1)
            val index = y * outWidth + x
            for (channel in 0..2) {
                val shift = 16 - channel * 8
                val top = ((c00 shr shift) and 255) * (1 - fx) + ((c10 shr shift) and 255) * fx
                val bottom = ((c01 shr shift) and 255) * (1 - fx) + ((c11 shr shift) and 255) * fx
                val value = Math.rint(top * (1 - fy) + bottom * fy).toInt().coerceIn(0, 255)
                result[channel * plane + index] = value / 255f
            }
        }
    }

    /** Remove letterbox padding before the existing source-aligned mask selector sees probabilities.
     * Grid endpoints map to source pixel endpoints, matching selector normalized coordinates.
     * Training masks use input origin/stride2 (not half-pixel resize coordinates).
     */
    internal fun sourceMask(
        probabilities: FloatArray,
        width: Int,
        height: Int,
        size: Int = SIZE,
        maskSize: Int = MASK,
    ): FloatArray = sourceMask(probabilities, width, height, size, size, maskSize, maskSize)

    internal fun sourceMask(
        probabilities: FloatArray,
        width: Int,
        height: Int,
        outWidth: Int,
        outHeight: Int,
        maskWidth: Int,
        maskHeight: Int,
    ): FloatArray {
        val plane = maskWidth * maskHeight
        require(probabilities.size == 3 * plane && probabilities.all { it.isFinite() && it in 0f..1f })
        val t = V2ModelGeometry.transform(width, height, outWidth, outHeight)
        val strideX = outWidth.toDouble() / maskWidth
        val strideY = outHeight.toDouble() / maskHeight
        val result = FloatArray(probabilities.size)
        for (y in 0 until maskHeight) for (x in 0 until maskWidth) {
            val gx = ((t.left + x.toDouble() / (maskWidth - 1) * (width - 1) * t.sx) / strideX).coerceIn(0.0, maskWidth - 1.0)
            val gy = ((t.top + y.toDouble() / (maskHeight - 1) * (height - 1) * t.sy) / strideY).coerceIn(0.0, maskHeight - 1.0)
            val x0 = floor(gx).toInt(); val x1 = (x0 + 1).coerceAtMost(maskWidth - 1)
            val y0 = floor(gy).toInt(); val y1 = (y0 + 1).coerceAtMost(maskHeight - 1)
            val fx = gx - x0; val fy = gy - y0
            for (channel in 0..2) {
                val base = channel * plane
                val top = probabilities[base + y0 * maskWidth + x0] * (1 - fx) + probabilities[base + y0 * maskWidth + x1] * fx
                val bottom = probabilities[base + y1 * maskWidth + x0] * (1 - fx) + probabilities[base + y1 * maskWidth + x1] * fx
                result[base + y * maskWidth + x] = (top * (1 - fy) + bottom * fy).toFloat().coerceIn(0f, 1f)
            }
        }
        return result
    }
}

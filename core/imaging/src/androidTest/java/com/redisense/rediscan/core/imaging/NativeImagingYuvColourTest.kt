package com.redisense.rediscan.core.imaging

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/** Synthetic buffers only: requires Android/JNI, but no camera or user image. */
@RunWith(AndroidJUnit4::class)
class NativeImagingYuvColourTest {
    private fun plane(samples: IntArray, width: Int, height: Int, row: Int, pixel: Int, prefix: Int = 3): ByteBuffer {
        val available = (height - 1) * row + (width - 1) * pixel + 1
        val buffer = ByteBuffer.allocateDirect(prefix + available + 4)
        for (i in 0 until buffer.capacity()) buffer.put(i, 0xEE.toByte())
        for (y in 0 until height) for (x in 0 until width) {
            buffer.put(prefix + y * row + x * pixel, samples[y * width + x].toByte())
        }
        buffer.position(prefix)
        buffer.limit(prefix + available)
        return buffer.slice()
    }

    @Test fun paddedPixelStridesAndSlicesRotateUprightWithoutSecondBitmap() {
        val width = 3
        val height = 2
        val values = intArrayOf(20, 40, 60, 80, 100, 120)
        val y = plane(values, width, height, row = 9, pixel = 2)
        val u = plane(intArrayOf(128, 128), 2, 1, row = 4, pixel = 2)
        val v = plane(intArrayOf(128, 128), 2, 1, row = 5, pixel = 2)
        for (rotation in listOf(0, 90, 180, 270)) {
            val swapped = rotation == 90 || rotation == 270
            val dst = Bitmap.createBitmap(if (swapped) height else width, if (swapped) width else height, Bitmap.Config.ARGB_8888)
            try {
                assertTrue(NativeImaging.yuv420ToBitmap(y, u, v, width, height, 9, 2, 4, 2, 5, 2, rotation, 601, true, dst))
                for (sy in 0 until height) for (sx in 0 until width) {
                    val (dx, dy) = when (rotation) {
                        90 -> height - 1 - sy to sx
                        180 -> width - 1 - sx to height - 1 - sy
                        270 -> sy to width - 1 - sx
                        else -> sx to sy
                    }
                    val gray = values[sy * width + sx]
                    assertEquals("rotation=$rotation source=$sx,$sy", Color.rgb(gray, gray, gray), dst.getPixel(dx, dy))
                }
            } finally { dst.recycle() }
        }
    }

    @Test fun independentlyStridedChromaPreservesColourAndMatrixRange() {
        // Reference rounded BT.601/709 RGB values for Y=100,Cb=90,Cr=180.
        val cases = listOf(
            Triple(601, false, intArrayOf(181, 70, 21)),
            Triple(709, false, intArrayOf(191, 78, 17)),
            Triple(601, true, intArrayOf(173, 76, 33)),
            Triple(709, true, intArrayOf(182, 83, 29)),
        )
        for ((matrix, fullRange, expected) in cases) {
            val dst = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            try {
                assertTrue(NativeImaging.yuv420ToBitmap(
                    plane(IntArray(16) { 100 }, 4, 4, 8, 1),
                    plane(IntArray(4) { 90 }, 2, 2, 7, 2),
                    plane(IntArray(4) { 180 }, 2, 2, 9, 3),
                    4, 4, 8, 1, 7, 2, 9, 3, 0, matrix, fullRange, dst,
                ))
                for (y in 0 until 4) for (x in 0 until 4) {
                    val actual = dst.getPixel(x, y)
                    assertEquals(expected[0], Color.red(actual))
                    assertEquals(expected[1], Color.green(actual))
                    assertEquals(expected[2], Color.blue(actual))
                    assertEquals(255, Color.alpha(actual))
                }
            } finally { dst.recycle() }
        }
    }

    @Test fun limitedRangeBlackWhiteAndTruncationAreHandled() {
        val dst = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val y = plane(intArrayOf(16, 235, 0, 255), 2, 2, 2, 1)
        val u = plane(intArrayOf(128), 1, 1, 1, 1)
        val v = plane(intArrayOf(128), 1, 1, 1, 1)
        try {
            assertTrue(NativeImaging.yuv420ToBitmap(y, u, v, 2, 2, 2, 1, 1, 1, 1, 1, 0, 601, false, dst))
            assertEquals(Color.BLACK, dst.getPixel(0, 0))
            assertEquals(Color.WHITE, dst.getPixel(1, 0))
            assertEquals(Color.BLACK, dst.getPixel(0, 1))
            assertEquals(Color.WHITE, dst.getPixel(1, 1))
            val shortY = y.duplicate().apply { limit(3) }.slice()
            assertFalse(NativeImaging.yuv420ToBitmap(shortY, u, v, 2, 2, 2, 1, 1, 1, 1, 1, 0, 601, false, dst))
            assertFalse(NativeImaging.yuv420ToBitmap(y, u, v, 2, 2, 2, 1, 1, 1, 1, 1, 0, 2020, false, dst))
        } finally { dst.recycle() }
    }
}

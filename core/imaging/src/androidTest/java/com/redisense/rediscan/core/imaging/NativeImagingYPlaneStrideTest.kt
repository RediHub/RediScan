package com.redisense.rediscan.core.imaging

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/**
 * Real-device instrumented test — proves the native Y-plane wrap
 * (`wrapYPlane`, used by every ImageAnalysis-frame consumer starting with
 * quad detection) respects `rowStride != width`. SPEC.md §5 calls a stride
 * mixup "the single most common bug in this file" — hardware pads rows, and
 * feeding `width` as the Mat step instead of the real `rowStride` produces a
 * sheared image and garbage downstream results. This is the Batch-2 gate,
 * same seriousness as Batch 1's NativeImagingWarpTest.
 *
 * Buffer content is `(r*31 + c*17) % 256` — deliberately diagonal, not a
 * pure horizontal or vertical gradient, so a bug that swaps row/col stride
 * handling can't accidentally still pass. Padding columns are filled with a
 * sentinel that never appears in real data; if it shows up in the packed
 * output, padding leaked into row data.
 */
@RunWith(AndroidJUnit4::class)
class NativeImagingYPlaneStrideTest {

    private companion object {
        const val PADDING_SENTINEL = 0xFF.toByte()
    }

    private fun expectedValue(r: Int, c: Int): Byte = ((r * 31 + c * 17) % 256).toByte()

    private fun buildPaddedPlane(width: Int, height: Int, rowStride: Int): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(rowStride * height)
        for (r in 0 until height) {
            for (c in 0 until rowStride) {
                val value = if (c < width) expectedValue(r, c) else PADDING_SENTINEL
                buffer.put(r * rowStride + c, value)
            }
        }
        buffer.rewind()
        return buffer
    }

    private fun assertUnpaddedMatches(packed: ByteArray, width: Int, height: Int) {
        assertEquals("packed length", width * height, packed.size)
        for (r in 0 until height) {
            for (c in 0 until width) {
                val expected = expectedValue(r, c)
                val actual = packed[r * width + c]
                assertEquals(
                    "pixel ($r,$c): expected $expected, got $actual — stride mishandled " +
                        "(check ptr + r*rowStride + c, not ptr + r*width + c)",
                    expected,
                    actual,
                )
            }
        }
    }

    @Test
    fun debugCopyGrayPlane_handlesPaddedStride_noShear() {
        val width = 641 // odd, forces real alignment padding
        val height = 480
        val rowStride = 768 // > width

        val buffer = buildPaddedPlane(width, height, rowStride)
        val packed = NativeImaging.debugCopyGrayPlane(buffer, width, height, rowStride)

        assertUnpaddedMatches(packed, width, height)
    }

    @Test
    fun debugCopyGrayPlane_handlesUnpaddedStride_regressionGuard() {
        val width = 320
        val height = 240
        val rowStride = width // no padding

        val buffer = buildPaddedPlane(width, height, rowStride)
        val packed = NativeImaging.debugCopyGrayPlane(buffer, width, height, rowStride)

        assertUnpaddedMatches(packed, width, height)
    }
}

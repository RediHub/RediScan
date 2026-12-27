package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StagedImageIOTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writeReadDimensionsAndSampledPixelsRoundTripExact() {
        val width = 120
        val height = 80
        val pixels = IntArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            (0xFF shl 24) or ((x * 2) shl 16) or ((y * 3) shl 8) or ((x + y) and 0xFF)
        }
        val file = tempFolder.newFile("capture_test.rgba")

        StagedImageIO.writeStagedRgbaRows(width, height, file) { y, row ->
            System.arraycopy(pixels, y * width, row, 0, width)
        }

        val dims = StagedImageIO.readStagedDimensions(file)
        assertEquals(width to height, dims)

        // Full-res round-trip via step = 1
        val full = StagedImageIO.decodeStagedSampledPixels(file, maxDimension = 120)
        assertNotNull(full)
        assertEquals(width, full!!.first)
        assertEquals(height, full.second)
        assertArrayEquals(pixels, full.third)

        // Strided downsampled round-trip (120 / 40 = step 3 -> 40 x 27)
        val sampled = StagedImageIO.decodeStagedSampledPixels(file, maxDimension = 40)
        assertNotNull(sampled)
        assertEquals(40, sampled!!.first)
        assertEquals(27, sampled.second)
        assertEquals(pixels[0], sampled.third[0])
        assertEquals(pixels[3 * width + 3], sampled.third[40 + 1])
    }
}

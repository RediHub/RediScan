package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.storage.StoredImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class ImageEncoder1BitPngTest {
    @Test
    fun encode1BitPngProducesValid1BitGrayscaleChunksAndTinyOutput() {
        val width = 1024
        val height = 1024
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val pixels = IntArray(width * height) { idx ->
            val y = idx / width
            val x = idx % width
            if (y % 40 in 10..18 && x in 80 until 920) black else white
        }

        val png = ImageEncoder.encode1BitPng(pixels, width, height)

        assertEquals(StoredImageFormat.PNG, StoredImageFormat.detect(png))
        val buf = ByteBuffer.wrap(png)
        // Skip 8-byte PNG signature
        buf.position(8)
        val ihdrLen = buf.getInt()
        assertEquals(13, ihdrLen)
        val ihdrType = ByteArray(4).also { buf.get(it) }
        assertEquals("IHDR", String(ihdrType, Charsets.US_ASCII))
        assertEquals(width, buf.getInt())
        assertEquals(height, buf.getInt())
        assertEquals(1, buf.get().toInt()) // bit depth = 1
        assertEquals(0, buf.get().toInt()) // color type = 0 (grayscale)

        // Ends with 12-byte IEND chunk (length=0, "IEND", CRC=AE426082)
        val iendType = String(png, png.size - 8, 4, Charsets.US_ASCII)
        assertEquals("IEND", iendType)

        // 1024x1024 32-bit RGBA is 4 MB; 1-bit compressed PNG on B&W document pattern should be < 5 KB
        assertTrue("Expected < 5000 bytes, got ${png.size}", png.size < 5000)
    }
}

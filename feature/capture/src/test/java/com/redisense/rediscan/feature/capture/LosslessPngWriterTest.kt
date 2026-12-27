package com.redisense.rediscan.feature.capture

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.Random
import java.util.zip.CRC32
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Test

class LosslessPngWriterTest {
    @Test fun pixelsRoundTripExactly() {
        val random = Random(42)
        for ((width, height) in listOf(1 to 1, 1 to 17, 17 to 1, 319 to 257, 1024 to 513)) {
            val pixels = IntArray(width * height) { random.nextInt() or -0x1000000 }
            val bytes = encode(width, height, pixels)
            val decoded = ImageIO.read(ByteArrayInputStream(bytes))
            assertEquals(width, decoded.width)
            assertEquals(height, decoded.height)
            assertArrayEquals(pixels, decoded.getRGB(0, 0, width, height, null, 0, width))
            verifyChunks(bytes)
        }
    }

    @Test fun flatBlackWhiteAndColourRoundTrip() {
        for (colour in intArrayOf(-1, -0x1000000, -0xff0100, -0x10000, -0xffff01)) {
            val pixels = IntArray(123 * 257) { colour }
            val decoded = ImageIO.read(ByteArrayInputStream(encode(123, 257, pixels)))
            assertArrayEquals(pixels, decoded.getRGB(0, 0, 123, 257, null, 0, 123))
        }
    }

    @Test fun alphaIsNotSilentlyDiscarded() {
        assertThrows(IllegalArgumentException::class.java) { encode(1, 1, intArrayOf(0x12345678)) }
    }

    @Test fun dimensionsBoundedBeforeAllocating() {
        for ((width, height) in listOf(0 to 1, 1 to 0, -1 to 1, 16320 to 12240, Int.MAX_VALUE to 2)) {
            assertThrows(IllegalArgumentException::class.java) {
                LosslessPngWriter.write(width, height, ByteArrayOutputStream()) { _, _ -> fail("Must not read rows") }
            }
        }
    }

    @Test fun rowFailurePropagatesWithoutClosingCallerStream() {
        var closed = false
        val stream = object : ByteArrayOutputStream() { override fun close() { closed = true } }
        assertThrows(IllegalStateException::class.java) {
            LosslessPngWriter.write(10, 10, stream) { y, row ->
                if (y == 5) error("cancelled")
                row.fill(-1)
            }
        }
        assertFalse(closed)
    }

    private fun encode(width: Int, height: Int, pixels: IntArray): ByteArray = ByteArrayOutputStream().use { stream ->
        LosslessPngWriter.write(width, height, stream) { y, row ->
            pixels.copyInto(row, 0, y * width, (y + 1) * width)
        }
        stream.toByteArray()
    }

    private fun verifyChunks(bytes: ByteArray) {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val signature = ByteArray(8).also { input.readFully(it) }
        assertArrayEquals(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10), signature)
        val types = mutableListOf<String>()
        while (input.available() > 0) {
            val size = input.readInt()
            val type = ByteArray(4).also { input.readFully(it) }
            val data = ByteArray(size).also { input.readFully(it) }
            val crc = CRC32().apply { update(type); update(data) }.value.toInt()
            assertEquals(crc, input.readInt())
            types += type.toString(Charsets.US_ASCII)
        }
        assertEquals("IHDR", types.first())
        assertTrue("sRGB" in types)
        assertTrue("IDAT" in types)
        assertEquals("IEND", types.last())
    }
}

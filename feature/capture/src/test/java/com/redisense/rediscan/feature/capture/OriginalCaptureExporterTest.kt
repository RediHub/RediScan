package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CancellationException

class OriginalCaptureExporterTest {
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

    @Test fun detectsActualPngAndJpegBytes() {
        assertEquals(OriginalCaptureFormat("png", "image/png"), originalCaptureFormat(png, png.size))
        assertEquals(OriginalCaptureFormat("jpg", "image/jpeg"),
            originalCaptureFormat(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()), 3))
    }

    @Test fun rejectsEmptyTruncatedAndUnrecognizedHeaders() {
        assertThrows(IllegalStateException::class.java) { originalCaptureFormat(ByteArray(12), 0) }
        assertThrows(IllegalStateException::class.java) { originalCaptureFormat(png, 7) }
        val corrupt = png.clone().also { it[3] = 0 }
        assertThrows(IllegalStateException::class.java) { originalCaptureFormat(corrupt, corrupt.size) }
    }

    @Test fun copiesLargePngAndJpegExactlyAcrossBufferBoundaries() {
        for (signature in listOf(png, byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()))) {
            val bytes = ByteArray(3 * 64 * 1024 + 317) { ((it * 71 + 13) % 256).toByte() }
            signature.copyInto(bytes)
            val header = bytes.copyOfRange(0, 12)
            val output = ByteArrayOutputStream()
            val copied = copyOriginalCaptureBytes(ByteArrayInputStream(bytes, 12, bytes.size - 12), output, header, 12)
            assertEquals(bytes.size.toLong(), copied)
            assertArrayEquals(bytes, output.toByteArray())
        }
    }

    @Test fun handlesShortReadsWithoutDroppingOrDuplicatingBytes() {
        val bytes = ByteArray(1773) { it.toByte() }
        png.copyInto(bytes)
        val input = object : ByteArrayInputStream(bytes, 12, bytes.size - 12) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(length, 7))
        }
        val output = ByteArrayOutputStream()
        assertEquals(bytes.size.toLong(), copyOriginalCaptureBytes(input, output, bytes.copyOf(12), 12))
        assertArrayEquals(bytes, output.toByteArray())
    }

    @Test fun cancellationStopsBeforeWritingMoreChunks() {
        val bytes = ByteArray(200_000) { it.toByte() }
        val output = ByteArrayOutputStream()
        var checks = 0
        assertThrows(CancellationException::class.java) {
            copyOriginalCaptureBytes(ByteArrayInputStream(bytes, 12, bytes.size - 12), output, bytes.copyOf(12), 12) {
                if (++checks == 3) throw CancellationException("cancelled")
            }
        }
        assertEquals(12 + 64 * 1024, output.size())
    }

    @Test fun failedDestinationIsNotReportedAsSuccessfulCopy() {
        val output = object : OutputStream() {
            override fun write(value: Int) { throw IOException("disk full") }
        }
        assertThrows(IOException::class.java) { copyOriginalCaptureBytes(ByteArrayInputStream(png), output, png, png.size) }
    }
}

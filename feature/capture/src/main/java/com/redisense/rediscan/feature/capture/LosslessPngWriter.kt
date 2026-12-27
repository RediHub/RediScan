package com.redisense.rediscan.feature.capture

import java.io.DataOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Streaming, lossless 8-bit sRGB PNG for opaque camera pixels. Android's PNG compressor
 * ignores the quality argument, so temporary staging needs an explicit speed-first codec.
 * SUB filtering and zlib level 1 change only compression, not a single pixel. Scratch
 * storage is one ARGB row, one filtered RGB row, and a bounded compressed-data chunk.
 */
internal object LosslessPngWriter {
    fun write(width: Int, height: Int, output: OutputStream, readRow: (Int, IntArray) -> Unit) {
        require(width > 0 && height > 0 && width.toLong() * height <= MAX_JPEG_FREE_CAPTURE_PIXELS)
        val stream = DataOutputStream(output)
        stream.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        val header = byteArrayOf(
            (width ushr 24).toByte(), (width ushr 16).toByte(), (width ushr 8).toByte(), width.toByte(),
            (height ushr 24).toByte(), (height ushr 16).toByte(), (height ushr 8).toByte(), height.toByte(),
            8, 2, 0, 0, 0,
        )
        chunk(stream, "IHDR", header, header.size)
        chunk(stream, "sRGB", byteArrayOf(0), 1)
        val pixels = IntArray(width)
        val row = ByteArray(Math.addExact(Math.multiplyExact(width, 3), 1))
        val compressed = ByteArray(64 * 1024)
        val deflater = Deflater(Deflater.BEST_SPEED)
        try {
            for (y in 0 until height) {
                readRow(y, pixels)
                row[0] = 1 // PNG SUB: each channel minus the same channel of the previous pixel.
                var previousRed = 0
                var previousGreen = 0
                var previousBlue = 0
                for (x in pixels.indices) {
                    val pixel = pixels[x]
                    require(pixel ushr 24 == 255) { "Capture staging requires opaque pixels" }
                    val red = (pixel ushr 16) and 255
                    val green = (pixel ushr 8) and 255
                    val blue = pixel and 255
                    val offset = x * 3 + 1
                    row[offset] = (red - previousRed).toByte()
                    row[offset + 1] = (green - previousGreen).toByte()
                    row[offset + 2] = (blue - previousBlue).toByte()
                    previousRed = red
                    previousGreen = green
                    previousBlue = blue
                }
                deflater.setInput(row)
                while (!deflater.needsInput()) {
                    val count = deflater.deflate(compressed)
                    if (count > 0) chunk(stream, "IDAT", compressed, count)
                }
            }
            deflater.finish()
            while (!deflater.finished()) {
                val count = deflater.deflate(compressed)
                check(count > 0) { "PNG compression stalled" }
                chunk(stream, "IDAT", compressed, count)
            }
            chunk(stream, "IEND", byteArrayOf(), 0)
            stream.flush()
        } finally {
            deflater.end()
        }
    }

    private fun chunk(output: DataOutputStream, type: String, bytes: ByteArray, count: Int) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(typeBytes)
            update(bytes, 0, count)
        }
        output.writeInt(count)
        output.write(typeBytes)
        output.write(bytes, 0, count)
        output.writeInt(crc.value.toInt())
    }
}

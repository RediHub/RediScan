package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Fast, lossless raw `.rgba` staging I/O with transparent fallback to PNG/JPEG/HEIC.
 *
 * Binary layout:
 *  - Bytes 0..3: ASCII magic `"RIMG"`
 *  - Bytes 4..7: little-endian `width` (Int)
 *  - Bytes 8..11: little-endian `height` (Int)
 *  - Bytes 12..: `width * height * 4` raw `ARGB_8888` (RGBA byte-order) pixel bytes.
 */
internal object StagedImageIO {
    private val MAGIC = byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'M'.code.toByte(), 'G'.code.toByte())
    private const val HEADER_BYTES = 12
    private const val DIRECT_BUFFER_MAX_PIXELS = 16_000_000L

    fun isStagedRgba(file: File): Boolean {
        if (file.extension.equals("rgba", ignoreCase = true)) return true
        if (!file.isFile || file.length() < HEADER_BYTES) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val hdr = ByteArray(4)
                raf.readFully(hdr)
                hdr.contentEquals(MAGIC)
            }
        }.getOrDefault(false)
    }

    fun writeStagedRgba(bitmap: Bitmap, target: File): File {
        check(!bitmap.isRecycled) { "Staged bitmap was recycled" }
        val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        try {
            val w = argb.width
            val h = argb.height
            val parent = requireNotNull(target.absoluteFile.parentFile)
            check(parent.isDirectory || parent.mkdirs()) { "Cannot create staging directory" }
            val temp = File.createTempFile("staged-", ".rgba.part", parent)
            try {
                FileOutputStream(temp).use { fos ->
                    val channel = fos.channel
                    writeHeader(channel, w, h)
                    val totalPixels = w.toLong() * h
                    if (totalPixels <= DIRECT_BUFFER_MAX_PIXELS) {
                        val buf = ByteBuffer.allocateDirect((totalPixels * 4L).toInt())
                        argb.copyPixelsToBuffer(buf)
                        buf.flip()
                        while (buf.hasRemaining()) channel.write(buf)
                    } else {
                        val rowInts = IntArray(w)
                        val rowBuf = ByteBuffer.allocateDirect(w * 4)
                        for (y in 0 until h) {
                            argb.getPixels(rowInts, 0, w, 0, y, w, 1)
                            argbIntsToRgbaBytes(rowInts, rowBuf)
                            while (rowBuf.hasRemaining()) channel.write(rowBuf)
                        }
                    }
                }
                if (target.exists()) target.delete()
                check(temp.renameTo(target)) { "Cannot publish staged .rgba file $target" }
                return target
            } finally {
                temp.delete()
            }
        } finally {
            if (argb !== bitmap && !argb.isRecycled) argb.recycle()
        }
    }

    /** Pure-JVM helper for writing raw ARGB pixel ints as `.rgba` (also used by row-streaming & tests). */
    internal fun writeStagedRgbaRows(
        width: Int,
        height: Int,
        target: File,
        readRow: (y: Int, rowInts: IntArray) -> Unit,
    ): File {
        require(width > 0 && height > 0)
        val parent = requireNotNull(target.absoluteFile.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "Cannot create staging directory" }
        val temp = File.createTempFile("staged-", ".rgba.part", parent)
        try {
            FileOutputStream(temp).use { fos ->
                val channel = fos.channel
                writeHeader(channel, width, height)
                val rowInts = IntArray(width)
                val rowBuf = ByteBuffer.allocate(width * 4)
                for (y in 0 until height) {
                    readRow(y, rowInts)
                    argbIntsToRgbaBytes(rowInts, rowBuf)
                    while (rowBuf.hasRemaining()) channel.write(rowBuf)
                }
            }
            if (target.exists()) target.delete()
            check(temp.renameTo(target)) { "Cannot publish staged .rgba file $target" }
            return target
        } finally {
            temp.delete()
        }
    }

    fun readStagedDimensions(file: File): Pair<Int, Int>? {
        if (!file.isFile || file.length() < 4L) return null
        readRgbaHeader(file)?.let { return it }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        return if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
    }

    fun decodeStagedFull(file: File): Bitmap? {
        val header = readRgbaHeader(file)
        if (header != null) {
            val (w, h) = header
            val expectedSize = HEADER_BYTES + w.toLong() * h * 4L
            if (file.length() < expectedSize) return null
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            RandomAccessFile(file, "r").use { raf ->
                val channel = raf.channel
                channel.position(HEADER_BYTES.toLong())
                val totalPixels = w.toLong() * h
                if (totalPixels <= DIRECT_BUFFER_MAX_PIXELS) {
                    val buf = ByteBuffer.allocateDirect((totalPixels * 4L).toInt())
                    readFully(channel, buf)
                    buf.flip()
                    out.copyPixelsFromBuffer(buf)
                } else {
                    val rowBuf = ByteBuffer.allocate(w * 4)
                    val rowInts = IntArray(w)
                    for (y in 0 until h) {
                        rowBuf.clear()
                        readFully(channel, rowBuf)
                        rgbaBytesToArgbInts(rowBuf.array(), rowInts, w, step = 1)
                        out.setPixels(rowInts, 0, w, 0, y, w, 1)
                    }
                }
            }
            return out
        }
        return BitmapFactory.decodeFile(
            file.path,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
        )
    }

    fun decodeStagedSampled(file: File, maxDimension: Int): Bitmap? {
        require(maxDimension > 0)
        val header = readRgbaHeader(file)
        if (header != null) {
            val (w, h) = header
            val expectedSize = HEADER_BYTES + w.toLong() * h * 4L
            if (file.length() < expectedSize) return null
            val step = maxOf(1, maxOf(w, h) / maxDimension)
            if (step == 1) return decodeStagedFull(file)
            val outW = (w + step - 1) / step
            val outH = (h + step - 1) / step
            val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val rowBuf = ByteBuffer.allocate(w * 4)
            val rowInts = IntArray(outW)
            RandomAccessFile(file, "r").use { raf ->
                val channel = raf.channel
                val rowStrideBytes = w.toLong() * 4L
                for (oy in 0 until outH) {
                    val sy = oy * step
                    channel.position(HEADER_BYTES + sy * rowStrideBytes)
                    rowBuf.clear()
                    readFully(channel, rowBuf)
                    rgbaBytesToArgbInts(rowBuf.array(), rowInts, outW, step)
                    out.setPixels(rowInts, 0, outW, 0, oy, outW, 1)
                }
            }
            return out
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxDimension || bounds.outHeight / (sample * 2) >= maxDimension) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(
            file.path,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        )
    }

    /** Pure-JVM sampled pixel reader for unit testing `.rgba` without Android `Bitmap`. */
    internal fun decodeStagedSampledPixels(file: File, maxDimension: Int): Triple<Int, Int, IntArray>? {
        val (w, h) = readRgbaHeader(file) ?: return null
        val step = maxOf(1, maxOf(w, h) / maxDimension)
        val outW = (w + step - 1) / step
        val outH = (h + step - 1) / step
        val pixels = IntArray(outW * outH)
        val rowBuf = ByteBuffer.allocate(w * 4)
        val rowInts = IntArray(outW)
        RandomAccessFile(file, "r").use { raf ->
            val channel = raf.channel
            val rowStrideBytes = w.toLong() * 4L
            for (oy in 0 until outH) {
                val sy = oy * step
                channel.position(HEADER_BYTES + sy * rowStrideBytes)
                rowBuf.clear()
                readFully(channel, rowBuf)
                rgbaBytesToArgbInts(rowBuf.array(), rowInts, outW, step)
                System.arraycopy(rowInts, 0, pixels, oy * outW, outW)
            }
        }
        return Triple(outW, outH, pixels)
    }

    private fun readRgbaHeader(file: File): Pair<Int, Int>? {
        if (!file.isFile || file.length() < HEADER_BYTES) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val hdr = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                raf.readFully(hdr.array())
                val arr = hdr.array()
                if (arr[0] != MAGIC[0] || arr[1] != MAGIC[1] || arr[2] != MAGIC[2] || arr[3] != MAGIC[3]) {
                    return null
                }
                hdr.position(4)
                val w = hdr.int
                val h = hdr.int
                if (w > 0 && h > 0) w to h else null
            }
        }.getOrNull()
    }

    private fun writeHeader(channel: FileChannel, width: Int, height: Int) {
        val hdr = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put(MAGIC)
        hdr.putInt(width)
        hdr.putInt(height)
        hdr.flip()
        while (hdr.hasRemaining()) channel.write(hdr)
    }

    private fun readFully(channel: FileChannel, buf: ByteBuffer) {
        while (buf.hasRemaining()) {
            if (channel.read(buf) < 0) error("Unexpected EOF reading staged .rgba")
        }
    }

    private fun argbIntsToRgbaBytes(rowInts: IntArray, out: ByteBuffer) {
        out.clear()
        val arr = if (out.hasArray()) out.array() else null
        if (arr != null) {
            var bi = 0
            for (c in rowInts) {
                arr[bi++] = ((c ushr 16) and 0xFF).toByte()
                arr[bi++] = ((c ushr 8) and 0xFF).toByte()
                arr[bi++] = (c and 0xFF).toByte()
                arr[bi++] = ((c ushr 24) and 0xFF).toByte()
            }
            out.limit(rowInts.size * 4)
        } else {
            for (c in rowInts) {
                out.put(((c ushr 16) and 0xFF).toByte())
                out.put(((c ushr 8) and 0xFF).toByte())
                out.put((c and 0xFF).toByte())
                out.put(((c ushr 24) and 0xFF).toByte())
            }
            out.flip()
        }
    }

    private fun rgbaBytesToArgbInts(bytes: ByteArray, out: IntArray, count: Int, step: Int) {
        val byteStep = step * 4
        var bi = 0
        for (i in 0 until count) {
            val r = bytes[bi].toInt() and 0xFF
            val g = bytes[bi + 1].toInt() and 0xFF
            val b = bytes[bi + 2].toInt() and 0xFF
            val a = bytes[bi + 3].toInt() and 0xFF
            out[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            bi += byteStep
        }
    }
}

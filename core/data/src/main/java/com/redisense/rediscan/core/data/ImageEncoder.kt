package com.redisense.rediscan.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.util.Log
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.heifwriter.HeifWriter
import com.redisense.rediscan.core.imaging.EnhanceMode
import com.redisense.rediscan.core.imaging.NativeImaging
import com.redisense.rediscan.core.storage.StoredImageFormat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import javax.inject.Inject
import javax.inject.Singleton

internal fun shouldStopPreEosTileDrain(
    nowNs: Long,
    deadlineNs: Long,
    lastProgressNs: Long,
    idleTimeoutNs: Long = 250_000_000L,
): Boolean = nowNs >= deadlineNs || (nowNs - lastProgressNs) >= idleTimeoutNs

data class EncodedImage(val bytes: ByteArray, val format: StoredImageFormat)

/** Invoke off Main. A real HEIF container, not JPEG bytes under a different extension. */
@Singleton
class ImageEncoder @Inject constructor(@ApplicationContext private val context: Context) {
    private val _notice = MutableStateFlow<String?>(null)
    val notice = _notice.asStateFlow()
    private val heicLock = Any()
    @Volatile
    private var lastUsedHevcEncoder: String? = null
    private data class HeicEncoderChoice(
        val primaryHeifWriterCodec: MediaCodecInfo?,
        val hwHevcGridCodec: MediaCodecInfo?,
        val swFallbackCodec: MediaCodecInfo?,
    )

    private val encoderChoice: HeicEncoderChoice by lazy {
        if (Build.VERSION.SDK_INT < 28) {
            return@lazy HeicEncoderChoice(null, null, null)
        }
        val encoders = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
                it.isEncoder && !it.name.endsWith(".secure", ignoreCase = true)
            }
        }.getOrDefault(emptyList())

        fun isHw(info: MediaCodecInfo): Boolean =
            Build.VERSION.SDK_INT >= 29 && info.isHardwareAccelerated

        fun supportsCq(info: MediaCodecInfo, mime: String): Boolean = runCatching {
            info.getCapabilitiesForType(mime).encoderCapabilities
                ?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CQ) == true
        }.getOrDefault(false)

        val hwHeic = encoders.firstOrNull { info ->
            isHw(info) && info.supportedTypes.any { it.equals("image/vnd.android.heic", true) }
        }
        val hwHevcCq = encoders.firstOrNull { info ->
            isHw(info) && info.supportedTypes.any { t ->
                t.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) && supportsCq(info, t)
            }
        }
        val primaryHwHeif = hwHeic ?: hwHevcCq
        val hwHevcGrid = if (primaryHwHeif == null && Build.VERSION.SDK_INT >= 29) {
            encoders.firstOrNull { info ->
                isHw(info) && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) }
            }
        } else null

        val swFallback = encoders.firstOrNull { info ->
            info.supportedTypes.any { it.equals("image/vnd.android.heic", true) }
        } ?: encoders.firstOrNull { info ->
            info.supportedTypes.any { t ->
                t.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) && supportsCq(info, t)
            }
        } ?: encoders.firstOrNull { info ->
            info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) }
        }

        HeicEncoderChoice(
            primaryHeifWriterCodec = primaryHwHeif,
            hwHevcGridCodec = hwHevcGrid,
            swFallbackCodec = swFallback,
        )
    }

    val supportsHeic: Boolean by lazy {
        Build.VERSION.SDK_INT >= 28 && (
            encoderChoice.primaryHeifWriterCodec != null ||
                encoderChoice.hwHevcGridCodec != null ||
                encoderChoice.swFallbackCodec?.let { info ->
                    info.supportedTypes.any { t ->
                        t.equals("image/vnd.android.heic", true) ||
                            (t.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) && runCatching {
                                info.getCapabilitiesForType(t).encoderCapabilities
                                    ?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CQ) == true
                            }.getOrDefault(false))
                    }
                } == true
            )
    }

    fun defaultQualityFor(format: StoredImageFormat): Int = when (format) {
        StoredImageFormat.HEIC -> HEIC_QUALITY
        StoredImageFormat.JPEG, StoredImageFormat.PNG -> JPEG_QUALITY
    }

    fun describeHevcEncoder(): String = lastUsedHevcEncoder ?: runCatching {
        val choice = encoderChoice
        choice.primaryHeifWriterCodec?.let { return@runCatching "${it.name}, HW" }
        choice.hwHevcGridCodec?.let { return@runCatching "${it.name}, HW (HEVC grid)" }
        val fallback = choice.swFallbackCodec ?: return@runCatching "unavailable"
        val hwSw = if (Build.VERSION.SDK_INT >= 29) {
            if (fallback.isHardwareAccelerated) "HW" else "SW"
        } else "API<29"
        "${fallback.name}, $hwSw"
    }.getOrDefault("unavailable")

    fun encode(
        bitmap: Bitmap,
        format: StoredImageFormat,
        quality: Int = defaultQualityFor(format),
        enhanceMode: EnhanceMode = EnhanceMode.ORIGINAL,
        allowJpegFallback: Boolean = true,
    ): EncodedImage {
        if (enhanceMode == EnhanceMode.BLACK_AND_WHITE) {
            return EncodedImage(encode1BitPng(bitmap), StoredImageFormat.PNG)
        }
        if (format == StoredImageFormat.PNG) {
            return EncodedImage(png(bitmap), StoredImageFormat.PNG)
        }
        if (format == StoredImageFormat.JPEG) {
            val bytes = if (enhanceMode == EnhanceMode.GRAYSCALE) {
                NativeImaging.encodeGrayscaleJpeg(bitmap, quality) ?: jpeg(bitmap, quality)
            } else {
                jpeg(bitmap, quality)
            }
            return EncodedImage(bytes, format)
        }
        try {
            if (Build.VERSION.SDK_INT < 28 || !supportsHeic) error("This device does not expose a compatible HEIC encoder")
            val file = File.createTempFile("rediscan_encode_", ".heic", context.cacheDir)
            try {
                // Avoid competing hardware encoder sessions during concurrent import/export.
                val bytes = synchronized(heicLock) {
                    val hwGridCodec = if (Build.VERSION.SDK_INT >= 29 && encoderChoice.primaryHeifWriterCodec == null) {
                        encoderChoice.hwHevcGridCodec
                    } else null

                    if (hwGridCodec != null && Build.VERSION.SDK_INT >= 29) {
                        val hwResult = runCatching {
                            encodeHeicWithHwHevc(bitmap, quality, file, hwGridCodec)
                            readAndValidateHeic(file, bitmap.width, bitmap.height)
                        }
                        if (hwResult.isSuccess) {
                            lastUsedHevcEncoder = "${hwGridCodec.name}, HW (HEVC grid)"
                            return@synchronized hwResult.getOrThrow()
                        }
                        Log.w(TAG, "HW HEVC grid encode failed (${hwResult.exceptionOrNull()?.message}); falling back to HeifWriter")
                        file.delete()
                    }

                    HeifWriter.Builder(file.path, bitmap.width, bitmap.height, HeifWriter.INPUT_MODE_BITMAP)
                        .setQuality(quality).setMaxImages(1).setGridEnabled(true).build().use { writer ->
                            writer.start()
                            writer.addBitmap(bitmap)
                            writer.stop(30_000)
                        }
                    lastUsedHevcEncoder = encoderChoice.primaryHeifWriterCodec?.let { "${it.name}, HW" }
                        ?: encoderChoice.swFallbackCodec?.let { codec ->
                            val hwSw = if (Build.VERSION.SDK_INT >= 29 && codec.isHardwareAccelerated) "HW" else "SW"
                            val suffix = if (hwGridCodec != null) " (HeifWriter fallback)" else ""
                            "${codec.name}, $hwSw$suffix"
                        }
                        ?: "HeifWriter"
                    readAndValidateHeic(file, bitmap.width, bitmap.height)
                }
                return EncodedImage(bytes, StoredImageFormat.HEIC)
            } finally { file.delete() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!allowJpegFallback) throw IllegalStateException("HEIC encoding failed: ${e.message}", e)
            _notice.value = "HEIC encoding unavailable (${e.message}). JPEG is being used instead."
            return EncodedImage(jpeg(bitmap, quality), StoredImageFormat.JPEG)
        }
    }

    private fun readAndValidateHeic(file: File, expectedWidth: Int, expectedHeight: Int): ByteArray {
        val bytes = file.readBytes()
        check(StoredImageFormat.detect(bytes) == StoredImageFormat.HEIC) { "Encoder did not produce HEIC" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        check(bounds.outWidth == expectedWidth && bounds.outHeight == expectedHeight) {
            "HEIC encoder changed image dimensions"
        }
        return bytes
    }

    @RequiresApi(29)
    private fun encodeHeicWithHwHevc(
        bitmap: Bitmap,
        quality: Int,
        outputFile: File,
        codecInfo: MediaCodecInfo,
    ) {
        val caps = codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC)
        val videoCaps = checkNotNull(caps.videoCapabilities) { "Missing videoCapabilities for ${codecInfo.name}" }
        val encCaps = caps.encoderCapabilities
        val grid = computeHevcTileGrid(
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            minTileWidth = videoCaps.supportedWidths.lower,
            maxTileWidth = videoCaps.supportedWidths.upper,
            widthAlignment = videoCaps.widthAlignment,
            minTileHeight = videoCaps.supportedHeights.lower,
            maxTileHeight = videoCaps.supportedHeights.upper,
            heightAlignment = videoCaps.heightAlignment,
        )

        val frameRate = 1
        val bitsPerPixel = 0.15 + 0.35 * (quality.coerceIn(1, 100) / 100.0)
        val targetBitrate = (grid.tileWidth.toLong() * grid.tileHeight * frameRate * bitsPerPixel)
            .toInt()
            .coerceIn(videoCaps.bitrateRange.lower, videoCaps.bitrateRange.upper)

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, grid.tileWidth, grid.tileHeight).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            if (encCaps?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) == true) {
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            }
            setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 0)
        }

        val codec = MediaCodec.createByCodecName(codecInfo.name)
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var tileIndex = 0L

        val expectedTiles = (grid.gridRows * grid.gridCols).toLong()

        fun drain(waitForEos: Boolean, targetTileCount: Long = Long.MAX_VALUE) {
            val bufferInfo = MediaCodec.BufferInfo()
            val waitingForTarget = targetTileCount < Long.MAX_VALUE
            val startNs = System.nanoTime()
            val deadlineNs = startNs + if (waitForEos) 5_000_000_000L else 2_000_000_000L
            var lastProgressNs = startNs
            while (true) {
                val timeoutUs = if (waitForEos || waitingForTarget) 10_000L else 0L
                val outIdx = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        val nowNs = System.nanoTime()
                        val stop = if (waitForEos) {
                            nowNs >= deadlineNs
                        } else if (!waitingForTarget || tileIndex >= targetTileCount) {
                            true
                        } else {
                            shouldStopPreEosTileDrain(
                                nowNs = nowNs,
                                deadlineNs = deadlineNs,
                                lastProgressNs = lastProgressNs,
                            )
                        }
                        if (stop) {
                            break
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        lastProgressNs = System.nanoTime()
                        if (!muxerStarted) {
                            val outFormat = codec.outputFormat
                            outFormat.setString(MediaFormat.KEY_MIME, MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC)
                            outFormat.setInteger(MediaFormat.KEY_WIDTH, bitmap.width)
                            outFormat.setInteger(MediaFormat.KEY_HEIGHT, bitmap.height)
                            outFormat.setInteger(MediaFormat.KEY_TILE_WIDTH, grid.tileWidth)
                            outFormat.setInteger(MediaFormat.KEY_TILE_HEIGHT, grid.tileHeight)
                            outFormat.setInteger(MediaFormat.KEY_GRID_ROWS, grid.gridRows)
                            outFormat.setInteger(MediaFormat.KEY_GRID_COLUMNS, grid.gridCols)
                            outFormat.setInteger(MediaFormat.KEY_IS_DEFAULT, 1)
                            outFormat.setInteger(MediaFormat.KEY_ROTATION, 0)
                            val activeMuxer = checkNotNull(muxer)
                            trackIndex = activeMuxer.addTrack(outFormat)
                            activeMuxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        lastProgressNs = System.nanoTime()
                        val encoded = codec.getOutputBuffer(outIdx)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            bufferInfo.size = 0
                        }
                        if (bufferInfo.size > 0 && muxerStarted && encoded != null) {
                            encoded.position(bufferInfo.offset)
                            encoded.limit(bufferInfo.offset + bufferInfo.size)
                            val writeInfo = MediaCodec.BufferInfo().apply {
                                set(
                                    bufferInfo.offset,
                                    bufferInfo.size,
                                    tileIndex * 1_000_000L,
                                    bufferInfo.flags or MediaCodec.BUFFER_FLAG_KEY_FRAME,
                                )
                            }
                            checkNotNull(muxer).writeSampleData(trackIndex, encoded, writeInfo)
                            tileIndex++
                        }
                        val eos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outIdx, false)
                        if (eos || (!waitForEos && waitingForTarget && tileIndex >= targetTileCount)) break
                    }
                }
            }
        }

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface().also { inputSurface = it }
            codec.start()
            muxer = MediaMuxer(outputFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_HEIF)

            for (row in 0 until grid.gridRows) {
                for (col in 0 until grid.gridCols) {
                    val srcLeft = col * grid.tileWidth
                    val srcTop = row * grid.tileHeight
                    val srcRight = minOf(bitmap.width, srcLeft + grid.tileWidth)
                    val srcBottom = minOf(bitmap.height, srcTop + grid.tileHeight)
                    val drawW = srcRight - srcLeft
                    val drawH = srcBottom - srcTop

                    val canvas = runCatching { surface.lockHardwareCanvas() }
                        .getOrElse { surface.lockCanvas(null) }
                    try {
                        canvas.drawColor(Color.WHITE)
                        if (drawW > 0 && drawH > 0) {
                            canvas.drawBitmap(
                                bitmap,
                                Rect(srcLeft, srcTop, srcRight, srcBottom),
                                Rect(0, 0, drawW, drawH),
                                null,
                            )
                        }
                    } finally {
                        surface.unlockCanvasAndPost(canvas)
                    }
                    drain(waitForEos = false)
                }
            }

            // Drain all posted tiles before signaling EOS so GraphicBufferSource never drops the final tile.
            drain(waitForEos = false, targetTileCount = expectedTiles)
            codec.signalEndOfInputStream()
            drain(waitForEos = true)
            check(muxerStarted && tileIndex >= grid.gridRows * grid.gridCols) {
                "Incomplete HEVC grid output ($tileIndex/${grid.gridRows * grid.gridCols} tiles)"
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { inputSurface?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    private fun jpeg(bitmap: Bitmap, quality: Int): ByteArray = ByteArrayOutputStream().use { out ->
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "JPEG encoding failed" }
        out.toByteArray()
    }

    private fun png(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().use { out ->
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG encoding failed" }
        out.toByteArray()
    }

    private fun encode1BitPng(bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return encode1BitPng(pixels, w, h)
    }

    companion object {
        private const val TAG = "ImageEncoder"
        const val HEIC_QUALITY = 86
        const val JPEG_QUALITY = 89

        private val PNG_SIGNATURE = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )

        /** Encodes ARGB [pixels] as a lossless 1-bit grayscale PNG (bit depth 1, color type 0). */
        internal fun encode1BitPng(pixels: IntArray, width: Int, height: Int): ByteArray {
            require(width > 0 && height > 0 && pixels.size >= width * height) {
                "Invalid dimensions ${width}x$height for ${pixels.size} pixels"
            }
            val rowBytes = (width + 7) / 8
            val raw = ByteArray(height * (1 + rowBytes))
            var rawIdx = 0
            for (y in 0 until height) {
                raw[rawIdx++] = 0 // Filter type 0 (None)
                val rowStart = y * width
                var byteVal = 0
                var bitMask = 0x80
                for (x in 0 until width) {
                    val argb = pixels[rowStart + x]
                    val r = (argb ushr 16) and 0xFF
                    val g = (argb ushr 8) and 0xFF
                    val b = argb and 0xFF
                    val luma = (77 * r + 150 * g + 29 * b) ushr 8
                    if (luma >= 128) byteVal = byteVal or bitMask
                    bitMask = bitMask ushr 1
                    if (bitMask == 0) {
                        raw[rawIdx++] = byteVal.toByte()
                        byteVal = 0
                        bitMask = 0x80
                    }
                }
                if (bitMask != 0x80) {
                    raw[rawIdx++] = byteVal.toByte()
                }
            }

            val idatData = ByteArrayOutputStream().use { deflated ->
                val deflater = Deflater(Deflater.BEST_COMPRESSION)
                try {
                    deflater.setInput(raw)
                    deflater.finish()
                    val buf = ByteArray(8192)
                    while (!deflater.finished()) {
                        val count = deflater.deflate(buf)
                        if (count > 0) deflated.write(buf, 0, count)
                    }
                } finally {
                    deflater.end()
                }
                deflated.toByteArray()
            }

            val ihdr = ByteArrayOutputStream(13).apply {
                DataOutputStream(this).use { d ->
                    d.writeInt(width)
                    d.writeInt(height)
                    d.writeByte(1) // bit depth = 1
                    d.writeByte(0) // color type = 0 (grayscale)
                    d.writeByte(0) // compression = 0
                    d.writeByte(0) // filter = 0
                    d.writeByte(0) // interlace = 0
                }
            }.toByteArray()

            return ByteArrayOutputStream(64 + idatData.size).use { out ->
                out.write(PNG_SIGNATURE)
                writePngChunk(out, "IHDR", ihdr)
                writePngChunk(out, "IDAT", idatData)
                writePngChunk(out, "IEND", ByteArray(0))
                out.toByteArray()
            }
        }

        private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            val crc = CRC32().apply {
                update(typeBytes)
                if (data.isNotEmpty()) update(data)
            }.value
            DataOutputStream(out).use { d ->
                d.writeInt(data.size)
                d.write(typeBytes)
                if (data.isNotEmpty()) d.write(data)
                d.writeInt(crc.toInt())
            }
        }
    }
}

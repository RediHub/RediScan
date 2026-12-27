package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.PointF
import android.os.Build
import android.util.Log
import com.redisense.rediscan.core.imaging.Quad
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/** Detection consumes upright pixels; capture normalization/import staging owns EXIF handling. */
@Singleton
class StillDocumentDetector @Inject constructor(private val model: CornerModel) {
    fun detect(file: File, width: Int, predecodedBitmap: Bitmap? = null): Quad? =
        detectStillDocumentWithMask(file, width, predecodedBitmap = predecodedBitmap, model = model::predictStill)
}

/** Compatibility path for unit tests; production supplies the complete joint prediction. */
internal fun detectStillDocument(file: File, originalWidth: Int, model: (Bitmap) -> Quad?): Quad? =
    detectStillDocumentWithMask(file, originalWidth) { StillPrediction(model(it)) }

/** Nearest-center downsample of 3-class planar probabilities to fit MainPageMaskSelector's 192x192 grid. */
internal fun downsampleMaskProbabilities(
    src: FloatArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int,
): FloatArray {
    val srcPlane = srcW * srcH
    val dstPlane = dstW * dstH
    val out = FloatArray(3 * dstPlane)
    for (y in 0 until dstH) {
        val sy = (((y + 0.5f) * srcH / dstH).toInt()).coerceIn(0, srcH - 1)
        val srcRow = sy * srcW
        val dstRow = y * dstW
        for (x in 0 until dstW) {
            val sx = (((x + 0.5f) * srcW / dstW).toInt()).coerceIn(0, srcW - 1)
            val si = srcRow + sx
            val di = dstRow + x
            val p0 = src[si].coerceIn(0f, 1f)
            val p1 = src[srcPlane + si].coerceIn(0f, 1f)
            val p2 = src[2 * srcPlane + si].coerceIn(0f, 1f)
            val sum = p0 + p1 + p2
            if (sum > 0f) {
                out[di] = p0 / sum
                out[dstPlane + di] = p1 / sum
                out[2 * dstPlane + di] = p2 / sum
            } else {
                out[di] = 1f
            }
        }
    }
    return out
}

internal data class StillDetectionTrace(
    val raw: FloatArray?, val native: FloatArray?, val mask: FloatArray?,
    val selected: FloatArray?, val final: FloatArray?, val source: String,
    val reason: String, val rawScore: Float?, val nativeScore: Float?, val maskScore: Float?,
    val refinementAccepted: Boolean,
)

/** Pure neural still-image document detection with learned main-page mask selection (no Canny fallback). */
internal fun detectStillDocumentWithMask(
    file: File, originalWidth: Int, trace: ((StillDetectionTrace) -> Unit)? = null,
    predecodedBitmap: Bitmap? = null,
    model: (Bitmap) -> StillPrediction?,
): Quad? {
    val (w, h) = StagedImageIO.readStagedDimensions(file) ?: return null
    if (w < 8 || h < 8 || originalWidth != w) return null
    val ownsBitmap = predecodedBitmap == null
    val bitmap = predecodedBitmap ?: decodeStillForDetection(file, w, h) ?: return null
    return try {
        val prediction = runCatching { model(bitmap) }.getOrNull()
        prediction?.let { V2Masks.remember(file, it, bitmap.width, bitmap.height) }
        val proposal = prediction?.quad?.toFloatArray()
        fun normalized(values: FloatArray?, width: Int, height: Int): FloatArray? = values?.let {
            FloatArray(8) { i -> it[i] / if (i % 2 == 0) (width - 1f) else (height - 1f) }
        }
        val rawNorm = normalized(proposal, bitmap.width, bitmap.height)
        val probabilities = prediction?.probabilities
        val selectorMask = if (probabilities != null && (prediction.maskWidth > 192 || prediction.maskHeight > 192)) {
            downsampleMaskProbabilities(probabilities, prediction.maskWidth, prediction.maskHeight, 192, 192)
        } else probabilities
        val selectorW = if (probabilities != null && (prediction.maskWidth > 192 || prediction.maskHeight > 192)) 192 else prediction?.maskWidth ?: 0
        val selectorH = if (probabilities != null && (prediction.maskWidth > 192 || prediction.maskHeight > 192)) 192 else prediction?.maskHeight ?: 0
        val choice = if (selectorMask != null) {
            val small = Bitmap.createScaledBitmap(bitmap, selectorW, selectorH, true)
            val samples = IntArray(selectorW * selectorH)
            try { small.getPixels(samples, 0, selectorW, 0, 0, selectorW, selectorH) }
            finally { if (small !== bitmap) small.recycle() }
            for (i in samples.indices) {
                val c = samples[i]
                samples[i] = ((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000
            }
            MainPageMaskSelector.select(rawNorm, null, samples, selectorMask, selectorW, selectorH)
        } else null
        // Trust valid neural 4-point corners when a slightly bleeding mask would otherwise override them.
        val rawTrusted = rawNorm != null && MainPageMaskSelector.validGeometry(rawNorm) &&
            choice?.rawMetrics != null && choice.rawMetrics.precision >= 0.85f && choice.rawMetrics.iou >= 0.70f
        val chosenNorm = when {
            choice?.source == MainPageMaskSelector.Source.MASK && rawTrusted -> rawNorm
            choice != null -> choice.candidate
            else -> rawNorm
        }
        fun original(values: FloatArray?): Quad? = values?.let { q ->
            fun p(i: Int) = PointF(q[i * 2] * (w - 1f), q[i * 2 + 1] * (h - 1f))
            Quad(p(0), p(1), p(2), p(3))
        }
        val final = original(chosenNorm)
        val source = choice?.source?.name ?: if (rawNorm != null) "RAW" else "NONE"
        val reason = choice?.reason ?: if (rawNorm != null) "neural quad only" else "neural model unavailable"
        Log.i("StillDocumentDetector", "selection=$source reason=$reason raw=${choice?.rawMetrics?.score} " +
            "mask=${choice?.maskMetrics?.score}")
        trace?.invoke(StillDetectionTrace(original(rawNorm)?.toFloatArray(), null,
            original(choice?.maskQuad)?.toFloatArray(), final?.toFloatArray(), final?.toFloatArray(),
            source, reason, choice?.rawMetrics?.score, null, choice?.maskMetrics?.score, false))
        final
    } catch (error: Exception) {
        Log.w("StillDocumentDetector", "Document detection failed", error)
        null
    } finally { if (ownsBitmap) bitmap.recycle() }
}

/** Decode at most one bounded edge region at a time, never a full 50MP ARGB bitmap. */
@Suppress("DEPRECATION")
internal fun computeStillDecodeTarget(width: Int, height: Int, maxLongEdge: Int = 1024): Pair<Int, Int> {
    val longEdge = max(width, height)
    if (longEdge <= maxLongEdge) return width to height
    val scale = maxLongEdge.toDouble() / longEdge.toDouble()
    return max(8, (width * scale).toInt()) to max(8, (height * scale).toInt())
}

/**
 * Anti-aliased decode for still detection. BitmapFactory(inSampleSize=2) on PNG uses unfiltered
 * point-subsampling in Skia, which aliases sensor noise into faint white-on-white page edges.
 * ImageDecoder.setTargetSize (API 28+) applies proper filtered downscaling across PNG, JPEG & HEIC.
 */
private fun decodeStillForDetection(file: File, width: Int, height: Int): Bitmap? {
    val (targetW, targetH) = computeStillDecodeTarget(width, height)
    if (StagedImageIO.isStagedRgba(file)) {
        return StagedImageIO.decodeStagedSampled(file, max(targetW, targetH))
    }
    if (Build.VERSION.SDK_INT >= 28) {
        val decoded = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                if (info.size.width == width && info.size.height == height &&
                    (targetW < width || targetH < height)
                ) {
                    decoder.setTargetSize(targetW, targetH)
                }
            }
        }.getOrNull()
        if (decoded != null) {
            val sameOrientation = (decoded.width >= decoded.height) == (width >= height)
            if (sameOrientation) return decoded
            decoded.recycle()
        }
    }
    var sample = 1
    val longEdge = max(width, height)
    while (longEdge / (sample * 2) >= 1024) sample *= 2
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    })
}

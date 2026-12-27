package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.Color
import com.redisense.rediscan.core.imaging.Quad
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class EdgeSnapSession(
    val normalX: Float,
    val normalY: Float,
    val candidatesFullRes: FloatArray,
    val baseQuad: Quad,
)

internal object EdgeSnapHelper {
    private const val MAX_SAMPLE_DIM = 480

    fun prepareSession(
        bitmap: Bitmap,
        maskAlpha: Triple<ByteArray, Int, Int>?,
        renderQuad: Quad,
        edgeFirst: Quad.CornerId,
        edgeSecond: Quad.CornerId,
        renderWidth: Int,
        renderHeight: Int,
    ): EdgeSnapSession {
        val aFull = renderQuad.corner(edgeFirst)
        val bFull = renderQuad.corner(edgeSecond)
        val dxFull = bFull.x - aFull.x
        val dyFull = bFull.y - aFull.y
        val lenFull = hypot(dxFull.toDouble(), dyFull.toDouble()).toFloat().coerceAtLeast(1e-3f)
        val nx = -dyFull / lenFull
        val ny = dxFull / lenFull

        val bw = bitmap.width
        val bh = bitmap.height
        if (bw < 16 || bh < 16 || renderWidth <= 0 || renderHeight <= 0) {
            return EdgeSnapSession(nx, ny, floatArrayOf(), renderQuad)
        }

        val maxSide = maxOf(bw, bh)
        val stride = maxOf(1, (maxSide + MAX_SAMPLE_DIM - 1) / MAX_SAMPLE_DIM)
        val sw = bw / stride
        val sh = bh / stride
        if (sw < 16 || sh < 16) {
            return EdgeSnapSession(nx, ny, floatArrayOf(), renderQuad)
        }

        val luma = FloatArray(sw * sh)
        val rowPixels = IntArray(bw)
        for (sy in 0 until sh) {
            bitmap.getPixels(rowPixels, 0, bw, 0, sy * stride, bw, 1)
            val rowOff = sy * sw
            for (sx in 0 until sw) {
                val px = rowPixels[sx * stride]
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                luma[rowOff + sx] = 0.299f * r + 0.587f * g + 0.114f * b
            }
        }

        val scaleToSampleX = sw.toFloat() / renderWidth
        val scaleToSampleY = sh.toFloat() / renderHeight
        val ax = aFull.x * scaleToSampleX
        val ay = aFull.y * scaleToSampleY
        val bx = bFull.x * scaleToSampleX
        val by = bFull.y * scaleToSampleY

        val maskCandidateSample = maskAlpha?.let { (alpha, mw, mh) ->
            computeMaskBoundaryOffset(
                alpha = alpha,
                maskW = mw,
                maskH = mh,
                ax = aFull.x * (mw.toFloat() / renderWidth),
                ay = aFull.y * (mh.toFloat() / renderHeight),
                bx = bFull.x * (mw.toFloat() / renderWidth),
                by = bFull.y * (mh.toFloat() / renderHeight),
                nx = nx,
                ny = ny,
            )?.let { maskOffset ->
                // Convert mask-space offset to sampled-bitmap space along the normal
                val maskToSample = 0.5f * ((sw.toFloat() / mw) + (sh.toFloat() / mh))
                maskOffset * maskToSample
            }
        }

        val candidatesSample = computeEdgeNormalSnapCandidates(
            luma = luma,
            width = sw,
            height = sh,
            ax = ax,
            ay = ay,
            bx = bx,
            by = by,
            maskBoundaryOffsetPx = maskCandidateSample,
        )

        val sampleToFull = 0.5f * ((renderWidth.toFloat() / sw) + (renderHeight.toFloat() / sh))
        val candidatesFull = FloatArray(candidatesSample.size) { i -> candidatesSample[i] * sampleToFull }
        return EdgeSnapSession(nx, ny, candidatesFull, renderQuad)
    }
}

/**
 * Projects directional gradient magnitude along the edge normal across 24 samples in the middle
 * 70% of the edge, returning up to 6 distinct local-maximum offsets (minimum 8 px separation).
 */
internal fun computeEdgeNormalSnapCandidates(
    luma: FloatArray,
    width: Int,
    height: Int,
    ax: Float,
    ay: Float,
    bx: Float,
    by: Float,
    maskBoundaryOffsetPx: Float? = null,
): FloatArray {
    if (width < 8 || height < 8 || luma.size != width * height) return floatArrayOf()
    val dx = bx - ax
    val dy = by - ay
    val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
    if (len < 4f) return floatArrayOf()
    val nx = -dy / len
    val ny = dx / len

    val maxRange = (0.15f * maxOf(width, height)).roundToInt().coerceIn(8, 120)
    val profileLen = 2 * maxRange + 1
    val profile = FloatArray(profileLen)
    val edgeSamples = 24

    for (k in 0 until edgeSamples) {
        val t = 0.15f + 0.70f * (k.toFloat() / (edgeSamples - 1))
        val px = ax + t * dx
        val py = ay + t * dy
        for (idx in 0 until profileLen) {
            val s = (idx - maxRange).toFloat()
            val xPrev = (px + (s - 1f) * nx).roundToInt().coerceIn(0, width - 1)
            val yPrev = (py + (s - 1f) * ny).roundToInt().coerceIn(0, height - 1)
            val xNext = (px + (s + 1f) * nx).roundToInt().coerceIn(0, width - 1)
            val yNext = (py + (s + 1f) * ny).roundToInt().coerceIn(0, height - 1)
            val grad = abs(luma[yNext * width + xNext] - luma[yPrev * width + xPrev]) * 0.5f
            profile[idx] += grad
        }
    }

    var sum = 0f
    for (idx in 0 until profileLen) {
        profile[idx] /= edgeSamples.toFloat()
        sum += profile[idx]
    }
    val mean = sum / profileLen.toFloat()
    val noiseThreshold = maxOf(6f, mean * 1.6f)

    val peaks = ArrayList<Pair<Int, Float>>()
    for (idx in 1 until profileLen - 1) {
        val v = profile[idx]
        if (v >= noiseThreshold && v >= profile[idx - 1] && v > profile[idx + 1]) {
            peaks.add((idx - maxRange) to v)
        }
    }
    peaks.sortByDescending { it.second }

    val chosen = ArrayList<Float>(7)
    for ((offset, _) in peaks) {
        val fOff = offset.toFloat()
        if (chosen.none { abs(it - fOff) < 8f }) {
            chosen.add(fOff)
            if (chosen.size >= 6) break
        }
    }

    if (maskBoundaryOffsetPx != null && abs(maskBoundaryOffsetPx) <= maxRange.toFloat()) {
        if (chosen.none { abs(it - maskBoundaryOffsetPx) < 4f }) {
            chosen.add(maskBoundaryOffsetPx)
        }
    }
    return chosen.toFloatArray()
}

internal fun computeMaskBoundaryOffset(
    alpha: ByteArray,
    maskW: Int,
    maskH: Int,
    ax: Float,
    ay: Float,
    bx: Float,
    by: Float,
    nx: Float,
    ny: Float,
): Float? {
    if (maskW < 8 || maskH < 8 || alpha.size != maskW * maskH) return null
    val dx = bx - ax
    val dy = by - ay
    val maxRange = (0.15f * maxOf(maskW, maskH)).roundToInt().coerceIn(6, 96)
    val offsets = ArrayList<Float>(24)
    for (k in 0 until 24) {
        val t = 0.15f + 0.70f * (k.toFloat() / 23f)
        val px = ax + t * dx
        val py = ay + t * dy
        var bestS: Int? = null
        for (s in -maxRange until maxRange) {
            val x0 = (px + s * nx).roundToInt()
            val y0 = (py + s * ny).roundToInt()
            val x1 = (px + (s + 1) * nx).roundToInt()
            val y1 = (py + (s + 1) * ny).roundToInt()
            if (x0 !in 0 until maskW || y0 !in 0 until maskH || x1 !in 0 until maskW || y1 !in 0 until maskH) continue
            val a0 = alpha[y0 * maskW + x0].toInt() and 0xFF
            val a1 = alpha[y1 * maskW + x1].toInt() and 0xFF
            if ((a0 >= 128) != (a1 >= 128)) {
                if (bestS == null || abs(s) < abs(bestS)) bestS = s
            }
        }
        if (bestS != null) offsets.add(bestS.toFloat() + 0.5f)
    }
    if (offsets.size < 6) return null
    offsets.sort()
    return offsets[offsets.size / 2]
}

internal fun findEdgeSnapTarget(
    rawOffsetPx: Float,
    candidatesPx: FloatArray,
    snapThresholdPx: Float,
): Float? {
    var best: Float? = null
    var bestDist = snapThresholdPx
    for (cand in candidatesPx) {
        val d = abs(cand - rawOffsetPx)
        if (d <= bestDist) {
            bestDist = d
            best = cand
        }
    }
    return best
}

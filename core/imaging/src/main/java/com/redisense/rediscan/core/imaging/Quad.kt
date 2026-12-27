package com.redisense.rediscan.core.imaging

import android.graphics.PointF
import android.util.Log
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Four corners of a document region in some image's pixel space, in
 * TL, TR, BR, BL order. Order is load-bearing — it must match the order
 * [NativeImaging.warpBitmap] assumes and the order the output rectangle's
 * corners are generated in, or the warp silently mirrors/rotates the page.
 */
data class Quad(
    val topLeft: PointF,
    val topRight: PointF,
    val bottomRight: PointF,
    val bottomLeft: PointF,
) {
    fun toFloatArray(): FloatArray = floatArrayOf(
        topLeft.x, topLeft.y,
        topRight.x, topRight.y,
        bottomRight.x, bottomRight.y,
        bottomLeft.x, bottomLeft.y,
    )

    fun corner(id: CornerId): PointF = when (id) {
        CornerId.TOP_LEFT -> topLeft
        CornerId.TOP_RIGHT -> topRight
        CornerId.BOTTOM_RIGHT -> bottomRight
        CornerId.BOTTOM_LEFT -> bottomLeft
    }

    fun withCorner(id: CornerId, point: PointF): Quad = when (id) {
        CornerId.TOP_LEFT -> copy(topLeft = point)
        CornerId.TOP_RIGHT -> copy(topRight = point)
        CornerId.BOTTOM_RIGHT -> copy(bottomRight = point)
        CornerId.BOTTOM_LEFT -> copy(bottomLeft = point)
    }

    /**
     * SPEC.md v1 sizing (W = max(topLen, botLen), H = max(leftLen, rightLen))
     * as a pixel-scale anchor, corrected by [recoverAspectRatio]'s v2
     * two-vanishing-point aspect when that succeeds — v1 alone is slightly
     * off at steep angles (foreshortened far edge). [imageWidth]/[imageHeight]
     * are the full source image's dimensions (not this quad's own bounds) —
     * needed as the assumed principal point (image center) for v2.
     */
    fun outputSize(imageWidth: Int, imageHeight: Int): Size {
        val size = computeOutputSize(
            topLeft.x, topLeft.y,
            topRight.x, topRight.y,
            bottomRight.x, bottomRight.y,
            bottomLeft.x, bottomLeft.y,
            imageWidth, imageHeight,
        )
        runCatching {
            Log.d(
                "Quad",
                "outputSize: corners=($topLeft,$topRight,$bottomRight,$bottomLeft) image=${imageWidth}x$imageHeight " +
                    "result=${size.width}x${size.height}",
            )
        }
        return size
    }

    internal fun computeOutputSize(
        tlX: Float, tlY: Float,
        trX: Float, trY: Float,
        brX: Float, brY: Float,
        blX: Float, blY: Float,
        imageWidth: Int,
        imageHeight: Int,
    ): Size {
        if (!tlX.isFinite() || !tlY.isFinite() ||
            !trX.isFinite() || !trY.isFinite() ||
            !brX.isFinite() || !brY.isFinite() ||
            !blX.isFinite() || !blY.isFinite()
        ) {
            return Size(imageWidth.coerceIn(1, MAX_OUTPUT_DIMENSION), imageHeight.coerceIn(1, MAX_OUTPUT_DIMENSION))
        }
        val topLen = dist(tlX, tlY, trX, trY)
        val botLen = dist(blX, blY, brX, brY)
        val leftLen = dist(tlX, tlY, blX, blY)
        val rightLen = dist(trX, trY, brX, brY)
        val naiveW = max(topLen, botLen)
        val naiveH = max(leftLen, rightLen)
        if (!naiveW.isFinite() || !naiveH.isFinite() || naiveW <= 0f || naiveH <= 0f) {
            return Size(imageWidth.coerceIn(1, MAX_OUTPUT_DIMENSION), imageHeight.coerceIn(1, MAX_OUTPUT_DIMENSION))
        }

        val ratio = recoverAspectRatio(
            tlX, tlY, trX, trY, brX, brY, blX, blY,
            imageWidth, imageHeight, naiveW / naiveH,
        )
        val maxDim = max(naiveW, naiveH) * 2.0f
        val (outW, outH) = if (ratio != null) {
            val candidateH = naiveW / ratio
            if (candidateH >= naiveH) {
                naiveW.coerceAtMost(maxDim) to candidateH.coerceAtMost(maxDim)
            } else {
                (naiveH * ratio).coerceAtMost(maxDim) to naiveH.coerceAtMost(maxDim)
            }
        } else {
            naiveW to naiveH
        }
        val safeW = if (outW.isFinite()) outW.roundToInt().coerceIn(1, MAX_OUTPUT_DIMENSION) else 1
        val safeH = if (outH.isFinite()) outH.roundToInt().coerceIn(1, MAX_OUTPUT_DIMENSION) else 1
        return Size(safeW, safeH)
    }

    /**
     * Two-vanishing-point aspect recovery (single-view metrology), with a
     * single-axis tilt fallback using a 24-26mm equivalent focal estimate
     * (`0.85 * max(W, H)`) when exactly one edge pair is parallel.
     */
    private fun recoverAspectRatio(
        tlX: Float, tlY: Float,
        trX: Float, trY: Float,
        brX: Float, brY: Float,
        blX: Float, blY: Float,
        imageWidth: Int,
        imageHeight: Int,
        naiveRatio: Float,
    ): Float? {
        val u0 = imageWidth / 2f
        val v0 = imageHeight / 2f

        val vp1 = intersectLines(tlX, tlY, trX, trY, blX, blY, brX, brY)
        val vp2 = intersectLines(tlX, tlY, blX, blY, trX, trY, brX, brY)

        val f: Float
        val n: Vec3
        if (vp1 != null && vp2 != null) {
            val v1x = vp1.first - u0; val v1y = vp1.second - v0
            val v2x = vp2.first - u0; val v2y = vp2.second - v0
            val fSquared = -(v1x * v2x + v1y * v2y)
            if (!fSquared.isFinite() || fSquared <= 0f) return null
            f = sqrt(fSquared)
            val d1 = Vec3(v1x, v1y, f)
            val d2 = Vec3(v2x, v2y, f)
            n = d1.cross(d2)
        } else if (vp1 != null || vp2 != null) {
            f = 0.85f * max(imageWidth, imageHeight).coerceAtLeast(1)
            val (vp, dx, dy) = if (vp1 != null) {
                // Top/bottom converge; left/right are parallel.
                Triple(vp1, ((blX - tlX) + (brX - trX)) * 0.5f, ((blY - tlY) + (brY - trY)) * 0.5f)
            } else {
                // Left/right converge; top/bottom are parallel.
                Triple(vp2!!, ((trX - tlX) + (brX - blX)) * 0.5f, ((trY - tlY) + (brY - blY)) * 0.5f)
            }
            val d1 = Vec3(vp.first - u0, vp.second - v0, f)
            val d2 = Vec3(dx, dy, 0f)
            n = d1.cross(d2)
        } else {
            return null
        }

        if (n.length() < EPS) return null

        fun ray(x: Float, y: Float) = Vec3(x - u0, y - v0, f)
        val r1 = ray(tlX, tlY)
        val p1n = r1.dot(n)
        fun solveT(r: Vec3): Float? {
            val denom = r.dot(n)
            return if (abs(denom) < EPS) null else p1n / denom
        }
        val t2 = solveT(ray(trX, trY)) ?: return null
        val t3 = solveT(ray(blX, blY)) ?: return null
        val t4 = solveT(ray(brX, brY)) ?: return null

        val p1 = r1
        val p2 = ray(trX, trY) * t2
        val p3 = ray(blX, blY) * t3
        val p4 = ray(brX, brY) * t4

        val width = ((p2 - p1).length() + (p4 - p3).length()) / 2f
        val height = ((p3 - p1).length() + (p4 - p2).length()) / 2f
        if (height <= 0f) return null
        val ratio = width / height
        if (!ratio.isFinite() || ratio !in 0.05f..20f) return null // reject numerically blown-up results
        return ratio.takeIf { it in naiveRatio * 0.5f..naiveRatio * 2f } // reject noise-driven drift from a barely-tilted quad
    }

    /** Intersection of line(p1,p2) and line(p3,p4) via homogeneous cross products; null if parallel. */
    private fun intersectLines(
        x1: Float, y1: Float, x2: Float, y2: Float,
        x3: Float, y3: Float, x4: Float, y4: Float,
    ): Pair<Float, Float>? {
        fun lineThrough(ax: Float, ay: Float, bx: Float, by: Float) =
            Vec3(ay - by, bx - ax, ax * by - bx * ay)
        val (x, y, w) = lineThrough(x1, y1, x2, y2).cross(lineThrough(x3, y3, x4, y4))
        return if (abs(w) < EPS) null else (x / w) to (y / w)
    }

    private data class Vec3(val x: Float, val y: Float, val z: Float) {
        operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
        operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
        fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
        fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
        fun length() = sqrt(x.pow(2) + y.pow(2) + z.pow(2))
    }

    data class Size(val width: Int, val height: Int)

    enum class CornerId { TOP_LEFT, TOP_RIGHT, BOTTOM_RIGHT, BOTTOM_LEFT }

    companion object {
        private const val EPS = 1e-6f
        private const val MAX_OUTPUT_DIMENSION = 8192

        private fun dist(ax: Float, ay: Float, bx: Float, by: Float): Float =
            hypot((ax - bx).toDouble(), (ay - by).toDouble()).toFloat()

        /** The image's own full bounds, corner to corner — "Select all," disregarding any detected page edges. */
        fun fullFrame(imageWidth: Int, imageHeight: Int): Quad {
            val pts = fullFrameArray(imageWidth, imageHeight)
            return Quad(
                topLeft = PointF(pts[0], pts[1]),
                topRight = PointF(pts[2], pts[3]),
                bottomRight = PointF(pts[4], pts[5]),
                bottomLeft = PointF(pts[6], pts[7]),
            )
        }

        internal fun fullFrameArray(imageWidth: Int, imageHeight: Int): FloatArray {
            val maxX = (imageWidth - 1).coerceAtLeast(0).toFloat()
            val maxY = (imageHeight - 1).coerceAtLeast(0).toFloat()
            return floatArrayOf(0f, 0f, maxX, 0f, maxX, maxY, 0f, maxY)
        }

        /** Default guess before any detection exists: a fixed inset rectangle. */
        fun defaultInset(imageWidth: Int, imageHeight: Int, marginFraction: Float = 0.05f): Quad {
            val mx = imageWidth * marginFraction
            val my = imageHeight * marginFraction
            return Quad(
                topLeft = PointF(mx, my),
                topRight = PointF(imageWidth - mx, my),
                bottomRight = PointF(imageWidth - mx, imageHeight - my),
                bottomLeft = PointF(mx, imageHeight - my),
            )
        }
    }
}

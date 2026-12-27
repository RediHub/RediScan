package com.redisense.rediscan.feature.capture

import android.content.Context
import android.graphics.*
import com.redisense.rediscan.core.imaging.NativeImaging
import com.redisense.rediscan.core.imaging.Quad
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor

/** Review-only visible silhouette with smooth anti-aliased edges and perspective straightening. */
enum class CropMode { FOUR_POINT, MASK }
internal object V2Masks {
    private data class CachedMask(val alpha: ByteArray, val width: Int, val height: Int)
    private const val EDGE_LOW = 0.35f
    private const val EDGE_HIGH = 0.65f
    private val cache = object : LinkedHashMap<String, CachedMask>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedMask>?): Boolean = size > 8
    }
    private fun key(file: File) = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
    @Synchronized fun remember(file: File, p: StillPrediction, bitmapWidth: Int = 0, bitmapHeight: Int = 0) {
        val v = p.probabilities ?: return
        val mw = p.maskWidth
        val mh = p.maskHeight
        val plane = mw * mh
        if (mw < 32 || mh < 32 || v.size != 3 * plane) return
        val quadGate = if (p.quad != null && bitmapWidth > 1 && bitmapHeight > 1) {
            buildPaddedQuadGate(p.quad, v, bitmapWidth, bitmapHeight, mw, mh)
        } else null
        val raw = ByteArray(plane) { i ->
            val pMain = v[2 * plane + i]
            val pOther = maxOf(v[i], v[plane + i])
            val inGate = quadGate == null || quadGate[i].toInt() != 0
            if (inGate && pMain >= 0.55f && pMain >= pOther + 0.08f) 1 else 0
        }
        val largest = keepLargestComponent(raw, mw, mh)
        if (largest.count { it.toInt() == 1 } < 64) return
        val dilated = dilate(largest, mw, mh, radius = 2)
        val soft = FloatArray(plane) { i ->
            val inGate = quadGate == null || quadGate[i].toInt() != 0
            if (inGate && dilated[i].toInt() != 0) v[2 * plane + i].coerceIn(0f, 1f) else 0f
        }
        val alpha = smoothMaskAlpha(soft, mw, mh)
        cache[key(file)] = CachedMask(alpha, mw, mh)
    }
    /**
     * Per-edge overlap-aware 8-point gate in mask coordinates (supports arbitrary rectangular mw x mh):
     * - Edges with backing-page (`other_page`) pixels outside get 0% outward pad (clips cleanly to the 4-point line).
     * - Clean-desk edges get a gentle 0.8% outward bow to preserve natural paper curvature.
     */
    private fun buildPaddedQuadGate(
        quad: Quad,
        probs: FloatArray,
        w: Int,
        h: Int,
        mw: Int,
        mh: Int,
    ): ByteArray {
        val plane = mw * mh
        val pts = arrayOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
        val sx = (mw - 1f) / (w - 1f)
        val sy = (mh - 1f) / (h - 1f)
        val rawX = FloatArray(4) { i -> pts[i].x * sx }
        val rawY = FloatArray(4) { i -> pts[i].y * sy }
        val cx = (rawX[0] + rawX[1] + rawX[2] + rawX[3]) * 0.25f
        val cy = (rawY[0] + rawY[1] + rawY[2] + rawY[3]) * 0.25f
        val stepScale = minOf(mw, mh) / 512f

        // Detect which of the 4 edges have backing/other-page pixels in the strip just outside the edge
        val edgeOverlap = BooleanArray(4)
        for (i in 0 until 4) {
            val j = (i + 1) and 3
            val ex = rawX[j] - rawX[i]
            val ey = rawY[j] - rawY[i]
            val len = kotlin.math.hypot(ex.toDouble(), ey.toDouble()).toFloat().coerceAtLeast(1f)
            val mx = 0.5f * (rawX[i] + rawX[j])
            val my = 0.5f * (rawY[i] + rawY[j])
            var nx = ey / len
            var ny = -ex / len
            if (nx * (mx - cx) + ny * (my - cy) < 0f) {
                nx = -nx
                ny = -ny
            }
            var otherHits = 0
            for (s in 0 until 15) {
                val t = 0.15f + (s / 14f) * 0.70f
                val bx = rawX[i] + ex * t
                val by = rawY[i] + ey * t
                for (dStep in 0 until 6) {
                    val dist = (6f + dStep * 4.5f) * stepScale
                    val gx = (bx + nx * dist).toInt()
                    val gy = (by + ny * dist).toInt()
                    if (gx in 0 until mw && gy in 0 until mh) {
                        val pOther = probs[plane + gy * mw + gx]
                        if (pOther >= 0.20f) otherHits++
                    }
                }
            }
            edgeOverlap[i] = otherHits >= 5
        }

        // Corners touching any overlapping edge stay flush (0% pad); clean-desk corners get 0.3%
        val cX = FloatArray(4)
        val cY = FloatArray(4)
        for (i in 0 until 4) {
            val prevEdge = (i + 3) and 3
            val pad = if (edgeOverlap[i] || edgeOverlap[prevEdge]) 0f else 0.003f
            val scale = 1f + pad * 2f
            cX[i] = cx + (rawX[i] - cx) * scale
            cY[i] = cy + (rawY[i] - cy) * scale
        }

        // Interleave 4 corners with 4 edge midpoints (0% bow on overlap edges, 0.8% on clean-desk edges)
        val px = FloatArray(8)
        val py = FloatArray(8)
        for (i in 0 until 4) {
            val j = (i + 1) and 3
            px[i * 2] = cX[i]
            py[i * 2] = cY[i]
            val mx = 0.5f * (cX[i] + cX[j])
            val my = 0.5f * (cY[i] + cY[j])
            val ex = cX[j] - cX[i]
            val ey = cY[j] - cY[i]
            val len = kotlin.math.hypot(ex.toDouble(), ey.toDouble()).toFloat().coerceAtLeast(1f)
            var nx = ey / len
            var ny = -ex / len
            if (nx * (mx - cx) + ny * (my - cy) < 0f) {
                nx = -nx
                ny = -ny
            }
            val bow = if (edgeOverlap[i]) 0f else len * 0.008f
            px[i * 2 + 1] = mx + nx * bow
            py[i * 2 + 1] = my + ny * bow
        }
        val gate = ByteArray(plane)
        for (y in 0 until mh) {
            val row = y * mw
            for (x in 0 until mw) {
                var pos = 0
                var neg = 0
                for (i in 0 until 8) {
                    val j = (i + 1) and 7
                    val cross = (px[j] - px[i]) * (y - py[i]) - (py[j] - py[i]) * (x - px[i])
                    if (cross >= -1e-4f) pos++
                    if (cross <= 1e-4f) neg++
                }
                if (pos == 8 || neg == 8) gate[row + x] = 1
            }
        }
        return gate
    }
    private fun dilate(mask: ByteArray, w: Int, h: Int, radius: Int): ByteArray {
        val tmp = ByteArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var on = 0
                val x0 = maxOf(0, x - radius)
                val x1 = minOf(w - 1, x + radius)
                for (xx in x0..x1) if (mask[row + xx].toInt() != 0) { on = 1; break }
                tmp[row + x] = on.toByte()
            }
        }
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val y0 = maxOf(0, y - radius)
            val y1 = minOf(h - 1, y + radius)
            for (x in 0 until w) {
                var on = 0
                for (yy in y0..y1) if (tmp[yy * w + x].toInt() != 0) { on = 1; break }
                out[y * w + x] = on.toByte()
            }
        }
        return out
    }
    /** Runs 4 passes of separable 5-tap Gaussian [1,4,6,4,1]/16 (sigma=2.0) and smoothsteps 0.38..0.62. */
    internal fun smoothMaskAlpha(soft: FloatArray, w: Int, h: Int): ByteArray {
        val blurred = gaussianBlur5Tap(soft, w, h, passes = 4)
        return ByteArray(w * h) { i ->
            val t = ((blurred[i] - 0.38f) / (0.62f - 0.38f)).coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)
            (smooth * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
    }
    private fun gaussianBlur5Tap(src: FloatArray, w: Int, h: Int, passes: Int): FloatArray {
        var cur = src.copyOf()
        var tmp = FloatArray(w * h)
        var next = FloatArray(w * h)
        repeat(passes) {
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    val v0 = cur[row + maxOf(0, x - 2)]
                    val v1 = cur[row + maxOf(0, x - 1)]
                    val v2 = cur[row + x]
                    val v3 = cur[row + minOf(w - 1, x + 1)]
                    val v4 = cur[row + minOf(w - 1, x + 2)]
                    tmp[row + x] = (v0 + 4f * v1 + 6f * v2 + 4f * v3 + v4) * (1f / 16f)
                }
            }
            for (y in 0 until h) {
                val y0 = maxOf(0, y - 2) * w
                val y1 = maxOf(0, y - 1) * w
                val y2 = y * w
                val y3 = minOf(h - 1, y + 1) * w
                val y4 = minOf(h - 1, y + 2) * w
                for (x in 0 until w) {
                    next[y2 + x] = (tmp[y0 + x] + 4f * tmp[y1 + x] + 6f * tmp[y2 + x] + 4f * tmp[y3 + x] + tmp[y4 + x]) * (1f / 16f)
                }
            }
            val swap = cur; cur = next; next = swap
        }
        return cur
    }
    private fun blur3x3(src: FloatArray, w: Int, h: Int): FloatArray {
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val l = src[row + maxOf(0, x - 1)]
                val c = src[row + x]
                val r = src[row + minOf(w - 1, x + 1)]
                tmp[row + x] = 0.25f * l + 0.5f * c + 0.25f * r
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val up = maxOf(0, y - 1) * w
            val cur = y * w
            val dn = minOf(h - 1, y + 1) * w
            for (x in 0 until w) {
                out[cur + x] = 0.25f * tmp[up + x] + 0.5f * tmp[cur + x] + 0.25f * tmp[dn + x]
            }
        }
        return out
    }
    private fun keepLargestComponent(mask: ByteArray, w: Int, h: Int): ByteArray {
        val n = w * h
        val visited = BooleanArray(n)
        val queue = IntArray(n)
        var best = IntArray(0)
        for (start in 0 until n) {
            if (mask[start].toInt() == 0 || visited[start]) continue
            var head = 0
            var tail = 0
            visited[start] = true
            queue[tail++] = start
            while (head < tail) {
                val cur = queue[head++]
                val x = cur % w
                val y = cur / w
                if (x > 0 && mask[cur - 1].toInt() != 0 && !visited[cur - 1]) { visited[cur - 1] = true; queue[tail++] = cur - 1 }
                if (x + 1 < w && mask[cur + 1].toInt() != 0 && !visited[cur + 1]) { visited[cur + 1] = true; queue[tail++] = cur + 1 }
                if (y > 0 && mask[cur - w].toInt() != 0 && !visited[cur - w]) { visited[cur - w] = true; queue[tail++] = cur - w }
                if (y + 1 < h && mask[cur + w].toInt() != 0 && !visited[cur + w]) { visited[cur + w] = true; queue[tail++] = cur + w }
            }
            if (tail > best.size) best = queue.copyOf(tail)
        }
        val out = ByteArray(n)
        for (idx in best) out[idx] = 1
        return out
    }
    @Synchronized private fun get(context: Context, file: File): CachedMask? {
        cache[key(file)]?.let { return it }
        val bitmap = StagedImageIO.decodeStagedSampled(file, 1536) ?: return null
        try { CornerModel(context.applicationContext).predictStill(bitmap)?.let { remember(file, it, bitmap.width, bitmap.height) } } finally { bitmap.recycle() }
        return cache[key(file)]
    }
    private fun rotateCachedMask(cached: CachedMask, rotationDegrees: Int): CachedMask {
        val rot = ((rotationDegrees % 360) + 360) % 360
        if (rot == 0) return cached
        val w = cached.width
        val h = cached.height
        val src = cached.alpha
        val out = ByteArray(src.size)
        return when (rot) {
            90 -> {
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        out[x * h + (h - 1 - y)] = src[y * w + x]
                    }
                }
                CachedMask(out, h, w)
            }
            180 -> {
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        out[(h - 1 - y) * w + (w - 1 - x)] = src[y * w + x]
                    }
                }
                CachedMask(out, w, h)
            }
            270 -> {
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        out[(w - 1 - x) * h + y] = src[y * w + x]
                    }
                }
                CachedMask(out, h, w)
            }
            else -> cached
        }
    }
    @Synchronized internal fun cachedAlphaIfPresent(file: File, rotationDegrees: Int = 0): Triple<ByteArray, Int, Int>? {
        val raw = cache[key(file)] ?: return null
        val rotated = rotateCachedMask(raw, rotationDegrees)
        return Triple(rotated.alpha, rotated.width, rotated.height)
    }
    fun preview(context: Context, file: File, rotationDegrees: Int = 0): Bitmap? {
        val raw = get(context, file) ?: return null
        val cached = rotateCachedMask(raw, rotationDegrees)
        val mask = cached.alpha
        val mw = cached.width
        val mh = cached.height
        val pixels = IntArray(mw * mh) { i ->
            val a = mask[i].toInt() and 0xFF
            val dimAlpha = (((128 - a).coerceIn(0, 128) / 128f) * 0.60f * 255f + 0.5f).toInt().coerceIn(0, 153)
            val dist = kotlin.math.abs(a - 128)
            if (dist <= 40) {
                val edgeT = 1f - (dist / 40f)
                val smoothEdge = edgeT * edgeT * (3f - 2f * edgeT)
                val cyanA = (smoothEdge * 255f + 0.5f).toInt().coerceIn(0, 255)
                val outA = maxOf(cyanA, dimAlpha)
                val r = (0x22 * smoothEdge + 0.5f).toInt().coerceIn(0, 255)
                val g = (0xCD * smoothEdge + 0.5f).toInt().coerceIn(0, 255)
                val b = (0xE5 * smoothEdge + 0.5f).toInt().coerceIn(0, 255)
                Color.argb(outA, r, g, b)
            } else if (a < 128) {
                Color.argb(dimAlpha, 0, 0, 0)
            } else {
                0
            }
        }
        return Bitmap.createBitmap(pixels, mw, mh, Bitmap.Config.ARGB_8888)
    }
    private fun sampleSmoothAlpha(mask: ByteArray, mw: Int, mh: Int, fx: Double, fy: Double): Float {
        val x0 = floor(fx).toInt().coerceIn(0, mw - 1)
        val y0 = floor(fy).toInt().coerceIn(0, mh - 1)
        val x1 = (x0 + 1).coerceAtMost(mw - 1)
        val y1 = (y0 + 1).coerceAtMost(mh - 1)
        val tx = (fx - x0).toFloat()
        val ty = (fy - y0).toFloat()
        val a00 = (mask[y0 * mw + x0].toInt() and 0xFF)
        val a10 = (mask[y0 * mw + x1].toInt() and 0xFF)
        val a01 = (mask[y1 * mw + x0].toInt() and 0xFF)
        val a11 = (mask[y1 * mw + x1].toInt() and 0xFF)
        val top = a00 + (a10 - a00) * tx
        val bot = a01 + (a11 - a01) * tx
        val raw = (top + (bot - top) * ty) / 255f
        val t = ((raw - EDGE_LOW) / (EDGE_HIGH - EDGE_LOW)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
    private fun blendOverWhite(pixel: Int, alpha: Float): Int {
        if (alpha >= 0.996f) return pixel
        if (alpha <= 0.004f) return Color.WHITE
        val inv = 1f - alpha
        val r = (Color.red(pixel) * alpha + 255f * inv + 0.5f).toInt().coerceIn(0, 255)
        val g = (Color.green(pixel) * alpha + 255f * inv + 0.5f).toInt().coerceIn(0, 255)
        val b = (Color.blue(pixel) * alpha + 255f * inv + 0.5f).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
    private fun renderMaskedRegion(
        source: Bitmap,
        cached: CachedMask,
        dst: Bitmap,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        dstOffsetX: Int,
        dstOffsetY: Int,
    ) {
        val w = x1 - x0 + 1
        if (w <= 0 || y1 < y0) return
        val mw = cached.width
        val mh = cached.height
        val mask = cached.alpha
        val row = IntArray(w)
        val scaleX = (mw - 1).toDouble() / (source.width - 1).coerceAtLeast(1)
        val scaleY = (mh - 1).toDouble() / (source.height - 1).coerceAtLeast(1)
        for (sy in y0..y1) {
            source.getPixels(row, 0, w, x0, sy, w, 1)
            val fy = (sy * scaleY).coerceIn(0.0, (mh - 1).toDouble())
            for (i in 0 until w) {
                val fx = ((x0 + i) * scaleX).coerceIn(0.0, (mw - 1).toDouble())
                val a = sampleSmoothAlpha(mask, mw, mh, fx, fy)
                row[i] = blendOverWhite(row[i], a)
            }
            dst.setPixels(row, 0, w, dstOffsetX, dstOffsetY + (sy - y0), w, 1)
        }
    }
    fun crop(context: Context, file: File, source: Bitmap, quad: Quad? = null, rotationDegrees: Int = 0): Bitmap {
        val raw = get(context, file) ?: error("No main-page mask available. Choose 4-point crop.")
        val cached = rotateCachedMask(raw, rotationDegrees)
        val mask = cached.alpha
        val mw = cached.width
        val mh = cached.height
        var left = mw; var top = mh; var right = -1; var bottom = -1
        mask.forEachIndexed { i, b ->
            if ((b.toInt() and 0xFF) >= 128) {
                left = minOf(left, i % mw); right = maxOf(right, i % mw)
                top = minOf(top, i / mw); bottom = maxOf(bottom, i / mw)
            }
        }
        check(right >= left && bottom >= top)
        val x0 = (maxOf(0, left - 2).toLong() * (source.width - 1) / (mw - 1)).toInt()
        val y0 = (maxOf(0, top - 2).toLong() * (source.height - 1) / (mh - 1)).toInt()
        val x1 = ((minOf(mw - 1, right + 2).toLong() * (source.width - 1) + (mw - 2)) / (mw - 1)).toInt()
        val y1 = ((minOf(mh - 1, bottom + 2).toLong() * (source.height - 1) + (mh - 2)) / (mh - 1)).toInt()

        if (quad != null) {
            val size = quad.outputSize(source.width, source.height)
            if (size.width >= 16 && size.height >= 16) {
                val maskedSource = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
                try {
                    val compositedOnGpu = NativeImaging.compositeMaskOnWhite(source, mask, mw, mh, maskedSource)
                    if (!compositedOnGpu) {
                        maskedSource.eraseColor(Color.WHITE)
                        val qxs = floatArrayOf(quad.topLeft.x, quad.topRight.x, quad.bottomRight.x, quad.bottomLeft.x)
                        val qys = floatArrayOf(quad.topLeft.y, quad.topRight.y, quad.bottomRight.y, quad.bottomLeft.y)
                        val rx0 = maxOf(x0, floor(qxs.min()).toInt().coerceIn(0, source.width - 1))
                        val ry0 = maxOf(y0, floor(qys.min()).toInt().coerceIn(0, source.height - 1))
                        val rx1 = minOf(x1, ceil(qxs.max()).toInt().coerceIn(0, source.width - 1))
                        val ry1 = minOf(y1, ceil(qys.max()).toInt().coerceIn(0, source.height - 1))
                        renderMaskedRegion(source, cached, maskedSource, rx0, ry0, rx1, ry1, rx0, ry0)
                    }
                    val warped = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                    if (NativeImaging.warpBitmap(maskedSource, warped, quad.toFloatArray())) {
                        return warped
                    }
                    warped.recycle()
                } finally {
                    maskedSource.recycle()
                }
            }
        }

        val out = Bitmap.createBitmap(x1 - x0 + 1, y1 - y0 + 1, Bitmap.Config.ARGB_8888)
        renderMaskedRegion(source, cached, out, x0, y0, x1, y1, 0, 0)
        return out
    }
}

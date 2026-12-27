package com.redisense.rediscan.feature.capture

import android.graphics.PointF
import androidx.compose.ui.geometry.Offset
import com.redisense.rediscan.core.imaging.Quad
import kotlin.math.min

/** Clockwise image-space corners, with enough separation for a non-degenerate perspective warp. */
internal fun isValidCropPoints(points: List<Offset>, width: Float, height: Float): Boolean {
    if (points.size != 4 || width <= 0f || height <= 0f || !width.isFinite() || !height.isFinite()) return false
    if (points.any { !it.x.isFinite() || !it.y.isFinite() || it.x !in 0f..width || it.y !in 0f..height }) return false
    val minimumEdge = min(width, height) * .01f
    val clearance = min(width, height) * .002f
    var twiceArea = 0f
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % 4]
        val c = points[(i + 2) % 4]
        val edge = b - a
        val length = edge.getDistance()
        if (length < minimumEdge) return false
        val turn = edge.x * (c.y - b.y) - edge.y * (c.x - b.x)
        if (turn <= clearance * length) return false
        twiceArea += a.x * b.y - b.x * a.y
    }
    return twiceArea >= width * height * .0002f
}

/** Clamp the whole gesture together, stopping at the closest valid point before an edge crosses. */
internal fun constrainCropPoints(current: List<Offset>, proposed: List<Offset>, width: Float, height: Float): List<Offset> {
    if (width <= 0 || height <= 0 || !width.isFinite() || !height.isFinite()) return current
    val fallback = listOf(Offset.Zero, Offset(width, 0f), Offset(width, height), Offset(0f, height))
    val start = current.takeIf { isValidCropPoints(it, width, height) } ?: fallback
    if (proposed.size != 4 || proposed.any { !it.x.isFinite() || !it.y.isFinite() }) return start
    val target = proposed.map { Offset(it.x.coerceIn(0f, width), it.y.coerceIn(0f, height)) }
    if (isValidCropPoints(target, width, height)) return target
    var low = 0f
    var high = 1f
    repeat(24) {
        val fraction = (low + high) / 2f
        val candidate = start.zip(target) { a, b -> a + (b - a) * fraction }
        if (isValidCropPoints(candidate, width, height)) low = fraction else high = fraction
    }
    return start.zip(target) { a, b -> a + (b - a) * low }
}

internal fun constrainCropQuad(current: Quad, proposed: Quad, width: Int, height: Int): Quad {
    fun points(quad: Quad) = Quad.CornerId.entries.map { quad.corner(it).let { p -> Offset(p.x, p.y) } }
    val result = constrainCropPoints(points(current), points(proposed), width.toFloat(), height.toFloat())
    return Quad(PointF(result[0].x, result[0].y), PointF(result[1].x, result[1].y),
        PointF(result[2].x, result[2].y), PointF(result[3].x, result[3].y))
}

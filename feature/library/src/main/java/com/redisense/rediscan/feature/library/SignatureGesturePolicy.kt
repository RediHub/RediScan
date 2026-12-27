package com.redisense.rediscan.feature.library

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.redisense.rediscan.core.imaging.SignatureCompositor
import kotlin.math.*

internal enum class SignatureControl(val x: Float = 0f, val y: Float = 0f) {
    MOVE, TOP_LEFT(-1f, -1f), TOP_RIGHT(1f, -1f), BOTTOM_LEFT(-1f, 1f), BOTTOM_RIGHT(1f, 1f), ROTATE,
}

/** A dedicated rotation event must never carry stale placement or size back into current state. */
internal fun PlacementTransformUi.withSignatureRotation(degrees: Float): PlacementTransformUi =
    if (degrees.isFinite()) copy(rotationDegrees = degrees) else this

internal fun rotateSignatureVector(point: Offset, degrees: Float): Offset {
    val radians = Math.toRadians(degrees.toDouble())
    return Offset((point.x * cos(radians) - point.y * sin(radians)).toFloat(),
        (point.x * sin(radians) + point.y * cos(radians)).toFloat())
}

internal fun signatureCenter(t: PlacementTransformUi, page: IntSize) = Offset(t.centerXNorm * page.width, t.centerYNorm * page.height)

internal fun signatureBaseSize(page: IntSize, aspect: Float): Offset {
    val width = page.width * SignatureCompositor.BASE_WIDTH_FRACTION
    return Offset(width, width * aspect)
}

internal fun signatureControlPoint(control: SignatureControl, t: PlacementTransformUi, page: IntSize, aspect: Float, padding: Float): Offset {
    val base = signatureBaseSize(page, aspect)
    val half = base * (t.scale / 2f) + Offset(padding, padding)
    val local = if (control == SignatureControl.ROTATE) Offset(0f, -half.y - padding * 1.5f)
        else Offset(control.x * half.x, control.y * half.y)
    return signatureCenter(t, page) + rotateSignatureVector(local, t.rotationDegrees)
}

/** Pick once on pointer-down. Handles have priority; dragging outside the signature does nothing. */
internal fun hitSignatureControl(point: Offset, t: PlacementTransformUi, page: IntSize, aspect: Float, radius: Float): SignatureControl? {
    val handles = SignatureControl.entries.filter { it != SignatureControl.MOVE }
    val nearest = handles.minBy { (point - signatureControlPoint(it, t, page, aspect, radius)).getDistanceSquared() }
    if ((point - signatureControlPoint(nearest, t, page, aspect, radius)).getDistance() <= radius) return nearest
    val local = rotateSignatureVector(point - signatureCenter(t, page), -t.rotationDegrees)
    val half = signatureBaseSize(page, aspect) * (t.scale / 2f) + Offset(radius / 2, radius / 2)
    return SignatureControl.MOVE.takeIf { abs(local.x) <= half.x && abs(local.y) <= half.y }
}

internal fun dragSignature(start: PlacementTransformUi, control: SignatureControl, down: Offset, current: Offset, page: IntSize, aspect: Float): PlacementTransformUi {
    if (page.width <= 0 || page.height <= 0) return start
    val center = signatureCenter(start, page)
    val next = when (control) {
        SignatureControl.MOVE -> start.copy(centerXNorm = start.centerXNorm + (current.x - down.x) / page.width,
            centerYNorm = start.centerYNorm + (current.y - down.y) / page.height)
        SignatureControl.ROTATE -> {
            val a = down - center
            val b = current - center
            val delta = Math.toDegrees((atan2(b.y, b.x) - atan2(a.y, a.x)).toDouble()).toFloat()
            start.copy(rotationDegrees = start.rotationDegrees + delta)
        }
        else -> {
            val base = signatureBaseSize(page, aspect)
            val diagonal = Offset(control.x * base.x, control.y * base.y)
            val delta = rotateSignatureVector(current - down, -start.rotationDegrees)
            val scale = (start.scale + (delta.x * diagonal.x + delta.y * diagonal.y) / diagonal.getDistanceSquared()).coerceIn(0.2f, 5f)
            val anchor = center - rotateSignatureVector(diagonal * (start.scale / 2), start.rotationDegrees)
            val newCenter = anchor + rotateSignatureVector(diagonal * (scale / 2), start.rotationDegrees)
            start.copy(scale = scale, centerXNorm = newCenter.x / page.width, centerYNorm = newCenter.y / page.height)
        }
    }
    return next.copy(centerXNorm = next.centerXNorm.coerceIn(0f, 1f), centerYNorm = next.centerYNorm.coerceIn(0f, 1f))
}

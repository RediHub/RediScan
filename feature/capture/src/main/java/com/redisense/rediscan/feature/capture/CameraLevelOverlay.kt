package com.redisense.rediscan.feature.capture

import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.abs
import kotlin.math.roundToInt

/** Transparent, non-interactive level guide drawn over the live preview. */
@Composable
internal fun CameraLevelOverlay(
    state: CameraLevelState?,
    modifier: Modifier = Modifier,
) {
    if (state == null) return
    val density = LocalDensity.current.density
    Canvas(
        modifier = modifier.fillMaxSize().semantics {
            contentDescription = state.levelDescription()
        },
    ) {
        drawIntoCanvas { canvas ->
            drawCameraLevelOverlay(canvas.nativeCanvas, size.width, size.height, density, state)
        }
    }
}

/** Draw entry point also used by instrumentation tests with a Bitmap canvas. */
internal fun drawCameraLevelOverlay(
    canvas: AndroidCanvas,
    widthPx: Float,
    heightPx: Float,
    density: Float,
    state: CameraLevelState,
) {
    if (widthPx <= 0f || heightPx <= 0f || density <= 0f || !density.isFinite()) return
    val centerX = widthPx * 0.5f
    val centerY = heightPx * 0.5f
    val unit = density
    val white = 0xFFEEEEEE.toInt()
    val ringWhite = 0xD9DDDDDD.toInt()
    val alignedYellow = 0xFFF2D179.toInt()
    val alignedGreen = 0xFFA8FF00.toInt()
    val ringColor = if (state.mode == CameraLevelMode.FLAT && state.flatAligned) alignedYellow else ringWhite

    fun paint(color: Int, strokeDp: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = strokeDp * unit
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    val ringPaint = paint(ringColor, 1f)
    val ringRadius = 30f * unit
    if (state.mode == CameraLevelMode.UPRIGHT) {
        canvas.save()
        canvas.rotate(state.uprightRotationDegrees.toFloat(), centerX, centerY)
        val bounds = RectF(centerX - ringRadius, centerY - ringRadius,
            centerX + ringRadius, centerY + ringRadius)
        // Small left/right openings match the reference horizon gauge.
        canvas.drawArc(bounds, 8f, 164f, false, ringPaint)
        canvas.drawArc(bounds, 188f, 164f, false, ringPaint)
        drawUpright(
            canvas = canvas,
            centerX = centerX,
            centerY = centerY,
            unit = unit,
            state = state,
            white = white,
            alignedYellow = alignedYellow,
            alignedGreen = alignedGreen,
            makePaint = ::paint,
        )
        canvas.restore()
    } else {
        canvas.drawCircle(centerX, centerY, ringRadius, ringPaint)
        drawFlat(
            canvas = canvas,
            centerX = centerX,
            centerY = centerY,
            unit = unit,
            state = state,
            white = white,
            alignedYellow = alignedYellow,
            makePaint = ::paint,
        )
    }
}

private fun drawUpright(
    canvas: AndroidCanvas,
    centerX: Float,
    centerY: Float,
    unit: Float,
    state: CameraLevelState,
    white: Int,
    alignedYellow: Int,
    alignedGreen: Int,
    makePaint: (Int, Float) -> Paint,
) {
    val ticks = intArrayOf(-3, -2, -1, 1, 2, 3)
    fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)
    val rungWhite = withAlpha(white, 0xCC)

    // The six pitch-scale rungs stay fixed to the gauge; only the selected gravity band is green.
    for (tick in ticks) {
        val y = centerY - tick * 5f * unit
        val lengthDp = when (abs(tick)) {
            1 -> 7f
            2 -> 13f
            else -> 21f
        }
        val active = tick == state.pitchRung
        val color = if (active) alignedGreen else rungWhite
        val tickPaint = makePaint(color, if (active) 1.8f else 1.25f)
        canvas.drawLine(centerX - lengthDp * 0.5f * unit, y,
            centerX + lengthDp * 0.5f * unit, y, tickPaint)
    }

    // Fixed stubs are underneath the moving roll line so the aligned line
    // remains gold all the way to its endpoints.
    val fixedPaint = makePaint(white, 1.4f)
    canvas.drawLine(centerX - 42f * unit, centerY, centerX - 26f * unit, centerY, fixedPaint)
    canvas.drawLine(centerX + 26f * unit, centerY, centerX + 42f * unit, centerY, fixedPaint)

    val roll = state.rollDegrees.takeIf { it.isFinite() }?.coerceIn(-90f, 90f) ?: 0f
    val rollPaint = makePaint(if (state.rollAligned) alignedYellow else white, 1.7f)
    canvas.save()
    canvas.rotate(roll, centerX, centerY)
    canvas.drawLine(centerX - 42f * unit, centerY, centerX + 42f * unit, centerY, rollPaint)
    canvas.restore()

    // A centered pitch cue stays gauge-horizontal and visible over the horizon line.
    val centerLengthDp = if (state.pitchCentered) 13f else 7f
    val centerColor = withAlpha(if (state.pitchCentered) alignedYellow else white, 0xCC)
    val centerPaint = makePaint(centerColor, 1.9f)
    canvas.drawLine(centerX - centerLengthDp * 0.5f * unit, centerY,
        centerX + centerLengthDp * 0.5f * unit, centerY, centerPaint)
}

private fun drawFlat(
    canvas: AndroidCanvas,
    centerX: Float,
    centerY: Float,
    unit: Float,
    state: CameraLevelState,
    white: Int,
    alignedYellow: Int,
    makePaint: (Int, Float) -> Paint,
) {
    fun plus(x: Float, y: Float, armDp: Float, color: Int, strokeDp: Float) {
        val p = makePaint(color, strokeDp)
        canvas.drawLine(x - armDp * unit, y, x + armDp * unit, y, p)
        canvas.drawLine(x, y - armDp * unit, x, y + armDp * unit, p)
    }

    if (state.flatAligned) {
        plus(centerX, centerY, 9f, alignedYellow, 1.7f)
    } else {
        plus(centerX, centerY, 8f, white, 1.35f)
        val xOffset = state.flatOffsetX.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        val yOffset = state.flatOffsetY.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        val radialScale = maxOf(1f, kotlin.math.hypot(xOffset, yOffset))
        plus(centerX + xOffset / radialScale * 28f * unit, centerY + yOffset / radialScale * 28f * unit,
            9f, white, 1.7f)
    }
}

private fun CameraLevelState.levelDescription(): String = when (mode) {
    CameraLevelMode.UPRIGHT -> {
        val roll = rollDegrees.takeIf { it.isFinite() }?.roundToInt() ?: 0
        val pitch = pitchDegrees.takeIf { it.isFinite() }?.roundToInt() ?: 0
        "Upright level guide. Roll $roll degrees, pitch $pitch degrees. " +
            if (rollAligned) "Horizon aligned." else "Horizon tilted."
    }
    CameraLevelMode.FLAT -> if (flatAligned) "Flat level guide. Aligned." else "Flat level guide. Move the device toward the center target."
}

package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.redisense.rediscan.core.ui.RsTokens

/**
 * Magnifier loupe — the most-used repair tool in the app (SPEC.md §5): the
 * finger covers the exact pixel it's trying to place, so this shows a
 * zoomed circular crop around [focalPoint] (in [sourceBitmap]'s own pixel
 * space). Pure presentation only — positioning (offset above the finger,
 * flipped below near the top edge) is the caller's job, per the plan.
 */
@Composable
fun MagnifierLoupe(
    sourceBitmap: Bitmap,
    focalPoint: Offset,
    modifier: Modifier = Modifier,
    diameter: Dp = 104.dp,
    zoom: Float = 2.0f,
    quadBitmapPoints: List<Offset>? = null,
    isCorner: Boolean = true,
    edgeAngleDegrees: Float = 0f,
) {
    val imageBitmap = remember(sourceBitmap) { sourceBitmap.asImageBitmap() }

    Canvas(modifier = modifier.size(diameter)) {
        drawMagnifierLoupe(
            imageBitmap = imageBitmap,
            focalPoint = focalPoint,
            zoom = zoom,
            quadBitmapPoints = quadBitmapPoints,
            isCorner = isCorner,
            edgeAngleDegrees = edgeAngleDegrees,
        )
    }
}

internal fun DrawScope.drawMagnifierLoupe(
    imageBitmap: ImageBitmap,
    focalPoint: Offset,
    zoom: Float,
    quadBitmapPoints: List<Offset>? = null,
    isCorner: Boolean = true,
    edgeAngleDegrees: Float = 0f,
) {
    val radiusPx = size.minDimension / 2f
    val center = Offset(size.width / 2f, size.height / 2f)

    clipPath(Path().apply { addOval(Rect(Offset.Zero, Size(size.width, size.height))) }) {
        // Pure black out-of-bounds backing for the magnifier loupe.
        drawRect(Color.Black)
        withTransform({
            translate(center.x, center.y)
            scale(zoom, zoom, pivot = Offset.Zero)
            translate(-focalPoint.x, -focalPoint.y)
        }) {
            drawImage(imageBitmap)
            if (quadBitmapPoints != null && quadBitmapPoints.size == 4) {
                val quadPath = Path().apply {
                    moveTo(quadBitmapPoints[0].x, quadBitmapPoints[0].y)
                    lineTo(quadBitmapPoints[1].x, quadBitmapPoints[1].y)
                    lineTo(quadBitmapPoints[2].x, quadBitmapPoints[2].y)
                    lineTo(quadBitmapPoints[3].x, quadBitmapPoints[3].y)
                    close()
                }
                drawPath(
                    path = quadPath,
                    color = RsTokens.PrimaryBlue,
                    style = Stroke(
                        width = 2.dp.toPx() / zoom,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f / zoom, 8f / zoom), 0f),
                    ),
                )
            }
        }
        if (isCorner) {
            val handleRadius = 6.25.dp.toPx()
            drawCircle(color = Color.White, radius = handleRadius, center = center)
            drawCircle(color = RsTokens.PrimaryBlue, radius = handleRadius, center = center, style = Stroke(width = 1.75.dp.toPx()))
        } else {
            val pillLength = 34.dp.toPx()
            val pillThickness = 7.5.dp.toPx()
            val topLeft = Offset(center.x - pillLength / 2f, center.y - pillThickness / 2f)
            val pillSize = Size(pillLength, pillThickness)
            val cornerRadius = CornerRadius(pillThickness / 2f)
            rotate(degrees = edgeAngleDegrees, pivot = center) {
                drawRoundRect(color = Color.White, topLeft = topLeft, size = pillSize, cornerRadius = cornerRadius)
                drawRoundRect(color = RsTokens.PrimaryBlue, topLeft = topLeft, size = pillSize, cornerRadius = cornerRadius, style = Stroke(width = 1.75.dp.toPx()))
            }
        }
    }

    drawCircle(color = Color(0xFFD8D8DC).copy(alpha = 0.85f), radius = radiusPx, style = Stroke(width = 1.5.dp.toPx()))
}

package com.redisense.rediscan.feature.library

import androidx.compose.ui.geometry.Offset
import kotlin.math.max

/** Keeps a fitted image inside its viewport after zoom and pan transforms. */
internal fun constrainViewerPan(
    imageWidth: Float,
    imageHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    zoom: Float,
    pan: Offset,
): Offset {
    val values = floatArrayOf(imageWidth, imageHeight, viewportWidth, viewportHeight, zoom, pan.x, pan.y)
    if (values.any { !it.isFinite() } || imageWidth <= 0f || imageHeight <= 0f ||
        viewportWidth <= 0f || viewportHeight <= 0f || zoom <= 1f
    ) return Offset.Zero

    val maxX = max(0f, (imageWidth * zoom - viewportWidth) / 2f)
    val maxY = max(0f, (imageHeight * zoom - viewportHeight) / 2f)
    val boundedX = if (maxX == 0f) 0f else pan.x.coerceIn(-maxX, maxX)
    val boundedY = if (maxY == 0f) 0f else pan.y.coerceIn(-maxY, maxY)
    return Offset(boundedX, boundedY)
}

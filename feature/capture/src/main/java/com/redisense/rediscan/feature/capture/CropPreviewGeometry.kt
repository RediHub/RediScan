package com.redisense.rediscan.feature.capture

import androidx.compose.ui.geometry.Rect
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/** Match Compose padding's integer pixel measurement, even in very small viewports. */
internal fun cropPreviewGutter(boxWidth: Float, boxHeight: Float, requested: Float): Float {
    if (!boxWidth.isFinite() || !boxHeight.isFinite() || !requested.isFinite()) return 0f
    val available = floor((min(boxWidth, boxHeight) - 1f) / 2f).coerceAtLeast(0f)
    return min(requested.coerceAtLeast(0f).roundToInt().toFloat(), available)
}

/**
 * ContentScale.Fit's own centered-letterbox rect — kept in sync with what Image actually renders.
 * Fit the entire image inside a handle gutter; never move an individual quad point.
 */
internal fun cropPreviewFitRect(
    boxWidth: Float,
    boxHeight: Float,
    contentWidth: Float,
    contentHeight: Float,
    gutterPx: Float,
): Rect {
    if (listOf(boxWidth, boxHeight, contentWidth, contentHeight).any { !it.isFinite() || it <= 0f } ||
        !gutterPx.isFinite()) return Rect.Zero
    val gutter = cropPreviewGutter(boxWidth, boxHeight, gutterPx)
    val scale = min((boxWidth - gutter * 2f) / contentWidth, (boxHeight - gutter * 2f) / contentHeight)
    val width = contentWidth * scale
    val height = contentHeight * scale
    val left = (boxWidth - width) / 2f
    val top = (boxHeight - height) / 2f
    return Rect(left, top, left + width, top + height)
}

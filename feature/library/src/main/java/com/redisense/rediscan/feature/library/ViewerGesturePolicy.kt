package com.redisense.rediscan.feature.library

import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.unit.IntSize

internal data class ViewerTransform(val zoom: Float, val pan: Offset)

/** Null leaves the current transform untouched and allows ordinary pager swipes. */
internal fun applyViewerGesture(
    current: ViewerTransform,
    event: PointerEvent,
    imageSize: IntSize,
    viewportSize: IntSize,
): ViewerTransform? {
    val pressedCount = event.changes.count { it.pressed }
    // Up events have no centroid. Even multiplying its NaN coordinates by zero
    // invalidates an otherwise unchanged pan, causing the bounds guard to recenter.
    if (pressedCount == 0 || (pressedCount == 1 && current.zoom <= 1f)) return null
    val zoom = (current.zoom * event.calculateZoom()).coerceIn(1f, 5f)
    val ratio = zoom / current.zoom
    val boundedPan = constrainViewerPan(imageSize.width.toFloat(), imageSize.height.toFloat(),
        viewportSize.width.toFloat(), viewportSize.height.toFloat(), current.zoom, current.pan)
    val anchorCorrection = if (ratio == 1f) Offset.Zero else {
        val centroid = event.calculateCentroid(useCurrent = false) - Offset(
            viewportSize.width / 2f, viewportSize.height / 2f,
        )
        centroid * (1f - ratio)
    }
    val pan = boundedPan * ratio + anchorCorrection + event.calculatePan()
    return ViewerTransform(zoom, constrainViewerPan(imageSize.width.toFloat(), imageSize.height.toFloat(),
        viewportSize.width.toFloat(), viewportSize.height.toFloat(), zoom, pan))
}

internal const val DOUBLE_TAP_ZOOM = 2.5f

/**
 * Samsung Gallery-style double-tap zoom target:
 * zooms smoothly into [tapPosition] at [DOUBLE_TAP_ZOOM] when unzoomed,
 * or resets cleanly back to 1× centered when already zoomed in.
 */
internal fun doubleTapViewerTransform(
    current: ViewerTransform,
    tapPosition: Offset,
    imageSize: IntSize,
    viewportSize: IntSize,
): ViewerTransform {
    if (current.zoom > 1.05f) return ViewerTransform(1f, Offset.Zero)
    val centroid = tapPosition - Offset(viewportSize.width / 2f, viewportSize.height / 2f)
    val rawPan = centroid * (1f - DOUBLE_TAP_ZOOM)
    val boundedPan = constrainViewerPan(
        imageSize.width.toFloat(), imageSize.height.toFloat(),
        viewportSize.width.toFloat(), viewportSize.height.toFloat(),
        DOUBLE_TAP_ZOOM, rawPan,
    )
    return ViewerTransform(DOUBLE_TAP_ZOOM, boundedPan)
}

package com.redisense.rediscan.feature.capture

internal data class ImagePoint(val x: Float, val y: Float)

/** Fits the center-cropped analysis stream inside the full still sensor field without stretching. */
internal fun sensorPointToFittedImage(
    x: Float,
    y: Float,
    analysisWidth: Int,
    analysisHeight: Int,
    rotationDegrees: Int,
    imageWidth: Int,
    imageHeight: Int,
): ImagePoint {
    val rotation = ((rotationDegrees % 360) + 360) % 360
    val rotatedWidth = if (rotation % 180 == 0) analysisWidth.toFloat() else analysisHeight.toFloat()
    val rotatedHeight = if (rotation % 180 == 0) analysisHeight.toFloat() else analysisWidth.toFloat()
    val rotated = when (rotation) {
        90 -> ImagePoint(analysisHeight - y, x)
        180 -> ImagePoint(analysisWidth - x, analysisHeight - y)
        270 -> ImagePoint(y, analysisWidth - x)
        else -> ImagePoint(x, y)
    }

    val scale = minOf(imageWidth / rotatedWidth, imageHeight / rotatedHeight)
    return ImagePoint(
        x = rotated.x * scale + (imageWidth - rotatedWidth * scale) / 2f,
        y = rotated.y * scale + (imageHeight - rotatedHeight * scale) / 2f,
    )
}

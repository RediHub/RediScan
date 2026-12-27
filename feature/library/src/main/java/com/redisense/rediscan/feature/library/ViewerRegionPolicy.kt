package com.redisense.rediscan.feature.library

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/** Source-pixel bounds to decode for the current viewer viewport. */
internal data class ViewerRegion(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val sampleSize: Int,
)

/** Calculates a bounded source crop for a centered, zoomed image with viewport-relative pan. */
internal fun viewerRegion(
    sourceWidth: Int,
    sourceHeight: Int,
    imageWidth: Float,
    imageHeight: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    zoom: Float,
    panX: Float,
    panY: Float,
): ViewerRegion? {
    if (sourceWidth <= 0 || sourceHeight <= 0) return null
    val inputs = floatArrayOf(imageWidth, imageHeight, viewportWidth, viewportHeight, zoom, panX, panY)
    if (inputs.any { !it.isFinite() } || imageWidth <= 0f || imageHeight <= 0f ||
        viewportWidth <= 0f || viewportHeight <= 0f || zoom <= MIN_ZOOM
    ) return null

    val leftOnImage = imageWidth / 2.0 + (-viewportWidth / 2.0 - panX) / zoom
    val rightOnImage = imageWidth / 2.0 + (viewportWidth / 2.0 - panX) / zoom
    val topOnImage = imageHeight / 2.0 + (-viewportHeight / 2.0 - panY) / zoom
    val bottomOnImage = imageHeight / 2.0 + (viewportHeight / 2.0 - panY) / zoom

    // The expression above is the inverse of graphicsLayer's center pivot and pan translation.
    val scaleX = sourceWidth / imageWidth.toDouble()
    val scaleY = sourceHeight / imageHeight.toDouble()
    val visibleLeft = leftOnImage * scaleX
    val visibleRight = rightOnImage * scaleX
    val visibleTop = topOnImage * scaleY
    val visibleBottom = bottomOnImage * scaleY
    if (visibleRight <= 0.0 || visibleBottom <= 0.0 || visibleLeft >= sourceWidth || visibleTop >= sourceHeight) return null

    val padX = (visibleRight - visibleLeft) * REGION_PADDING
    val padY = (visibleBottom - visibleTop) * REGION_PADDING
    val left = floor((visibleLeft - padX).coerceIn(0.0, sourceWidth.toDouble())).toInt()
    val top = floor((visibleTop - padY).coerceIn(0.0, sourceHeight.toDouble())).toInt()
    val right = ceil((visibleRight + padX).coerceIn(0.0, sourceWidth.toDouble())).toInt()
    val bottom = ceil((visibleBottom + padY).coerceIn(0.0, sourceHeight.toDouble())).toInt()
    if (right <= left || bottom <= top) return null

    val width = (right - left).toLong()
    val height = (bottom - top).toLong()
    val pixels = width * height
    val screenPixelsPerSourcePixel = maxOf(
        imageWidth.toDouble() * zoom / sourceWidth,
        imageHeight.toDouble() * zoom / sourceHeight,
    )
    // Keep at least 1.5 decoded pixels per on-screen pixel whenever the memory cap allows it.
    val densityLimit = 1.0 / (SAMPLES_PER_SCREEN_PIXEL * screenPixelsPerSourcePixel)
    var sample = 1
    while (sample <= MAX_SAMPLE_SIZE / 2 && sample * 2 <= densityLimit) sample *= 2
    val requiredForBudget = ceil(sqrt(pixels.toDouble() / MAX_DECODED_PIXELS)).toLong().coerceAtLeast(1)
    while (sample < requiredForBudget && sample <= MAX_SAMPLE_SIZE / 2) sample *= 2
    // Align requested origins to both the codec's even-pixel grid and the sampled pixel grid.
    // This keeps the visible crop and its draw coordinates identical for every sample size.
    fun alignedOrigin(value: Int): Int = (value.toLong() / (2L * sample) * (2L * sample)).toInt()
    while (decodedDimension((right - alignedOrigin(left)).toLong(), sample) *
        decodedDimension((bottom - alignedOrigin(top)).toLong(), sample) > MAX_DECODED_PIXELS &&
        sample <= MAX_SAMPLE_SIZE / 2
    ) sample *= 2
    return ViewerRegion(alignedOrigin(left), alignedOrigin(top), right, bottom, sample)
}

private fun decodedDimension(dimension: Long, sampleSize: Int): Long = (dimension + sampleSize - 1L) / sampleSize

private const val MIN_ZOOM = 1.01f
private const val REGION_PADDING = 0.10
private const val SAMPLES_PER_SCREEN_PIXEL = 1.5
private const val MAX_DECODED_PIXELS = 8_000_000.0
private const val MAX_SAMPLE_SIZE = 1 shl 30

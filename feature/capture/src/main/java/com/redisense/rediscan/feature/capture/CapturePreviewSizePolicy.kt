package com.redisense.rediscan.feature.capture

import kotlin.math.abs

internal data class CapturePreviewSize(val width: Int, val height: Int) {
    val fullHd: Boolean
        get() = width > 0 && height > 0 && minOf(width, height) >= 1080 && maxOf(width, height) >= 1920

    val pixelCount: Long
        get() = width.toLong() * height
}

/** Selects advertised, bounded camera outputs for CPU preview, with the existing VGA fallback. */
internal fun capturePreviewCandidates(
    advertised: List<CapturePreviewSize>,
    stillWidth: Int,
    stillHeight: Int,
): List<CapturePreviewSize> {
    val fallback = CapturePreviewSize(640, 480)
    if (stillWidth <= 0 || stillHeight <= 0) return listOf(fallback)

    val eligible = advertised
        .asSequence()
        .filter { it.width > 0 && it.height > 0 }
        .distinctBy { it.width to it.height }
        .filter { it.pixelCount <= MAX_PREVIEW_PIXELS && maxOf(it.width, it.height) <= MAX_PREVIEW_LONG_EDGE }
        .toList()
    val stillAspect = aspectRatio(stillWidth, stillHeight)
    val ranked = compareBy<CapturePreviewSize> { abs(aspectRatio(it.width, it.height) - stillAspect) }
        .thenBy { abs(it.pixelCount - TARGET_PREVIEW_PIXELS) }
        .thenBy { it.pixelCount }
        .thenBy { maxOf(it.width, it.height) }
        .thenBy { minOf(it.width, it.height) }

    val preferred = eligible
        .filter { minOf(it.width, it.height) >= 1080 }
        .sortedWith(ranked)
    val sub1080Fallback = eligible
        .filter { minOf(it.width, it.height) in 960..1079 && maxOf(it.width, it.height) <= 1920 }
        .sortedWith(ranked)
    val selected = if (preferred.isNotEmpty()) {
        val chosen = preferred.take(MAX_FULL_HD_CANDIDATES).toMutableList()
        val advertised1440 = preferred.firstOrNull { it.width == 1440 && it.height == 1080 }
        val advertised1080 = preferred.firstOrNull { it.width == 1920 && it.height == 1080 }
        val reserve = if (abs(stillAspect - 4.0 / 3.0) < 0.05) {
            advertised1440 ?: advertised1080
        } else {
            advertised1080 ?: advertised1440
        }
        if (reserve != null && reserve !in chosen) {
            if (chosen.size == MAX_FULL_HD_CANDIDATES) chosen.removeAt(chosen.lastIndex)
            chosen += reserve
        }
        chosen.sortedWith(ranked) + sub1080Fallback.take(1)
    } else {
        sub1080Fallback.take(MAX_FULL_HD_CANDIDATES)
    }

    return (selected + fallback).distinctBy { it.width to it.height }
}

private fun aspectRatio(width: Int, height: Int): Double = maxOf(width, height).toDouble() / minOf(width, height)

private const val MAX_FULL_HD_CANDIDATES = 3
private const val MAX_PREVIEW_LONG_EDGE = 2560
private const val MAX_PREVIEW_PIXELS = 4_000_000L
private const val TARGET_PREVIEW_PIXELS = 1440L * 1080L

package com.redisense.rediscan.feature.capture

import kotlin.math.max

internal data class FrameLimitInput(
    val width: Int,
    val height: Int,
    val availableMemoryBytes: Long,
    val maxHeapBytes: Long,
    val lowRam: Boolean,
    val lastCaptureMs: Long? = null,
    val lastMergeMs: Long? = null,
    val queuedPages: Int = 0,
    val maximumFrames: Int = 3,
)

internal data class FrameLimitDecision(val frameCount: Int, val reason: String?)

/**
 * Chooses a fusion burst length without changing the selected capture dimensions.
 * The estimate reserves half of the heap and at least 128 MiB (or 25% of free
 * system memory) for the rest of the app and Android before budgeting fusion.
 *
 * For N frames, the conservative full-resolution estimate is 8 bytes/pixel for
 * the RGB reference plus RGBA output, 1.5 bytes/pixel for every retained YUV420
 * frame, and 3 bytes/pixel for two additional camera picture buffers (reader
 * capacity is two). It adds two downscaled grayscale alignment planes, one
 * downscaled RGBA alignment image (all bounded to a 1024-pixel long side), and
 * 4 MiB for the tile scratch buffer, row buffers, and allocator/object overhead.
 * Thus the full-resolution term is (11 + 1.5*N) * pixels.
 */
internal fun adaptiveFrameLimits(input: FrameLimitInput): FrameLimitDecision {
    if (input.width <= 0 || input.height <= 0 || input.availableMemoryBytes <= 0L ||
        input.maxHeapBytes <= 0L || input.queuedPages < 0 || input.maximumFrames !in 1..MAX_SUPPORTED_FRAMES ||
        input.lastCaptureMs?.let { it < 0L } == true || input.lastMergeMs?.let { it < 0L } == true
    ) {
        return FrameLimitDecision(1, "Invalid frame-limit inputs; using one frame.")
    }

    val pixelCount = input.width.toLong() * input.height.toLong()
    val safeBudget = safeMemoryBudget(input.availableMemoryBytes, input.maxHeapBytes)
    val memoryFrameLimit = (input.maximumFrames downTo 1).firstOrNull { frameCount ->
        estimateFusionBytes(input.width, input.height, pixelCount, frameCount)?.let { it <= safeBudget } == true
    } ?: 0

    if (memoryFrameLimit == 0) {
        return FrameLimitDecision(1, "One full-resolution frame exceeds the safe memory budget; using one frame.")
    }

    var frameLimit = minOf(input.maximumFrames, memoryFrameLimit)
    val reasons = mutableListOf<String>()
    if (memoryFrameLimit < input.maximumFrames) {
        reasons += "Safe memory budget allows up to $memoryFrameLimit frames at the selected resolution."
    }

    if (input.lowRam) {
        frameLimit = minOf(frameLimit, 1)
        reasons += "Low-memory device limits fusion to one frame."
    }

    when {
        input.queuedPages >= 2 -> {
            frameLimit = minOf(frameLimit, 1)
            reasons += "Queued pages limit fusion to one frame."
        }
        input.queuedPages == 1 -> {
            frameLimit = minOf(frameLimit, 2)
            reasons += "A queued page limits fusion to two frames."
        }
    }

    input.lastCaptureMs?.let { captureMs ->
        when {
            captureMs >= VERY_SLOW_CAPTURE_MS -> {
                frameLimit = minOf(frameLimit, 1)
                reasons += "Slow capture limits fusion to one frame."
            }
            captureMs >= SLOW_CAPTURE_MS -> {
                frameLimit = minOf(frameLimit, 2)
                reasons += "Slow capture limits fusion to two frames."
            }
        }
    }

    input.lastMergeMs?.let { mergeMs ->
        when {
            mergeMs >= VERY_SLOW_MERGE_MS -> {
                frameLimit = minOf(frameLimit, 1)
                reasons += "Slow merge limits fusion to one frame."
            }
            mergeMs >= SLOW_MERGE_MS -> {
                frameLimit = minOf(frameLimit, 2)
                reasons += "Slow merge limits fusion to two frames."
            }
        }
    }

    return FrameLimitDecision(frameLimit, reasons.takeIf { it.isNotEmpty() }?.joinToString(" "))
}

private fun safeMemoryBudget(availableMemoryBytes: Long, maxHeapBytes: Long): Long {
    val heapBudget = maxHeapBytes / HEAP_BUDGET_DIVISOR
    val availableReserve = max(MIN_AVAILABLE_RESERVE_BYTES, availableMemoryBytes / AVAILABLE_RESERVE_DIVISOR)
    val systemBudget = (availableMemoryBytes - availableReserve).coerceAtLeast(0L)
    return minOf(heapBudget, systemBudget)
}

private fun estimateFusionBytes(width: Int, height: Int, pixelCount: Long, frameCount: Int): Long? {
    // Twice the model: RGB reference/output + two camera buffers = 22,
    // plus 3 for every retained YUV420 fusion frame. Divide by two, rounding up.
    val doubledBytesPerPixel = FULL_RES_BYTES_PER_PIXEL_DOUBLED +
        YUV420_BYTES_PER_PIXEL_DOUBLED * frameCount
    if (pixelCount > (Long.MAX_VALUE - 1L) / doubledBytesPerPixel) return null
    val fullResolutionBytes = (pixelCount * doubledBytesPerPixel + 1L) / 2L

    val longSide = max(width, height).toLong()
    val scale = ceilDiv(longSide, ALIGNMENT_LONG_SIDE_LIMIT)
    val scaledWidth = ceilDiv(width.toLong(), scale)
    val scaledHeight = ceilDiv(height.toLong(), scale)
    if (scaledWidth > Long.MAX_VALUE / scaledHeight) return null
    val alignmentPixels = scaledWidth * scaledHeight
    if (alignmentPixels > (Long.MAX_VALUE - ALIGNMENT_FIXED_OVERHEAD_BYTES) / ALIGNMENT_BYTES_PER_PIXEL) return null

    val alignmentBytes = alignmentPixels * ALIGNMENT_BYTES_PER_PIXEL + ALIGNMENT_FIXED_OVERHEAD_BYTES
    if (fullResolutionBytes > Long.MAX_VALUE - alignmentBytes) return null
    return fullResolutionBytes + alignmentBytes
}

private fun ceilDiv(value: Long, divisor: Long): Long = value / divisor + if (value % divisor == 0L) 0L else 1L

private const val MAX_SUPPORTED_FRAMES = 4
private const val HEAP_BUDGET_DIVISOR = 2L
private const val AVAILABLE_RESERVE_DIVISOR = 4L
private const val MIN_AVAILABLE_RESERVE_BYTES = 128L * 1024L * 1024L
private const val ALIGNMENT_LONG_SIDE_LIMIT = 1024L
private const val ALIGNMENT_BYTES_PER_PIXEL = 6L
private const val ALIGNMENT_FIXED_OVERHEAD_BYTES = 4L * 1024L * 1024L
private const val FULL_RES_BYTES_PER_PIXEL_DOUBLED = 22L
private const val YUV420_BYTES_PER_PIXEL_DOUBLED = 3L
// Sustained capture above 2.5s or merge above 1.5s reduces queued work;
// at 5s/3.5s respectively, use one frame until the pipeline recovers.
private const val SLOW_CAPTURE_MS = 2_500L
private const val VERY_SLOW_CAPTURE_MS = 5_000L
private const val SLOW_MERGE_MS = 1_500L
private const val VERY_SLOW_MERGE_MS = 3_500L

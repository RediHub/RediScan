package com.redisense.rediscan.feature.capture

import kotlin.math.abs
import kotlin.math.roundToInt

/** Sensor-oriented JPEG size. Vendor-only metadata is informational, not a capture contract. */
data class CaptureResolution(val width: Int, val height: Int, val vendorOnly: Boolean = false) {
    val pixelCount: Long get() = width.toLong() * height
    val displayLabel: String get() = label
    val unavailableReason: String? get() = if (vendorOnly) {
        "Samsung lists $label in vendor metadata, but does not expose it as a supported Android JPEG output."
    } else null

    // Camera marketing labels are nominal (e.g. 4000x3000 and 4032x3024 are both 12M).
    val label: String get() {
        val megapixels = pixelCount / 1_000_000.0
        val nominal = listOf(8, 12, 24, 48, 50, 64, 108, 200)
            .minBy { abs(it - megapixels) }
        val rounded = if (abs(nominal - megapixels) / nominal <= 0.05) nominal else megapixels.roundToInt()
        return if (rounded >= 1) "${rounded}M" else "${pixelCount / 1000}K"
    }
}

/** Samsung's vendor list advertises possibilities, NOT verified third-party capture support. */
internal fun samsungVendorResolutions(entries: IntArray): List<CaptureResolution> =
    entries.toList().chunked(4).mapNotNull { entry ->
        if (entry.size != 4 || entry[0] != 33 || entry[3] != 0) return@mapNotNull null
        val (width, height) = entry[1] to entry[2]
        if (width <= 0 || height <= 0 || abs(width.toDouble() / height - 4.0 / 3.0) >= 0.02) {
            return@mapNotNull null
        }
        CaptureResolution(width, height, vendorOnly = true)
            // Only the requested 24/50M modes. 200M needs a separate memory-safe processing path.
            .takeIf { it.label == "24M" || it.label == "50M" }
    }.sortedByDescending { it.pixelCount }.distinctBy { it.label }

internal data class SensorCandidate(val id: String, val area: Double, val focalLength: Double)

/** Observed Samsung encoding, not an advertised or guaranteed high-resolution contract. */
internal const val SAMSUNG_EXPERIMENTAL_PICTURE_USE_CASE = 2L shl 16

internal fun CaptureResolution.matchesExactDimensions(width: Int, height: Int): Boolean =
    (this.width == width && this.height == height) || (this.width == height && this.height == width)

internal fun CaptureResolution.canAttemptSamsungStream(enabled: Boolean, api: Int, cameraAvailable: Boolean): Boolean =
    enabled && api >= 33 && cameraAvailable && vendorOnly && label in listOf("24M", "50M") &&
        pixelCount <= 51_000_000L

/** Prefer the largest rear sensor; focal length only breaks ties (never confuse telephoto with main). */
internal fun selectMainSensor(candidates: List<SensorCandidate>, defaultFocalLength: Double): String? =
    candidates.maxWithOrNull(compareBy<SensorCandidate> { it.area }
        .thenBy { -abs(it.focalLength - defaultFocalLength) })?.id

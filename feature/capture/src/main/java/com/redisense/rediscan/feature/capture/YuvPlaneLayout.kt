package com.redisense.rediscan.feature.capture

/** Bounds checks shared by staging and JVM tests; the last row need not include padding. */
internal object YuvPlaneLayout {
    fun requiredBytes(width: Int, height: Int, rowStride: Int, pixelStride: Int): Long {
        require(width > 0 && height > 0) { "Empty YUV plane" }
        require(rowStride > 0 && pixelStride > 0) { "Invalid YUV stride" }
        val rowBytes = (width - 1L) * pixelStride + 1L
        require(rowBytes <= rowStride) { "YUV rows overlap" }
        return (height - 1L) * rowStride + rowBytes
    }

    fun validate(width: Int, height: Int, rowStride: Int, pixelStride: Int, remaining: Int) {
        require(remaining.toLong() >= requiredBytes(width, height, rowStride, pixelStride)) {
            "Truncated YUV plane"
        }
    }

    fun uprightSize(width: Int, height: Int, rotation: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        require(rotation in setOf(0, 90, 180, 270)) { "Rotation must be a clockwise quarter turn" }
        return if (rotation == 90 || rotation == 270) height to width else width to height
    }
}

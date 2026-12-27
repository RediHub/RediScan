package com.redisense.rediscan.core.data

/** Optional multi-frame processing applied to a captured still. */
enum class CaptureMultiFrameMode {
    OFF,
    FUSION,
    HDR,
    FUSION_HDR;

    val fusionEnabled: Boolean get() = this == FUSION || this == FUSION_HDR
    val hdrEnabled: Boolean get() = this == HDR || this == FUSION_HDR
    val maximumFrames: Int get() = if (this == FUSION_HDR) 4 else 3

    fun withFusionEnabled(enabled: Boolean): CaptureMultiFrameMode = of(enabled, hdrEnabled)
    fun withHdrEnabled(enabled: Boolean): CaptureMultiFrameMode = of(fusionEnabled, enabled)

    companion object {
        fun of(fusionEnabled: Boolean, hdrEnabled: Boolean): CaptureMultiFrameMode = when {
            fusionEnabled && hdrEnabled -> FUSION_HDR
            fusionEnabled -> FUSION
            hdrEnabled -> HDR
            else -> OFF
        }
    }
}

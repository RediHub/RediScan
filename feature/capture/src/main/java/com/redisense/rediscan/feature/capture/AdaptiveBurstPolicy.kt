package com.redisense.rediscan.feature.capture

internal data class AdaptiveBurstDecision(val frameCount: Int, val note: String?)

internal fun chooseAdaptiveFusionFrameCount(
    maxFrameCount: Int,
    requestedHdr: Boolean,
    requestedFusion: Boolean,
    sensitivityIso: Int?,
    exposureNs: Long?,
    sceneStable: Boolean,
): AdaptiveBurstDecision {
    if (maxFrameCount <= 1 || !requestedFusion || requestedHdr) {
        return AdaptiveBurstDecision(maxFrameCount, null)
    }
    if (sensitivityIso == null || sensitivityIso <= 0 || exposureNs == null || exposureNs <= 0L) {
        return AdaptiveBurstDecision(maxFrameCount, null)
    }
    if (sensitivityIso <= 150 && exposureNs <= 20_000_000L && sceneStable) {
        return AdaptiveBurstDecision(
            1,
            "Adaptive burst: 1 frame (bright/steady ISO $sensitivityIso, ${exposureNs / 1_000_000}ms).",
        )
    }
    if (sensitivityIso <= 350 && exposureNs <= 35_000_000L) {
        val target = minOf(maxFrameCount, 2)
        return AdaptiveBurstDecision(
            target,
            "Adaptive burst: $target frames (ISO $sensitivityIso, ${exposureNs / 1_000_000}ms).",
        )
    }
    return AdaptiveBurstDecision(maxFrameCount, null)
}

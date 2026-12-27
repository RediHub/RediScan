package com.redisense.rediscan.feature.capture

import android.os.SystemClock
import kotlin.math.hypot

internal data class LiveQuadUpdate(
    val coords: FloatArray?,
    val isStable: Boolean,
)

/**
 * Smooths live-preview document quads while rejecting isolated 1-frame glitches
 * without stalling during continuous page movement.
 */
internal class LiveQuadSmoother(
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var smoothedCoords: FloatArray? = null
    private var pendingJumpCoords: FloatArray? = null
    private var missCount: Int = 0
    private var stableFrames: Int = 0
    private var lastUpdateMs: Long = -1L

    fun reset() {
        smoothedCoords = null
        pendingJumpCoords = null
        missCount = 0
        stableFrames = 0
        lastUpdateMs = -1L
    }

    fun update(
        chosenCoords: FloatArray?,
        width: Int,
        height: Int,
        nowMs: Long = clockMs(),
    ): LiveQuadUpdate {
        if (smoothedCoords != null && lastUpdateMs >= 0L && (nowMs - lastUpdateMs) >= STALE_TIMEOUT_MS) {
            smoothedCoords = null
            pendingJumpCoords = null
            stableFrames = 0
        }

        if (chosenCoords == null) {
            val hadPendingJump = pendingJumpCoords != null
            stableFrames = 0
            pendingJumpCoords = null
            val stale = lastUpdateMs >= 0L && (nowMs - lastUpdateMs) >= STALE_TIMEOUT_MS
            return if (hadPendingJump || stale || ++missCount >= 2) {
                smoothedCoords = null
                LiveQuadUpdate(null, isStable = false)
            } else {
                LiveQuadUpdate(smoothedCoords, isStable = false)
            }
        }

        missCount = 0
        val prev = smoothedCoords
        val elapsedSinceLast = if (lastUpdateMs >= 0L) (nowMs - lastUpdateMs).coerceAtLeast(0L) else 0L
        var heldPrev = false
        val next = if (prev == null) {
            stableFrames = 1
            pendingJumpCoords = null
            chosenCoords.copyOf()
        } else {
            val diag = hypot(width.toDouble(), height.toDouble()).toFloat().coerceAtLeast(1f)
            val maxJump = maxCornerDist(chosenCoords, prev) / diag
            stableFrames = if (maxJump < 0.018f) (stableFrames + 1).coerceAtMost(10) else 0
            if (maxJump > 0.28f) {
                // Reject an isolated 1-frame giant teleport on fast devices, but snap immediately on
                // slow devices (elapsed >= 350ms) or on the 2nd consecutive large-jump frame.
                if (pendingJumpCoords != null || elapsedSinceLast >= SLOW_DEVICE_SNAP_MS) {
                    pendingJumpCoords = null
                    chosenCoords.copyOf()
                } else {
                    pendingJumpCoords = chosenCoords.copyOf()
                    heldPrev = true
                    prev
                }
            } else {
                pendingJumpCoords = null
                val a = when {
                    maxJump < 0.015f -> 0.30f
                    maxJump < 0.05f -> 0.55f
                    maxJump < 0.14f -> 0.78f
                    else -> 0.92f
                }
                FloatArray(8) { i -> prev[i] + (chosenCoords[i] - prev[i]) * a }
            }
        }
        val isStable = stableFrames >= 4
        smoothedCoords = next
        if (!heldPrev) {
            lastUpdateMs = nowMs
        }
        return LiveQuadUpdate(next, isStable = isStable)
    }

    private companion object {
        const val SLOW_DEVICE_SNAP_MS = 350L
        const val STALE_TIMEOUT_MS = 450L
    }

    private fun maxCornerDist(a: FloatArray, b: FloatArray): Float {
        var max = 0f
        for (i in 0 until 8 step 2) {
            val d = hypot((a[i] - b[i]).toDouble(), (a[i + 1] - b[i + 1]).toDouble()).toFloat()
            if (d > max) max = d
        }
        return max
    }
}

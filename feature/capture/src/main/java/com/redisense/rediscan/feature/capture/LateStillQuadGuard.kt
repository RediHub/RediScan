package com.redisense.rediscan.feature.capture

import java.util.Collections

/**
 * Pure-JVM guard preventing late async still-detection quads from overwriting
 * user-edited crops, while rotating unedited late quads to match current page orientation.
 */
internal class LateStillQuadGuard {
    private val manuallyEditedPageIds = Collections.synchronizedSet(mutableSetOf<String>())

    fun markManuallyEdited(pageId: String) {
        manuallyEditedPageIds.add(pageId)
    }

    fun clearPage(pageId: String) {
        manuallyEditedPageIds.remove(pageId)
    }

    fun clearAll() {
        manuallyEditedPageIds.clear()
    }

    fun isManuallyEdited(pageId: String): Boolean = pageId in manuallyEditedPageIds

    /**
     * Returns the late still quad coordinates [tlX, tlY, trX, trY, brX, brY, blX, blY]
     * rotated into the page's current [width] x [height] ([rotationDegrees] CW),
     * or null if the user has already manually edited [pageId].
     */
    fun resolveLateQuadCoords(
        pageId: String,
        rawCoords: FloatArray,
        width: Int,
        height: Int,
        rotationDegrees: Int,
    ): FloatArray? {
        if (pageId in manuallyEditedPageIds) return null
        val steps = (((rotationDegrees % 360) + 360) % 360) / 90
        if (steps == 0) return rawCoords.copyOf()
        var current = rawCoords.copyOf()
        var w = if (steps % 2 == 0) width else height
        var h = if (steps % 2 == 0) height else width
        repeat(steps) {
            val hMax = (h - 1).coerceAtLeast(0).toFloat()
            // Rotate 90° CW: (x, y) -> (hMax - y, x); TL<-BL, TR<-TL, BR<-TR, BL<-BR
            current = floatArrayOf(
                hMax - current[7], current[6],
                hMax - current[1], current[0],
                hMax - current[3], current[2],
                hMax - current[5], current[4],
            )
            val nextW = h
            h = w
            w = nextW
        }
        return current
    }
}

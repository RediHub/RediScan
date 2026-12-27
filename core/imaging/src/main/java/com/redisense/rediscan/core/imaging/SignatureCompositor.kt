package com.redisense.rediscan.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint

/** A placement's normalized transform (position/scale/rotation, resolution-independent — see SignaturePlacementEntity). */
data class SignaturePlacementTransform(
    val centerXNorm: Float,
    val centerYNorm: Float,
    val scale: Float,
    val rotationDegrees: Float,
)

/**
 * Export-time-only compositing (never during normal viewing/editing — the working page image
 * stays untouched, per spec). No existing "draw bitmap A onto bitmap B" utility exists anywhere
 * in this codebase (every prior `Matrix` use is a whole-bitmap self-rotation) — this is new.
 */
object SignatureCompositor {
    /** Signature's on-page width at scale=1.0, as a fraction of the page's width. */
    const val BASE_WIDTH_FRACTION = 0.28f

    /** Mutates and returns [pageBitmap] (caller decides whether to copy first) with every (transform, signature bitmap) pair drawn on top, centered/rotated/scaled per [BASE_WIDTH_FRACTION]. */
    fun composite(pageBitmap: Bitmap, placements: List<Pair<SignaturePlacementTransform, Bitmap>>): Bitmap {
        val canvas = Canvas(pageBitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        for ((transform, sigBitmap) in placements) {
            val baseWidthPx = pageBitmap.width * BASE_WIDTH_FRACTION * transform.scale
            val aspect = sigBitmap.height.toFloat() / sigBitmap.width
            val baseHeightPx = baseWidthPx * aspect
            val matrix = Matrix().apply {
                postScale(baseWidthPx / sigBitmap.width, baseHeightPx / sigBitmap.height)
                postRotate(transform.rotationDegrees, baseWidthPx / 2f, baseHeightPx / 2f)
                postTranslate(
                    pageBitmap.width * transform.centerXNorm - baseWidthPx / 2f,
                    pageBitmap.height * transform.centerYNorm - baseHeightPx / 2f,
                )
            }
            canvas.drawBitmap(sigBitmap, matrix, paint)
        }
        return pageBitmap
    }
}

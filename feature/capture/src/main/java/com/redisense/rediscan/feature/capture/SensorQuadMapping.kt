package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import com.redisense.rediscan.core.imaging.Quad

// Shared rotate/rescale math between ImageAnalysis's unrotated sensor-space
// output and its view overlay or still-image review seed. The live overlay
// follows PreviewView's fit/cover choice; still seeding fits the centered,
// potentially narrower analysis crop into the full still sensor field.

private fun rotatedWidth(width: Int, height: Int, rotationDegrees: Int): Int =
    if (rotationDegrees % 180 == 0) width else height

private fun rotatedHeight(width: Int, height: Int, rotationDegrees: Int): Int =
    if (rotationDegrees % 180 == 0) height else width

/**
 * Live overlay: analysis sensor space -> PreviewView's view space.
 * [cover]: false = fit-inside/letterbox (matches FIT_CENTER); true =
 * fill/crop (matches FILL_CENTER — the viewport box's own aspect no longer
 * matches the 4:3 stream, so it crops to fill instead of letterboxing).
 */
fun sensorToViewMatrix(
    analysisWidth: Int,
    analysisHeight: Int,
    rotationDegrees: Int,
    viewWidth: Int,
    viewHeight: Int,
    cover: Boolean = false,
): Matrix {
    val rotatedW = rotatedWidth(analysisWidth, analysisHeight, rotationDegrees)
    val rotatedH = rotatedHeight(analysisWidth, analysisHeight, rotationDegrees)
    val scale = if (cover) {
        maxOf(viewWidth / rotatedW.toFloat(), viewHeight / rotatedH.toFloat()) // fill, cropped
    } else {
        minOf(viewWidth / rotatedW.toFloat(), viewHeight / rotatedH.toFloat()) // fit-inside, letterboxed
    }
    return Matrix().apply {
        setRotate(rotationDegrees.toFloat(), analysisWidth / 2f, analysisHeight / 2f)
        postTranslate((rotatedW - analysisWidth) / 2f, (rotatedH - analysisHeight) / 2f)
        postScale(scale, scale)
        postTranslate((viewWidth - rotatedW * scale) / 2f, (viewHeight - rotatedH * scale) / 2f)
    }
}

/**
 * Rotates a quad's corners 90° clockwise to match a same-rotation physical
 * image rotation (Review screen's Rotate action). [oldHeight] is the
 * pre-rotation image height — a CW rotation maps point (x,y) to
 * (oldHeight - y, x), and relabels which corner is which: what was TL is
 * now nearest the new TR, TR -> BR, BR -> BL, BL -> TL.
 */
fun rotateQuad90Cw(quad: Quad, oldHeight: Int): Quad {
    fun rotated(p: PointF) = PointF(oldHeight - p.y, p.x)
    return Quad(
        topLeft = rotated(quad.bottomLeft),
        topRight = rotated(quad.topLeft),
        bottomRight = rotated(quad.topRight),
        bottomLeft = rotated(quad.bottomRight),
    )
}

/** Rotate a quad 90° counter-clockwise in pixel coordinates alongside the bitmap. */
fun rotateQuad90Ccw(quad: Quad, oldWidth: Int): Quad {
    fun rotated(p: PointF) = PointF(p.y, oldWidth - p.x)
    return Quad(
        topLeft = rotated(quad.topRight),
        topRight = rotated(quad.bottomRight),
        bottomRight = rotated(quad.bottomLeft),
        bottomLeft = rotated(quad.topLeft),
    )
}

/** Rotates [quad] by [rotationDegrees] CW (0, 90, 180, 270) from unrotated [unrotatedWidth] x [unrotatedHeight]. */
fun rotateQuadCw(quad: Quad, unrotatedWidth: Int, unrotatedHeight: Int, rotationDegrees: Int): Quad {
    val steps = (((rotationDegrees % 360) + 360) % 360) / 90
    var current = quad
    var w = unrotatedWidth
    var h = unrotatedHeight
    repeat(steps) {
        current = rotateQuad90Cw(current, h)
        val nextW = h
        h = w
        w = nextW
    }
    return current
}

/** Returns [source] if [rotationDegrees] is 0, or a newly allocated rotated [Bitmap]. */
fun rotateBitmapByDegrees(source: Bitmap, rotationDegrees: Int): Bitmap {
    val rot = ((rotationDegrees % 360) + 360) % 360
    if (rot == 0) return source
    return Bitmap.createBitmap(
        source,
        0,
        0,
        source.width,
        source.height,
        Matrix().apply { postRotate(rot.toFloat()) },
        true,
    )
}

/** CornerAdjust seeding: fits the center-cropped analysis stream inside the full still sensor field. */
fun sensorToImageQuad(
    sensorQuad: Quad,
    analysisWidth: Int,
    analysisHeight: Int,
    rotationDegrees: Int,
    imageWidth: Int,
    imageHeight: Int,
): Quad {
    fun map(point: PointF): PointF {
        val mapped = sensorPointToFittedImage(
            point.x, point.y, analysisWidth, analysisHeight, rotationDegrees, imageWidth, imageHeight,
        )
        return PointF(mapped.x, mapped.y)
    }
    return Quad(
        topLeft = map(sensorQuad.topLeft),
        topRight = map(sensorQuad.topRight),
        bottomRight = map(sensorQuad.bottomRight),
        bottomLeft = map(sensorQuad.bottomLeft),
    )
}

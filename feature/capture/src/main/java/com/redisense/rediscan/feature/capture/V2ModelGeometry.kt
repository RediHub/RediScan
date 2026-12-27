package com.redisense.rediscan.feature.capture

/** Exact training letterbox geometry; coordinates refer to pixel origins. */
internal object V2ModelGeometry {
    const val SIZE = 1024
    const val MASK = 512

    data class Transform(val width: Int, val height: Int, val resizedWidth: Int, val resizedHeight: Int,
                         val left: Int, val top: Int) {
        val sx: Double get() = resizedWidth.toDouble() / width
        val sy: Double get() = resizedHeight.toDouble() / height
        fun sourceX(x: Float): Float = ((x.toDouble() - left) / sx).coerceIn(0.0, width - 1.0).toFloat()
        fun sourceY(y: Float): Float = ((y.toDouble() - top) / sy).coerceIn(0.0, height - 1.0).toFloat()
    }

    fun transform(width: Int, height: Int, size: Int = SIZE): Transform =
        transform(width, height, size, size)

    fun transform(width: Int, height: Int, outWidth: Int, outHeight: Int): Transform {
        require(width > 0 && height > 0 && outWidth > 0 && outHeight > 0)
        val scale = minOf(outWidth.toDouble() / width, outHeight.toDouble() / height)
        // Python round() uses ties-to-even, unlike Kotlin roundToInt().
        val rw = Math.rint(width * scale).toInt().coerceIn(1, outWidth)
        val rh = Math.rint(height * scale).toInt().coerceIn(1, outHeight)
        return Transform(width, height, rw, rh, (outWidth - rw) / 2, (outHeight - rh) / 2)
    }
}

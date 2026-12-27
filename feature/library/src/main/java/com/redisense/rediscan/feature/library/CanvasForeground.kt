package com.redisense.rediscan.feature.library

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

/** Contrast only for text/icons drawn directly on the fixed app canvas, never on widget surfaces. */
fun canvasForeground(preferred: Color): Color {
    val canvas = Color(0xFF141518)
    val foreground = preferred.compositeOver(canvas)
    val contrast = (foreground.luminance() + 0.05f) / (canvas.luminance() + 0.05f)
    return if (contrast >= 4.5f) preferred else Color(0xFFF3F3F6)
}

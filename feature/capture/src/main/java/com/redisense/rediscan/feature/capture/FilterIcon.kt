package com.redisense.rediscan.feature.capture

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** User-approved trace: centered upper ring, shaded right circle and dotted left circle. */
val FilterIcon: ImageVector by lazy {
    val ink = SolidColor(Color.Black)
    ImageVector.Builder(
        name = "FilterIcon", defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f,
    ).apply {
        addPath(
            fill = ink, fillAlpha = 0.46f, stroke = ink, strokeAlpha = 0.65f,
            strokeLineWidth = 1f,
            pathData = PathParser().parsePathString(
                "M23.2,15a6.8,6.8 0,1 1,-13.6 0a6.8,6.8 0,1 1,13.6 0z",
            ).toNodes(),
        )
        addPath(
            fill = null, stroke = ink, strokeAlpha = 0.65f, strokeLineWidth = 1.5f,
            pathData = PathParser().parsePathString(
                "M18.3,7.5a6.5,6.5 0,1 1,-13 0a6.5,6.5 0,1 1,13 0z",
            ).toNodes(),
        )
        // The circular dot pattern includes the four smaller diagonal edge dots.
        val dots = listOf(
            Triple(5.1f,9.2f,.92f), Triple(9.2f,9.2f,.92f),
            Triple(1.4f,12.8f,.92f), Triple(5.1f,12.8f,.92f),
            Triple(9.2f,12.8f,.92f), Triple(12.9f,12.8f,.92f),
            Triple(1.4f,16.4f,.92f), Triple(5.1f,16.4f,.92f),
            Triple(9.2f,16.4f,.92f), Triple(12.9f,16.4f,.92f),
            Triple(5.1f,20.6f,.92f), Triple(9.2f,20.6f,.92f),
            Triple(2.8f,10.5f,.5f), Triple(11.5f,10.5f,.5f),
            Triple(2.8f,19.3f,.5f), Triple(11.5f,19.3f,.5f),
        )
        addPath(
            fill = ink, fillAlpha = 0.92f,
            pathData = PathParser().parsePathString(dots.joinToString(" ") { (x,y,r) ->
                "M${x+r},${y}a${r},${r} 0,1 1,${-2*r} 0a${r},${r} 0,1 1,${2*r} 0z"
            }).toNodes(),
        )
    }.build()
}

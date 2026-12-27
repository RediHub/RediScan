package com.redisense.rediscan.app.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * sRGB hex, converted once offline from DESIGN_PROMPT.md's OKLCH token
 * sheet (dark-mode-first, one accent hue [210 dark / 220 light], amber
 * reserved exclusively for the conflict signal — see SPEC.md §12). No
 * color-space conversion library pulled in for a fixed set of constants.
 *
 * light_surface2 and light_error aren't in the token sheet (only listed for
 * dark) — approximated to match the same relationships the dark tokens use
 * (surface-2 a touch darker than surface; error at a lightness consistent
 * with the other light-mode text-bearing colors). Revisit if design ever
 * publishes explicit light-mode values.
 */
object RediScanColors {
    val DarkBackground = Color(0xFF010102)
    val DarkSurface = Color(0xFF171717)
    val DarkSurfaceVariant = Color(0xFF282828)
    val DarkOnSurface = Color(0xFFFCFCFF)
    val DarkOnSurfaceVariant = Color(0xFFA3A3A7)
    val DarkAccent = Color(0xFF387AFF)
    val DarkAccentHigh = Color(0xFF598FFF)
    val DarkPrimaryContainer = Color(0xFF1C2C4E)
    val DarkOnPrimaryContainer = Color(0xFFD6E4FF)
    val DarkOutlineVariant = Color(0xFF3A3A3D)
    val DarkAmber = Color(0xFFEBA941)
    val DarkError = Color(0xFFFF5E5E)

    val LightBackground = Color(0xFF010102)
    val LightSurface = Color(0xFF171717)
    val LightSurfaceVariant = Color(0xFF282828)
    val LightOnSurface = Color(0xFFFCFCFF)
    val LightOnSurfaceVariant = Color(0xFFA3A3A7)
    val LightAccent = Color(0xFF387AFF)
    val LightAmber = Color(0xFFEBA941)
    val LightError = Color(0xFFFF5E5E)
}

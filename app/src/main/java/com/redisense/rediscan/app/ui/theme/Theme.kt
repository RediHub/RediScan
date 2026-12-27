package com.redisense.rediscan.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val RsDarkColorScheme = darkColorScheme(
    background = RediScanColors.DarkBackground,
    surface = RediScanColors.DarkSurface,
    surfaceVariant = RediScanColors.DarkSurfaceVariant,
    surfaceContainerLowest = RediScanColors.DarkBackground,
    surfaceContainerLow = RediScanColors.DarkSurface,
    surfaceContainer = RediScanColors.DarkSurface,
    surfaceContainerHigh = RediScanColors.DarkSurfaceVariant,
    surfaceContainerHighest = RediScanColors.DarkSurfaceVariant,
    onBackground = RediScanColors.DarkOnSurface,
    onSurface = RediScanColors.DarkOnSurface,
    onSurfaceVariant = RediScanColors.DarkOnSurfaceVariant,
    primary = RediScanColors.DarkAccent,
    onPrimary = RediScanColors.DarkOnSurface,
    primaryContainer = RediScanColors.DarkPrimaryContainer,
    onPrimaryContainer = RediScanColors.DarkOnPrimaryContainer,
    secondary = RediScanColors.DarkAccentHigh,
    onSecondary = RediScanColors.DarkBackground,
    secondaryContainer = RediScanColors.DarkPrimaryContainer,
    onSecondaryContainer = RediScanColors.DarkOnPrimaryContainer,
    outline = RediScanColors.DarkOutlineVariant,
    outlineVariant = RediScanColors.DarkOutlineVariant,
    error = RediScanColors.DarkError,
    onError = RediScanColors.DarkBackground,
)

/**
 * RediScan dark OLED theme.
 */
@Composable
fun RediScanTheme(
    @Suppress("UNUSED_PARAMETER") darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = RsDarkColorScheme,
        typography = RediScanTypography,
        content = content,
    )
}

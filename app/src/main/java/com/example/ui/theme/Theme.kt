package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val StudioDarkColorScheme = darkColorScheme(
    primary = BroadcastGold,
    onPrimary = Color(0xFF1A1200),
    primaryContainer = BroadcastGoldDark,
    onPrimaryContainer = Color(0xFFFFE082),
    secondary = ElectricCyan,
    onSecondary = Color(0xFF002026),
    secondaryContainer = Color(0xFF0E2C3E),
    onSecondaryContainer = Color(0xFFB2EBF2),
    tertiary = EmeraldVerified,
    onTertiary = Color(0xFF00210B),
    tertiaryContainer = EmeraldContainer,
    onTertiaryContainer = Color(0xFFB9F6CA),
    background = StudioObsidian,
    onBackground = TextPrimary,
    surface = StudioNavySurface,
    onSurface = TextPrimary,
    surfaceVariant = StudioCardElevated,
    onSurfaceVariant = TextSecondary,
    outline = StudioCardBorder,
    error = ErrorCoral,
    onError = Color.White,
    errorContainer = ErrorContainerDark,
    onErrorContainer = Color(0xFFFFCDD2)
)

@Composable
fun MyApplicationTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = StudioDarkColorScheme,
        typography = StudioTypography,
        content = content
    )
}

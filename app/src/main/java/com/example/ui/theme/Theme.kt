package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val BassAiDarkColorScheme = darkColorScheme(
    primary = NeonGreenPrimary,
    onPrimary = OnNeonGreen,
    primaryContainer = NeonGreenContainer,
    onPrimaryContainer = OnNeonGreenContainer,
    secondary = ElectricCyanSecondary,
    onSecondary = OnElectricCyan,
    secondaryContainer = ElectricCyanContainer,
    onSecondaryContainer = OnElectricCyanContainer,
    tertiary = AmberOfflineTertiary,
    onTertiary = OnAmberOffline,
    tertiaryContainer = AmberOfflineContainer,
    onTertiaryContainer = OnAmberOfflineContainer,
    error = AlertRedError,
    onError = OnAlertRed,
    errorContainer = AlertRedContainer,
    onErrorContainer = OnAlertRedContainer,
    background = CyberPitchBackground,
    onBackground = CrispOffWhite,
    surface = CyberPitchSurface,
    onSurface = CrispOffWhite,
    surfaceVariant = CyberPitchSurfaceVariant,
    onSurfaceVariant = SlateSecondaryText,
    surfaceContainerLowest = CyberPitchBackground,
    surfaceContainerLow = CyberPitchSurface,
    surfaceContainer = CyberPitchSurface,
    surfaceContainerHigh = CyberPitchSurfaceVariant,
    surfaceContainerHighest = CyberPitchSurfaceHigh,
    outline = CyberPitchOutline,
    outlineVariant = CyberPitchSurfaceHigh
)

val BassAiShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun BassAiEqTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = BassAiDarkColorScheme,
        typography = BassAiTypography,
        shapes = BassAiShapes,
        content = content
    )
}

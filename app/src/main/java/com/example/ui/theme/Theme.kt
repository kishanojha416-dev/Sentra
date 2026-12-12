package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

enum class ThemeMode(val label: String) {
    LIGHT("Light Mode"),
    DARK("Charcoal Dark Mode"),
    SYSTEM("Follow System Theme")
}

data class SentraExtendedColors(
    val isDark: Boolean,
    val lightRedSurface: Color,
    val lightGreenSurface: Color,
    val lightAmberSurface: Color,
    val subtleBorder: Color,
    val warningAmber: Color,
    val safeGreen: Color,
    val emergencyRed: Color,
    val pressedEmergencyRed: Color,
    val secondaryText: Color
)

val LocalSentraColors = staticCompositionLocalOf {
    SentraExtendedColors(
        isDark = false,
        lightRedSurface = LightRedBackground,
        lightGreenSurface = LightGreenBackground,
        lightAmberSurface = LightAmberBackground,
        subtleBorder = BorderGray,
        warningAmber = WarningAmber,
        safeGreen = SafeGreen,
        emergencyRed = EmergencyRed,
        pressedEmergencyRed = PressedEmergencyRed,
        secondaryText = SecondaryText
    )
}

private val SentraLightColorScheme = lightColorScheme(
    primary = Charcoal,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF1F3F5),
    onPrimaryContainer = PrimaryText,
    secondary = SecondaryText,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF3F4F6),
    onSecondaryContainer = PrimaryText,
    tertiary = SafeGreen,
    onTertiary = Color.White,
    tertiaryContainer = LightGreenBackground,
    onTertiaryContainer = SafeGreen,
    error = EmergencyRed,
    onError = Color.White,
    errorContainer = LightRedBackground,
    onErrorContainer = EmergencyRed,
    background = PrimaryBackground,
    onBackground = PrimaryText,
    surface = SurfaceWhite,
    onSurface = PrimaryText,
    surfaceVariant = Color(0xFFF1F3F5),
    onSurfaceVariant = SecondaryText,
    outline = BorderGray,
    outlineVariant = BorderGray
)

private val SentraDarkColorScheme = darkColorScheme(
    primary = DarkModeText,
    onPrimary = DarkModeBackground,
    primaryContainer = DarkModeSurfaceElevated,
    onPrimaryContainer = DarkModeText,
    secondary = DarkModeSecondaryText,
    onSecondary = DarkModeBackground,
    secondaryContainer = DarkModeSurfaceElevated,
    onSecondaryContainer = DarkModeText,
    tertiary = Color(0xFF4ADE80),
    onTertiary = Color(0xFF052E16),
    tertiaryContainer = DarkLightGreenBg,
    onTertiaryContainer = Color(0xFF86EFAC),
    error = EmergencyRed,
    onError = Color.White,
    errorContainer = DarkLightRedBg,
    onErrorContainer = Color(0xFFFCA5A5),
    background = DarkModeBackground,
    onBackground = DarkModeText,
    surface = DarkModeSurface,
    onSurface = DarkModeText,
    surfaceVariant = DarkModeSurfaceElevated,
    onSurfaceVariant = DarkModeSecondaryText,
    outline = DarkModeBorder,
    outlineVariant = DarkModeBorder
)

val SentraShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun SentraTheme(
    themeMode: ThemeMode = ThemeMode.LIGHT,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = if (isDark) SentraDarkColorScheme else SentraLightColorScheme
    val extended = if (isDark) {
        SentraExtendedColors(
            isDark = true,
            lightRedSurface = DarkLightRedBg,
            lightGreenSurface = DarkLightGreenBg,
            lightAmberSurface = DarkLightAmberBg,
            subtleBorder = DarkModeBorder,
            warningAmber = Color(0xFFF59E0B),
            safeGreen = Color(0xFF22C55E),
            emergencyRed = EmergencyRed,
            pressedEmergencyRed = PressedEmergencyRed,
            secondaryText = DarkModeSecondaryText
        )
    } else {
        SentraExtendedColors(
            isDark = false,
            lightRedSurface = LightRedBackground,
            lightGreenSurface = LightGreenBackground,
            lightAmberSurface = LightAmberBackground,
            subtleBorder = BorderGray,
            warningAmber = WarningAmber,
            safeGreen = SafeGreen,
            emergencyRed = EmergencyRed,
            pressedEmergencyRed = PressedEmergencyRed,
            secondaryText = SecondaryText
        )
    }

    CompositionLocalProvider(LocalSentraColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = SentraTypography,
            shapes = SentraShapes,
            content = content
        )
    }
}

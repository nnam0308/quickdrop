package com.example.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Neutral grayscale fallback color schemes for Android 8–11 (API 26–30).
// Android 12+ (API 31+) uses dynamicLightColorScheme / dynamicDarkColorScheme automatically.
// Zero brand hue is introduced anywhere in the app theme.

val NeutralLightColorScheme = lightColorScheme(
    primary = Color(0xFF2B2B2B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE0E0E0),
    onPrimaryContainer = Color(0xFF141414),
    secondary = Color(0xFF525252),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE6E6E6),
    onSecondaryContainer = Color(0xFF1B1B1B),
    tertiary = Color(0xFF666666),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFECECEC),
    onTertiaryContainer = Color(0xFF1F1F1F),
    background = Color(0xFFF5F5F5),
    onBackground = Color(0xFF171717),
    surface = Color(0xFFF5F5F5),
    onSurface = Color(0xFF171717),
    surfaceVariant = Color(0xFFE8E8E8),
    onSurfaceVariant = Color(0xFF545454),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F0F0),
    surfaceContainer = Color(0xFFEAEAEA),
    surfaceContainerHigh = Color(0xFFE4E4E4),
    surfaceContainerHighest = Color(0xFFDDDDDD),
    outline = Color(0xFF7A7A7A),
    outlineVariant = Color(0xFFCFCFCF),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

val NeutralDarkColorScheme = darkColorScheme(
    primary = Color(0xFFDADADA),
    onPrimary = Color(0xFF1C1C1C),
    primaryContainer = Color(0xFF3A3A3A),
    onPrimaryContainer = Color(0xFFF0F0F0),
    secondary = Color(0xFFC2C2C2),
    onSecondary = Color(0xFF242424),
    secondaryContainer = Color(0xFF353535),
    onSecondaryContainer = Color(0xFFE8E8E8),
    tertiary = Color(0xFFB0B0B0),
    onTertiary = Color(0xFF282828),
    tertiaryContainer = Color(0xFF303030),
    onTertiaryContainer = Color(0xFFE0E0E0),
    background = Color(0xFF121212),
    onBackground = Color(0xFFEBEBEB),
    surface = Color(0xFF121212),
    onSurface = Color(0xFFEBEBEB),
    surfaceVariant = Color(0xFF2E2E2E),
    onSurfaceVariant = Color(0xFFB3B3B3),
    surfaceContainerLowest = Color(0xFF0C0C0C),
    surfaceContainerLow = Color(0xFF1A1A1A),
    surfaceContainer = Color(0xFF202020),
    surfaceContainerHigh = Color(0xFF292929),
    surfaceContainerHighest = Color(0xFF333333),
    outline = Color(0xFF8C8C8C),
    outlineVariant = Color(0xFF444444),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
)

package com.example.ui.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.R

/**
 * Bundled Google Sans Flex variable TTF (SIL OFL 1.1) with `ROND = 100` locked across
 * every weight and typographic role, including emphasized Material 3 Expressive styles.
 */
@OptIn(ExperimentalTextApi::class)
private fun flexFont(weight: FontWeight): Font = Font(
    resId = R.font.google_sans_flex,
    weight = weight,
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight.weight),
        FontVariation.Setting("ROND", 100f),
    ),
)

val GoogleSansFlexRounded: FontFamily = FontFamily(
    flexFont(FontWeight.Normal),
    flexFont(FontWeight.Medium),
    flexFont(FontWeight.SemiBold),
    flexFont(FontWeight.Bold),
)

private val defaultFontSettings = "ROND 100"

private fun roundedStyle(
    size: Int,
    lineHeight: Int,
    weight: FontWeight,
    letterSpacing: Double = 0.0,
) = TextStyle(
    fontFamily = GoogleSansFlexRounded,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = letterSpacing.sp,
    fontFeatureSettings = defaultFontSettings,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
val QuickDropTypography = Typography(
    displayLarge = roundedStyle(57, 64, FontWeight.Normal, -0.25),
    displayMedium = roundedStyle(45, 52, FontWeight.Normal),
    displaySmall = roundedStyle(36, 44, FontWeight.Normal),
    headlineLarge = roundedStyle(32, 40, FontWeight.Medium, -0.2),
    headlineMedium = roundedStyle(28, 36, FontWeight.Medium),
    headlineSmall = roundedStyle(24, 32, FontWeight.Medium),
    titleLarge = roundedStyle(22, 28, FontWeight.Medium),
    titleMedium = roundedStyle(17, 24, FontWeight.SemiBold, 0.1),
    titleSmall = roundedStyle(14, 20, FontWeight.SemiBold, 0.1),
    bodyLarge = roundedStyle(16, 24, FontWeight.Normal, 0.15),
    bodyMedium = roundedStyle(14, 20, FontWeight.Normal, 0.2),
    bodySmall = roundedStyle(12, 16, FontWeight.Normal, 0.3),
    labelLarge = roundedStyle(14, 20, FontWeight.SemiBold, 0.1),
    labelMedium = roundedStyle(12, 16, FontWeight.SemiBold, 0.4),
    labelSmall = roundedStyle(11, 16, FontWeight.Medium, 0.4),
    // Material 3 Expressive emphasized slots — also locked to ROND = 100
    displayLargeEmphasized = roundedStyle(57, 64, FontWeight.SemiBold, -0.25),
    displayMediumEmphasized = roundedStyle(45, 52, FontWeight.SemiBold),
    displaySmallEmphasized = roundedStyle(36, 44, FontWeight.SemiBold),
    headlineLargeEmphasized = roundedStyle(32, 40, FontWeight.Bold, -0.2),
    headlineMediumEmphasized = roundedStyle(28, 36, FontWeight.Bold),
    headlineSmallEmphasized = roundedStyle(24, 32, FontWeight.Bold),
    titleLargeEmphasized = roundedStyle(22, 28, FontWeight.Bold),
    titleMediumEmphasized = roundedStyle(17, 24, FontWeight.Bold, 0.1),
    titleSmallEmphasized = roundedStyle(14, 20, FontWeight.Bold, 0.1),
    bodyLargeEmphasized = roundedStyle(16, 24, FontWeight.Medium, 0.15),
    bodyMediumEmphasized = roundedStyle(14, 20, FontWeight.Medium, 0.2),
    bodySmallEmphasized = roundedStyle(12, 16, FontWeight.Medium, 0.3),
    labelLargeEmphasized = roundedStyle(14, 20, FontWeight.Bold, 0.1),
    labelMediumEmphasized = roundedStyle(12, 16, FontWeight.Bold, 0.4),
    labelSmallEmphasized = roundedStyle(11, 16, FontWeight.Bold, 0.4),
)

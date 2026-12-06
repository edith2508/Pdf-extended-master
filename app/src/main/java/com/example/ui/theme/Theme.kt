package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val ColorMixLightHigh = Color(0xFFE7E2D8)
private val ColorMixLightHighest = Color(0xFFDFD9CD)
private val ColorMixDarkHigh = Color(0xFF282F3B)
private val ColorMixDarkHighest = Color(0xFF313947)

enum class StudioWindowWidthClass {
    COMPACT,   // < 600.dp (Phones)
    MEDIUM,    // 600.dp .. 839.dp (Foldables / Small Tablets)
    EXPANDED   // >= 840.dp (Tablets / Desktop / ChromeOS)
}

@Immutable
data class StudioSemanticColors(
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val info: Color,
    val infoContainer: Color,
    val canvasBackdrop: Color
)

private val LightSemanticColors = StudioSemanticColors(
    success = VerifiedEmerald,
    successContainer = Color(0xFFDFF4E9),
    warning = WarningAmber,
    warningContainer = Color(0xFFFEF1D6),
    danger = DangerCrimson,
    dangerContainer = Color(0xFFFDE2E2),
    info = IndigoSlateSecondary,
    infoContainer = IndigoSlateContainer,
    canvasBackdrop = Color(0xFFEAE6DE)
)

private val DarkSemanticColors = StudioSemanticColors(
    success = VerifiedEmeraldDark,
    successContainer = Color(0xFF123626),
    warning = WarningAmberDark,
    warningContainer = Color(0xFF3E2D0B),
    danger = DangerCrimsonDark,
    dangerContainer = Color(0xFF47181A),
    info = SteelBlueSecondaryDark,
    infoContainer = SteelContainerDark,
    canvasBackdrop = Color(0xFF0B0E12)
)

val LocalStudioWindowClass = staticCompositionLocalOf { StudioWindowWidthClass.COMPACT }
val LocalStudioSemanticColors = staticCompositionLocalOf { LightSemanticColors }

private val LightColors = lightColorScheme(
    primary = VermilionPrimary,
    onPrimary = OnVermilionPrimary,
    primaryContainer = VermilionContainer,
    onPrimaryContainer = OnVermilionContainer,
    secondary = IndigoSlateSecondary,
    onSecondary = OnIndigoSlateSecondary,
    secondaryContainer = IndigoSlateContainer,
    onSecondaryContainer = OnIndigoSlateContainer,
    tertiary = AmberGoldTertiary,
    onTertiary = OnAmberGoldTertiary,
    tertiaryContainer = AmberGoldContainer,
    onTertiaryContainer = OnAmberGoldContainer,
    background = ArchivalIvoryBg,
    onBackground = InkSlateOnBg,
    surface = PaperWhiteSurface,
    onSurface = InkSlateOnBg,
    surfaceVariant = WarmParchmentSurfaceVariant,
    onSurfaceVariant = MutedInkOnSurfaceVariant,
    surfaceContainerLowest = PaperWhiteSurface,
    surfaceContainerLow = ArchivalIvoryBg,
    surfaceContainer = WarmParchmentSurfaceVariant,
    surfaceContainerHigh = ColorMixLightHigh,
    surfaceContainerHighest = ColorMixLightHighest,
    outline = HairlineOutline,
    outlineVariant = SoftHairlineOutlineVariant,
    error = DangerCrimson,
    onError = OnVermilionPrimary
)

private val DarkColors = darkColorScheme(
    primary = CoralVermilionPrimaryDark,
    onPrimary = OnCoralPrimaryDark,
    primaryContainer = VermilionContainerDark,
    onPrimaryContainer = OnVermilionContainerDark,
    secondary = SteelBlueSecondaryDark,
    onSecondary = OnSteelSecondaryDark,
    secondaryContainer = SteelContainerDark,
    onSecondaryContainer = OnSteelContainerDark,
    tertiary = SoftAmberTertiaryDark,
    onTertiary = OnSoftAmberDark,
    tertiaryContainer = AmberContainerDark,
    onTertiaryContainer = OnAmberContainerDark,
    background = ObsidianCanvasDark,
    onBackground = ChalkOnBgDark,
    surface = GraphiteSurfaceDark,
    onSurface = ChalkOnBgDark,
    surfaceVariant = ElevatedGraphiteVariantDark,
    onSurfaceVariant = SilverInkOnSurfaceVariantDark,
    surfaceContainerLowest = ObsidianCanvasDark,
    surfaceContainerLow = GraphiteSurfaceDark,
    surfaceContainer = ElevatedGraphiteVariantDark,
    surfaceContainerHigh = ColorMixDarkHigh,
    surfaceContainerHighest = ColorMixDarkHighest,
    outline = SlateOutlineDark,
    outlineVariant = SubtleOutlineDark,
    error = DangerCrimsonDark,
    onError = ObsidianCanvasDark
)

val PdfMasterShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

enum class ThemePreference { SYSTEM, LIGHT, DARK }

@Composable
fun PdfMasterTheme(
    themePreference: ThemePreference = ThemePreference.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themePreference) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }

    val semantic = if (darkTheme) DarkSemanticColors else LightSemanticColors

    CompositionLocalProvider(LocalStudioSemanticColors provides semantic) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = PdfMasterTypography,
            shapes = PdfMasterShapes,
            content = content
        )
    }
}

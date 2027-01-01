package dev.fitbridge.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * FitBridge brand palette, taken from the launcher icon (#1F6FEB): a calm blue
 * for actions, teal for telemetry, amber for warnings and a soft paper
 * background so long lists of cards stay readable on small screens.
 */
private val BrandBlue = Color(0xFF2259C7)
private val BrandBlueDark = Color(0xFF0A2A5E)

private fun lightScheme() = lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE7FF),
    onPrimaryContainer = BrandBlueDark,
    secondary = Color(0xFF08766E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFF5F0),
    onSecondaryContainer = Color(0xFF06302C),
    tertiary = Color(0xFFB5651A),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE7D1),
    onTertiaryContainer = Color(0xFF3D1F05),
    background = Color(0xFFF1F5FC),
    onBackground = Color(0xFF111826),
    surface = Color.White,
    onSurface = Color(0xFF111826),
    surfaceVariant = Color(0xFFE7EDF6),
    onSurfaceVariant = Color(0xFF5B6573),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAFBFD),
    surfaceContainer = Color(0xFFF2F5FA),
    surfaceContainerHigh = Color(0xFFEDF1F7),
    surfaceContainerHighest = Color(0xFFE7EDF6),
    outline = Color(0xFFC2CBD7),
    outlineVariant = Color(0xFFDCE3EC),
    error = Color(0xFFD93B3B),
    onError = Color.White,
)

private fun darkScheme() = darkColorScheme(
    primary = Color(0xFF8AB4FF),
    onPrimary = Color(0xFF06214A),
    primaryContainer = Color(0xFF173A6B),
    onPrimaryContainer = Color(0xFFD6E3FF),
    secondary = Color(0xFF6FD8CB),
    onSecondary = Color(0xFF003731),
    secondaryContainer = Color(0xFF0B4A43),
    onSecondaryContainer = Color(0xFFCFF5F0),
    tertiary = Color(0xFFFFB877),
    onTertiary = Color(0xFF462100),
    tertiaryContainer = Color(0xFF63380D),
    onTertiaryContainer = Color(0xFFFFE7D1),
    background = Color(0xFF0C1320),
    onBackground = Color(0xFFE6EAF0),
    surface = Color(0xFF151F30),
    onSurface = Color(0xFFE6EAF0),
    surfaceVariant = Color(0xFF222A33),
    onSurfaceVariant = Color(0xFFA3ADBA),
    surfaceContainerLowest = Color(0xFF0B0E12),
    surfaceContainerLow = Color(0xFF131820),
    surfaceContainer = Color(0xFF181E26),
    surfaceContainerHigh = Color(0xFF1E252E),
    surfaceContainerHighest = Color(0xFF242C36),
    outline = Color(0xFF3A434E),
    outlineVariant = Color(0xFF2A323C),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF4A0E0E),
)

/** Slightly rounder shapes than the Material default: friendlier cards. */
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Typography with a tighter hierarchy: big bold numbers for telemetry, quiet
 * small labels for secondary text. Uses the platform font, so no font assets.
 */
private val AppTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 24.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.2.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.3.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
    ),
)

/** App-wide theme: brand colors, rounded shapes and a calm typography scale. */
@Composable
fun FitBridgeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) darkScheme() else lightScheme(),
        shapes = AppShapes,
        typography = AppTypography,
        content = {
            content()
            dev.fitbridge.UpdateBanner()
        },
    )
}

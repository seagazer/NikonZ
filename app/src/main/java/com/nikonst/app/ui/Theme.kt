package com.nikonst.app.ui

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Single brand accent: warm viewfinder gold. All highlights derive from this hue; semantic colors are reserved for status.

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF2D24B),
    onPrimary = Color(0xFF3A3000),
    primaryContainer = Color(0xFF554700),
    onPrimaryContainer = Color(0xFFFFE57A),
    secondary = Color(0xFFD0C6A0),
    onSecondary = Color(0xFF363117),
    secondaryContainer = Color(0xFF3E3A22),
    onSecondaryContainer = Color(0xFFECE1BC),
    tertiary = Color(0xFFE0C36A),
    onTertiary = Color(0xFF3B2F00),
    tertiaryContainer = Color(0xFF544600),
    onTertiaryContainer = Color(0xFFFFE08A),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF12130F),
    onBackground = Color(0xFFE7E2D8),
    surface = Color(0xFF12130F),
    onSurface = Color(0xFFE7E2D8),
    surfaceVariant = Color(0xFF2A2A22),
    onSurfaceVariant = Color(0xFFCFC9B4),
    surfaceTint = Color(0xFFF2D24B),
    inverseSurface = Color(0xFFE7E2D8),
    inverseOnSurface = Color(0xFF31312B),
    inversePrimary = Color(0xFF6A5B00),
    outline = Color(0xFF96917F),
    outlineVariant = Color(0xFF4A483C),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF383930),
    surfaceDim = Color(0xFF12130F),
    surfaceContainerLowest = Color(0xFF0D0E0A),
    surfaceContainerLow = Color(0xFF1A1B16),
    surfaceContainer = Color(0xFF1F201A),
    surfaceContainerHigh = Color(0xFF292A23),
    surfaceContainerHighest = Color(0xFF34352D),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF6A5B00),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF7E36A),
    onPrimaryContainer = Color(0xFF201C00),
    secondary = Color(0xFF655F41),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEDE4BF),
    onSecondaryContainer = Color(0xFF201C05),
    tertiary = Color(0xFF7A5A00),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDEA6),
    onTertiaryContainer = Color(0xFF271900),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFCF9F0),
    onBackground = Color(0xFF1C1C17),
    surface = Color(0xFFFCF9F0),
    onSurface = Color(0xFF1C1C17),
    surfaceVariant = Color(0xFFE7E2D6),
    onSurfaceVariant = Color(0xFF4A473C),
    surfaceTint = Color(0xFF6A5B00),
    inverseSurface = Color(0xFF31312B),
    inverseOnSurface = Color(0xFFF4F1E8),
    inversePrimary = Color(0xFFF2D24B),
    outline = Color(0xFF7B7767),
    outlineVariant = Color(0xFFCCC7B8),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFCF9F0),
    surfaceDim = Color(0xFFDDDAD1),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6F3EA),
    surfaceContainer = Color(0xFFF1EEE5),
    surfaceContainerHigh = Color(0xFFEBE8DF),
    surfaceContainerHighest = Color(0xFFE5E2D9),
)

private val AppTypography = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.2).sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.1.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.15.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.15.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.2.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.3.sp),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun NikonStTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}

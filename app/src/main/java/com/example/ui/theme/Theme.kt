package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = RoyalNavy,
    onPrimary = PureWhite,
    primaryContainer = NavyTintSurface,
    onPrimaryContainer = RoyalNavy,
    secondary = RoyalMaroon,
    onSecondary = PureWhite,
    secondaryContainer = RoyalMaroonSoft,
    onSecondaryContainer = RoyalMaroon,
    tertiary = DeepNavy,
    onTertiary = PureWhite,
    tertiaryContainer = NavyTintSurface,
    onTertiaryContainer = DeepNavy,
    background = LightGreyBg,
    onBackground = DarkText,
    surface = PureWhite,
    onSurface = DarkText,
    surfaceVariant = LightGreyBg,
    onSurfaceVariant = MutedText,
    surfaceContainerLowest = PureWhite,
    surfaceContainerLow = PureWhite,
    surfaceContainer = PureWhite,
    surfaceContainerHigh = NavyTintSurface,
    surfaceContainerHighest = BorderGrey,
    outline = MutedText,
    outlineVariant = BorderGrey,
    error = RoyalMaroon,
    onError = PureWhite,
    errorContainer = RoyalMaroonSoft,
    onErrorContainer = RoyalMaroon
)

private val DarkColorScheme = darkColorScheme(
    primary = PureWhite,
    onPrimary = RoyalNavy,
    primaryContainer = DeepNavy,
    onPrimaryContainer = PureWhite,
    secondary = SecondaryRedDark,
    onSecondary = RoyalMaroonDark,
    secondaryContainer = RoyalMaroon,
    onSecondaryContainer = PureWhite,
    tertiary = BorderGrey,
    onTertiary = RoyalNavy,
    background = RoyalNavy,
    onBackground = PureWhite,
    surface = DeepNavy,
    onSurface = PureWhite,
    surfaceVariant = DeepNavy,
    onSurfaceVariant = BorderGrey,
    outline = BorderGrey.copy(alpha = 0.35f),
    outlineVariant = BorderGrey.copy(alpha = 0.2f),
    error = SecondaryRedDark,
    onError = RoyalMaroonDark,
    errorContainer = RoyalMaroon,
    onErrorContainer = PureWhite
)

val AcademyShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = false,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = AcademyShapes,
        content = content
    )
}

package com.pureplay.player.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object PureColors {
    val Background = Color(0xFF101010)
    val Surface = Color(0xFF242424)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFCCCCCC)
    val Disabled = Color(0xFF777777)
    val Divider = Color(0xFF333333)
    val NowPlaying = Color(0xFF303030)
    val Active = Color(0xFFFFFFFF)
    val MiniPlayer = Color(0xFF181818)
    val TextTertiary = Color(0xFFAAAAAA)
}

private val Scheme = darkColorScheme(
    primary = PureColors.Active,
    onPrimary = PureColors.Background,
    secondary = PureColors.TextSecondary,
    onSecondary = PureColors.Background,
    background = PureColors.Background,
    onBackground = PureColors.TextPrimary,
    surface = PureColors.Background,
    onSurface = PureColors.TextPrimary,
    surfaceVariant = PureColors.Surface,
    onSurfaceVariant = PureColors.TextSecondary,
    surfaceContainer = PureColors.Surface,
    surfaceContainerHigh = PureColors.Surface,
    surfaceContainerHighest = PureColors.NowPlaying,
    surfaceContainerLow = PureColors.Background,
    surfaceContainerLowest = PureColors.Background,
    outline = PureColors.Divider,
    outlineVariant = PureColors.Divider,
    error = PureColors.TextPrimary,
    onError = PureColors.Background,
    inverseSurface = PureColors.TextPrimary,
    inverseOnSurface = PureColors.Background,
    secondaryContainer = PureColors.NowPlaying,
    onSecondaryContainer = PureColors.TextPrimary,
    primaryContainer = PureColors.Surface,
    onPrimaryContainer = PureColors.TextPrimary,
    scrim = Color(0xCC000000),
)

private val PureTypography = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = PureColors.TextPrimary),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium, color = PureColors.TextPrimary),
    bodyLarge = TextStyle(fontSize = 16.sp, color = PureColors.TextPrimary),
    bodyMedium = TextStyle(fontSize = 15.sp, color = PureColors.TextPrimary),
    bodySmall = TextStyle(fontSize = 13.sp, color = PureColors.TextSecondary),
    labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 13.sp, color = PureColors.TextSecondary),
)

/** PurePlay is always monochrome dark; dynamic colour is deliberately not used. */
@Composable
fun PurePlayTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = PureTypography, content = content)
}

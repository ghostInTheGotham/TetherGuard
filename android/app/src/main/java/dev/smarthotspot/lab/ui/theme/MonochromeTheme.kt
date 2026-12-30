package dev.smarthotspot.lab.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Static ink-and-paper identity. Dynamic wallpaper colors never override it.
// Error red is the only chromatic accent; state labels remain meaningful without color.
private val Light = lightColorScheme(
    primary = Color(0xFF222222),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE5E5E5),
    onPrimaryContainer = Color(0xFF171717),
    secondary = Color(0xFF515151),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFECECEC),
    onSecondaryContainer = Color(0xFF242424),
    tertiary = Color(0xFF515151),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFECECEC),
    onTertiaryContainer = Color(0xFF222222),
    background = Color(0xFFF7F7F7),
    onBackground = Color(0xFF181818),
    surface = Color.White,
    onSurface = Color(0xFF181818),
    surfaceVariant = Color(0xFFF0F0F0),
    onSurfaceVariant = Color(0xFF575757),
    outline = Color(0xFF777777),
    outlineVariant = Color(0xFFD5D5D5),
    inverseSurface = Color(0xFF242424),
    inverseOnSurface = Color(0xFFF7F7F7),
    inversePrimary = Color(0xFFF1F1F1),
    error = Color(0xFF9D282C),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD8),
    onErrorContainer = Color(0xFF410007),
    surfaceTint = Color(0xFF222222)
)

private val Dark = darkColorScheme(
    primary = Color(0xFFF1F1F1),
    onPrimary = Color(0xFF1B1B1B),
    primaryContainer = Color(0xFF414141),
    onPrimaryContainer = Color(0xFFF1F1F1),
    secondary = Color(0xFFD1D1D1),
    onSecondary = Color(0xFF252525),
    secondaryContainer = Color(0xFF373737),
    onSecondaryContainer = Color(0xFFEDEDED),
    tertiary = Color(0xFFD1D1D1),
    onTertiary = Color(0xFF252525),
    tertiaryContainer = Color(0xFF333333),
    onTertiaryContainer = Color(0xFFEDEDED),
    background = Color(0xFF141414),
    onBackground = Color(0xFFF0F0F0),
    surface = Color(0xFF1F1F1F),
    onSurface = Color(0xFFF0F0F0),
    surfaceVariant = Color(0xFF303030),
    onSurfaceVariant = Color(0xFFCCCCCC),
    outline = Color(0xFFA0A0A0),
    outlineVariant = Color(0xFF484848),
    inverseSurface = Color(0xFFF0F0F0),
    inverseOnSurface = Color(0xFF202020),
    inversePrimary = Color(0xFF222222),
    error = Color(0xFFFFB4B1),
    onError = Color(0xFF680010),
    errorContainer = Color(0xFF660C13),
    onErrorContainer = Color(0xFFFFDAD8),
    surfaceTint = Color(0xFFF1F1F1)
)

@Composable
internal fun TetherGuardMonochromeTheme(
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (dark) Dark else Light,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(6.dp),
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(14.dp),
            large = RoundedCornerShape(20.dp),
            extraLarge = RoundedCornerShape(26.dp)
        ),
        content = content
    )
}

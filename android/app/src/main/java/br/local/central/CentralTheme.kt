package br.local.central

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

private val Background = Color(0xFF000000)
private val Foreground = Color(0xFFFFFFFF)
private val Accent = Color(0xFF8D8D8D)
private val Selection = Color(0xFF1A1A1A)
private val Surface = Color(0xFF101010)
private val SurfaceRaised = Color(0xFF232323)
private val SurfaceHighest = Color(0xFF303030)
private val Silver = Color(0xFFB6B6B6)
private val LightSilver = Color(0xFFCECECE)
private val MidSilver = Color(0xFFA4A4A4)
private val Outline = Color(0xFF7A7A7A)

// Omarchy Vantablack: https://omarchytheme.com/themes/vantablack/
private val Vantablack = darkColorScheme(
    primary = Accent,
    onPrimary = Background,
    primaryContainer = Selection,
    onPrimaryContainer = Foreground,
    inversePrimary = Selection,
    secondary = Silver,
    onSecondary = Background,
    secondaryContainer = Selection,
    onSecondaryContainer = Foreground,
    tertiary = LightSilver,
    onTertiary = Background,
    tertiaryContainer = SurfaceRaised,
    onTertiaryContainer = Foreground,
    background = Background,
    onBackground = Foreground,
    surface = Surface,
    onSurface = Foreground,
    surfaceVariant = Selection,
    onSurfaceVariant = Silver,
    surfaceTint = Accent,
    inverseSurface = Foreground,
    inverseOnSurface = Background,
    error = LightSilver,
    onError = Background,
    errorContainer = SurfaceHighest,
    onErrorContainer = Foreground,
    outline = Outline,
    outlineVariant = SurfaceHighest,
    scrim = Background,
    surfaceBright = SurfaceHighest,
    surfaceDim = Background,
    surfaceContainer = Selection,
    surfaceContainerHigh = SurfaceRaised,
    surfaceContainerHighest = SurfaceHighest,
    surfaceContainerLow = Surface,
    surfaceContainerLowest = Background,
    primaryFixed = Silver,
    primaryFixedDim = Accent,
    onPrimaryFixed = Background,
    onPrimaryFixedVariant = Selection,
    secondaryFixed = LightSilver,
    secondaryFixedDim = Silver,
    onSecondaryFixed = Background,
    onSecondaryFixedVariant = Selection,
    tertiaryFixed = LightSilver,
    tertiaryFixedDim = MidSilver,
    onTertiaryFixed = Background,
    onTertiaryFixedVariant = Selection,
)

internal fun ComponentActivity.enableCentralEdgeToEdge() {
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.dark(Color.Transparent.toArgb()),
        navigationBarStyle = SystemBarStyle.dark(Background.toArgb()),
    )
}

@Composable
internal fun CentralTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Vantablack, content = content)
}

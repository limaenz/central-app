package br.local.central

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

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
    primary = Foreground,
    onPrimary = Background,
    primaryContainer = Selection,
    onPrimaryContainer = Foreground,
    inversePrimary = Selection,
    secondary = Silver,
    onSecondary = Background,
    secondaryContainer = Foreground,
    onSecondaryContainer = Background,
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
    MaterialTheme(
        colorScheme = Vantablack,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(16.dp),
            small = RoundedCornerShape(24.dp),
            medium = RoundedCornerShape(20.dp),
        ),
        content = content,
    )
}

internal val CentralEase = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

@Composable
internal fun Glyph(drawable: Int, modifier: Modifier = Modifier) {
    Icon(painterResource(drawable), null, modifier)
}

@Composable
internal fun ActionIcon(drawable: Int, label: String, action: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.96f else 1f, tween(120, easing = CentralEase))
    IconButton(onClick = action, interactionSource = interaction) {
        Icon(painterResource(drawable), label, Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        })
    }
}

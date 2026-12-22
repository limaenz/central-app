package br.local.central

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Off means no connection, no service and no alert. Only the person leaves this state. */
enum class Power { Off, Starting, On }

/**
 * Every connection in use is open, or was refused for good. A first failure is not an answer, because the VPN
 * may still be starting.
 */
internal fun settled(central: CentralState, work: WorkState): Boolean =
    (central.pairing == null || central.connection == Connection.Connected || central.connection == Connection.InvalidPairing) &&
        (work.link == null || AppService.Code in central.hiddenServices || work.phase == WorkPhase.Online ||
            work.phase == WorkPhase.Expired)

/** The services the button opens, and whether each one has answered. */
internal fun opening(central: CentralState, work: WorkState): List<Pair<String, Boolean>> = buildList {
    if (central.pairing != null) central.services.forEach { add(it.title to (central.connection == Connection.Connected)) }
    if (work.link != null && AppService.Code !in central.hiddenServices) add(AppService.Code.title to (work.phase == WorkPhase.Online))
}

private val Travel = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)

private class Iris(private val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(RoundRect(Rect(size.center, radius), CornerRadius(radius)))
}

/**
 * The app opens out of the button and closes back into it. The circle is an outline of one layer, so the
 * graphics processor clips it and nothing is composed or measured while it grows.
 */
@Composable
internal fun PowerGate(open: Boolean, on: Boolean, button: @Composable () -> Unit, app: @Composable () -> Unit) {
    val iris = remember { Animatable(if (open) 1f else 0f) }
    val shut by remember { derivedStateOf { iris.value == 0f } }
    val whole by remember { derivedStateOf { iris.value == 1f } }
    LaunchedEffect(open) {
        // The first frames of a side are the expensive ones. They pass before anything moves.
        if (iris.value == if (open) 0f else 1f) repeat(2) { withFrameNanos {} }
        if (open) {
            iris.animateTo(1f, tween(460, delayMillis = if (iris.value == 0f) 120 else 0, easing = Travel))
        } else iris.animateTo(0f, tween(340, easing = Travel))
    }
    if (!whole || !open) button()
    if (on || !shut) Box(Modifier.layout { child, constraints ->
        // Behind the button the app keeps its place in the list and costs no drawing.
        if (shut && !open) layout(0, 0) {}
        else child.measure(constraints).let { layout(it.width, it.height) { it.place(0, 0) } }
    }.graphicsLayer {
        val part = iris.value
        if (part < 1f) {
            alpha = if (part == 0f) 0f else 1f
            clip = true
            shape = Iris((Offset(size.width, size.height).getDistance() / 2f * part).coerceAtLeast(1f))
        }
    }) { app() }
}

/** The one place that turns everything on or off. */
@Composable
internal fun PowerScreen(state: CentralState, work: WorkState, secure: Boolean, press: () -> Unit, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val power = state.power
    val services = opening(state, work)
    val haptics = LocalHapticFeedback.current
    // The app covers the button right after the last connection, so the button does not flash its other face.
    val entering = remember { booleanArrayOf(false) }
    if (power != Power.On) entering[0] = power == Power.Starting
    val face = if (entering[0]) Power.Starting else power
    var before by remember { mutableStateOf(power) }
    LaunchedEffect(power) {
        if (before != power) haptics.performHapticFeedback(when (power) {
            Power.Starting -> HapticFeedbackType.ToggleOn
            Power.On -> HapticFeedbackType.Confirm
            Power.Off -> HapticFeedbackType.ToggleOff
        })
        before = power
    }
    Box(Modifier.fillMaxSize().background(colors.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        if (face == Power.On) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
            ActionIcon(R.drawable.ic_close, stringResource(R.string.close), close)
        }
        Box(Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
            Ring(services.map { it.second && power != Power.Off })
            if (power == Power.Starting) Comet()
            PowerButton(face, press)
        }
        Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 420.dp).padding(horizontal = 24.dp, vertical = 28.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            val message = if (power != Power.Off) null else if (!secure) R.string.power_needs_lock else state.connectionMessage
            if (message != null) Text(stringResource(message), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                services.forEach { (name, ready) -> key(name) {
                    val tone by animateColorAsState(if (ready && power != Power.Off) colors.onBackground else colors.onSurfaceVariant,
                        tween(200, easing = CentralEase))
                    Text(name, style = MaterialTheme.typography.labelLarge, color = tone)
                } }
            }
        }
    }
}

private val RingSize = 220.dp

private fun DrawScope.ringArc(color: Color, start: Float, sweep: Float) {
    val line = 2.5.dp.toPx()
    drawArc(color, start, sweep, false, Offset(line, line), Size(size.width - 2 * line, size.height - 2 * line),
        style = Stroke(line, cap = StrokeCap.Round))
}

/** One arc for each service. It fills when that service answers and empties when everything is turned off. */
@Composable
private fun Ring(ready: List<Boolean>) {
    val fills = ready.mapIndexed { index, lit -> key(index) {
        animateFloatAsState(if (lit) 1f else 0f, tween(360, delayMillis = index * 60, easing = CentralEase))
    } }
    Canvas(Modifier.size(RingSize)) {
        val part = 360f / fills.size.coerceAtLeast(1)
        val gap = if (fills.size > 1) 9f else 0f
        fills.forEachIndexed { index, fill ->
            val start = -90f + index * part + gap / 2
            ringArc(Color.White.copy(alpha = 0.14f), start, part - gap)
            if (fill.value > 0f) ringArc(Color.White, start, (part - gap) * fill.value)
        }
    }
}

/** Circles the button while a connection is opening. Only its layer turns, and it leaves with the wait. */
@Composable
private fun Comet() {
    val turn = rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(1_200, easing = LinearEasing)))
    Canvas(Modifier.size(RingSize).graphicsLayer { rotationZ = turn.value }) {
        repeat(4) { ringArc(Color.White.copy(alpha = 0.25f), -90f + it * 9f, 36f - it * 9f) }
    }
}

@Composable
private fun PowerButton(power: Power, press: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val focused by touch.collectIsFocusedAsState()
    val scale = animateFloatAsState(if (pressed) 0.95f else if (power == Power.Starting) 0.93f else 1f, tween(180, easing = CentralEase))
    val light = animateFloatAsState(if (power == Power.On) 0f else 1f, tween(280, easing = CentralEase))
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) { grow.animateTo(1f, tween(300, easing = CentralEase)) }
    val dark = MaterialTheme.colorScheme.surfaceContainerHigh
    val glyph = painterResource(R.drawable.ic_power)
    val label = when (power) {
        Power.Off -> R.string.connect
        Power.Starting -> R.string.start_connecting
        Power.On -> R.string.disconnect
    }
    val spoken = stringResource(label)
    Column(Modifier.size(184.dp).graphicsLayer {
        val size = scale.value * (0.9f + 0.1f * grow.value)
        scaleX = size
        scaleY = size
    }.clip(CircleShape).drawBehind {
        drawRect(lerp(dark, Color.White, light.value))
        if (focused) drawCircle(Color.Gray, size.minDimension / 2 - 4.dp.toPx(), style = Stroke(3.dp.toPx()))
    }.clickable(touch, null, enabled = power != Power.Starting, role = Role.Button, onClick = press)
        .semantics(mergeDescendants = true) { contentDescription = spoken; liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Canvas(Modifier.size(56.dp)) {
            with(glyph) { draw(size, colorFilter = ColorFilter.tint(lerp(Color.White, Color.Black, light.value))) }
        }
        AnimatedContent(label, Modifier.clearAndSetSemantics {}, contentAlignment = Alignment.Center,
            transitionSpec = { fadeIn(tween(160, 60)) togetherWith fadeOut(tween(90)) }) { text ->
            BasicText(stringResource(text), style = MaterialTheme.typography.titleMedium,
                color = { lerp(Color.White, Color.Black, light.value) })
        }
    }
}

package br.local.central

import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.BackEventCompat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Tells the list below a page when it can be seen. A covered list is not measured or drawn. */
internal class Cover {
    var clear by mutableStateOf(true)
}

/**
 * A page that opens over a list, follows the finger on the back gesture and leaves the way it came.
 * Every value is read while drawing, so the motion never recomposes or measures the page.
 */
@Composable
internal fun CoverPage(cover: Cover, close: () -> Unit, content: @Composable (leave: () -> Unit) -> Unit) {
    val scope = rememberCoroutineScope()
    val enter = remember { Animatable(0f) }
    val exit = remember { Animatable(0f) }
    val pull = remember { Animatable(0f) }
    var side by remember { mutableFloatStateOf(1f) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        cover.clear = true
        enter.animateTo(1f, tween(200, easing = CentralEase))
        if (pull.value == 0f && !leaving) cover.clear = false
    }
    DisposableEffect(Unit) { onDispose { cover.clear = true } }
    val leave: () -> Unit = {
        if (!leaving) {
            leaving = true
            cover.clear = true
            scope.launch {
                exit.animateTo(1f, tween(180, easing = CentralEase))
                close()
            }
        }
    }
    PredictiveBackHandler(!leaving) { events ->
        try {
            events.collect {
                side = if (it.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                cover.clear = true
                pull.snapTo(it.progress)
            }
            leave()
        } catch (cancelled: CancellationException) {
            scope.launch {
                pull.animateTo(0f, tween(180, easing = CentralEase))
                if (!leaving) cover.clear = false
            }
            throw cancelled
        }
    }
    val background = MaterialTheme.colorScheme.background
    val edge = MaterialTheme.colorScheme.outlineVariant
    // The list fades out before the page fades in, so their texts never cross. The gesture shows part of it.
    Box(Modifier.fillMaxSize().drawBehind {
        val shade = (2f * enter.value).coerceAtMost(1f) * (2f - 2f * exit.value).coerceAtMost(1f)
        drawRect(Color.Black, alpha = shade * (1f - 0.45f * (pull.value * 8f).coerceAtMost(1f)))
    }) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val away = (1f - enter.value) + side * exit.value
            translationX = away * size.width * 0.12f + side * pull.value * 20.dp.toPx()
            alpha = (2f * enter.value - 1f).coerceAtLeast(0f) * (1f - 2f * exit.value).coerceAtLeast(0f)
            scaleX = 1f - 0.08f * pull.value
            scaleY = scaleX
            clip = pull.value > 0f
            if (clip) shape = RoundedCornerShape((28 * pull.value.coerceAtMost(0.5f) * 2).dp)
        }.background(background).drawWithContent {
            drawContent()
            // Black over black needs an outline to read as a page being lifted.
            if (pull.value > 0f) drawRoundRect(edge, alpha = (pull.value * 4).coerceAtMost(1f),
                cornerRadius = CornerRadius(56.dp.toPx() * pull.value.coerceAtMost(0.5f)), style = Stroke(2.dp.toPx()))
        }.pointerInput(Unit) { }) { content(leave) }
    }
}

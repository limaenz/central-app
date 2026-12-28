package br.local.central

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * A row sinks a little under the finger. Compose creates the node on the first touch, so a list pays nothing
 * for it while it scrolls. Both effects happen while drawing.
 */
internal object Sink : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = SinkNode(interactionSource)
    override fun equals(other: Any?) = other === this
    override fun hashCode() = -1
}

private class SinkNode(private val source: InteractionSource) : Modifier.Node(), DrawModifierNode {
    private val depth = Animatable(0f)
    private var focused by mutableStateOf(false)

    override fun onAttach() {
        coroutineScope.launch {
            source.interactions.collect { action ->
                when (action) {
                    is PressInteraction.Press -> launch { depth.animateTo(1f, tween(110, easing = CentralEase)) }
                    is PressInteraction.Release, is PressInteraction.Cancel ->
                        launch { depth.animateTo(0f, tween(220, easing = CentralEase)) }
                    is FocusInteraction.Focus -> focused = true
                    is FocusInteraction.Unfocus -> focused = false
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val down = depth.value
        val light = 0.07f * down + if (focused) 0.1f else 0f
        if (light > 0f) drawRoundRect(Color.White, alpha = light, cornerRadius = CornerRadius(20.dp.toPx()))
        if (down == 0f) drawContent() else scale(1f - 0.02f * down) { this@draw.drawContent() }
    }
}

/** The list dissolves into the black instead of being cut. It paints over the rows and needs no extra layer. */
internal fun Modifier.fadingEdges(list: LazyListState, reversed: Boolean = false) = drawWithCache {
    val edge = 28.dp.toPx()
    val top = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), 0f, edge)
    val bottom = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), size.height - edge, size.height)
    onDrawWithContent {
        drawContent()
        // How much of each edge shows depends on how much is hidden behind it.
        val before = if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / edge).coerceIn(0f, 1f)
        val after = if (list.canScrollForward) 1f else 0f
        val above = if (reversed) after else before
        val below = if (reversed) before else after
        if (above > 0f) drawRect(top, size = Size(size.width, edge), alpha = above)
        if (below > 0f) drawRect(bottom, Offset(0f, size.height - edge), Size(size.width, edge), alpha = below)
    }
}

private const val INTRO = 440
private const val INTRO_STEP = 26
private const val INTRO_ROW = 200
private var introduced = false

/** Runs once each time the app starts cold. Later visits show the list at once. */
@Composable
internal fun rememberIntro(ready: Boolean): Animatable<Float, AnimationVector1D>? {
    var intro by remember { mutableStateOf(if (introduced) null else Animatable(0f)) }
    LaunchedEffect(ready) {
        val running = intro ?: return@LaunchedEffect
        if (!ready) return@LaunchedEffect
        introduced = true
        try {
            running.animateTo(1f, tween(INTRO, easing = LinearEasing))
        } finally {
            intro = null
        }
    }
    return intro
}

internal fun introProgress(elapsed: Float, index: Int): Float =
    CentralEase.transform(((elapsed * INTRO - index * INTRO_STEP) / INTRO_ROW).coerceIn(0f, 1f))

internal fun Modifier.intro(intro: Animatable<Float, AnimationVector1D>?, index: Int) =
    if (intro == null || index * INTRO_STEP + INTRO_ROW > INTRO) this else graphicsLayer {
        val shown = introProgress(intro.value, index)
        alpha = shown
        translationY = (1f - shown) * 14.dp.toPx()
        // Fades each drawing by itself. The default keeps a texture per row in video memory.
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }

/** Opens a strip above a list. The spring of the default version keeps the rows moving for too long. */
@Composable
internal fun Unfold(visible: Boolean, content: @Composable () -> Unit) = AnimatedVisibility(visible,
    enter = expandVertically(tween(200, easing = CentralEase)) + fadeIn(tween(160)),
    exit = shrinkVertically(tween(160, easing = CentralEase)) + fadeOut(tween(100))) { content() }

/** A new filter swaps the whole list. A short fade ties the rows to the tap without delaying them. */
@Composable
internal fun Modifier.refreshed(key: Any?, fromAlpha: Float = 0.35f): Modifier {
    // Rows introduced by scrolling have nothing to crossfade. Allocate the
    // layer and animation only for a real change and release them at rest.
    var settled by remember { mutableStateOf(key) }
    if (settled == key) return this
    val shown = remember(key) { Animatable(fromAlpha) }
    LaunchedEffect(key) {
        shown.animateTo(1f, tween(160, easing = CentralEase))
        settled = key
    }
    return graphicsLayer {
        alpha = shown.value
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}

/** Holds the place of the rows. It waits a moment, so a quick answer never flashes. */
@Composable
internal fun Skeleton(rows: Int, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.thread_loading)
    val phase = slowPhase(1_600)
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(220, delayMillis = 140, easing = CentralEase)) }
    val fill = MaterialTheme.colorScheme.surfaceVariant
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = label }.graphicsLayer {
        alpha = shown.value * (0.5f + 0.5f * abs(1f - 2f * phase.value))
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }) {
        repeat(rows) { index ->
            Row(Modifier.padding(horizontal = 8.dp, vertical = 11.dp).graphicsLayer {
                alpha = 1f - index / rows.toFloat()
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).background(fill, CircleShape))
                Column(Modifier.padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Box(Modifier.fillMaxWidth(if (index % 2 == 0) 0.45f else 0.6f).height(12.dp).background(fill, CircleShape))
                    Box(Modifier.fillMaxWidth(if (index % 3 == 0) 0.85f else 0.7f).height(10.dp).background(fill, CircleShape))
                }
            }
        }
    }
}

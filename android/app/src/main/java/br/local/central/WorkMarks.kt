package br.local.central

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

// Color in this tab only carries what it means in T3 Code: which project, which account, which status.
private val Tints = longArrayOf(0xFF9CA3AF, 0xFFF87171, 0xFFFB923C, 0xFFFBBF24, 0xFFFACC15, 0xFFA3E635, 0xFF4ADE80, 0xFF34D399, 0xFF2DD4BF,
    0xFF22D3EE, 0xFF38BDF8, 0xFF60A5FA, 0xFF818CF8, 0xFFA78BFA, 0xFFC084FC, 0xFFE879F9, 0xFFF472B6, 0xFFFB7185).map(::Color)
internal val StatusGreen = Color(0xFF4ADE80)
private val StatusBlue = Color(0xFF38BDF8)
private val StatusAmber = Color(0xFFFBBF24)
private val StatusRed = Color(0xFFF87171)
private val StatusIndigo = Color(0xFFA5B4FC)
private val ClaudeClay = Color(0xFFD97757)

/** "42s", "8m" and "1h 13m" for a run, or only the largest unit for a time in the list. */
internal fun duration(millis: Long, short: Boolean = false): String {
    val seconds = millis.coerceAtLeast(0) / 1000
    val minutes = seconds / 60
    val hours = minutes / 60
    return when {
        minutes < 1 -> "${seconds}s"
        hours < 1 -> "${minutes}m"
        !short -> "${hours}h ${minutes % 60}m"
        hours < 24 -> "${hours}h"
        else -> "${hours / 24}d"
    }
}

@Composable
internal fun ProjectMark(project: WorkProject?, scratch: Boolean, modifier: Modifier = Modifier) {
    val mark = project?.mark
    val tint = Tints[mark?.color ?: 0]
    Box(modifier.size(26.dp).background(if (scratch) Color.Transparent else tint.copy(alpha = 0.16f), RoundedCornerShape(7.dp))
        .clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        if (scratch || mark == null) Icon(painterResource(R.drawable.ic_chat), null, Modifier.size(21.dp), tint = Tints[0])
        else Text(mark.text, color = tint, fontSize = 12.sp, lineHeight = 12.sp, fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun ProviderMark(provider: WorkProvider, modifier: Modifier = Modifier) {
    val icon = when (provider.driver) {
        "claudeAgent" -> R.drawable.ic_claude
        "codex" -> R.drawable.ic_openai
        else -> R.drawable.ic_code
    }
    Row(modifier.clearAndSetSemantics { contentDescription = provider.name }, verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), null, Modifier.size(15.dp),
            tint = if (provider.driver == "claudeAgent") ClaudeClay else MaterialTheme.colorScheme.onSurfaceVariant)
        provider.badge?.let {
            val fill = provider.accent?.let(::Color) ?: MaterialTheme.colorScheme.surfaceContainerHighest
            Text(it, Modifier.padding(start = 3.dp).background(fill, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                color = if (fill.luminance() > 0.179f) Color.Black else Color.White, fontSize = 9.sp, lineHeight = 13.sp,
                fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
internal fun StatusLabel(thread: WorkThread) {
    val (label, color) = when (thread.state) {
        WorkStatus.Approval -> R.string.work_asks_approval to StatusAmber
        WorkStatus.Input -> R.string.work_asks_input to StatusIndigo
        WorkStatus.Action -> R.string.work_asks_action to StatusIndigo
        WorkStatus.Request -> R.string.work_asks_request to StatusIndigo
        WorkStatus.Preparing -> R.string.work_preparing to StatusBlue
        WorkStatus.Working -> R.string.work_working to StatusBlue
        WorkStatus.Waiting -> R.string.work_waiting to MaterialTheme.colorScheme.onSurfaceVariant
        WorkStatus.Failed -> R.string.work_failed to StatusRed
        WorkStatus.Limited -> R.string.work_limited to StatusAmber
        WorkStatus.Done -> R.string.work_done to StatusGreen
        WorkStatus.Ready -> return
    }
    Row(Modifier.semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
        if (thread.busy) BusyRing(color, thread.state != WorkStatus.Waiting) else Box(Modifier.size(7.dp).background(color, CircleShape))
        Text(stringResource(label) + if (thread.since > 0) " " + elapsed(thread.since) else "", Modifier.padding(start = 6.dp),
            maxLines = 1, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = color)
    }
}

/** Turns while the agent works and rests while it waits. */
@Composable
private fun BusyRing(color: Color, turning: Boolean) {
    val ring = Modifier.size(12.dp).drawBehind {
        val width = 1.6.dp.toPx()
        val radius = (size.minDimension - width) / 2
        val dash = (2 * Math.PI * radius / 16).toFloat()
        drawCircle(color, radius, style = Stroke(width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
        if (!turning) drawCircle(color, width)
    }
    if (!turning) return Box(ring)
    val phase = slowPhase(4_000)
    Box(Modifier.graphicsLayer { rotationZ = 360f * phase.value }.then(ring))
}

/**
 * Moves from 0 to 1 every [period] milliseconds in ten steps a second. An endless animation at the full
 * rate of the screen keeps half a processor core busy, and a mark this small looks the same.
 */
@Composable
internal fun slowPhase(period: Int): State<Float> {
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(period) {
        if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        while (true) {
            // The frame clock stops with the screen. Every mark ticks on the same frame.
            val now = withFrameMillis { time -> time.also { phase.floatValue = it % period / period.toFloat() } }
            delay(100 - now % 100)
        }
    }
    return phase
}

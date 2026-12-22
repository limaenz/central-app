package br.local.central

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun ImageViewer(
    preview: ImageBitmap,
    loadDetail: suspend (Int) -> ImageBitmap?,
    close: () -> Unit,
) {
    Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        var size by remember { mutableStateOf(IntSize.Zero) }
        var detail by remember { mutableStateOf<ImageBitmap?>(null) }
        // Bucket sizes so small window or inset changes do not start another download.
        val target = ((maxOf(size.width, size.height) + 255) / 256 * 256).coerceAtMost(2048)
        LaunchedEffect(target) {
            val shown = detail ?: preview
            if (target > maxOf(shown.width, shown.height)) {
                loadDetail(target)?.let { detail = it }
            }
        }
        val image = detail ?: preview
        var controls by remember { mutableStateOf(true) }
        val viewport = remember(size, image) { ImageViewport(size.width, size.height, image.width, image.height) }
        var pose by remember(size) { mutableStateOf(ImagePose()) }
        val scope = rememberCoroutineScope()
        var motion by remember { mutableStateOf<Job?>(null) }
        DisposableEffect(viewport) {
            pose = viewport.transform(pose, pose.zoom)
            onDispose { motion?.cancel() }
        }
        fun zoomTo(scale: Float, at: Offset = Offset(viewport.centerX, viewport.centerY)) {
            motion?.cancel()
            val start = pose
            motion = scope.launch {
                animate(start.zoom, scale.coerceIn(1f, MaxImageZoom), animationSpec = tween(200, easing = CentralEase)) { value, _ ->
                    pose = viewport.transform(start, value, at.x, at.y)
                }
            }
        }
        val label = stringResource(R.string.chat_image)
        val fitLabel = stringResource(R.string.image_fit)
        val zoomIn = stringResource(R.string.image_zoom_in)
        val zoomOut = stringResource(R.string.image_zoom_out)
        val percent by remember(size) { derivedStateOf { (pose.zoom * 100).roundToInt() } }
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            // Render from the source bitmap at the actual scale, without allocating a zoomed copy.
            Canvas(Modifier.fillMaxSize().clipToBounds().onSizeChanged { size = it }
                .semantics {
                    contentDescription = label
                    stateDescription = "$percent%"
                    customActions = listOf(
                        CustomAccessibilityAction(zoomIn) { zoomTo(pose.zoom * 1.5f); true },
                        CustomAccessibilityAction(zoomOut) { zoomTo(pose.zoom / 1.5f); true },
                        CustomAccessibilityAction(fitLabel) { zoomTo(1f); true },
                    )
                }
                .pointerInput(viewport) {
                    detectTapGestures(
                        onTap = { controls = !controls },
                        onDoubleTap = { zoomTo(if (pose.zoom > 1.01f) 1f else 2.5f, it) },
                    )
                }
                .pointerInput(viewport) {
                    detectTransformGestures { center, pan, zoom, _ ->
                        motion?.cancel()
                        pose = viewport.transform(pose, pose.zoom * zoom, center.x, center.y, pan.x, pan.y)
                    }
                }) {
                val current = pose
                val scale = viewport.fit * current.zoom
                withTransform({
                    translate(viewport.centerX + current.x - image.width * scale / 2,
                        viewport.centerY + current.y - image.height * scale / 2)
                    scale(scale, scale, Offset.Zero)
                }) {
                    drawImage(image, dstSize = IntSize(image.width, image.height), filterQuality = FilterQuality.Medium)
                }
            }
            if (controls) {
                val chrome = Color(0xE6202020)
                CompositionLocalProvider(LocalContentColor provides Color.White) {
                    Box(Modifier.align(Alignment.TopEnd).padding(12.dp).background(chrome, CircleShape)) {
                        ActionIcon(R.drawable.ic_close, stringResource(R.string.close), close)
                    }
                    Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp)
                        .background(chrome, CircleShape).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { zoomTo(pose.zoom / 1.5f) }, enabled = percent > 100) {
                            Icon(painterResource(R.drawable.ic_minus), zoomOut)
                        }
                        TextButton(onClick = { zoomTo(1f) }, modifier = Modifier.semantics { contentDescription = fitLabel }) {
                            Text("$percent%", color = Color.White, style = MaterialTheme.typography.labelLarge)
                        }
                        IconButton(onClick = { zoomTo(pose.zoom * 1.5f) }, enabled = percent < MaxImageZoom * 100) {
                            Icon(painterResource(R.drawable.ic_plus), zoomIn)
                        }
                    }
                }
            }
        }
    }
}

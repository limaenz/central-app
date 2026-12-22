package br.local.central

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.json.JSONObject

/** An image stored on the T3 server. The server gives a sent image a new id and keeps its name. */
internal data class WorkImage(val id: String, val name: String, val type: String, val bytes: Long) {
    fun json(): JSONObject = JSONObject().put("type", "image").put("id", id).put("name", name)
        .put("mimeType", type).put("sizeBytes", bytes)

    companion object {
        fun parse(json: JSONObject): WorkImage? {
            if (json.optString("type") != "image") return null
            return WorkImage(json.textOrNull("id") ?: return null, json.optString("name"), json.optString("mimeType"),
                json.optLong("sizeBytes"))
        }
    }
}

/** An image waiting in the composer. [image] exists once the server has received it. */
internal data class WorkPhoto(val key: String, val preview: ImageBitmap? = null, val image: WorkImage? = null)

/** Longest side sent to the server. It keeps text in a screenshot readable without a slow upload. */
internal const val PhotoEdge = 2048
internal const val ThumbEdge = 720

internal fun sampleSize(width: Int, height: Int, edge: Int): Int {
    var sample = 1
    while (maxOf(width, height) / (sample * 2) >= edge) sample *= 2
    return sample
}

/** Reads an image no larger than [edge], turned the way the camera was held. */
internal fun decodePicture(data: ByteArray, edge: Int): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val ratio = edge.toFloat() / maxOf(info.size.width, info.size.height)
        if (ratio < 1f) decoder.setTargetSize((info.size.width * ratio).toInt().coerceAtLeast(1),
            (info.size.height * ratio).toInt().coerceAtLeast(1))
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        BitmapFactory.decodeByteArray(data, 0, data.size,
            BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, edge) })
    }
}.getOrNull()

/** Encoding again also drops the location and camera data stored in the original file. */
internal fun Bitmap.photo(): ByteArray = ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()

@Composable
internal fun WorkPictures(images: List<WorkImage>, work: Work) {
    if (images.isNotEmpty()) FlowRow(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        images.forEach { image -> key(image.id) { WorkPicture(image, work) } }
    }
}

@Composable
private fun WorkPicture(image: WorkImage, work: Work) {
    val saved = remember { work.savedPicture(image) }
    var failed by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val picture by produceState(saved, attempt) {
        if (value == null) {
            failed = false
            value = work.picture(image, ThumbEdge)
            failed = value == null
        }
    }
    val shown = picture
    val label = stringResource(if (failed) R.string.chat_image_missing else R.string.chat_image)
    // The tile keeps its size, so a picture that arrives late never moves the text being read.
    Box(Modifier.size(132.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
        .clickable(enabled = shown != null || failed) { if (shown != null) viewing = true else attempt++ }
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        if (shown != null) {
            val alpha = remember { mutableFloatStateOf(if (saved != null) 1f else 0f) }
            LaunchedEffect(Unit) { alpha.floatValue = 1f }
            val fade = animateFloatAsState(alpha.floatValue, tween(160, easing = CentralEase))
            Image(shown, null, Modifier.fillMaxSize().graphicsLayer { this.alpha = fade.value }, contentScale = ContentScale.Crop)
        } else if (failed) Text(label, Modifier.padding(10.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (viewing && shown != null) ImageViewer(shown, { edge -> work.picture(image, edge) }) { viewing = false }
}

@Composable
internal fun PhotoStrip(photos: List<WorkPhoto>, remove: (WorkPhoto) -> Unit) {
    val label = stringResource(R.string.work_remove_photo)
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        photos.forEach { photo ->
            key(photo.key) {
                Box(Modifier.size(68.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { remove(photo) }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                    photo.preview?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = if (photo.image == null) 0.45f else 1f },
                        contentScale = ContentScale.Crop) }
                    if (photo.image == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(20.dp).background(MaterialTheme.colorScheme.background, CircleShape),
                        contentAlignment = Alignment.Center) { Glyph(R.drawable.ic_close, Modifier.size(13.dp)) }
                }
            }
        }
    }
}

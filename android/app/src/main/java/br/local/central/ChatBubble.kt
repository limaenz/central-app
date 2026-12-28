package br.local.central

import android.graphics.BitmapFactory
import android.text.format.DateFormat
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun rememberChatClock(): DateTimeFormatter {
    val locale = LocalConfiguration.current.locales[0]
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val zone = ZoneId.systemDefault()
    return remember(locale, use24Hour, zone) {
        val pattern = DateFormat.getBestDateTimePattern(locale, if (use24Hour) "Hm" else "hm")
        DateTimeFormatter.ofPattern(pattern, locale).withZone(zone)
    }
}

@Composable
internal fun ChatBubble(
    message: Message, older: Message?, newer: Message?, selected: Boolean,
    clock: DateTimeFormatter, modifier: Modifier,
    loadImage: suspend (Int, Int) -> String? = { _, _ -> null },
) {
    val zone = clock.zone
    val day = message.day(zone)
    val joinedAbove = message.follows(older, zone)
    val joinedBelow = newer?.follows(message, zone) == true
    val mine = message.own
    val colors = MaterialTheme.colorScheme
    val alignment = if (mine) Alignment.End else Alignment.Start
    Column(modifier.fillMaxWidth(), horizontalAlignment = alignment) {
        if (day != null && day != older?.day(zone)) DayBreak(day)
        Spacer(Modifier.height(if (joinedAbove) 3.dp else 12.dp))
        if (!joinedAbove && !mine && message.author.isNotBlank()) {
            Text(message.author, Modifier.padding(start = 5.dp, bottom = 4.dp),
                style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                color = colors.onSurfaceVariant)
        }
        val sender = if (mine) stringResource(R.string.thread_you) else message.author
        val top = if (joinedAbove) 6.dp else 20.dp
        val bottom = if (joinedBelow) 6.dp else 14.dp
        val shape = remember(mine, top, bottom) {
            if (mine) RoundedCornerShape(20.dp, top, bottom, 20.dp)
            else RoundedCornerShape(top, 20.dp, 20.dp, bottom)
        }
        val stamp = remember(message.timestamp, clock) {
            if (day == null) null else clock.format(Instant.ofEpochMilli(message.timestamp))
        }
        val fill = when {
            selected -> colors.surfaceBright
            mine -> colors.surfaceContainerHigh
            else -> colors.surface
        }
        val outline = when {
            selected -> Modifier.border(2.dp, colors.onSurface, shape)
            mine -> Modifier.border(1.dp, colors.outlineVariant, shape)
            else -> Modifier
        }
        val body = Modifier.background(fill, shape).then(outline).padding(horizontal = 14.dp, vertical = 9.dp)
        val author = sender.takeIf { mine || joinedAbove }
        Box(Modifier.fillMaxWidth(0.91f), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
            // Long messages use the entire line instead of reserving a permanent clock column.
            if (message.images.isNotEmpty() || message.text.length > 72 || '\n' in message.text || LocalDensity.current.fontScale > 1.3f) {
                Column(body, horizontalAlignment = Alignment.End) {
                    if (message.text.isNotBlank()) BubbleText(message.text, author, Modifier.align(Alignment.Start))
                    message.images.forEachIndexed { index, preview ->
                        key(index, preview) {
                            ChatImage(preview) { size -> loadImage(index, size) }
                        }
                    }
                    if (stamp != null) BubbleTime(stamp, Modifier.padding(top = 4.dp))
                }
            } else {
                Row(body, verticalAlignment = Alignment.Bottom) {
                    BubbleText(message.text, author, Modifier.weight(1f, fill = false))
                    if (stamp != null) BubbleTime(stamp, Modifier.padding(start = 10.dp, bottom = 1.dp))
                }
            }
        }
    }
}

private suspend fun decodePhoto(encoded: String, limit: Int): ImageBitmap? = withContext(Dispatchers.Default) {
    runCatching {
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..limit && bounds.outHeight in 1..limit)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}

@Composable
internal fun ChatImage(preview: String, loadImage: suspend (Int) -> String?) {
    val label = stringResource(R.string.chat_image)
    var failed by remember { mutableStateOf(preview.isEmpty()) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(null, preview) {
        if (preview.isEmpty()) return@produceState
        value = decodePhoto(preview, 720)
        failed = value == null
    }
    val image = bitmap
    when {
        failed -> Text(stringResource(R.string.chat_image_missing), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        image == null -> Spacer(Modifier.size(148.dp))
        else -> {
            val window = LocalWindowInfo.current.containerSize
            val ratio = image.width.toFloat() / image.height
            val width = with(LocalDensity.current) {
                val maxHeight = (window.height.toDp() * 0.45f).coerceAtMost(440.dp)
                minOf(window.width.toDp() * 0.78f, maxHeight * ratio, 440.dp)
            }
            Image(image, label, Modifier.padding(vertical = 4.dp).width(width).aspectRatio(ratio)
                .clip(RoundedCornerShape(12.dp)).clickable { expanded = true },
                filterQuality = FilterQuality.Medium)
            if (expanded) ImageViewer(image, { edge ->
                loadImage(edge)?.let { decodePhoto(it, edge) }
                    ?.takeIf { it.width > image.width || it.height > image.height }
            }) { expanded = false }
        }
    }
}

@Composable
private fun BubbleText(text: String, author: String?, modifier: Modifier = Modifier) {
    SelectionContainer(modifier.semantics(mergeDescendants = true) {
        if (author != null) stateDescription = author
    }) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun BubbleTime(stamp: String, modifier: Modifier) {
    Text(stamp, modifier, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DayBreak(day: LocalDate) {
    val today = LocalDate.now()
    val locale = LocalConfiguration.current.locales[0]
    val label = when (day) {
        today -> stringResource(R.string.chat_today)
        today.minusDays(1) -> stringResource(R.string.chat_yesterday)
        else -> remember(day, locale, today.year) {
            val pattern = DateFormat.getBestDateTimePattern(locale, if (day.year == today.year) "MMMd" else "yMMMd")
            day.format(DateTimeFormatter.ofPattern(pattern, locale))
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f))
        Text(label, Modifier.padding(horizontal = 16.dp).semantics { heading() },
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.weight(1f))
    }
}

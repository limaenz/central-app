package br.local.central

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
            if (message.text.length > 72 || '\n' in message.text || LocalDensity.current.fontScale > 1.3f) {
                Column(body, horizontalAlignment = Alignment.End) {
                    BubbleText(message.text, author)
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

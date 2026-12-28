package br.local.central

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Says when something happened with as few characters as the date allows. */
internal class ShortClock(private val locale: Locale, private val yesterday: String, val zone: ZoneId,
    pattern: (String) -> String) {
    private val hour = DateTimeFormatter.ofPattern(pattern("time"), locale).withZone(zone)
    private val day = DateTimeFormatter.ofPattern(pattern("MMMd"), locale)
    private val year = DateTimeFormatter.ofPattern(pattern("yMMMd"), locale)
    private val week = DateTimeFormatter.ofPattern("EEE", locale)

    fun bubbleTime(time: Long): String = hour.format(Instant.ofEpochMilli(time))

    fun calendarDate(date: LocalDate, today: LocalDate): String =
        (if (date.year == today.year) day else year).format(date)

    fun snapshot(time: Long): String {
        if (time <= 0) return "—"
        val moment = LocalDateTime.ofInstant(Instant.ofEpochMilli(time), zone)
        return if (moment.toLocalDate() == LocalDate.now(zone)) hour.format(moment)
            else day.format(moment) + " " + hour.format(moment)
    }

    fun text(item: InboxItem, today: LocalDate = LocalDate.now(zone)): String {
        fun local(time: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(time), zone)
        val moment = when {
            item.timestamp > 0L -> local(item.timestamp)
            else -> item.metadata.civilTime ?: return ""
        }
        val date = moment.toLocalDate()
        return when {
            date == today -> hour.format(moment)
            date == today.minusDays(1) -> yesterday
            date < today && date > today.minusDays(7) -> week.format(moment)
            else -> calendarDate(date, today)
        }
    }
}

@Composable
internal fun rememberShortClock(): ShortClock {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val yesterday = stringResource(R.string.chat_yesterday)
    val zone = ZoneId.systemDefault()
    return remember(locale, use24Hour, yesterday, zone) {
        ShortClock(locale, yesterday, zone) { DateFormat.getBestDateTimePattern(locale, if (it != "time") it else if (use24Hour) "Hm" else "hm") }
    }
}

internal fun initials(name: String): String {
    val words = name.split(' ').mapNotNull { it.firstOrNull()?.takeIf(Char::isLetterOrDigit) }
    return listOfNotNull(words.firstOrNull(), words.lastOrNull()?.takeIf { words.size > 1 }).joinToString("").uppercase()
}

/** A chat is round and an email is square, so the source is clear before reading. A screen reader says the source, not the letters. */
@Composable
internal fun Avatar(name: String, source: Source, modifier: Modifier = Modifier) {
    val teams = source == Source.Teams
    val letters = remember(name) { initials(name) }
    Box(modifier.size(42.dp).background(MaterialTheme.colorScheme.surfaceVariant, if (teams) CircleShape else RoundedCornerShape(13.dp))
        .clearAndSetSemantics { contentDescription = source.title },
        contentAlignment = Alignment.Center) {
        if (letters.isEmpty()) Glyph(if (teams) R.drawable.ic_chat else R.drawable.ic_mail, Modifier.size(20.dp))
        else Text(letters, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Two lines per conversation. [mixed] marks the emails when the list also holds chats. */
@Composable
internal fun InboxRow(item: InboxItem, clock: ShortClock, mixed: Boolean, modifier: Modifier, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val mail = item.source == Source.Outlook
    val unread = item.metadata.readState == "unread"
    // Like any mail app: who wrote comes first, then the subject.
    val name = item.metadata.sender?.takeIf { mail } ?: item.title
    val line = if (mail) listOfNotNull(item.title.takeIf { it != name }, item.preview.ifBlank { null }).joinToString(" · ")
        else item.preview.ifBlank { item.metadata.section.orEmpty() }
    val marks: @Composable () -> Unit = {
        if (item.metadata.flagged == true) Mark(R.drawable.ic_flag, stringResource(R.string.inbox_flagged))
        if (item.metadata.hasAttachment == true) Mark(R.drawable.ic_attachment, stringResource(R.string.inbox_attachment))
        if (item.metadata.muted == true) Mark(R.drawable.ic_muted, stringResource(R.string.inbox_muted))
        if (mixed && mail) Mark(R.drawable.ic_mail, null)
        if (unread) Box(Modifier.padding(start = 10.dp).size(8.dp).background(colors.primary, CircleShape))
    }
    val state = if (unread) stringResource(R.string.inbox_unread) else null
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(interactionSource = null, indication = Sink, onClick = open)
        .semantics { if (state != null) stateDescription = state }.padding(horizontal = 8.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Avatar(name, item.source)
        Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium)
                if (line.isEmpty()) marks()
                Text(clock.text(item), Modifier.padding(start = 12.dp), maxLines = 1,
                    style = MaterialTheme.typography.labelMedium, color = if (unread) colors.onSurface else colors.onSurfaceVariant)
            }
            // A chat the browser has not loaded yet has a name only, so its marks go beside the name.
            if (line.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(line, Modifier.weight(1f).refreshed(line, fromAlpha = 0.65f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, color = if (unread) colors.onSurface else colors.onSurfaceVariant)
                marks()
            }
        }
    }
}

@Composable
private fun Mark(drawable: Int, label: String?) = Icon(painterResource(drawable), label,
    Modifier.padding(start = 8.dp).size(14.dp), tint = MaterialTheme.colorScheme.outline)

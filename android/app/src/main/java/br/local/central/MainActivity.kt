package br.local.central

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val central: Central get() = (application as CentralApp).central

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableCentralEdgeToEdge()
        setContent {
            val state by central.state.collectAsState()
            var inboxFilters by remember(state.pairing, state.bindingRevision) { mutableStateOf(InboxFilters()) }
            val inboxList = rememberLazyListState()
            val permission = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) {}
            val requestNotifications: () -> Unit = {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            CentralTheme {
                BackHandler(enabled = state.detail != null) { central.close() }
                BackHandler(enabled = state.editingPairing) { central.editPairing(false) }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                        contentAlignment = Alignment.TopCenter) {
                        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                            val detail = state.detail
                            when {
                                state.pairing == null || state.editingPairing -> PairScreen(state, central)
                                detail != null -> DetailScreen(state, detail, central)
                                else -> InboxScreen(state, central, requestNotifications, inboxFilters, inboxList, { inboxFilters = it })
                            }
                        }
                    }
                }
            }
            LaunchedEffect(inboxFilters) { inboxList.scrollToItem(0) }
            LaunchedEffect(state.pairing, state.connection) {
                if (state.pairing != null && state.connection == Connection.Connected &&
                    Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                    !getPreferences(MODE_PRIVATE).getBoolean("asked_notifications", false)
                ) {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply()
                    requestNotifications()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        central.resumeIfEnabled()
    }

}

@Composable
internal fun ConnectionCard(state: CentralState, central: Central) {
    val status = when (state.connection) {
        Connection.Paused -> R.string.connection_paused
        Connection.Connecting -> R.string.connection_connecting
        Connection.Connected -> R.string.connection_connected
        Connection.Unreachable -> R.string.connection_unreachable
        Connection.InvalidPairing -> R.string.connection_invalid
    }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(stringResource(status), fontWeight = FontWeight.SemiBold)
                    val line = state.connectionMessage?.let { stringResource(it) } ?: when {
                        state.checkedAt > 0L && state.connection != Connection.Connected ->
                            stringResource(R.string.last_update, formatTime(state.checkedAt))
                        state.connection == Connection.Paused -> stringResource(R.string.connection_no_alerts)
                        else -> if (state.pairing?.endpoint?.tailscale == true) "Tailscale" else stringResource(R.string.local_network)
                    }
                    Text(line, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when (state.connection) {
                    Connection.Paused -> Button({ central.connect() }) { Text(stringResource(R.string.connect)) }
                    Connection.Unreachable -> Column(horizontalAlignment = Alignment.End) {
                        TextButton({ central.connect() }) { Text(stringResource(R.string.reconnect)) }
                        TextButton(central::disconnect) { Text(stringResource(R.string.disconnect)) }
                    }
                    Connection.InvalidPairing -> TextButton(central::forget) { Text(stringResource(R.string.pair_again)) }
                    else -> OutlinedButton(central::disconnect) { Text(stringResource(R.string.disconnect)) }
                }
            }
            if (state.connection == Connection.Connected) {
                Source.entries.forEach { source ->
                    val detail = state.sourceDetails[source]
                    val description = when (detail?.state ?: state.sources[source]) {
                        "ready" -> R.string.source_ready
                        "signed_out" -> R.string.source_sign_in
                        "frozen" -> R.string.source_frozen
                        "discarded" -> R.string.source_discarded
                        "stale" -> R.string.source_stale
                        else -> R.string.source_waiting
                    }
                    if (detail != null || description != R.string.source_ready) {
                        val statusText = stringResource(description)
                        val lastUpdate = formatTime(detail?.lastSnapshot ?: 0L)
                        val summary = if (lastUpdate.isEmpty()) statusText else
                            stringResource(R.string.source_state_refresh, statusText, lastUpdate)
                        Text(stringResource(R.string.source_status, source.title, summary),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
internal fun InboxRow(item: InboxItem, showObserved: Boolean, open: () -> Unit) {
    Card(onClick = open, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(13.dp), horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            val teams = item.source == Source.Teams
            Surface(color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp), modifier = Modifier.size(37.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text(if (teams) "T" else "O", fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val metadata = listOfNotNull(item.metadata.sender, item.metadata.folder, item.metadata.section)
                    .distinct().joinToString(" · ")
                if (metadata.isNotEmpty()) Text(metadata, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (item.preview.isNotBlank()) Text(item.preview, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val time = when {
                    item.timestamp > 0L -> formatTime(item.timestamp)
                    item.metadata.civilTime != null -> stringResource(R.string.inbox_mail_time,
                        formatCivilTime(item.metadata.civilTime))
                    else -> stringResource(R.string.inbox_time_unknown)
                }
                val labels = buildList {
                    if (showObserved && item.observedAt > 0L) {
                        add(stringResource(R.string.inbox_observed_at, formatTime(item.observedAt)))
                    }
                    add(time)
                    if (item.metadata.readState == "unread") add(stringResource(R.string.inbox_unread))
                    if (item.metadata.hasAttachment == true) add(stringResource(R.string.inbox_attachment))
                    if (item.metadata.flagged == true) add(stringResource(R.string.inbox_flagged))
                    if (item.metadata.muted == true) add(stringResource(R.string.inbox_muted))
                }
                Text(labels.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DetailScreen(state: CentralState, detail: Detail, central: Central) {
    val item = detail.item
    val isTeams = item.source == Source.Teams
    val list = rememberLazyListState()
    var confirmDiscard by remember(item.id) { mutableStateOf(false) }
    var searchOpen by remember(item.id) { mutableStateOf(false) }
    var query by remember(item.id) { mutableStateOf("") }
    val searchFocus = remember { FocusRequester() }
    val visible = remember(detail.messages, isTeams, query) {
        // The reversed list anchors index zero at the bottom while older pages append above it.
        if (isTeams) visibleTeamsMessages(detail.messages, query).asReversed() else detail.messages
    }
    val reply = state.reply?.takeIf { it.itemId == item.id }
    LaunchedEffect(item.id, item.binding, query) { list.scrollToItem(0) }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 15.dp)) {
            TextButton(central::close) { Text(stringResource(R.string.back)) }
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(listOfNotNull(item.source.title, item.metadata.sender, item.metadata.folder ?: item.metadata.section)
                    .distinct().joinToString(" · "), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (detail.loading && detail.messages.isEmpty()) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
        if (isTeams) {
            TextButton({
                searchOpen = !searchOpen
                if (!searchOpen) query = ""
            }, modifier = Modifier.align(Alignment.End).padding(end = 12.dp)) {
                Text(stringResource(if (searchOpen) R.string.search_close else R.string.search_open))
            }
            if (searchOpen) {
                SearchField(query, { query = it }, stringResource(R.string.thread_search_label),
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                        .focusRequester(searchFocus))
                LaunchedEffect(searchFocus) { searchFocus.requestFocus() }
            }
        }
        HorizontalDivider()
        detail.error?.let {
            Row(Modifier.fillMaxWidth().padding(horizontal = 15.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(it), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error)
                TextButton(central::retryHistory) { Text(stringResource(R.string.reconnect)) }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            reverseLayout = isTeams, contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp, if (isTeams) Alignment.Bottom else Alignment.Top)) {
            items(visible, key = { "message:${it.id}" }) { message ->
                MessageRow(message, isTeams)
            }
            if (visible.isEmpty() && !detail.loading && detail.error == null) {
                item {
                    Text(if (query.isNotBlank()) stringResource(R.string.thread_no_search_results)
                        else stringResource(R.string.thread_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (detail.before != null) item(key = "older") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextButton(central::loadOlder, enabled = !detail.loading &&
                        state.connection == Connection.Connected) {
                        Text(stringResource(if (detail.loading) R.string.thread_loading else R.string.thread_load_older))
                    }
                }
            }
        }
        if (isTeams) {
            HorizontalDivider()
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val text = state.drafts[item.id].orEmpty()
                reply?.let {
                    val delivery = it.result.delivery
                    val label = it.message ?: when (delivery) {
                        Delivery.Pending -> R.string.sending
                        Delivery.Sent -> R.string.reply_sent
                        Delivery.Failed -> R.string.reply_failed
                        Delivery.Uncertain -> R.string.reply_uncertain
                    }
                    Text(stringResource(label), style = MaterialTheme.typography.bodySmall,
                        color = if (delivery == Delivery.Failed) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (delivery == Delivery.Uncertain && state.connection == Connection.Connected) {
                        TextButton({ confirmDiscard = true }) { Text(stringResource(R.string.reply_allow_retry)) }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(text, { central.draft(item, it) },
                        label = { Text(stringResource(R.string.message)) }, maxLines = 5, modifier = Modifier.weight(1f))
                    val unresolved = state.reply?.result?.delivery in setOf(Delivery.Pending, Delivery.Uncertain)
                    Button({ central.sendReply(item) }, enabled = text.isNotBlank() && !state.sending &&
                        !unresolved && state.connection == Connection.Connected &&
                        state.sources[Source.Teams] == "ready") { Text(stringResource(R.string.send)) }
                }
            }
        }
    }
    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text(stringResource(R.string.reply_uncertain_title)) },
        text = { Text(stringResource(R.string.reply_uncertain_body)) },
        confirmButton = {
            TextButton({ confirmDiscard = false; central.dismissUncertain(item.id) }) { Text(stringResource(R.string.reply_checked)) }
        },
        dismissButton = { TextButton({ confirmDiscard = false }) { Text(stringResource(R.string.reply_wait)) } },
    )
}

@Composable
private fun MessageRow(message: Message, teams: Boolean) {
    Column(Modifier.fillMaxWidth(),
        horizontalAlignment = if (teams && message.own) Alignment.End else Alignment.Start) {
        val author = if (message.own) stringResource(R.string.thread_you) else message.author
        val caption = listOf(author, formatTime(message.timestamp)).filter(String::isNotBlank).joinToString(" · ")
        if (caption.isNotBlank()) Text(caption, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 3.dp))
        Surface(
            color = if (teams && message.own) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surface,
            shape = if (teams) RoundedCornerShape(14.dp) else RoundedCornerShape(8.dp),
            modifier = if (teams) Modifier.fillMaxWidth(0.88f) else Modifier.fillMaxWidth(),
        ) {
            Text(message.text, modifier = Modifier.padding(12.dp),
                style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
internal fun formatTime(value: Long): String {
    if (value <= 0L) return ""
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val zone = ZoneId.systemDefault()
    val formatter = remember(locale, use24Hour, zone) {
        val pattern = DateFormat.getBestDateTimePattern(locale, if (use24Hour) "MdHm" else "Mdhm")
        DateTimeFormatter.ofPattern(pattern, locale).withZone(zone)
    }
    return formatter.format(Instant.ofEpochMilli(value))
}

@Composable
private fun formatCivilTime(value: LocalDateTime): String {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val formatter = remember(locale, use24Hour) {
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, if (use24Hour) "MdHm" else "Mdhm"), locale)
    }
    return formatter.format(value)
}

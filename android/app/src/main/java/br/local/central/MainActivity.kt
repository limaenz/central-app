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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                        contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                            val detail = state.detail
                            if (state.pairing == null || state.editingPairing) {
                                PairScreen(state, central)
                            } else {
                                val focus = LocalFocusManager.current
                                // Keep pagination and composed rows across navigation. Skip measuring,
                                // placing and exposing the inbox while a detail owns the viewport.
                                val inbox by remember {
                                    derivedStateOf(structuralEqualityPolicy()) {
                                        state.copy(detail = null, drafts = emptyMap(), reply = null, sending = false)
                                    }
                                }
                                val hidden = detail != null
                                LaunchedEffect(hidden) { if (hidden) focus.clearFocus(force = true) }
                                Box(Modifier.layout { child, constraints ->
                                    if (hidden) layout(0, 0) {}
                                    else {
                                        val page = child.measure(constraints)
                                        layout(page.width, page.height) { page.place(0, 0) }
                                    }
                                }) {
                                    InboxScreen(inbox, central, requestNotifications, inboxFilters, inboxList,
                                        { inboxFilters = it }, hidden)
                                }
                                if (detail != null) key(detail.item.id, detail.item.binding) {
                                    DetailScreen(state, detail, central)
                                }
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

    override fun onStop() {
        central.onBackground()
        super.onStop()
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
    val healthy = state.connection == Connection.Connected && state.connectionMessage == null &&
        Source.entries.all { (state.sourceDetails[it]?.state ?: state.sources[it]) == "ready" }
    var expanded by remember(healthy) { mutableStateOf(false) }
    val angle = animateFloatAsState(if (expanded) 180f else 0f, tween(180, easing = CentralEase))
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(if (healthy) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline, CircleShape))
                Text(stringResource(status), Modifier.weight(1f).padding(10.dp),
                    style = MaterialTheme.typography.titleSmall)
                if (healthy) {
                    val label = stringResource(R.string.connection_details)
                    androidx.compose.material3.IconToggleButton(expanded, { expanded = it },
                        Modifier.semantics { contentDescription = label }) {
                        Glyph(R.drawable.ic_expand, Modifier.graphicsLayer { rotationZ = angle.value })
                    }
                }
            }
            AnimatedVisibility(!healthy || expanded,
                enter = expandVertically(tween(200, easing = CentralEase), expandFrom = Alignment.Top) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(160, easing = CentralEase), shrinkTowards = Alignment.Top) + fadeOut(tween(120))) {
                Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val line = state.connectionMessage?.let { stringResource(it) } ?: when {
                            state.checkedAt > 0L && state.connection != Connection.Connected ->
                                stringResource(R.string.last_update, formatTime(state.checkedAt))
                            state.connection == Connection.Paused -> stringResource(R.string.connection_no_alerts)
                            else -> if (state.pairing?.endpoint?.tailscale == true) "Tailscale" else stringResource(R.string.local_network)
                        }
                        Text(line, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    }
}

@Composable
internal fun InboxRow(item: InboxItem, showObserved: Boolean, open: () -> Unit) {
    val unread = item.metadata.readState == "unread"
    val colors = MaterialTheme.colorScheme
    Card(onClick = open, colors = CardDefaults.cardColors(containerColor =
        if (unread) colors.surface else colors.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val teams = item.source == Source.Teams
            Surface(color = if (unread) colors.primary else colors.surfaceVariant,
                shape = if (teams) CircleShape else RoundedCornerShape(14.dp), modifier = Modifier.size(42.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Glyph(if (teams) R.drawable.ic_chat else R.drawable.ic_mail, Modifier.size(22.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(item.source.title.uppercase(Locale.ROOT), style = MaterialTheme.typography.labelSmall,
                    color = if (unread) colors.onSurface else colors.onSurfaceVariant)
                Text(item.title, style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val metadata = listOfNotNull(item.metadata.sender, item.metadata.folder, item.metadata.section)
                    .filterNot { it == item.title }.distinct().joinToString(" · ")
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
internal fun formatTime(value: Long): String {
    if (value <= 0L) return ""
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val zone = ZoneId.systemDefault()
    val formatter = remember(locale, use24Hour, zone) {
        val pattern = DateFormat.getBestDateTimePattern(locale, if (use24Hour) "MdHm" else "Mdhm")
        DateTimeFormatter.ofPattern(pattern, locale).withZone(zone)
    }
    return remember(formatter, value) { formatter.format(Instant.ofEpochMilli(value)) }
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

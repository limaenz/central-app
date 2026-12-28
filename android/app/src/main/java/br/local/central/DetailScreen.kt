package br.local.central

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DetailScreen(state: CentralState, detail: Detail, central: Central, clock: ShortClock, back: () -> Unit) {
    val item = detail.item
    val teams = item.source == Source.Teams
    val messages = remember(detail.messages, teams) {
        if (teams) orderedMessages(detail.messages).asReversed() else detail.messages
    }
    // Stage the header, editor and reverse list separately. Keep the newest row
    // anchored while older bubbles fill the viewport during the entrance.
    var editorReady by remember { mutableStateOf(false) }
    var viewportReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (teams) withFrameNanos { editorReady = true }
        withFrameNanos { viewportReady = true }
    }
    // Retain a small strip of adjacent bubbles for short direction changes.
    val history = if (teams) {
        val window = remember { LazyLayoutCacheWindow(ahead = 180.dp, behind = 320.dp) }
        rememberLazyListState(cacheWindow = window)
    } else rememberLazyListState()
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    fun closeSearch() {
        query = ""
        searching = false
    }
    BackHandler(searching) { closeSearch() }
    // Keep the reader's anchor intact while navigating results in a separate viewport.
    val list = if (searching) remember {
        LazyListState(history.firstVisibleItemIndex, history.firstVisibleItemScrollOffset)
    } else history

    // Override key anchoring only if the reader was at the live edge before remeasurement.
    if (teams) DisposableEffect(messages.firstOrNull()?.id) {
        if (history.layoutInfo.totalItemsCount > 0 && !history.canScrollBackward && !history.isScrollInProgress) {
            history.requestScrollToItem(0)
        }
        onDispose { }
    }
    // Normalize author names and message bodies off the UI thread, once per history snapshot.
    val index = if (searching) {
        var search by remember(messages) { mutableStateOf<MessageSearch?>(null) }
        LaunchedEffect(messages) {
            search = withContext(Dispatchers.Default) { MessageSearch(messages) }
        }
        search
    } else null
    val matches = remember(index, query) { index?.matches(query).orEmpty() }
    var selectedId by remember(query) { mutableStateOf<String?>(null) }
    val selected = remember(matches, messages, selectedId) {
        matches.indexOfFirst { messages[it].id == selectedId }.coerceAtLeast(0)
    }
    val target = matches.getOrNull(selected)
    LaunchedEffect(target, target?.let { messages[it].id }) {
        if (target != null) {
            selectedId = messages[target].id
            list.requestScrollToItem(target, -list.layoutInfo.viewportSize.height / 3)
        }
    }

    val connected = state.connection == Connection.Connected
    Column(Modifier.fillMaxSize()) {
        if (searching) {
            val focus = remember { FocusRequester() }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 12.dp, bottom = 6.dp)) {
                ActionIcon(R.drawable.ic_back, stringResource(R.string.search_close), ::closeSearch)
                SearchField(query, { query = it.take(240) }, stringResource(R.string.thread_search_label),
                    Modifier.weight(1f).focusRequester(focus))
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        } else {
            ThreadHeader(item, detail.syncedAt, clock, back) { searching = true }
        }
        val paused = teams && (!connected || state.sources[Source.Teams] != "ready" ||
            detail.error == R.string.chat_sync_paused)
        // Avoid inserting and removing a 40 dp banner during a quick cache check.
        val checking = detail.cached && detail.loading && !paused
        var slow by remember(checking) { mutableStateOf(false) }
        if (checking) LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(350)
            slow = true
        }
        val notice = when {
            detail.error != null && detail.error != R.string.chat_sync_paused -> detail.error
            paused && messages.isNotEmpty() -> R.string.chat_last_sync
            paused -> R.string.chat_sync_paused
            !detail.loading && detail.hasNewerActivity() -> R.string.chat_newer_activity
            slow -> R.string.chat_updating
            detail.cached && !detail.loading -> R.string.chat_last_sync
            else -> null
        }
        if (notice != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(notice), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (detail.loading || state.refreshing || state.connection == Connection.Connecting) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(central::retryHistory) {
                        Text(when {
                            !connected -> stringResource(R.string.connect)
                            teams && !paused -> stringResource(R.string.inbox_refresh_source, item.source.title)
                            else -> stringResource(R.string.reconnect)
                        })
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!viewportReady && !searching) return@Box
            val batch = remember { mutableIntStateOf(if (teams) 2 else Int.MAX_VALUE) }
            if (teams && messages.isNotEmpty()) LaunchedEffect(Unit) {
                withFrameNanos { batch.intValue = 5 }
                withFrameNanos { batch.intValue = Int.MAX_VALUE }
            }
            LazyColumn(Modifier.fillMaxSize().fadingEdges(list, teams), state = list, reverseLayout = teams,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = if (teams) Arrangement.Bottom else Arrangement.spacedBy(10.dp)) {
                if (!teams) item(key = "subject") {
                    SelectionContainer {
                        Text(item.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    }
                }
                val count = if (searching) messages.size else minOf(messages.size, batch.intValue)
                items(count, key = { "message:${messages[it].id}" }, contentType = { "message" }) { i ->
                    val message = messages[i]
                    if (teams) {
                        val motion = if (searching || i != 0) Modifier else Modifier.animateItem(
                            fadeInSpec = tween(160, easing = CentralEase), placementSpec = null,
                            fadeOutSpec = null)
                        ChatBubble(message, messages.getOrNull(i + 1), messages.getOrNull(i - 1), i == target, clock, motion) { index, size ->
                            central.imageDetail(item, message, index, size)
                        }
                    } else {
                        MailBody(message)
                    }
                }
                if (count == messages.size && detail.before != null && !paused && !(detail.cached && detail.loading)) item(key = "older") {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton(central::loadOlder, enabled = !detail.loading && connected) {
                            Text(stringResource(if (detail.loading) R.string.thread_loading else R.string.thread_load_older))
                        }
                    }
                }
                if (teams && messages.isEmpty() && item.preview.isNotBlank() && (paused || detail.loading)) {
                    item(key = "preview") {
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(stringResource(R.string.chat_preview), style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                SelectionContainer { Text(item.preview, style = MaterialTheme.typography.bodyLarge) }
                                if (detail.loading && !paused) LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                        }
                    }
                } else if (messages.isEmpty() && notice == null) item(key = "empty") {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        if (detail.loading) {
                            // The subject is visible immediately. Avoid spinning up an animation
                            // just to cancel it on the first response during the page transition.
                            var waiting by remember { mutableStateOf(false) }
                            LaunchedEffect(Unit) {
                                kotlinx.coroutines.delay(200)
                                waiting = true
                            }
                            if (waiting) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        } else Text(stringResource(R.string.thread_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (teams && !searching) JumpToLatest(history, Modifier.align(Alignment.BottomEnd).padding(12.dp))
        }
        if (searching && query.isNotBlank()) {
            if (index == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else ResultBar(selected, matches.size) { selectedId = messages[matches[it]].id }
        } else if (teams && !searching && editorReady) {
            ChatComposer(state, item, central)
        }
    }
}

@Composable
private fun ThreadHeader(item: InboxItem, syncedAt: Long, clock: ShortClock, back: () -> Unit, search: () -> Unit) {
    val teams = item.source == Source.Teams
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(end = 6.dp).heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
        ActionIcon(R.drawable.ic_back, stringResource(R.string.back), back)
        if (teams) {
            Avatar(item.title, item.source)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(if (teams) item.title else item.metadata.sender ?: item.source.title, maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            val checked = if (syncedAt > 0L) clock.snapshot(syncedAt) else null
            Text(listOfNotNull(item.source.title, checked, item.metadata.folder ?: item.metadata.section)
                .filterNot { it == item.title }.distinct().joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
        if (teams) ActionIcon(R.drawable.ic_search, stringResource(R.string.search_open), search)
    }
}

@Composable
internal fun JumpToLatest(list: LazyListState, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 64.dp.roundToPx() }
    val away by remember(list, threshold) {
        derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > threshold }
    }
    AnimatedVisibility(away, modifier, enter = fadeIn(tween(150)) + scaleIn(tween(180, easing = CentralEase), 0.94f),
        exit = fadeOut(tween(100)) + scaleOut(tween(120, easing = CentralEase), 0.96f)) {
        FilledTonalIconButton(onClick = {
            scope.launch {
                if (list.firstVisibleItemIndex > 8) list.scrollToItem(0) else list.animateScrollToItem(0)
            }
        }, colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceBright,
            contentColor = MaterialTheme.colorScheme.onSurface)) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_down), stringResource(R.string.latest_messages))
        }
    }
}

@Composable
private fun ResultBar(selected: Int, count: Int, select: (Int) -> Unit) {
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (count == 0) stringResource(R.string.thread_no_search_results)
            else stringResource(R.string.chat_matches, selected + 1, count),
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        if (count > 1) {
            IconButton({ select(selected + 1) }, enabled = selected < count - 1) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_down), stringResource(R.string.chat_earlier),
                    Modifier.rotate(180f))
            }
            IconButton({ select(selected - 1) }, enabled = selected > 0) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_down), stringResource(R.string.chat_later))
            }
        }
    }
}

@Composable
private fun MailBody(message: Message) {
    Column {
        val author = if (message.own) stringResource(R.string.thread_you) else message.author
        val caption = listOf(author, formatTime(message.timestamp)).filter(String::isNotBlank).joinToString(" · ")
        if (caption.isNotBlank()) Text(caption, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (message.text.isNotBlank()) SelectionContainer {
            Text(message.text, modifier = Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyLarge)
        }
        message.images.forEachIndexed { index, preview ->
            if (preview.isNotEmpty()) key(index, preview) { ChatImage(preview) { null } }
        }
        if (message.text.isBlank() && message.images.all(String::isEmpty)) Text(stringResource(R.string.mail_picture_only),
            Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

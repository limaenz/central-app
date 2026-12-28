package br.local.central

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.activity.compose.LocalActivity
import android.app.NotificationManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InboxScreen(
    state: CentralState,
    central: Central,
    requestNotifications: () -> Unit,
    filters: InboxFilters,
    list: LazyListState,
    updateFilters: (InboxFilters) -> Unit,
    hidden: State<Boolean>,
    clock: ShortClock,
    power: () -> Unit,
) = key(state.pairing, state.bindingRevision) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showNativeSearch by rememberSaveable { mutableStateOf(false) }
    val bridge = remember(state.pairing, state.connection) {
        state.pairing?.takeIf { state.connection == Connection.Connected }?.let { Bridge(it.endpoint, it.token) }
    }
    // /inbox includes the first 150 rows. A shorter list is already complete
    // for the everyday All / Teams / Outlook views, including offline chats.
    val localView = state.items.size < 150 && filters.query.isEmpty() && !filters.advanced
    val remote = bridge?.takeIf { !localView && "items" in state.capabilities }
    val nativeSources = remember(state.connection, state.capabilities, state.sourceDetails, state.sources, state.bindings, state.hiddenServices) {
        state.availableNativeSearchSources()
    }
    // With one service in use, every query and refresh is about that service.
    val scoped = remember(filters, state.hiddenServices) {
        filters.copy(source = filters.source ?: state.services.singleOrNull())
    }
    // A remote filter page belongs to the inbox it was queried against. Show the
    // incoming local rows immediately while the server recomputes the filters.
    var page by remember(scoped, remote, state.items) { mutableStateOf<FilterPage?>(null) }
    var loading by remember(scoped, remote) { mutableStateOf(remote != null) }
    var failed by remember(scoped, remote) { mutableStateOf(false) }
    var retry by remember(scoped, remote) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val localFacets = remember(state.items, state.hiddenServices) {
        InboxFacets.collect(state.items.filter { it.source in state.services })
    }
    val facets = page?.facets ?: localFacets
    val visible = remember(page, state.items, state.bindings, state.sources, scoped) {
        val result = page
        if (result == null) visibleInbox(state.items, scoped) else {
            val rows = result.items.filter { item ->
                item.binding == state.bindings[item.source] && state.sources[item.source] != "signed_out"
            }
            if (result.next != null) rows else rows.withSavedChats(
                visibleInbox(state.items, scoped), state.bindings[Source.Teams])
        }
    }

    LaunchedEffect(scoped, remote, retry, state.items, state.refreshRevision) {
        if (remote == null) return@LaunchedEffect
        loading = true
        failed = false
        if (filters.query.isNotEmpty()) delay(250)
        try {
            page = remote.items(scoped)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    var searching by rememberSaveable { mutableStateOf(false) }
    // The keyboard comes up for a tap, not when the tab returns with the search still open.
    var askFocus by remember { mutableStateOf(false) }
    val searchOpen = searching || filters.query.isNotEmpty()
    fun closeSearch() {
        searching = false
        updateFilters(filters.copy(query = ""))
    }
    BackHandler(searchOpen && !hidden.value, ::closeSearch)
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.app_name), Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            val status = connectionLabel(state.connection)
            Box(Modifier.padding(start = 10.dp).semantics { contentDescription = status }) {
                PulseDot(state.connection == Connection.Connecting, state.connection == Connection.Connected)
            }
            Spacer(Modifier.weight(1f))
            ActionIcon(R.drawable.ic_search, stringResource(R.string.inbox_search_label)) {
                if (searchOpen) closeSearch() else { searching = true; askFocus = true }
            }
            ActionIcon(R.drawable.ic_power, stringResource(R.string.power), power)
            Box {
                var menu by remember { mutableStateOf(false) }
                ActionIcon(R.drawable.ic_more, stringResource(R.string.work_options)) { menu = true }
                DropdownMenu(menu, { menu = false }, containerColor = colors.surfaceContainerHigh) {
                    if ("refresh" in state.capabilities) DropdownMenuItem({
                        Text(scoped.source?.let { stringResource(R.string.inbox_refresh_source, it.title) } ?: stringResource(R.string.inbox_refresh_all))
                    }, { menu = false; central.refreshSources(scoped.source) }, enabled = bridge != null && !state.refreshing)
                    DropdownMenuItem({ Text(stringResource(R.string.settings)) }, { menu = false; showSettings = true })
                }
            }
        }
        if (state.sourceDetails.isNotEmpty()) {
            val sources = scoped.source?.let { listOf(it) } ?: state.services
            val times = sources.joinToString("  ·  ") { source ->
                "${source.title} ${clock.snapshot(state.sourceDetails[source]?.lastSnapshot ?: 0L)}"
            }
            Text(stringResource(R.string.last_update, times), Modifier.padding(start = 20.dp, end = 16.dp, bottom = 4.dp),
                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
        Unfold(searchOpen) {
            val focus = remember { FocusRequester() }
            Column {
                SearchField(filters.query, { searching = true; list.requestScrollToItem(0); updateFilters(filters.copy(query = it.take(240))) },
                    stringResource(R.string.inbox_search_label),
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).focusRequester(focus))
                if (nativeSources.isNotEmpty() && filters.query.isNotBlank()) TextButton({ showNativeSearch = true }, Modifier.padding(start = 8.dp)) {
                    Text(stringResource(R.string.inbox_source_search))
                }
            }
            LaunchedEffect(Unit) { if (askFocus) { askFocus = false; focus.requestFocus() } }
        }
        // Rows glide only when something new arrives. A filter or tab change shows its result at once.
        var calm by remember(scoped) { mutableStateOf(false) }
        LaunchedEffect(scoped, loading) {
            if (!loading) {
                delay(300)
                calm = true
            }
        }
        val intro = rememberIntro(visible.isNotEmpty())
        val haptics = LocalHapticFeedback.current
        PullToRefreshBox(state.refreshing, {
            haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
            if (state.connection == Connection.Connected) central.refreshSources(scoped.source) else central.connect()
        }, Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(Modifier.fillMaxSize().fadingEdges(list).refreshed(filters.copy(query = "")), state = list, contentPadding = PaddingValues(bottom = 18.dp)) {
            item(key = "controls") {
                Column {
                    Unfold(state.needsAttention) {
                        Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), shape = RoundedCornerShape(20.dp),
                            color = colors.surface) {
                            Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { ConnectionDetails(state, central, problemsOnly = true) }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state.services.size > 1) {
                                Pick(stringResource(R.string.all_sources), filters.source == null) { updateFilters(filters.copy(source = null)) }
                                for (source in state.services) Pick(source.title, filters.source == source) {
                                    updateFilters(filters.copy(source = source))
                                }
                            }
                            val unread = filters.readState == "unread"
                            Pick(stringResource(R.string.inbox_unread), unread) {
                                updateFilters(filters.copy(readState = if (unread) null else "unread"))
                            }
                        }
                        // The unread chip already shows its own state.
                        val active = filters.copy(readState = null).advanced
                        Box {
                            ActionIcon(R.drawable.ic_settings, stringResource(if (active) R.string.inbox_filters_active else R.string.inbox_filters)) {
                                showFilters = true
                            }
                            if (active) Box(Modifier.align(Alignment.TopEnd).padding(9.dp).size(8.dp).background(colors.primary, CircleShape))
                        }
                    }
                    // A good refresh is visible in the list. Only a problem needs words.
                    state.refreshMessage?.takeIf { it != R.string.inbox_refresh_success }?.let { message ->
                        Text(stringResource(message), Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelMedium,
                            color = if (message == R.string.inbox_refresh_failed) colors.error else colors.onSurfaceVariant)
                    }
                    if (failed) {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.inbox_search_failed), Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            TextButton({ retry++ }) { Text(stringResource(R.string.reconnect)) }
                        }
                    }
                }
            }
            itemsIndexed(visible, key = { _, item -> item.id }, contentType = { _, _ -> "inbox" }) { index, item ->
                InboxRow(item, clock, scoped.source == null, (if (!calm) Modifier else Modifier.animateItem(
                    tween(160, easing = CentralEase), tween(180, easing = CentralEase), tween(100))).padding(horizontal = 12.dp).intro(intro, index)) { central.open(item) }
            }
            // A silent sync keeps the rows still. Only an empty list needs to say it is working.
            if (loading && visible.isEmpty()) item(key = "loading") {
                Skeleton(7, Modifier.padding(horizontal = 12.dp))
            }
            if (visible.isEmpty() && !loading) item(key = "empty") {
                val message = when (state.connection) {
                    Connection.Paused -> stringResource(R.string.inbox_connect_to_update)
                    Connection.Connecting -> stringResource(R.string.inbox_waiting)
                    Connection.Connected -> if (filters != InboxFilters())
                        stringResource(R.string.inbox_no_search_results) else stringResource(R.string.inbox_no_activity)
                    else -> stringResource(R.string.inbox_waiting_for_connection)
                }
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (filters != InboxFilters()) TextButton({ updateFilters(InboxFilters()) }) {
                        Text(stringResource(R.string.inbox_reset_filters))
                    }
                }
            }
            val currentPage = page
            val next = currentPage?.next
            if (remote != null && currentPage != null && next != null) item(key = "more") {
                TextButton({
                    if (loading) return@TextButton
                    loading = true
                    failed = false
                    scope.launch {
                        try {
                            val more = remote.items(scoped, next)
                            if (page === currentPage) {
                                page = more.copy(items = (currentPage.items + more.items).distinctBy(InboxItem::id))
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: BridgeError) {
                            if (error.status == 400 && page === currentPage) {
                                page = null
                                retry++
                            } else {
                                failed = true
                            }
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            loading = false
                        }
                    }
                }, modifier = Modifier.fillMaxWidth(), enabled = !loading) { Text(stringResource(R.string.inbox_more)) }
            }
        }
        }
    }

    // Read navigation state only if a modal or search needs it. Opening a reader
    // otherwise leaves the whole inbox composition untouched, including its rows.
    if ((showSettings || showFilters || showNativeSearch) && hidden.value) {
        LaunchedEffect(Unit) {
            showSettings = false
            showFilters = false
            showNativeSearch = false
        }
    } else {
        if (showSettings) InboxSettings(state, central, requestNotifications, { showSettings = false })
        if (showFilters) {
            InboxFilterSheet(filters, facets, state.savedInboxViews, central::saveInboxView, central::removeInboxView,
                { next -> showFilters = false; updateFilters(next) }, { showFilters = false })
        }
        if (showNativeSearch) {
            NativeSearchDialog(bridge, nativeSources, state.bindings, filters, { showNativeSearch = false })
        }
    }
}

internal fun CentralState.availableNativeSearchSources(): List<Source> {
    if (connection != Connection.Connected || "search" !in capabilities) return emptyList()
    return services.filter { source ->
        val detail = sourceDetails[source]
        when (detail?.state ?: sources[source]) {
            "ready" -> detail?.search != false && detail?.binding == bindings[source]
            "frozen" -> detail?.search == true &&
                !detail.binding.isNullOrBlank() && detail.binding == bindings[source]
            else -> false
        }
    }
}

@Composable
private fun InboxSettings(
    state: CentralState,
    central: Central,
    requestNotifications: () -> Unit,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lock = central.lock
    val alerts = remember { context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (service in AppService.entries) {
                        val shown = service !in state.hiddenServices
                        FilterChip(shown, { central.toggleService(service) }, { Text(service.title) },
                            enabled = state.hiddenServices.toggled(service) != state.hiddenServices)
                    }
                }
                Text(stringResource(R.string.services_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val activity = LocalActivity.current
                if (lock.available && activity != null) Row(Modifier.fillMaxWidth().toggleable(lock.enabled, role = Role.Switch) { lock.toggle(activity) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(stringResource(R.string.lock_setting), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.lock_hint), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(lock.enabled, null)
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                ConnectionDetails(state, central)
                Text(state.pairing?.endpoint?.url.orEmpty(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton({ dismiss(); central.editPairing(true) }, contentPadding = PaddingValues()) { Text(stringResource(R.string.change_connection)) }
                if (android.os.Build.VERSION.SDK_INT >= 33 && !alerts) TextButton(requestNotifications, contentPadding = PaddingValues()) {
                    Text(stringResource(R.string.allow_notifications))
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.close)) } },
        dismissButton = { TextButton({ dismiss(); central.forget() }) { Text(stringResource(R.string.remove_pairing)) } })
}

@Composable
internal fun SearchField(query: String, update: (String) -> Unit, label: String, modifier: Modifier) {
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = CircleShape, color = colors.surface) {
        Row(Modifier.heightIn(min = 48.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.ic_search, Modifier.size(18.dp))
            BasicTextField(query, update, Modifier.weight(1f).padding(horizontal = 12.dp), singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }), decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(label, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
            if (query.isNotEmpty()) ActionIcon(R.drawable.ic_close, stringResource(R.string.search_clear)) { update("") }
        }
    }
}

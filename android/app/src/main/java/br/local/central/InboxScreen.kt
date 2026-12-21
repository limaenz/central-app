package br.local.central

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun InboxScreen(
    state: CentralState,
    central: Central,
    requestNotifications: () -> Unit,
    filters: InboxFilters,
    list: LazyListState,
    updateFilters: (InboxFilters) -> Unit,
) = key(state.pairing, state.bindingRevision) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showNativeSearch by rememberSaveable { mutableStateOf(false) }
    val bridge = remember(state.pairing, state.connection) {
        state.pairing?.takeIf { state.connection == Connection.Connected }?.let { Bridge(it.endpoint, it.token) }
    }
    val remote = bridge?.takeIf { "items" in state.capabilities }
    val nativeSources = state.availableNativeSearchSources()
    var page by remember(filters, remote) { mutableStateOf<FilterPage?>(null) }
    var loading by remember(filters, remote) { mutableStateOf(remote != null) }
    var failed by remember(filters, remote) { mutableStateOf(false) }
    var retry by remember(filters, remote) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val localFacets = remember(state.items) { InboxFacets.collect(state.items) }
    val facets = page?.facets ?: localFacets
    val visible = page?.items?.filter { item ->
        item.binding == state.bindings[item.source] && state.sources[item.source] != "signed_out"
    } ?: remember(state.items, filters) { visibleInbox(state.items, filters) }

    LaunchedEffect(filters, remote, retry, state.items, state.refreshRevision) {
        if (remote == null) return@LaunchedEffect
        loading = true
        failed = false
        if (filters.query.isNotEmpty()) delay(250)
        try {
            page = remote.items(filters)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, top = 15.dp, end = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.app_name), Modifier.weight(1f),
                style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            if ("refresh" in state.capabilities) {
                val refreshDescription = filters.source?.let { stringResource(R.string.inbox_refresh_source, it.title) }
                    ?: stringResource(R.string.inbox_refresh_all)
                TextButton({ central.refreshSources(filters.source) },
                    modifier = Modifier.semantics { contentDescription = refreshDescription },
                    enabled = bridge != null && !state.refreshing) {
                    if (state.refreshing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(stringResource(R.string.inbox_refresh))
                }
            }
            TextButton({ showSettings = true }) { Text(stringResource(R.string.settings)) }
        }
        ConnectionCard(state, central)
        SearchField(filters.query, { updateFilters(filters.copy(query = it.take(240))) },
            stringResource(R.string.inbox_search_label), Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        Row(Modifier.padding(start = 16.dp, top = 3.dp, end = 12.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            FilterChip(filters.source == null, { updateFilters(filters.copy(source = null)) },
                { Text(stringResource(R.string.all_sources)) })
            Source.entries.forEach { source ->
                FilterChip(filters.source == source, { updateFilters(filters.copy(source = source)) }, { Text(source.title) })
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            TextButton({ showFilters = true }) {
                Text(stringResource(if (filters.advanced) R.string.inbox_filters_active else R.string.inbox_filters))
            }
            if (nativeSources.isNotEmpty()) {
                TextButton({ showNativeSearch = true }) { Text(stringResource(R.string.inbox_source_search)) }
            }
        }
        Text(stringResource(if (page == null) R.string.inbox_loaded_scope else R.string.inbox_synced_scope),
            modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.refreshMessage?.let { message ->
            Text(stringResource(message),
                modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall, color = if (message == R.string.inbox_refresh_failed)
                    MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (failed) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.inbox_search_failed), Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                TextButton({ retry++ }) { Text(stringResource(R.string.reconnect)) }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(visible, key = { it.id }) { item ->
                InboxRow(item, filters.observed) { central.open(item) }
            }
            if (loading) item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
            if (visible.isEmpty() && !loading) item(key = "empty") {
                val message = when (state.connection) {
                    Connection.Paused -> stringResource(R.string.inbox_connect_to_update)
                    Connection.Connecting -> stringResource(R.string.inbox_waiting)
                    Connection.Connected -> if (filters != InboxFilters())
                        stringResource(R.string.inbox_no_search_results) else stringResource(R.string.inbox_no_activity)
                    else -> stringResource(R.string.inbox_waiting_for_connection)
                }
                Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
            }
            val currentPage = page
            val next = currentPage?.next
            if (remote != null && currentPage != null && next != null && !loading) item(key = "more") {
                TextButton({
                    if (loading) return@TextButton
                    loading = true
                    failed = false
                    scope.launch {
                        try {
                            val more = remote.items(filters, next)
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
                }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.inbox_more)) }
            }
        }
    }

    if (showSettings) InboxSettings(state, central, requestNotifications, { showSettings = false })
    if (showFilters) {
        InboxFilterDialog(filters, facets, state.savedInboxViews, central::saveInboxView, central::removeInboxView,
            { next -> showFilters = false; updateFilters(next) }, { showFilters = false })
    }
    if (showNativeSearch) {
        NativeSearchDialog(bridge, nativeSources, state.bindings, filters, { showNativeSearch = false })
    }
}

internal fun CentralState.availableNativeSearchSources(): List<Source> {
    if (connection != Connection.Connected || "search" !in capabilities) return emptyList()
    return Source.entries.filter { source ->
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
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.settings)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.computer_endpoint, state.pairing?.endpoint?.url.orEmpty()))
                Text(if (state.pairing?.endpoint?.tailscale == true) "Tailscale" else stringResource(R.string.local_network))
                TextButton({ dismiss(); central.editPairing(true) }) { Text(stringResource(R.string.change_connection)) }
                if (android.os.Build.VERSION.SDK_INT >= 33) TextButton(requestNotifications) {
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
    OutlinedTextField(query, update, modifier = modifier, singleLine = true, label = { Text(label) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        trailingIcon = if (query.isNotEmpty()) {
            { TextButton({ update("") }) { Text(stringResource(R.string.search_clear)) } }
        } else null)
}

package br.local.central

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun InboxFilterDialog(
    filters: InboxFilters,
    facets: InboxFacets,
    views: List<SavedInboxView>,
    save: (String, InboxFilters) -> Unit,
    remove: (String) -> Unit,
    applyFilters: (InboxFilters) -> Unit,
    dismiss: () -> Unit,
) {
    var selected by remember(filters) { mutableStateOf(filters) }
    var from by remember(filters) { mutableStateOf(filters.from?.toString().orEmpty()) }
    var through by remember(filters) { mutableStateOf(filters.to?.minusDays(1)?.toString().orEmpty()) }
    var newView by remember { mutableStateOf("") }
    val startDate = filterDate(from)
    val endDate = filterDate(through)
    val validDates = (from.isBlank() || startDate != null) && (through.isBlank() || endDate != null) &&
        (startDate == null || endDate == null || startDate <= endDate)
    val final = selected.copy(from = startDate, to = endDate?.plusDays(1))
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.inbox_filters)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (views.isNotEmpty()) {
                    Text(stringResource(R.string.inbox_saved_views), fontWeight = FontWeight.SemiBold)
                    views.forEach { view ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ applyFilters(view.filters) }, modifier = Modifier.weight(1f)) {
                                Text(view.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton({ remove(view.name) }) { Text(stringResource(R.string.inbox_remove_view)) }
                        }
                    }
                    HorizontalDivider()
                }
                FilterOptions(stringResource(R.string.inbox_sort), listOf(
                    false to stringResource(R.string.inbox_sort_recent),
                    true to stringResource(R.string.inbox_sort_observed)), selected.observed) {
                    selected = selected.copy(observed = it)
                }
                FacetFilter(stringResource(R.string.inbox_context), facets.folders + facets.sections, selected.context) {
                    selected = selected.copy(context = it)
                }
                FacetFilter(stringResource(R.string.inbox_sender), facets.senders, selected.sender) {
                    selected = selected.copy(sender = it)
                }
                val any = stringResource(R.string.all_sources)
                FilterOptions(stringResource(R.string.inbox_read_state), listOf(
                    null to any, "read" to stringResource(R.string.inbox_read),
                    "unread" to stringResource(R.string.inbox_unread),
                    "unknown" to stringResource(R.string.inbox_state_unknown)), selected.readState) {
                    selected = selected.copy(readState = it)
                }
                val booleanOptions = listOf(null to any, true to stringResource(R.string.inbox_filter_yes),
                    false to stringResource(R.string.inbox_filter_no))
                FilterOptions(stringResource(R.string.inbox_attachment), booleanOptions, selected.hasAttachment) {
                    selected = selected.copy(hasAttachment = it)
                }
                FilterOptions(stringResource(R.string.inbox_flagged), booleanOptions, selected.flagged) {
                    selected = selected.copy(flagged = it)
                }
                FilterOptions(stringResource(R.string.inbox_muted), booleanOptions, selected.muted) {
                    selected = selected.copy(muted = it)
                }
                FacetFilter(stringResource(R.string.inbox_importance), facets.importances, selected.importance) {
                    selected = selected.copy(importance = it)
                }
                FacetFilter(stringResource(R.string.inbox_category), facets.categories, selected.category) {
                    selected = selected.copy(category = it)
                }
                OutlinedTextField(from, { from = it.take(10) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.inbox_date_from)) }, isError = !validDates)
                OutlinedTextField(through, { through = it.take(10) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.inbox_date_through)) }, isError = !validDates)
                if (!validDates) Text(stringResource(R.string.inbox_date_invalid), color = MaterialTheme.colorScheme.error)
                HorizontalDivider(Modifier.padding(top = 8.dp))
                OutlinedTextField(newView, { newView = it.take(50) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.inbox_view_name)) })
                TextButton({ save(newView, final); newView = "" }, enabled = newView.isNotBlank() && validDates) {
                    Text(stringResource(R.string.inbox_save_view))
                }
            }
        },
        confirmButton = { TextButton({ applyFilters(final) }, enabled = validDates) {
            Text(stringResource(R.string.inbox_apply_filters))
        } },
        dismissButton = { TextButton({ applyFilters(InboxFilters(query = filters.query, source = filters.source)) }) {
            Text(stringResource(R.string.inbox_reset_filters))
        } })
}

private fun filterDate(raw: String): LocalDate? =
    runCatching { LocalDate.parse(raw) }.getOrNull()?.takeIf { it.year in 1..9998 }

@Composable
private fun FacetFilter(label: String, values: List<String>, selected: String?, change: (String?) -> Unit) {
    if (values.isEmpty() && selected == null) return
    FilterOptions(label, listOf(null to stringResource(R.string.all_sources)) +
        (values + listOfNotNull(selected)).distinct().sorted().map { it to it }, selected, change)
}

@Composable
private fun <T> FilterOptions(label: String, options: List<Pair<T, String>>, selected: T, change: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selected }?.second ?: options.first().second
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            TextButton({ open = true }) {
                Text(selectedLabel, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Glyph(R.drawable.ic_expand, Modifier.size(18.dp))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 260.dp)) {
                options.forEach { (value, title) ->
                    DropdownMenuItem(text = { Text(title) }, onClick = { change(value); open = false })
                }
            }
        }
    }
}

@Composable
internal fun NativeSearchDialog(
    bridge: Bridge?,
    sources: List<Source>,
    bindings: Map<Source, String>,
    filters: InboxFilters,
    dismiss: () -> Unit,
) {
    var source by remember { mutableStateOf(filters.source?.takeIf { it in sources } ?: sources.firstOrNull()) }
    var query by remember { mutableStateOf(filters.query) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<NativeSearchResult?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val canSearch = bridge != null && source in sources
    LaunchedEffect(sources) {
        if (source == null) source = filters.source?.takeIf { it in sources } ?: sources.firstOrNull()
    }

    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.inbox_source_search)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.inbox_source_search_help))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Source.entries.filter { it in sources || it == source }.forEach { option ->
                        FilterChip(source == option, { source = option; result = null; failed = false },
                            { Text(option.title) }, enabled = !loading && option in sources)
                    }
                }
                OutlinedTextField(query, { query = it.take(240); result = null; failed = false },
                    Modifier.fillMaxWidth(), singleLine = true, enabled = !loading,
                    label = { Text(stringResource(R.string.inbox_in_source_label)) })
                if (loading) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                if (failed || (!loading && !canSearch && result == null)) {
                    Text(stringResource(R.string.inbox_native_failed), color = MaterialTheme.colorScheme.error)
                }
                result?.let { found ->
                    val label = if (found.partial) R.string.inbox_native_partial else R.string.inbox_native_preview
                    Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
                    if (found.items.isEmpty()) Text(stringResource(R.string.inbox_no_search_results))
                    LazyColumn(Modifier.heightIn(max = 220.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(found.items, key = { it.id }) { item ->
                            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(item.title, fontWeight = FontWeight.SemiBold)
                                    item.metadata.sender?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                                    if (item.preview.isNotBlank()) Text(item.preview, maxLines = 4,
                                        style = MaterialTheme.typography.bodyMedium, overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                val client = bridge ?: return@TextButton
                val submittedSource = source?.takeIf { it in sources } ?: return@TextButton
                focus.clearFocus()
                val submittedQuery = query.trim()
                loading = true
                result = null
                failed = false
                scope.launch {
                    try {
                        result = client.search(submittedSource, submittedQuery, bindings[submittedSource])
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        loading = false
                    }
                }
            }, enabled = canSearch && query.isNotBlank() && !loading) { Text(stringResource(R.string.search_open)) }
        },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.close)) } })
}

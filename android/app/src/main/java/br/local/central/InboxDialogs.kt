package br.local.central

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Period and people first. The rest stays one tap away, and opens by itself when it is in use. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun InboxFilterSheet(
    filters: InboxFilters,
    facets: InboxFacets,
    views: List<SavedInboxView>,
    save: (String, InboxFilters) -> Unit,
    remove: (String) -> Unit,
    applyFilters: (InboxFilters) -> Unit,
    dismiss: () -> Unit,
) {
    val today = remember { LocalDate.now() }
    var selected by remember(filters) { mutableStateOf(filters) }
    var from by remember(filters) { mutableStateOf(filters.from?.toString().orEmpty()) }
    var through by remember(filters) { mutableStateOf(filters.to?.minusDays(1)?.toString().orEmpty()) }
    var typed by remember(filters) { mutableStateOf(filters.period(today) == null) }
    var more by remember(filters) { mutableStateOf(filters.detailed) }
    var naming by remember { mutableStateOf(false) }
    var newView by remember { mutableStateOf("") }
    val startDate = filterDate(from)
    val endDate = filterDate(through)
    val validDates = !typed || ((from.isBlank() || startDate != null) && (through.isBlank() || endDate != null) &&
        (startDate == null || endDate == null || startDate <= endDate))
    val final = if (typed) selected.copy(from = startDate, to = endDate?.plusDays(1)) else selected
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun finish(next: InboxFilters) {
        scope.launch { sheet.hide() }.invokeOnCompletion { applyFilters(next) }
    }
    ModalBottomSheet(dismiss, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.verticalScroll(rememberScrollState()).animateContentSize(tween(200, easing = CentralEase))
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.inbox_filters), Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (final.advanced) TextButton({ finish(InboxFilters(query = filters.query, source = filters.source)) }) {
                    Text(stringResource(R.string.inbox_reset_filters))
                }
            }
            views.forEach { view ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pick(view.name, view.filters == final) { finish(view.filters) }
                    Spacer(Modifier.weight(1f))
                    TextButton({ remove(view.name) }) { Text(stringResource(R.string.inbox_remove_view)) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val current = if (typed) null else selected.period(today)
                Period.entries.forEach { period ->
                    Pick(stringResource(period.label), current == period) {
                        typed = false
                        selected = selected.within(period, today)
                    }
                }
                Pick(stringResource(R.string.inbox_period_dates), typed) {
                    from = final.from?.toString().orEmpty()
                    through = final.to?.minusDays(1)?.toString().orEmpty()
                    typed = true
                }
            }
            if (typed) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(from, { from = it.take(10) }, Modifier.weight(1f), singleLine = true, isError = !validDates,
                        label = { Text(stringResource(R.string.inbox_date_from)) }, placeholder = { Text(today.toString()) })
                    OutlinedTextField(through, { through = it.take(10) }, Modifier.weight(1f), singleLine = true, isError = !validDates,
                        label = { Text(stringResource(R.string.inbox_date_through)) }, placeholder = { Text(today.toString()) })
                }
                if (!validDates) Text(stringResource(R.string.inbox_date_invalid), color = MaterialTheme.colorScheme.error)
            }
            FacetFilter(stringResource(R.string.inbox_sender), facets.senders, selected.sender) {
                selected = selected.copy(sender = it)
            }
            FacetFilter(stringResource(R.string.inbox_context), facets.folders + facets.sections, selected.context) {
                selected = selected.copy(context = it)
            }
            if (more) {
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
            }
            if (naming) OutlinedTextField(newView, { newView = it.take(50) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.inbox_view_name)) })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!more) TextButton({ more = true }) { Text(stringResource(R.string.work_more)) }
                TextButton({
                    if (!naming) naming = true else {
                        save(newView, final)
                        newView = ""
                        naming = false
                    }
                }, enabled = final.advanced && validDates && (!naming || newView.isNotBlank())) {
                    Text(stringResource(R.string.inbox_save_view))
                }
                Spacer(Modifier.weight(1f))
                Button({ finish(final) }, enabled = validDates) { Text(stringResource(R.string.inbox_apply_filters)) }
            }
        }
    }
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

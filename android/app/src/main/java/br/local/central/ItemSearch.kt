package br.local.central

import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

private val diacritics = Regex("\\p{M}+")
private val whitespace = Regex("\\s+")

private fun searchable(value: String): String =
    Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(diacritics, "")

private fun searchTerms(query: String): List<String> =
    searchable(query).trim().split(whitespace).filter(String::isNotEmpty)

private fun List<String>.matchFields(vararg fields: String): Boolean {
    if (isEmpty()) return true
    val searchableFields = fields.map(::searchable)
    return all { term -> searchableFields.any { it.contains(term) } }
}

internal fun visibleInbox(items: List<InboxItem>, source: Source?, query: String): List<InboxItem> =
    visibleInbox(items, InboxFilters(source = source, query = query))

private val recency = compareByDescending<InboxItem> { it.timestamp.coerceAtLeast(0L) }
    .thenByDescending { it.metadata.civilTime != null }
    .thenBy { if (it.timestamp <= 0L && it.metadata.civilTime != null) it.context.orEmpty() else "" }
    .thenByDescending { it.metadata.civilTime }
    .thenByDescending { it.observedAt }

internal fun visibleInbox(items: List<InboxItem>, filters: InboxFilters, zone: ZoneId = ZoneId.systemDefault()): List<InboxItem> {
    val terms = searchTerms(filters.query)
    return items.asSequence().filter { item ->
        val metadata = item.metadata
        if (filters.source != null && item.source != filters.source) return@filter false
        if (filters.context != null && filters.context !in listOf(item.context, metadata.folder, metadata.section)) return@filter false
        if (filters.sender != null && metadata.sender != filters.sender) return@filter false
        if (filters.readState != null && (metadata.readState ?: "unknown") != filters.readState) return@filter false
        if (filters.flagged != null && metadata.flagged != filters.flagged) return@filter false
        if (filters.muted != null && metadata.muted != filters.muted) return@filter false
        if (filters.hasAttachment != null && metadata.hasAttachment != filters.hasAttachment) return@filter false
        if (filters.category != null && filters.category !in metadata.categories) return@filter false
        if (filters.importance != null && metadata.importance != filters.importance) return@filter false
        if (filters.from != null || filters.to != null) {
            val date = if (item.timestamp > 0L) Instant.ofEpochMilli(item.timestamp).atZone(zone).toLocalDate()
                else metadata.civilTime?.toLocalDate() ?: return@filter false
            if (filters.from != null && date < filters.from || filters.to != null && date >= filters.to) return@filter false
        }
        terms.matchFields(item.title, item.preview, metadata.sender.orEmpty(), metadata.folder.orEmpty(),
            metadata.section.orEmpty(), metadata.categories.joinToString(" "))
    }.sortedWith(if (filters.observed) compareByDescending<InboxItem> { it.observedAt }.then(recency) else recency).toList()
}

internal fun visibleTeamsMessages(messages: List<Message>, query: String): List<Message> {
    val terms = searchTerms(query)
    // Pages arrive oldest first. Reverse first to keep their order for equal or unavailable dates.
    return messages.asReversed().filter { terms.matchFields(it.author, it.text) }
        .sortedByDescending { it.timestamp.coerceAtLeast(0L) }
}

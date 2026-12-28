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

/** When it happened, or null. Outlook may only tell a wall clock time, without a zone. */
private fun InboxItem.moment(zone: ZoneId): Long? = timestamp.takeIf { it > 0L }
    ?: metadata.civilTime?.atZone(zone)?.toInstant()?.toEpochMilli()

/** Newest first across sources and folders. Items without a known time come last. */
internal fun List<InboxItem>.newestFirst(zone: ZoneId = ZoneId.systemDefault()): List<InboxItem> =
    map { it to it.moment(zone) }.sortedWith(compareByDescending<Pair<InboxItem, Long?>, Long?>(nullsFirst()) { it.second }
        .thenByDescending { it.first.observedAt }).map { it.first }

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
    }.toList().newestFirst(zone)
}

// Sort once for a history snapshot. Equal timestamps retain the native order.
internal fun orderedMessages(messages: List<Message>): List<Message> {
    var previous = 0L
    var unsorted = false
    for (message in messages) {
        // A missing timestamp does not mean the message predates the conversation.
        if (message.timestamp <= 0L) return messages
        if (message.timestamp < previous) unsorted = true
        previous = message.timestamp
    }
    return if (unsorted) messages.sortedBy { it.timestamp } else messages
}

// Construct only while searching. Indexes refer to the displayed order (newest first).
internal class MessageSearch(messages: List<Message>) {
    private val fields = messages.map { searchable(it.author) to searchable(it.text) }

    fun matches(query: String): List<Int> {
        val terms = searchTerms(query)
        if (terms.isEmpty()) return emptyList()
        return fields.indices.filter { index ->
            val (author, text) = fields[index]
            terms.all { it in author || it in text }
        }
    }
}

internal fun Message.day(zone: ZoneId) =
    timestamp.takeIf { it > 0L }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }

internal fun Message.follows(previous: Message?, zone: ZoneId): Boolean =
    previous != null && previous.timestamp > 0L && timestamp - previous.timestamp in 0L..300_000L &&
        own == previous.own && author == previous.author && (own || author.isNotBlank()) &&
        day(zone) == previous.day(zone)

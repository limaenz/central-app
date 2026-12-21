package br.local.central

import java.util.concurrent.TimeUnit

internal const val ChatWindow = 160

internal fun HistoryPage.window(): HistoryPage {
    if (messages.size <= ChatWindow) return this
    val tail = messages.takeLast(ChatWindow)
    return HistoryPage(tail, tail.first().id)
}

internal fun List<InboxItem>.withSavedChats(saved: List<InboxItem>, binding: String?): List<InboxItem> {
    if (binding == null || saved.isEmpty()) return this
    val known = mapTo(HashSet()) { it.id }
    return this + saved.filter { it.source == Source.Teams && it.binding == binding && known.add(it.id) }
}

/** Hot pages only. Older conversations load from the encrypted store on demand. */
internal class ChatHistory(private val now: () -> Long = System::nanoTime) {
    private data class Snapshot(val page: HistoryPage, val preview: String, val timestamp: Long, val fetched: Long, var dirty: Boolean = false)

    private val recent = object : LinkedHashMap<Pair<String, String>, Snapshot>(6, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Snapshot>) =
            size > 6
    }

    fun open(item: InboxItem): Detail {
        val key = item.key() ?: return Detail(item)
        val entry = recent[key] ?: return Detail(item)
        val changed = item.preview != entry.preview || item.timestamp != entry.timestamp
        val expired = now() - entry.fetched >= TimeUnit.SECONDS.toNanos(30)
        return Detail(item, entry.page.messages, entry.page.before, loading = changed || expired, cached = true)
    }

    fun remember(detail: Detail, fromDisk: Boolean = false): HistoryPage? {
        val key = detail.item.key() ?: return null
        if (detail.error != null || detail.messages.isEmpty()) return null
        val page = HistoryPage(detail.messages, detail.before).window()
        val changed = recent[key]?.let { it.page != page || it.dirty } ?: true
        val fetched = now() - if (fromDisk) TimeUnit.MINUTES.toNanos(1) else 0L
        recent[key] = Snapshot(page, detail.item.preview, detail.item.timestamp, fetched)
        return page.takeIf { changed && !fromDisk }
    }

    fun retrySave(item: InboxItem) {
        item.key()?.let { recent[it]?.dirty = true }
    }

    fun clear() = recent.clear()

    private fun InboxItem.key() = binding?.takeIf { source == Source.Teams && it.isNotBlank() }?.let { it to id }
}

internal fun Detail.withPage(page: HistoryPage, older: Boolean): Detail {
    // Keep only the contiguous prefix preceding the new page. The latest
    // version wins for edits, and a gap must not look like continuous history.
    if (page.messages.isEmpty()) return copy(loading = false, before = if (older) null else before)
    val firstId = page.messages.firstOrNull()?.id
    val overlap = messages.indexOfFirst { it.id == firstId }
    val keepPrefix = !older && overlap > 0
    val combined = when {
        older -> (page.messages + messages).distinctBy(Message::id)
        keepPrefix -> messages.take(overlap) + page.messages
        else -> page.messages
    }
    return copy(messages = combined, before = if (keepPrefix) before else page.before,
        loading = false, cached = false, error = null)
}

internal fun Detail.needsSync(previous: CentralState, page: InboxPage): Boolean {
    if (loading || item.source != Source.Teams || page.sources[Source.Teams] != "ready") return false
    if (previous.connection != Connection.Connected || previous.sources[Source.Teams] != "ready") return true
    val updated = page.items.find { it.id == item.id && it.binding == item.binding }
    return (page.teams > 0 && page.itemId == item.id && page.itemBinding == item.binding) ||
        (updated != null && (updated.preview != item.preview || updated.timestamp != item.timestamp || updated.observedAt != item.observedAt))
}

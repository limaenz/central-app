package br.local.central

import org.junit.Assert.*
import org.junit.Test

class ChatHistoryTest {
    private val item = InboxItem("teams:1", Source.Teams, "Ana", "Oi", 1L, binding = "a")
    private fun message(id: Int) = Message("$id", "Ana", "Texto $id", id.toLong(), false)
    private val loaded = Detail(item, listOf(message(1), message(2)), before = "1", loading = false)

    @Test fun rapidReopenIsLocalAndChangedOrExpiredChatsKeepTheOldPageWhileUpdating() {
        var now = 0L
        val cache = ChatHistory { now }
        cache.remember(loaded)
        val reopened = cache.open(item)
        assertTrue(reopened.cached)
        assertFalse(reopened.loading)
        assertEquals(loaded.messages, reopened.messages)
        assertTrue(cache.open(item.copy(preview = "Outra")).loading)
        assertTrue(cache.open(item.copy(timestamp = 2L)).loading)
        now += 30_000_000_000L
        assertTrue(cache.open(item).loading)
        assertEquals("1", cache.open(item).before)
        assertEquals(loaded.messages, cache.open(item).messages)
    }

    @Test fun bindingsSourcesAndChatsAreIsolatedAndFailuresDoNotPoisonHistory() {
        val cache = ChatHistory()
        cache.remember(loaded)
        cache.remember(loaded.copy(messages = listOf(message(3)), error = R.string.chat_sync_paused))
        assertEquals(loaded.messages, cache.open(item).messages)
        assertTrue(cache.open(item.copy(binding = "b")).messages.isEmpty())
        assertTrue(cache.open(item.copy(id = "teams:2")).messages.isEmpty())
        for (other in listOf(item.copy(source = Source.Outlook), item.copy(binding = null))) {
            cache.remember(loaded.copy(item = other))
            assertTrue(cache.open(other).messages.isEmpty())
        }
        cache.clear()
        assertEquals(Detail(item), cache.open(item))
    }

    @Test fun cacheIsBoundedAndRetainsAPageCursorAtTheTruncationPoint() {
        val cache = ChatHistory()
        cache.remember(loaded.copy(messages = (1..185).map(::message)))
        assertEquals((26..185).map(::message), cache.open(item).messages)
        assertEquals("26", cache.open(item).before)
        repeat(6) { cache.remember(loaded.copy(item = item.copy(id = "other-$it"))) }
        assertTrue(cache.open(item).messages.isEmpty())
    }

    @Test fun refreshKeepsOlderHistoryAndUsesEditsButDoesNotSpliceDisjointPages() {
        val edit = message(2).copy(text = "Editada")
        val next = loaded.withPage(HistoryPage(listOf(edit, message(3)), "2"), false)
        assertEquals(listOf(message(1), edit, message(3)), next.messages)
        assertEquals("1", next.before)
        val older = next.withPage(HistoryPage(listOf(message(0)), null), true)
        assertNull(older.before)
        assertEquals(message(0), older.messages.first())
        val gap = older.withPage(HistoryPage(listOf(message(9)), "9"), false)
        assertEquals(listOf(message(9)), gap.messages)
        assertEquals("9", gap.before)
    }

    @Test fun recoveryRefreshesOnceAndDoesNotOpenAChatForUnrelatedActivity() {
        val ready = mapOf(Source.Teams to "ready")
        val state = CentralState(connection = Connection.Connected, sources = ready)
        val page = InboxPage(1, listOf(item), 1, 0, ready, itemId = "other", itemBinding = "a")
        val paused = loaded.copy(error = R.string.chat_sync_paused)
        assertFalse(paused.needsSync(state, page))
        assertFalse(paused.needsSync(state, page.copy(sources = mapOf(Source.Teams to "frozen"))))
        assertTrue(paused.needsSync(state.copy(connection = Connection.Unreachable), page))
        assertTrue(paused.needsSync(state.copy(sources = mapOf(Source.Teams to "frozen")), page))
        assertTrue(paused.needsSync(state, page.copy(itemId = item.id)))
        assertTrue(paused.needsSync(state, page.copy(items = listOf(item.copy(preview = "Novo")))))
        assertFalse(paused.copy(loading = true).needsSync(state, page.copy(itemId = item.id)))
    }
}

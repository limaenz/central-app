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

    @Test fun openMailFollowsRepliesWithoutReopeningOnReadReceiptsOrOtherBindings() {
        val mail = item.copy(source = Source.Outlook, id = "outlook:1")
        val detail = loaded.copy(item = mail)
        val ready = mapOf(Source.Outlook to "ready")
        val previous = CentralState(connection = Connection.Connected, sources = ready)
        val page = InboxPage(1, listOf(mail), 0, 1, ready, itemId = "other", itemBinding = "a")
        assertFalse(detail.needsSync(previous, page.copy(items = listOf(mail.copy(metadata = ItemMetadata(readState = "read"))))))
        assertFalse(detail.needsSync(previous, page.copy(items = listOf(mail.copy(binding = "b", preview = "Outra")))))
        assertTrue(detail.needsSync(previous, page.copy(items = listOf(mail.copy(preview = "Resposta")))))
        assertTrue(detail.needsSync(previous, page.copy(itemId = mail.id)))
    }

    @Test fun listAheadOfChatForcesRevalidationAndStaleWindowsCannotRollBackHistory() {
        val detail = loaded.copy(item = item.copy(timestamp = 576 * 60000L),
            messages = listOf(message(1), message(2).copy(timestamp = 568 * 60000L)))
        val cache = ChatHistory()
        cache.remember(detail)
        assertTrue(cache.open(detail.item).loading)
        assertTrue(detail.hasNewerActivity())
        val older = detail.withPage(HistoryPage(listOf(message(1)), null), false)
        assertEquals(detail.messages, older.messages)
        assertTrue(older.cached)
        val photo = Message("photo", "", "", detail.item.timestamp, false, listOf(""))
        val next = older.withPage(HistoryPage(detail.messages + photo, "1", monitored = true), false)
        assertFalse(next.hasNewerActivity())
        assertTrue(next.monitored)
        assertEquals(photo, next.messages.last())
    }

    @Test fun previewsKeepTheNewestPixelsAndNeverDropTextOrImageSlots() {
        val messages = (1..20).map { message(it).copy(images = listOf("a".repeat(60000))) }
        val bounded = HistoryPage(messages, null).window().messages
        assertEquals(20, bounded.size)
        assertEquals(listOf(""), bounded.first().images)
        assertEquals(messages.last(), bounded.last())
        assertEquals(480000, bounded.sumOf { it.images.single().length })
    }
}

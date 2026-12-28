package br.local.central

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ItemSearchTest {
    @Test
    fun `inbox orders by latest date and keeps undated entries in the original order`() {
        val items = listOf(
            InboxItem("unknown-first", Source.Teams, "Equipe", "", 0L),
            InboxItem("oldest", Source.Teams, "Projeto", "", 100L),
            InboxItem("latest", Source.Outlook, "Reunião", "", 500L),
            InboxItem("unknown-second", Source.Outlook, "Viagem", "", -1L),
            InboxItem("middle", Source.Teams, "Produto", "", 250L),
        )
        assertEquals(listOf("latest", "middle", "oldest", "unknown-first", "unknown-second"),
            visibleInbox(items, null, "").map(InboxItem::id))
    }

    @Test
    fun `chats and emails share one timeline whatever the source or folder`() {
        val zone = ZoneId.of("America/Sao_Paulo")
        fun chat(id: String, time: String) = InboxItem(id, Source.Teams, id, "",
            LocalDateTime.parse(time).atZone(zone).toInstant().toEpochMilli(), binding = "b")
        fun mail(id: String, time: String?, folder: String) = InboxItem(id, Source.Outlook, id, "", 0L, folder, 9_000_000_000_000L,
            ItemMetadata(folder = folder, civilTime = time?.let(LocalDateTime::parse)))
        val items = listOf(chat("chat-old", "2026-12-21T10:00"), mail("undated", null, "Inbox"),
            mail("mail-noon", "2026-12-22T12:00", "Archive"), chat("chat-new", "2026-12-22T15:25"),
            mail("mail-new", "2026-12-22T15:01", "Inbox"), chat("chat-noon", "2026-12-22T12:10"))
        val expected = listOf("chat-new", "mail-new", "chat-noon", "mail-noon", "chat-old", "undated")
        assertEquals(expected, visibleInbox(items, InboxFilters(), zone).map(InboxItem::id))
    }

    @Test
    fun `saved chats enter the timeline instead of the end`() {
        fun chat(id: String, time: Long) = InboxItem(id, Source.Teams, id, "", time, binding = "b")
        assertEquals(listOf("a", "saved", "c"), listOf(chat("a", 30), chat("c", 10)).withSavedChats(listOf(chat("saved", 20)), "b")
            .map(InboxItem::id))
    }

    @Test
    fun `inbox search combines source and terms from title and preview`() {
        val items = listOf(
            InboxItem("teams", Source.Teams, "Equipe de São Paulo", "Próxima reunião", 100L),
            InboxItem("outlook", Source.Outlook, "São Paulo", "O horário da reunião", 200L),
            InboxItem("unmatched", Source.Teams, "Equipe de São Paulo", "Próximo treinamento", 300L),
        )
        assertEquals(listOf("teams"), visibleInbox(items, Source.Teams, " sao  REUNIAO ").map(InboxItem::id))
        assertEquals(listOf("outlook", "teams"), visibleInbox(items, null, "são reunião").map(InboxItem::id))
        assertEquals(emptyList<InboxItem>(), visibleInbox(items, null, "viagem"))
    }

    @Test
    fun `civil dates and optional metadata remain independent of observation and device timezone`() {
        val mail = InboxItem("mail", Source.Outlook, "Reunião", "", 0L, observedAt = 5000L,
            metadata = ItemMetadata(sender = "João", folder = "Caixa", civilTime = LocalDateTime.parse("2026-10-25T00:10"),
                readState = "unread", hasAttachment = true))
        val incomplete = mail.copy(id = "incomplete", metadata = mail.metadata.copy(hasAttachment = null))
        val unknownDate = mail.copy(id = "unknown", metadata = mail.metadata.copy(civilTime = null))
        val filters = InboxFilters(query = "joao reuniao", context = "Caixa", readState = "unread",
            hasAttachment = true, from = LocalDate.parse("2026-10-25"), to = LocalDate.parse("2026-10-26"))
        assertEquals(listOf(mail), visibleInbox(listOf(incomplete, unknownDate, mail), filters, ZoneId.of("Asia/Tokyo")))
        assertEquals(listOf(mail), visibleInbox(listOf(incomplete, unknownDate, mail), filters, ZoneId.of("America/New_York")))
    }

    @Test
    fun `chronological histories reuse their list and sorting preserves ties`() {
        val first = Message("1", "Ana", "A", 100L, false)
        val second = first.copy(id = "2", timestamp = 200L)
        val third = second.copy(id = "3")
        val ordered = listOf(first, second, third)
        assertSame(ordered, orderedMessages(ordered))
        assertEquals(ordered, orderedMessages(listOf(second, third, first)))
    }

    @Test
    fun `an unknown time after an inversion still preserves the native order`() {
        val rows = listOf(300L, 100L, 0L).map { Message(it.toString(), "Ana", "Oi", it, false) }
        assertSame(rows, orderedMessages(rows))
    }

    @Test
    fun `history preserves native positions when some timestamps are missing`() {
        val messages = listOf(
            Message("oldest", "Ana", "Reunião inaugural", 100L, false),
            Message("unknown-first", "Bruno", "Prévia", 0L, false),
            Message("newer-first", "Ana", "Agenda", 200L, false),
            Message("newer-second", "Bruno", "Recado", 200L, false),
            Message("unknown-second", "Bruno", "Final", 0L, false),
        )
        assertEquals(listOf("oldest", "unknown-first", "newer-first", "newer-second", "unknown-second"),
            orderedMessages(messages).map(Message::id))
    }

    @Test
    fun `history search matches author and contents without treating unloaded messages as matches`() {
        val messages = listOf(
            Message("first", "José", "Reunião confirmada", 100L, false),
            Message("second", "Júlia", "Reunião remarcada", 300L, false),
        )
        val search = MessageSearch(messages)
        assertEquals(listOf(0), search.matches("JOSE reuniao"))
        assertEquals(listOf(0, 1), search.matches("reuniao"))
        assertEquals(emptyList<Int>(), search.matches("viagem"))
    }
}

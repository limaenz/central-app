package br.local.central

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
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
    fun `history orders dates descending and preserves the newest among tied dates`() {
        val messages = listOf(
            Message("oldest", "Ana", "Reunião inaugural", 100L, false),
            Message("unknown-first", "Bruno", "Prévia", 0L, false),
            Message("newer-first", "Ana", "Agenda", 200L, false),
            Message("newer-second", "Bruno", "Recado", 200L, false),
            Message("unknown-second", "Bruno", "Final", 0L, false),
        )
        assertEquals(listOf("newer-second", "newer-first", "oldest", "unknown-second", "unknown-first"),
            visibleTeamsMessages(messages, "").map(Message::id))
    }

    @Test
    fun `history search matches author and contents without treating unloaded messages as matches`() {
        val messages = listOf(
            Message("first", "José", "Reunião confirmada", 100L, false),
            Message("second", "Júlia", "Reunião remarcada", 300L, false),
        )
        assertEquals(listOf("first"), visibleTeamsMessages(messages, "JOSE reuniao").map(Message::id))
        assertEquals(listOf("second", "first"), visibleTeamsMessages(messages, "reuniao").map(Message::id))
        assertEquals(emptyList<Message>(), visibleTeamsMessages(messages, "viagem"))
    }
}

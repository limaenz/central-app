package br.local.central

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ChatTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val start = Instant.parse("2026-11-01T02:54:00Z").toEpochMilli()
    private val message = Message("a", "Ana", "Olá", start, false)
    private val pending = CentralState(drafts = mapOf("a" to "Primeira", "b" to "Outro chat"),
        sending = true, reply = ReplyView("a", ReplyResult(Delivery.Pending, null)))
    private val sent = ReplyResult(Delivery.Sent, null)

    @Test fun groupsOnlyKnownAdjacentAuthorsWithinFiveMinutes() {
        val next = message.copy(id = "b", timestamp = start + 300_000)
        assertTrue(next.follows(message, zone))
        assertFalse(next.copy(timestamp = start + 300_001).follows(message, zone))
        assertFalse(next.copy(own = true).follows(message, zone))
        assertFalse(next.copy(author = "Bia").follows(message, zone))
        assertFalse(next.copy(author = "").follows(message.copy(author = ""), zone))
        assertFalse(next.copy(timestamp = 0L).follows(message.copy(timestamp = 0L), zone))
        assertFalse(next.follows(null, zone))
    }

    @Test fun neverGroupsAcrossLocalMidnight() {
        val last = message.copy(timestamp = start + 300_000)
        val next = message.copy(timestamp = start + 360_000)
        assertFalse(next.follows(last, zone))
        assertTrue(next.follows(last, ZoneId.of("UTC")))
    }

    @Test fun confirmationOnlyClearsTheSubmittedDraft() {
        assertEquals(mapOf("b" to "Editado"), pending.withDraft("b", "Editado").withReply("a", sent).drafts)
        val edited = pending.withDraft("a", "Segunda")
        assertEquals("Segunda", edited.withReply("a", sent).drafts["a"])
        val uncertain = edited.withReply("a", ReplyResult(Delivery.Uncertain, null))
        assertTrue(uncertain.reply!!.unresolved)
        assertEquals("Segunda", uncertain.withReply("a", sent).drafts["a"])
        assertEquals("Primeira", pending.withReply("a", ReplyResult(Delivery.Failed, null)).drafts["a"])
    }

    @Test fun draftLimitDoesNotSplitAnEmoji() {
        val prefix = "x".repeat(DraftLimit - 1)
        assertEquals(prefix, pending.withDraft("a", prefix + "🚀").drafts["a"])
    }

    @Test fun searchIndexesReversedRowsAndKeepsNativeTies() {
        val newer = message.copy(id = "b", timestamp = start + 1, text = "final")
        val tied = message.copy(id = "c", text = "Olá, pessoal")
        val rows = orderedMessages(listOf(newer, message, tied)).asReversed()
        val index = MessageSearch(rows)
        assertEquals(listOf("c", "a"), index.matches("ANA  ola").map { rows[it].id })
        assertTrue(index.matches("   ").isEmpty())
    }
}

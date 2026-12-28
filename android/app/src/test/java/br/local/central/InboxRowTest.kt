package br.local.central

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class InboxRowTest {
    private val today = LocalDate.of(2026, 3, 11)
    private val clock = ShortClock(Locale.US, "Yesterday", ZoneOffset.UTC) {
        when (it) { "time" -> "HH:mm"; "MMMd" -> "MMM d"; else -> "MMM d, yyyy" }
    }

    private fun at(time: String) = InboxItem("id", Source.Teams, "Title", "",
        LocalDateTime.parse(time).toInstant(ZoneOffset.UTC).toEpochMilli())

    @Test
    fun timeGetsShorterDetailAsItAges() {
        val expected = mapOf("2026-03-11T08:05" to "08:05", "2026-03-10T23:59" to "Yesterday", "2026-03-05T10:00" to "Thu",
            "2026-03-04T10:00" to "Mar 4", "2025-12-31T10:00" to "Dec 31, 2025", "2026-03-12T10:00" to "Mar 12")
        expected.forEach { (time, text) -> assertEquals(time, text, clock.text(at(time), today)) }
    }

    @Test
    fun wallClockTimeIsShownAsItIsAndUnknownTimeStaysBlank() {
        val mail = at("1970-01-01T00:00")
        assertEquals("", clock.text(mail, today))
        assertEquals("15:01", clock.text(mail.copy(metadata = ItemMetadata(civilTime = LocalDateTime.parse("2026-03-11T15:01"))), today))
    }

    @Test
    fun chatAndInboxShareTheSameZoneAndCalendarPatterns() {
        val local = ShortClock(Locale.US, "Yesterday", ZoneOffset.ofHours(-3)) {
            when (it) { "time" -> "HH:mm"; "MMMd" -> "MMM d"; else -> "MMM d, yyyy" }
        }
        val instant = at("2026-03-12T01:05")
        assertEquals("22:05", local.bubbleTime(instant.timestamp))
        assertEquals(local.text(instant, today), local.bubbleTime(instant.timestamp))
        assertEquals("Mar 11", local.calendarDate(today, today))
        assertEquals("Dec 31, 2025", local.calendarDate(LocalDate.of(2025, 12, 31), today))
    }

    @Test
    fun initialsSkipSymbolsAndUseFirstAndLastWord() {
        assertEquals(listOf("AS", "T", "AC", ""), listOf("Ana Maria Souza", "Team", "ana | (x) costa", "• –").map(::initials))
    }
}

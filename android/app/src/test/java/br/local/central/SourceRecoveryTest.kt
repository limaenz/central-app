package br.local.central

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SourceRecoveryTest {
    private val page = InboxPage(0, emptyList(), 0, 0,
        mapOf(Source.Teams to "frozen", Source.Outlook to "stale"),
        sourceDetails = mapOf(Source.Teams to SourceDetail("frozen", 0, "teams"),
            Source.Outlook to SourceDetail("stale", 0, "outlook")), capabilities = setOf("refresh"))

    @Test fun checksOnlyRelevantBindingsAndBacksOffEvenAfterABriefWake() {
        val policy = SourceRecovery()
        assertNull(policy.next(page.copy(capabilities = emptySet()), null, 0))
        assertNull(policy.next(page.copy(sourceDetails = emptyMap()), null, 0))
        assertEquals(Source.Teams, policy.next(page, Source.Teams, 0))
        assertEquals(Source.Outlook, policy.next(page, Source.Teams, 8000))
        assertNull(policy.next(page, null, 8000))
        assertNull(policy.next(page.copy(sources = mapOf(Source.Teams to "ready")), Source.Teams, 9000))
        assertEquals(Source.Teams, policy.next(page, Source.Teams, 10000))
        assertEquals(Source.Outlook, policy.next(page, Source.Teams, 20000))
        assertNull(policy.next(page, Source.Teams, 29000))
        assertNull(policy.next(page.copy(sources = mapOf(Source.Teams to "signed_out")), Source.Teams, 340000))
        assertEquals(Source.Teams, policy.next(page.copy(sources = mapOf(Source.Teams to "discarded")), Source.Teams, 350000))
    }

    @Test fun hiddenServicesStaySilentAndOneSourceAlwaysRemains() {
        val hidden = emptySet<AppService>().toggled(AppService.Outlook)
        val state = CentralState(hiddenServices = hidden)
        assertEquals(listOf(Source.Teams), state.services)
        assertEquals(hidden, hidden.toggled(AppService.Teams))
        assertEquals(hidden + AppService.Code, hidden.toggled(AppService.Code))
        assertEquals(emptySet<AppService>(), hidden.toggled(AppService.Outlook))
        val news = page.copy(teams = 2, outlook = 3)
        assertEquals(mapOf(Source.Teams to 2), news.newIn(state.services))
        assertTrue(news.copy(teams = 0).newIn(state.services).isEmpty())
    }

    @Test fun suppressesUnclassifiedLinkArtAndKeepsExplicitPhotos() {
        val slots = JSONArray().put("jpeg")
        assertTrue(slots.previews("https://example.org", false).isEmpty())
        assertTrue(slots.previews("Veja https://example.org", false).isEmpty())
        assertEquals(listOf("jpeg"), slots.previews("", false))
        assertEquals(listOf("jpeg"), slots.previews("Captura", false))
        assertEquals(listOf("jpeg"), slots.previews("Veja https://example.org", true))
    }
}

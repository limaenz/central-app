package br.local.central

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeTest {
    @Test fun pairedInboxHistoryAndReplyUseTheAgreedContract() = fixture({ request ->
        val body = request.body.readUtf8()
        if (request.requestUrl?.encodedPath != "/v1/pair") {
            check(request.getHeader("Authorization") == "Bearer fixture-token")
        }
        val response = when (request.path) {
            "/v1/pair" -> {
                check(request.method == "POST" && JSONObject(body).getString("code") == "12345678")
                """{"token":"fixture-token"}"""
            }
            "/v1/inbox?after=0" -> """{"cursor":0,"items":[],"updates":{},"sources":{}}"""
            "/v1/inbox?after=5" -> """
                {"cursor":7,"items":[{"id":"chat","source":"teams","title":"Pessoa","preview":"Oi","timestamp":0}],
                 "updates":{"teams":2,"outlook":0},"sources":{"teams":"ready","outlook":"signed_out"}}
            """
            "/v1/history" -> {
                val json = JSONObject(body)
                check(json.getString("id") == "chat" && json.getString("before") == "previous")
                """{"messages":[{"id":"older","author":"Pessoa","text":"Olá","timestamp":0,"own":false}],"before":null}"""
            }
            "/v1/replies" -> {
                val json = JSONObject(body)
                check(request.method == "POST" && json.getString("requestId") == "test-request" &&
                    json.getString("id") == "chat" && json.getString("text") == "Resposta")
                """{"state":"pending"}"""
            }
            "/v1/replies/test-request" -> """{"state":"uncertain","error":"A confirmar."}"""
            else -> error("Rota inesperada")
        }
        MockResponse().setBody(response).setHeader("Content-Type", "application/json")
    }) { url ->
        runBlocking {
            val endpoint = Endpoint.parse(url, false)
            val token = Bridge(endpoint).pair("12345678")
            val api = Bridge(endpoint, token)
            val inbox = api.inbox(5)
            assertEquals(7L, inbox.cursor)
            assertEquals(0L, inbox.items.single().timestamp)
            assertEquals("signed_out", inbox.sources[Source.Outlook])
            assertEquals(2, inbox.teams)
            val history = api.history("chat", "previous")
            assertNull(history.before)
            assertEquals("Olá", history.messages.single().text)
            assertFalse(history.messages.single().own)
            assertEquals(Delivery.Pending, api.reply("chat", "Resposta", "test-request").delivery)
            assertEquals(ReplyResult(Delivery.Uncertain, "A confirmar."), api.status("test-request"))
        }
    }

    @Test fun passiveChecksCarryTheTailAndPreservePhotoSlots() = fixture({ request ->
        val body = JSONObject(request.body.readUtf8())
        check(request.path == "/v1/history" && body.getString("probe") == "last" &&
            body.getString("binding") == "bound" && !body.has("before"))
        MockResponse().setBody("""{"messages":[{"id":"new","text":"","images":["/9j/test",""]}],"monitored":true}""")
    }) { url ->
        runBlocking {
            val page = Bridge(Endpoint.parse(url, false), "token").history("chat", null, "bound", probe = "last")
            assertTrue(page.monitored)
            assertEquals(listOf("/9j/test", ""), page.messages.single().images)
        }
    }

    @Test fun imageDetailsAreScopedToOneChatMessageAndDeviceSize() = fixture({ request ->
        val body = JSONObject(request.body.readUtf8())
        check(request.path == "/v1/image" && request.method == "POST")
        check(body.getString("binding") == "b" && body.getString("id") == "chat")
        check(body.getString("messageId") == "photo" && body.getInt("index") == 1 && body.getInt("edge") == 1536)
        MockResponse().setBody("""{"image":"/9j//9k="}""")
    }) { url ->
        runBlocking {
            val api = Bridge(Endpoint.parse(url, false), "token")
            assertEquals("/9j//9k=", api.image("chat", "b", "photo", 1, 1536))
        }
    }

    @Test fun pairingRejectsATokenThatCannotOpenTheInbox() = fixture({ request ->
        when (request.path) {
            "/v1/pair" -> MockResponse().setBody("""{"token":"unverified-token"}""")
            "/v1/inbox?after=0" -> {
                check(request.getHeader("Authorization") == "Bearer unverified-token")
                MockResponse().setResponseCode(401)
            }
            else -> error("Rota inesperada")
        }
    }) { url ->
        val error = assertThrows(BridgeError::class.java) {
            runBlocking { Bridge(Endpoint.parse(url, false)).pair("12345678") }
        }
        assertEquals(401, error.status)
    }

    @Test fun metadataFiltersAndNativeSearchKeepTheirWireScopes() {
        val row = """{"id":"outlook:mail","source":"outlook","title":"Assunto","observedAt":2000,
            "timestamp":0,"binding":"fixture-binding","metadata":{"sender":"João","folder":"Caixa",
            "civilTime":"2026-03-08T01:15","readState":"unread","flagged":false}}"""
        fixture({ request ->
            val response = when (request.path) {
                "/v1/inbox?after=1" -> """{"cursor":2,"items":[$row],"updates":{"outlook":1},"sources":{},
                    "sourceDetails":{"outlook":{"state":"frozen","lastSnapshot":1500,"binding":"fixture-binding","search":true}},
                    "capabilities":["items","search"],"itemId":"outlook:mail","itemBinding":"fixture-binding"}"""
                "/v1/items" -> {
                    val json = JSONObject(request.body.readUtf8())
                    check(json.getString("source") == "outlook" && json.getString("cursor") == "page-1")
                    check(json.getString("from") == "2026-03-08" && json.getString("readState") == "unread")
                    """{"items":[$row],"next":null,"total":1,"facets":{"folders":["Caixa"]}}"""
                }
                "/v1/search" -> {
                    val json = JSONObject(request.body.readUtf8())
                    check(json.length() == 3 && json.getString("source") == "outlook" &&
                        json.getString("query") == "João" && json.getString("binding") == "fixture-binding")
                    """{"items":[$row],"partial":true}"""
                }
                "/v1/history" -> {
                    check(JSONObject(request.body.readUtf8()).getString("binding") == "fixture-binding")
                    """{"messages":[],"before":null}"""
                }
                else -> error("Rota inesperada")
            }
            MockResponse().setBody(response)
        }) { url ->
            runBlocking {
                val bridge = Bridge(Endpoint.parse(url, false), "fixture-token")
                val inbox = bridge.inbox(1)
                val item = inbox.items.single()
                assertEquals("outlook:mail", inbox.itemId)
                assertEquals("fixture-binding", inbox.itemBinding)
                assertEquals(1500L, inbox.sourceDetails[Source.Outlook]?.lastSnapshot)
                assertEquals(setOf("items", "search"), inbox.capabilities)
                assertEquals(0L, item.timestamp)
                assertEquals(LocalDateTime.parse("2026-03-08T01:15"), item.metadata.civilTime)
                assertEquals(false, item.metadata.flagged)
                assertNull(item.metadata.hasAttachment)
                val filters = InboxFilters(source = Source.Outlook, readState = "unread",
                    from = LocalDate.parse("2026-03-08"), to = LocalDate.parse("2026-03-09"))
                val bounds = filters.asRequest(null, ZoneId.of("America/New_York"))
                assertEquals(23 * 3_600_000L, bounds.getLong("toInstant") - bounds.getLong("fromInstant"))
                val page = bridge.items(filters, "page-1")
                assertEquals(listOf("Caixa"), page.facets.folders)
                assertNull(page.next)
                assertEquals(listOf(item), page.items)
                assertTrue(bridge.search(Source.Outlook, "João", "fixture-binding").partial)
                bridge.history(item.id, null, item.binding)
            }
        }
    }

    @Test fun frozenNativeSearchRequiresExplicitSupportAndTheSameBindingForBothSources() {
        val state = CentralState(connection = Connection.Connected, capabilities = setOf("search"))
        for (source in Source.entries) {
            val binding = "fixture-${source.wire}"
            val frozen = SourceDetail("frozen", 1000L, binding, search = true)
            val bound = state.copy(sourceDetails = mapOf(source to frozen), bindings = mapOf(source to binding))
            assertEquals(listOf(source), bound.availableNativeSearchSources())
            assertEquals(emptyList<Source>(), bound.copy(bindings = emptyMap()).availableNativeSearchSources())
            assertEquals(emptyList<Source>(), bound.copy(bindings = mapOf(source to "other")).availableNativeSearchSources())
            for (status in listOf("discarded", "signed_out", "stale", "unavailable")) {
                assertEquals(emptyList<Source>(), bound.copy(sourceDetails =
                    mapOf(source to frozen.copy(state = status))).availableNativeSearchSources())
            }
            for (capability in listOf(false, null)) {
                assertEquals(emptyList<Source>(), bound.copy(sourceDetails =
                    mapOf(source to frozen.copy(search = capability))).availableNativeSearchSources())
            }
            assertEquals(listOf(source), state.copy(sources = mapOf(source to "ready")).availableNativeSearchSources())
        }
    }

    @Test fun refreshSendsOnlyTheBindingsInScopeAndParsesIndependentResults() = fixture({ request ->
        check(request.path == "/v1/refresh" && request.method == "POST")
        check(request.getHeader("Authorization") == "Bearer fixture-token")
        val body = JSONObject(request.body.readUtf8())
        val bindings = body.getJSONObject("bindings")
        val result = if (body.has("source")) {
            check(body.getString("source") == "outlook" && bindings.length() == 1)
            check(bindings.getString("outlook") == "mail-binding")
            """{"sources":{"outlook":{"ok":true}}}"""
        } else {
            check(bindings.getString("teams") == "chat-binding" && bindings.getString("outlook") == "mail-binding")
            """{"sources":{"teams":{"ok":false},"outlook":{"ok":true}}}"""
        }
        MockResponse().setBody(result)
    }) { url ->
        runBlocking {
            val bridge = Bridge(Endpoint.parse(url, false), "fixture-token")
            val bindings = mapOf(Source.Outlook to "mail-binding", Source.Teams to "chat-binding")
            assertEquals(mapOf(Source.Outlook to true), bridge.refresh(Source.Outlook, bindings))
            assertEquals(mapOf(Source.Outlook to true, Source.Teams to false), bridge.refresh(null, bindings))
        }
    }

    @Test fun unchangedInboxReusesParsedPageOnlyForTheSameCursor() = fixture({ request ->
        when (request.path) {
            "/v1/inbox?after=1" -> if (request.getHeader("If-None-Match") == "v1") {
                MockResponse().setResponseCode(304)
            } else MockResponse().setHeader("ETag", "v1")
                .setBody("""{"cursor":1,"items":[],"updates":{},"sources":{}}""")
            else -> {
                check(request.getHeader("If-None-Match") == null)
                MockResponse().setBody("""{"cursor":2,"items":[],"updates":{},"sources":{}}""")
            }
        }
    }) { url ->
        runBlocking {
            val api = Bridge(Endpoint.parse(url, false), "fixture-token")
            val original = api.inbox(1)
            assertTrue(original === api.inbox(1))
            assertEquals(2L, api.inbox(2).cursor)
        }
    }

    @Test fun liveWaitUsesAuthenticatedRevisionAndLocalWakeInterruptsIt() {
        val revision = "a".repeat(32)
        var waits = 0
        fixture({ request ->
            check(request.getHeader("Authorization") == "Bearer test")
            if (request.path == "/v1/inbox?after=1") {
                MockResponse().setBody("""{"revision":"$revision","cursor":1,"items":[],"updates":{},"sources":{}}""")
            } else {
                check(request.path == "/v1/changes?revision=$revision&seconds=20")
                waits++
                MockResponse().setBody("{}").apply {
                    if (waits == 2) setHeadersDelay(2, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
        }) { url ->
            runBlocking {
                val api = Bridge(Endpoint.parse(url, false), "test")
                val wake = Channel<Unit>(Channel.CONFLATED)
                api.inbox(1)
                withTimeout(1500) { api.awaitChange(wake, 20) }
                launch { delay(200); wake.send(Unit) }
                withTimeout(1000) { api.awaitChange(wake, 20) }
                assertEquals(2, waits)
            }
        }
    }

    @Test fun redirectIsRejectedBeforeForwardingTheBearer() = fixture({ request ->
        check(request.requestUrl?.encodedPath == "/v1/inbox")
        MockResponse().setResponseCode(307).setHeader("Location", "/unexpected")
    }) { url ->
        val error = assertThrows(BridgeError::class.java) {
            runBlocking { Bridge(Endpoint.parse(url, false), "fixture-token").inbox(0) }
        }
        assertEquals(307, error.status)
        assertTrue(error.message.orEmpty().contains("307"))
    }

    private fun fixture(handler: (RecordedRequest) -> MockResponse, verify: (String) -> Unit) {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = handler(request)
            }
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            verify("http://127.0.0.1:${server.port}")
        }
    }
}

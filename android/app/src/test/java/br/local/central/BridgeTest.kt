package br.local.central

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import kotlinx.coroutines.runBlocking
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

package br.local.central

import java.io.IOException
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

internal class SoftwareKey : WorkSigner {
    private val pair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
    override val public = pair.public as ECPublicKey
    override fun sign(bytes: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(bytes); sign() }
}

class WorkRpcTest {
    private val server = MockWebServer()
    private val key = SoftwareKey()
    private val sent = LinkedBlockingQueue<JSONObject>()
    private lateinit var peer: WebSocket

    @After fun close() {
        // Answering the close frame is what lets the mock server release its socket.
        if (::peer.isInitialized) peer.close(1000, null)
        server.shutdown()
    }

    private fun part(token: String, index: Int) = JSONObject(String(Base64.getUrlDecoder().decode(token.split('.')[index])))

    @Test fun `proof carries the key, target and token hash with a raw signature`() {
        // Integers with leading zeros or a sign byte are where the two encodings differ.
        repeat(200) {
            val proof = key.proof("GET", "https://vm.example.com/ws?ticket=1", "token", now = 5_000)
            val (head, body, signature) = proof.split('.')
            val raw = Base64.getUrlDecoder().decode(signature)
            assertEquals(64, raw.size)
            fun integer(bytes: ByteArray) = BigInteger(1, bytes).toByteArray().let { byteArrayOf(2, it.size.toByte()) + it }
            val der = (integer(raw.copyOfRange(0, 32)) + integer(raw.copyOfRange(32, 64))).let { byteArrayOf(0x30, it.size.toByte()) + it }
            assertTrue(Signature.getInstance("SHA256withECDSA").run { initVerify(key.public); update("$head.$body".toByteArray()); verify(der) })
        }
        val proof = key.proof("GET", "https://vm.example.com/ws?ticket=1", "token", now = 5_000)
        assertEquals("dpop+jwt", part(proof, 0).getString("typ"))
        assertEquals("https://vm.example.com/ws", part(proof, 1).getString("htu"))
        assertEquals(5, part(proof, 1).getInt("iat"))
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest("token".toByteArray())),
            part(proof, 1).getString("ath"))
        assertFalse(part(key.proof("POST", "https://vm.example.com/oauth/token"), 1).has("ath"))
    }

    @Test fun `asks only for conversation access and refuses an unbound token`(): Unit = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"a","token_type":"DPoP","expires_in":3600}"""))
        server.enqueue(MockResponse().setBody("""{"access_token":"a","token_type":"Bearer","expires_in":3600}"""))
        val remote = WorkRemote(server.url("/").toString().removeSuffix("/"), key)
        assertEquals("a", remote.exchange("CODE", true).value)
        val form = server.takeRequest().body.readUtf8()
        assertTrue("scope=orchestration%3Aread%20orchestration%3Aoperate" in form)
        assertThrows(IOException::class.java) { runBlocking { remote.exchange("CODE", true) } }
    }

    @Test fun `separates a refused credential from a proxy failure`(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"_tag":"EnvironmentAuthInvalidError"}"""))
        server.enqueue(MockResponse().setResponseCode(403).setBody("<html>proxy</html>"))
        server.enqueue(MockResponse().setResponseCode(502))
        val remote = WorkRemote(server.url("/").toString().removeSuffix("/"), key)
        val denied = List(3) { runCatching { remote.exchange("t", false) }.exceptionOrNull() as WorkHttpException }.map { it.denied }
        assertEquals(listOf(true, false, false), denied)
    }

    private suspend fun connect(): WorkSocket {
        server.enqueue(MockResponse().setBody("""{"ticket":"one","expiresAt":"2030-01-01T00:00:00Z"}"""))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { peer = webSocket }
            override fun onMessage(webSocket: WebSocket, text: String) { sent += JSONObject(text) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        }))
        val socket = WorkRemote(server.url("/").toString().removeSuffix("/"), key).open("token")
        assertTrue(server.takeRequest().getHeader("authorization")!!.startsWith("DPoP "))
        assertTrue(server.takeRequest().path!!.startsWith("/ws?orchestrationProtocol=2&wsTicket=one&dpop="))
        return socket
    }

    private fun next() = sent.poll(5, TimeUnit.SECONDS)!!

    @Test fun `streams acknowledge chunks, multiplex and cancel`(): Unit = runBlocking {
        val socket = connect()
        val values = ArrayList<Int>()
        val stream = async(kotlinx.coroutines.Dispatchers.IO) {
            socket.stream("feed", JSONObject()) { events -> for (event in events) { values += event.getInt("n"); if (values.size == 3) return@stream } }
        }
        val id = next().getString("id")
        val call = async(kotlinx.coroutines.Dispatchers.IO) { socket.call("echo", JSONObject().put("a", 1)) }
        val request = next()
        assertEquals("echo", request.getString("tag"))
        peer.send("""{"_tag":"Chunk","requestId":"$id","values":[{"n":1},{"n":2}]}""")
        assertEquals("Ack", next().getString("_tag"))
        peer.send("""{"_tag":"Exit","requestId":"${request.getString("id")}","exit":{"_tag":"Success","value":{"ok":true}}}""")
        assertTrue(withTimeout(5_000) { call.await() }.getBoolean("ok"))
        peer.send("""{"_tag":"Chunk","requestId":"$id","values":[{"n":3}]}""")
        withTimeout(5_000) { stream.await() }
        assertEquals(listOf(1, 2, 3), values)
        assertEquals(setOf("Ack", "Interrupt"), setOf(next().getString("_tag"), next().getString("_tag")))
        socket.close()
    }

    @Test fun `reports server errors apart from a lost connection`(): Unit = runBlocking {
        val socket = connect()
        val refused = async(kotlinx.coroutines.Dispatchers.IO) { runCatching { socket.call("x", JSONObject()) }.exceptionOrNull() }
        val id = next().getString("id")
        peer.send("""{"_tag":"Exit","requestId":"$id","exit":{"_tag":"Failure","cause":[{"_tag":"Fail","error":{"_tag":"Nope","message":"Thread is busy"}}]}}""")
        withTimeout(5_000) { refused.await() }.let { assertTrue(it is WorkRpcException); assertEquals("Thread is busy", it?.message) }
        val lost = async(kotlinx.coroutines.Dispatchers.IO) { runCatching { socket.call("y", JSONObject()) }.exceptionOrNull() }
        next()
        peer.close(1001, "restart")
        assertTrue(withTimeout(5_000) { lost.await() } is IOException)
        assertTrue(runCatching { socket.call("z", JSONObject()) }.exceptionOrNull() is IOException)
    }

    @Test fun `images use the signed address without a credential and never leave the server`(): Unit = runBlocking {
        val remote = WorkRemote(server.url("/").toString().removeSuffix("/"), key)
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setBody("picture"))
        remote.upload("/api/attachments/upload/token.sign", byteArrayOf(1, 2, 3), "image/jpeg")
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("image/jpeg", sent.getHeader("content-type"))
        assertEquals(null, sent.getHeader("authorization"))
        assertEquals(3L, sent.bodySize)
        assertEquals("picture", String(remote.download("/api/assets/token/screen.png")))
        assertEquals(null, server.takeRequest().getHeader("authorization"))
        for (path in listOf("https://elsewhere.example/api/x", "//elsewhere.example/api/x", "/api/../secret", "file:///api/x")) {
            assertThrows(path, IOException::class.java) { runBlocking { remote.download(path) } }
        }
        assertEquals(2, server.requestCount)
    }
}

package br.local.central

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

/** [denied] means the T3 server itself refused the credential. A proxy error stays retryable. */
internal class WorkHttpException(val status: Int, val denied: Boolean) : IOException("HTTP $status")
internal class WorkRpcException(message: String) : Exception(message)

internal const val WorkProtocol = 2
private const val Grant = "urn:ietf:params:oauth:grant-type:token-exchange"
private const val AccessToken = "urn:ietf:params:oauth:token-type:access_token"
private const val Bootstrap = "urn:t3:params:oauth:token-type:environment-bootstrap"

internal class WorkRemote(private val origin: String, private val signer: WorkSigner) {
    private suspend fun json(request: Request): JSONObject = send(request) {
        runCatching { JSONObject(it.body?.string().orEmpty()) }.getOrElse { throw IOException("Unexpected response") }
    }

    private suspend fun <T> send(request: Request, read: (Response) -> T): T = suspendCancellableCoroutine { waiter ->
        val call = http.newCall(request)
        waiter.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { waiter.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw WorkHttpException(it.code, it.code in 400..403 &&
                            runCatching { JSONObject(it.body?.string().orEmpty()).has("_tag") }.getOrDefault(false))
                        read(it)
                    }
                }
                result.fold(waiter::resume, waiter::resumeWithException)
            }
        })
    }

    private fun signed(method: String, url: String, token: String) = Request.Builder().url(url)
        .header("authorization", "DPoP $token").header("dpop", signer.proof(method, url, token))
        .header("x-t3-orchestration-protocol", "$WorkProtocol")

    suspend fun describe(): JSONObject =
        json(Request.Builder().url("$origin/.well-known/t3/environment").build())

    /** Redeems an invitation, or renews the current token with the same key. */
    suspend fun exchange(subject: String, invitation: Boolean): WorkToken {
        val url = "$origin/oauth/token"
        val form = FormBody.Builder().add("grant_type", Grant).add("subject_token", subject)
            .add("subject_token_type", if (invitation) Bootstrap else AccessToken)
            .add("requested_token_type", AccessToken)
        if (invitation) form.add("scope", "orchestration:read orchestration:operate")
        form.add("client_label", "Central").add("client_device_type", "mobile").add("client_os", "android")
        val now = System.currentTimeMillis()
        val result = json(Request.Builder().url(url).header("dpop", signer.proof("POST", url)).post(form.build()).build())
        // A bearer token would work from any device, so this client only accepts a key-bound one.
        if (!result.optString("token_type").equals("DPoP", ignoreCase = true)) throw IOException("Unbound token")
        return WorkToken(result.getString("access_token"), now + result.getLong("expires_in") * 1000)
    }

    /** [folded] reads the steps behind a collapsed row. Otherwise this is an older page of the chat. */
    suspend fun history(token: String, thread: String, cursor: String, folded: Boolean): JSONObject {
        val url = "$origin/api/orchestration/threads".toHttpUrl().newBuilder().addPathSegment(thread)
            .addPathSegment("history").addQueryParameter("cursor", cursor)
            .addQueryParameter("compactItemBodies", "1").apply {
                if (folded) addQueryParameter("view", "work")
                else addQueryParameter("deferWork", "1").addQueryParameter("deferTurns", "1")
            }.build().toString()
        return json(signed("GET", url, token).build())
    }

    /** The server signs each file address, so these requests carry no credential. */
    private fun file(path: String): Request.Builder {
        val url = "$origin/".toHttpUrl().resolve(path) ?: throw IOException("Unexpected address")
        if (!path.startsWith("/api/") || !"$url".startsWith("$origin/api/")) throw IOException("Unexpected address")
        return Request.Builder().url(url)
    }

    suspend fun upload(path: String, data: ByteArray, type: String) =
        send(file(path).post(data.toRequestBody(type.toMediaType())).build()) { }

    suspend fun download(path: String): ByteArray = send(file(path).build()) { response ->
        val body = response.body ?: throw IOException("Unexpected response")
        val data = body.source().run { request(MaxDownload + 1); buffer }
        if (data.size > MaxDownload) throw IOException("Too large")
        data.readByteArray()
    }

    suspend fun open(token: String): WorkSocket {
        val url = "$origin/api/auth/websocket-ticket/rpc"
        val ticket = json(signed("POST", url, token).post(ByteArray(0).toRequestBody()).build()).getString("ticket")
        val address = "$origin/ws".toHttpUrl().newBuilder()
            .addQueryParameter("orchestrationProtocol", "$WorkProtocol").addQueryParameter("wsTicket", ticket)
            .addQueryParameter("dpop", signer.proof("GET", "$origin/ws", ticket)).build()
        val socket = WorkSocket()
        socket.attach(http.newWebSocket(Request.Builder().url(address).build(), socket))
        try {
            withTimeout(15_000) { socket.opened.await() }
        } catch (error: Throwable) {
            socket.close()
            throw error
        }
        return socket
    }

    private companion object {
        const val MaxDownload = 12L * 1024 * 1024
        val http by lazy {
            OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS)
                .followRedirects(false).build()
        }
    }
}

/** One Effect RPC connection. Requests multiplex over it and streams acknowledge every chunk. */
internal class WorkSocket : WebSocketListener() {
    private class Pending(val values: Channel<JSONObject>?, val result: CompletableDeferred<Any?>)

    private val ids = AtomicLong()
    private val pending = ConcurrentHashMap<String, Pending>()
    private lateinit var socket: WebSocket
    val opened = CompletableDeferred<Unit>()
    val closed = CompletableDeferred<Unit>()
    @Volatile var lastSeen = 0L
        private set

    fun attach(value: WebSocket) { socket = value }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        lastSeen = System.nanoTime()
        opened.complete(Unit)
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        lastSeen = System.nanoTime()
        val message = runCatching { JSONObject(text) }.getOrNull() ?: return
        val id = message.optString("requestId")
        when (message.optString("_tag")) {
            "Chunk" -> {
                val target = pending[id]?.values
                val values = message.optJSONArray("values") ?: JSONArray()
                for (i in 0 until values.length()) values.optJSONObject(i)?.let { target?.trySend(it) }
                webSocket.send(JSONObject().put("_tag", "Ack").put("requestId", id).toString())
            }
            "Exit" -> pending.remove(id)?.let { call ->
                val exit = message.getJSONObject("exit")
                if (exit.optString("_tag") == "Success") {
                    call.result.complete(exit.opt("value"))
                    call.values?.close()
                } else {
                    val error = WorkRpcException(reason(exit.opt("cause")))
                    call.result.completeExceptionally(error)
                    call.values?.close(error)
                }
            }
            "Defect", "ClientProtocolError" -> finish(IOException("Protocol error"))
        }
    }

    /** The server nests a tagged error in the cause. Its message is written for people. */
    private fun reason(cause: Any?): String = when (cause) {
        is JSONArray -> (0 until cause.length()).firstNotNullOfOrNull { reason(cause.opt(it)).ifEmpty { null } }.orEmpty()
        is JSONObject -> cause.textOrNull("message") ?: reason(cause.opt("error") ?: cause.opt("defect"))
        is String -> cause
        else -> ""
    }.take(400)

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        finish(IOException("Closed $code"))
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
        finish(if (response != null) WorkHttpException(response.code, false) else IOException(t))

    private fun finish(error: IOException) {
        opened.completeExceptionally(error)
        closed.complete(Unit)
        for (id in pending.keys) pending.remove(id)?.let {
            it.result.completeExceptionally(error)
            it.values?.close(error)
        }
    }

    private fun start(tag: String, payload: JSONObject, values: Channel<JSONObject>?): Pair<String, Pending> {
        val id = ids.incrementAndGet().toString()
        val call = Pending(values, CompletableDeferred())
        pending[id] = call
        val sent = socket.send(JSONObject().put("_tag", "Request").put("id", id).put("tag", tag)
            .put("payload", payload).put("headers", JSONArray()).toString())
        if (!sent || closed.isCompleted) finish(IOException("Disconnected"))
        return id to call
    }

    suspend fun call(tag: String, payload: JSONObject, timeout: Long = 30_000): JSONObject {
        val (id, call) = start(tag, payload, null)
        try {
            return withTimeout(timeout) { call.result.await() } as? JSONObject ?: JSONObject()
        } finally {
            pending.remove(id)
        }
    }

    suspend fun stream(tag: String, payload: JSONObject, use: suspend (ReceiveChannel<JSONObject>) -> Unit) {
        val values = Channel<JSONObject>(Channel.UNLIMITED)
        val (id) = start(tag, payload, values)
        try {
            use(values)
        } finally {
            if (pending.remove(id) != null) {
                socket.send(JSONObject().put("_tag", "Interrupt").put("requestId", id).toString())
            }
        }
    }

    fun ping() = socket.send("""{"_tag":"Ping"}""")

    fun close() {
        if (::socket.isInitialized) {
            if (!opened.isCompleted) socket.cancel() else socket.close(1000, null)
        }
        finish(IOException("Disconnected"))
    }
}

internal fun JSONObject.textOrNull(name: String): String? =
    if (isNull(name)) null else optString(name).ifEmpty { null }

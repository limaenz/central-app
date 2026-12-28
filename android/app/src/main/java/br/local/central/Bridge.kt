package br.local.central

import androidx.annotation.StringRes
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

internal fun pairingCode(value: String): String? =
    value.trim().takeIf { it.length == 8 && it.all { character -> character in '0'..'9' } }

internal class PairingInvitation(val endpoint: Endpoint, val code: String) {
    companion object {
        fun parse(value: String): PairingInvitation? {
            val text = value.trim()
            if (text.length > 300) return null
            return runCatching {
                val uri = URI(text)
                val code = uri.rawFragment?.let(::pairingCode) ?: return null
                val endpoint = Endpoint.parse(text.substringBeforeLast('#'), tailscale = true)
                PairingInvitation(endpoint, code)
            }.getOrNull()
        }
    }
}

enum class Source(val wire: String, val title: String) {
    Teams("teams", "Teams"),
    Outlook("outlook", "Outlook");

    companion object {
        fun fromWire(value: String) = entries.firstOrNull { it.wire == value }
            ?: throw IOException("Origem desconhecida")
    }
}

internal class EndpointInputError(@get:StringRes val reason: Int) : IllegalArgumentException()

class Endpoint private constructor(val url: String, val tailscale: Boolean) {
    companion object {
        fun parse(value: String, tailscale: Boolean): Endpoint {
            val uri = try { URI(value.trim()) } catch (_: Exception) { null }
            if (uri == null || uri.host == null || uri.userInfo != null ||
                uri.query != null || uri.fragment != null || uri.path !in setOf("", "/") ||
                (uri.port != -1 && uri.port !in 1..65535)
            ) throw EndpointInputError(R.string.pair_address_invalid)
            val host = uri.host.lowercase()
            val loopback = host == "localhost" || host == "127.0.0.1"
            if (uri.scheme != "https" && !(uri.scheme == "http" && loopback)) {
                throw EndpointInputError(R.string.pair_address_https)
            }
            if (tailscale && (uri.scheme != "https" || !host.endsWith(".ts.net"))) {
                throw EndpointInputError(R.string.pair_address_tailscale)
            }
            return Endpoint(uri.toASCIIString().trimEnd('/'), tailscale)
        }
    }
}

data class InboxItem(
    val id: String, val source: Source, val title: String, val preview: String, val timestamp: Long,
    val context: String? = null, val observedAt: Long = 0L, val metadata: ItemMetadata = ItemMetadata(),
    val binding: String? = null,
)
data class SourceDetail(val state: String, val lastSnapshot: Long, val binding: String? = null, val search: Boolean? = null)
data class InboxPage(
    val cursor: Long, val items: List<InboxItem>, val teams: Int, val outlook: Int,
    val sources: Map<Source, String>,
    val sourceDetails: Map<Source, SourceDetail> = emptyMap(),
    val capabilities: Set<String> = emptySet(), val itemId: String? = null, val itemBinding: String? = null,
) {
    fun newIn(services: List<Source>): Map<Source, Int> =
        mapOf(Source.Teams to teams, Source.Outlook to outlook).filter { (source, count) -> count > 0 && source in services }
}
data class FilterPage(val items: List<InboxItem>, val next: String?, val facets: InboxFacets, val total: Int)
data class NativeSearchResult(val items: List<InboxItem>, val partial: Boolean)
data class Message(
    val id: String, val author: String, val text: String, val timestamp: Long, val own: Boolean,
    val images: List<String> = emptyList(),
    val expandable: Boolean = false,
)
data class HistoryPage(val messages: List<Message>, val before: String?, val monitored: Boolean = false)

// Keep empty slots for unavailable previews. This also reads pre-image offline pages.
private val webLink = Regex("""(?:https?://|www\.)\S+""", RegexOption.IGNORE_CASE)

internal fun JSONArray?.previews(text: String, inlineOnly: Boolean): List<String> {
    if (this == null || length() == 0) return emptyList()
    // Older adapters also sent unfurled site artwork. Avoid persisting or rendering it.
    if (!inlineOnly && webLink.containsMatchIn(text)) return emptyList()
    return List(minOf(length(), 4)) { optString(it).takeIf { data -> data.length <= 64000 }.orEmpty() }
}

enum class Delivery(val wire: String) {
    Pending("pending"), Sent("sent"), Failed("failed"), Uncertain("uncertain");

    companion object {
        fun fromWire(value: String) = entries.firstOrNull { it.wire == value }
            ?: throw IOException("Status de envio desconhecido")
    }
}
data class ReplyResult(val delivery: Delivery, val error: String?)
class BridgeError(val status: Int, val code: String, message: String) : IOException(message)

class Bridge(private val endpoint: Endpoint, private val token: String? = null) {
    suspend fun pair(code: String): String {
        val candidate = request("/v1/pair", JSONObject().put("code", code)).getString("token")
        if (candidate.isBlank()) throw IOException("The computer returned an invalid authorization")
        Bridge(endpoint, candidate).inbox(0)
        return candidate
    }

    private var lastInbox: Pair<String, InboxPage>? = null

    private var revision: String? = null

    // This wait carries no inbox data and never holds the inbox mutex. Local network
    // changes and foreground transitions cancel it immediately, even on a dead route.
    internal suspend fun awaitChange(wake: ReceiveChannel<Unit>, seconds: Int) {
        val since = revision
        if (since == null || token == null) {
            withTimeoutOrNull(seconds * 1000L) { wake.receive() }
            return
        }
        val request = Request.Builder().url("${endpoint.url}/v1/changes?revision=$since&seconds=$seconds")
            .header("Authorization", "Bearer $token").build()
        val call = changeClient.newCall(request)
        val ready = CompletableDeferred<Boolean>()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { ready.complete(false) }
            override fun onResponse(call: Call, response: Response) {
                response.use { ready.complete(it.code == 200) }
            }
        })
        try {
            select<Unit> {
                wake.onReceive { }
                ready.onAwait { ok ->
                    if (!ok) withTimeoutOrNull(1_000L) { wake.receive() }
                }
            }
        } finally {
            call.cancel()
        }
    }

    private companion object {
        val changeClient by lazy {
            OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
                .connectTimeout(5, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS).build()
        }
    }

    suspend fun inbox(cursor: Long): InboxPage {
        val prior = lastInbox?.takeIf { it.second.cursor == cursor }
        var tag: String? = null
        val json = try {
            request("/v1/inbox?after=$cursor", validator = prior?.first) { tag = it }
        } catch (error: BridgeError) {
            if (error.status == 304 && prior != null) return prior.second
            throw error
        }
        val items = withContext(Dispatchers.Default) { json.getJSONArray("items").objects { it.asItem() } }
        val sources = json.getJSONObject("sources")
        val updates = json.getJSONObject("updates")
        val details = json.optJSONObject("sourceDetails")
        return InboxPage(
            json.getLong("cursor"), items, updates.optInt("teams"), updates.optInt("outlook"),
            Source.entries.associateWith { sources.optString(it.wire, "unavailable") },
            Source.entries.mapNotNull { source ->
                details?.optJSONObject(source.wire)?.let {
                    source to SourceDetail(it.optString("state", "unavailable"), it.optLong("lastSnapshot"),
                        it.stringOrNull("binding"), it.opt("search") as? Boolean)
                }
            }.toMap(), json.optJSONArray("capabilities").strings().toSet(), json.stringOrNull("itemId"),
            json.stringOrNull("itemBinding"),
        ).also { page ->
            revision = json.optString("revision").takeIf { it.matches(Regex("[a-f0-9]{32}")) }
            // Never replay an event-bearing response as a new notification.
            lastInbox = tag?.takeIf { page.teams == 0 && page.outlook == 0 }?.let { it to page }
        }
    }

    suspend fun items(filters: InboxFilters, cursor: String? = null): FilterPage {
        val json = request("/v1/items", filters.asRequest(cursor))
        val items = json.getJSONArray("items").objects { it.asItem() }
        return FilterPage(items, json.stringOrNull("next"), InboxFacets.parse(json.optJSONObject("facets")),
            json.optInt("total", items.size))
    }

    suspend fun search(source: Source, query: String, binding: String? = null): NativeSearchResult {
        val json = request("/v1/search", JSONObject().put("source", source.wire).put("query", query).put("binding", binding))
        val items = json.getJSONArray("items").objects { it.asItem() }.filter { it.source == source }
        return NativeSearchResult(items, json.optBoolean("partial", true))
    }

    suspend fun refresh(source: Source?, bindings: Map<Source, String>, automatic: Boolean = false): Map<Source, Boolean> {
        val requested = source?.let(::listOf) ?: Source.entries
        val scopedBindings = JSONObject().apply {
            requested.forEach { put(it.wire, bindings[it]) }
        }
        val body = JSONObject().put("source", source?.wire).put("bindings", scopedBindings)
        if (automatic) body.put("automatic", true)
        val statuses = request("/v1/refresh", body).getJSONObject("sources")
        return requested.associateWith { statuses.optJSONObject(it.wire)?.opt("ok") == true }
    }

    suspend fun history(id: String, before: String?, binding: String? = null, probe: String? = null): HistoryPage {
        val json = request("/v1/history", JSONObject().put("id", id).apply {
            if (before != null) put("before", before)
            if (probe != null) put("probe", probe)
            if (binding != null) put("binding", binding)
        })
        val messages = withContext(Dispatchers.Default) {
            json.getJSONArray("messages").objects { row ->
                Message(row.getString("id"), row.optString("author"), row.getString("text"),
                    row.optLong("timestamp"), row.optBoolean("own"), row.optJSONArray("images").previews(
                        row.getString("text"), row.optBoolean("inlineOnly")), row.optBoolean("expandable"))
            }
        }
        return HistoryPage(messages, json.stringOrNull("before"), json.optBoolean("monitored"))
    }

    suspend fun image(id: String, binding: String, messageId: String, index: Int, edge: Int): String? =
        request("/v1/image", JSONObject().put("id", id).put("binding", binding)
            .put("messageId", messageId).put("index", index).put("edge", edge))
            .stringOrNull("image")?.takeIf { it.length <= 480_000 }

    suspend fun reply(id: String, text: String, requestId: String, binding: String? = null): ReplyResult =
        request("/v1/replies", JSONObject().put("id", id).put("text", text).put("requestId", requestId)
            .put("binding", binding)).asReply()

    suspend fun status(requestId: String): ReplyResult =
        request("/v1/replies/$requestId").asReply()

    private fun JSONObject.asReply() = ReplyResult(
        Delivery.fromWire(getString("state")), stringOrNull("error"),
    )

    private suspend fun request(
        path: String, body: JSONObject? = null, validator: String? = null, onTag: (String) -> Unit = {},
    ): JSONObject =
        withContext(Dispatchers.IO) {
            val connection = URI(endpoint.url + path).toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept", "application/json")
                validator?.let { connection.setRequestProperty("If-None-Match", it) }
                token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) {
                    val data = body.toString().toByteArray(Charsets.UTF_8)
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.setFixedLengthStreamingMode(data.size)
                    connection.outputStream.use { it.write(data) }
                }
                val status = connection.responseCode
                if (status == 304) throw BridgeError(304, "unchanged", "HTTP 304")
                connection.getHeaderField("ETag")?.let(onTag)
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val bytes = stream?.use {
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8_192)
                    while (true) {
                        val count = it.read(buffer)
                        if (count == -1) break
                        if (output.size() + count > 2_000_000) throw IOException("Resposta muito grande")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                val json = if (bytes == null || bytes.isEmpty()) JSONObject() else try {
                    JSONObject(bytes.toString(Charsets.UTF_8))
                } catch (_: Exception) {
                    if (status in 200..299) throw IOException("The computer returned an invalid response")
                    JSONObject()
                }
                if (status !in 200..299) throw BridgeError(status, json.optString("code"),
                    json.optString("error").ifBlank { "Resposta HTTP $status" })
                json
            } finally {
                connection.disconnect()
            }
        }
}

private inline fun <T> JSONArray.objects(transform: (JSONObject) -> T): List<T> =
    (0 until length()).map { transform(getJSONObject(it)) }
internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else
    (0 until length()).mapNotNull { (opt(it) as? String)?.takeUnless(String::isBlank) }

internal fun JSONObject.stringOrNull(key: String): String? =
    (opt(key) as? String)?.takeUnless(String::isBlank)

internal fun JSONObject.asItem(): InboxItem {
    val metadata = optJSONObject("metadata")
    return InboxItem(getString("id"), Source.fromWire(getString("source")), getString("title"),
        optString("preview"), optLong("timestamp"), stringOrNull("context"), optLong("observedAt"),
        ItemMetadata(
            sender = metadata?.stringOrNull("sender"), folder = metadata?.stringOrNull("folder"),
            section = metadata?.stringOrNull("section"),
            civilTime = metadata?.stringOrNull("civilTime")?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() },
            timeMeaning = metadata?.stringOrNull("timeMeaning"), readState = metadata?.stringOrNull("readState"),
            flagged = metadata?.opt("flagged") as? Boolean, muted = metadata?.opt("muted") as? Boolean,
            hasAttachment = metadata?.opt("hasAttachment") as? Boolean, importance = metadata?.stringOrNull("importance"),
            categories = metadata?.optJSONArray("categories").strings(),
        ), stringOrNull("binding"))
}

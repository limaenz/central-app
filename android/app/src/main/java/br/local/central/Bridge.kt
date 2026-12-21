package br.local.central

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun pairingCode(value: String): String? =
    value.trim().takeIf { it.length == 8 && it.all { character -> character in '0'..'9' } }

enum class Source(val wire: String, val title: String) {
    Teams("teams", "Teams"),
    Outlook("outlook", "Outlook");

    companion object {
        fun fromWire(value: String) = entries.firstOrNull { it.wire == value }
            ?: throw IOException("Origem desconhecida")
    }
}

class Endpoint private constructor(val url: String, val tailscale: Boolean) {
    companion object {
        fun parse(value: String, tailscale: Boolean): Endpoint {
            val uri = try { URI(value.trim()) } catch (_: Exception) { null }
            require(uri != null && uri.host != null && uri.userInfo == null &&
                uri.query == null && uri.fragment == null && uri.path in setOf("", "/") &&
                (uri.port == -1 || uri.port in 1..65535)
            ) { "Informe só o endereço do serviço, com a porta quando necessário." }
            val host = uri.host.lowercase()
            val loopback = host == "localhost" || host == "127.0.0.1"
            require(uri.scheme == "https" || uri.scheme == "http" && loopback) {
                "Use HTTPS. HTTP local é reservado a testes no aparelho."
            }
            require(!tailscale || uri.scheme == "https" && host.endsWith(".ts.net")) {
                "No modo Tailscale, informe o endereço HTTPS do Fedora terminado em .ts.net."
            }
            return Endpoint(uri.toASCIIString().trimEnd('/'), tailscale)
        }
    }
}

data class InboxItem(
    val id: String, val source: Source, val title: String, val preview: String, val timestamp: Long,
)
data class InboxPage(
    val cursor: Long, val items: List<InboxItem>, val teams: Int, val outlook: Int,
    val sources: Map<Source, String>,
)
data class Message(
    val id: String, val author: String, val text: String, val timestamp: Long, val own: Boolean,
)
data class HistoryPage(val messages: List<Message>, val before: String?)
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
    suspend fun pair(code: String): String =
        request("/v1/pair", JSONObject().put("code", code)).getString("token")

    suspend fun inbox(cursor: Long): InboxPage {
        val json = request("/v1/inbox?after=$cursor")
        val items = json.getJSONArray("items").objects { row ->
            InboxItem(row.getString("id"), Source.fromWire(row.getString("source")),
                row.getString("title"), row.optString("preview"), row.optLong("timestamp"))
        }
        val sources = json.getJSONObject("sources")
        val updates = json.getJSONObject("updates")
        return InboxPage(
            json.getLong("cursor"), items, updates.optInt("teams"), updates.optInt("outlook"),
            Source.entries.associateWith { sources.optString(it.wire, "unavailable") },
        )
    }

    suspend fun history(id: String, before: String?): HistoryPage {
        val json = request("/v1/history", JSONObject().put("id", id).apply {
            if (before != null) put("before", before)
        })
        return HistoryPage(json.getJSONArray("messages").objects { row ->
            Message(row.getString("id"), row.optString("author"), row.getString("text"),
                row.optLong("timestamp"), row.optBoolean("own"))
        }, json.stringOrNull("before"))
    }

    suspend fun reply(id: String, text: String, requestId: String): ReplyResult =
        request("/v1/replies", JSONObject().put("id", id).put("text", text).put("requestId", requestId))
            .asReply()

    suspend fun status(requestId: String): ReplyResult =
        request("/v1/replies/$requestId").asReply()

    private fun JSONObject.asReply() = ReplyResult(
        Delivery.fromWire(getString("state")), stringOrNull("error"),
    )

    private suspend fun request(path: String, body: JSONObject? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val connection = URI(endpoint.url + path).toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept", "application/json")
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
                    if (status in 200..299) throw IOException("O Fedora enviou uma resposta inválida")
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
private fun JSONObject.stringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key).takeUnless(String::isBlank)

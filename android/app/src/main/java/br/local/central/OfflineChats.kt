package br.local.central

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

/** Confined to a serial IO dispatcher. Only the index is opened at startup. */
internal class OfflineChats(
    private val directory: File,
    private val key: () -> SecretKey,
    private val budget: Long = 5L * 1024 * 1024,
) {
    private val index = File(directory, "inbox")
    private val temporary = File(directory, "writing")

    fun items(scope: String): List<InboxItem> = read(index, scope) { data ->
        val rows = data.getJSONArray("items")
        List(rows.length()) { rows.getJSONObject(it).asItem() }
    }.orEmpty()

    fun saveItems(scope: String, items: List<InboxItem>) {
        val rows = JSONArray()
        for (item in items.take(200)) {
            require(item.source == Source.Teams && !item.binding.isNullOrBlank())
            val metadata = item.metadata
            rows.put(JSONObject().put("id", item.id).put("binding", item.binding).put("source", "teams")
                .put("title", item.title).put("preview", item.preview).put("timestamp", item.timestamp)
                .put("context", item.context).put("observedAt", item.observedAt)
                .put("metadata", JSONObject().put("section", metadata.section).put("muted", metadata.muted)
                    .put("sender", metadata.sender).put("readState", metadata.readState)
                    .put("timeMeaning", metadata.timeMeaning)))
        }
        write(index, scope, JSONObject().put("items", rows))
    }

    fun page(scope: String, item: InboxItem): HistoryPage? {
        val file = fileFor(scope, item)
        return read(file, scope) { data ->
            val rows = data.getJSONArray("messages")
            val messages = List(rows.length()) { i ->
                val row = rows.getJSONArray(i)
                Message(row.getString(0), row.getString(1), row.getString(2), row.getLong(3), row.getBoolean(4),
                    row.optJSONArray(5).previews(row.getString(2), row.optBoolean(6)))
            }
            require(messages.size in 1..ChatWindow)
            HistoryPage(messages, data.stringOrNull("before"))
        }
    }

    fun savePage(scope: String, item: InboxItem, page: HistoryPage) {
        if (page.messages.isEmpty()) return
        val rows = JSONArray()
        val window = page.window()
        for (message in window.messages) {
            rows.put(JSONArray().put(message.id).put(message.author).put(message.text)
                .put(message.timestamp).put(message.own).apply {
                    if (message.images.isNotEmpty()) put(JSONArray(message.images)).put(true)
                })
        }
        write(fileFor(scope, item), scope, JSONObject().put("messages", rows).put("before", window.before))
    }

    fun clear() {
        directory.listFiles()?.forEach { it.delete() }
    }

    private fun fileFor(scope: String, item: InboxItem): File {
        require(item.source == Source.Teams && !item.binding.isNullOrBlank())
        val identity = "$scope\u0000${item.binding}\u0000${item.id}"
        val bytes = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
        return File(directory, java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
    }

    private fun <T> read(file: File, scope: String, decode: (JSONObject) -> T): T? {
        if (file.length() !in 29L..budget) return null
        return runCatching {
            val bytes = file.readBytes()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD("central.history.v1:$scope:${file.name}".toByteArray())
            val zipped = cipher.doFinal(bytes, 12, bytes.size - 12)
            val json = GZIPInputStream(zipped.inputStream()).bufferedReader().use { it.readText() }
            decode(JSONObject(json))
        }.getOrNull()
    }

    private fun write(file: File, scope: String, data: JSONObject) {
        val zipped = ByteArrayOutputStream()
        GZIPOutputStream(zipped).bufferedWriter().use { it.write(data.toString()) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == 12)
        cipher.updateAAD("central.history.v1:$scope:${file.name}".toByteArray())
        val encrypted = cipher.doFinal(zipped.toByteArray())
        check(encrypted.size + 12 <= budget)
        directory.mkdirs()
        // Same filesystem, so a failed write never replaces a complete page.
        try {
            temporary.outputStream().use { it.write(cipher.iv); it.write(encrypted) }
            check(temporary.renameTo(file))
        } finally {
            temporary.delete()
        }
        val files = directory.listFiles() ?: return
        var total = files.sumOf { it.length() }
        val chats = files.filter { it != index }.sortedBy { it.lastModified() }
        for ((position, chat) in chats.withIndex()) {
            if (total <= budget && chats.size - position <= 64) break
            val size = chat.length()
            if (chat.delete()) total -= size
        }
    }
}

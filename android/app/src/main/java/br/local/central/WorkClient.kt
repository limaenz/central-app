package br.local.central

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal enum class WorkPhase { Connecting, Online, Offline, Expired }

internal data class WorkPending(val thread: String, val message: String, val text: String, val queued: Boolean,
    val images: List<WorkImage> = emptyList())

internal data class WorkState(
    val link: WorkLink? = null,
    val phase: WorkPhase = WorkPhase.Connecting,
    val pairing: Boolean = false,
    @get:StringRes val error: Int? = null,
    /** Text written by the T3 server, shown as received. */
    val reason: String? = null,
    val listed: Boolean = false,
    val threads: List<WorkThread> = emptyList(),
    val projects: List<WorkProject> = emptyList(),
    val older: Map<String, Int> = emptyMap(),
    val loadingOlder: Boolean = false,
    val config: WorkConfig = WorkConfig(),
    val open: String? = null,
    val chat: WorkChat? = null,
    val pending: List<WorkPending> = emptyList(),
    val drafts: Map<String, String> = emptyMap(),
    val photos: Map<String, List<WorkPhoto>> = emptyMap(),
    val responding: Set<String> = emptySet(),
    val launching: Boolean = false,
) {
    val thread get() = threads.firstOrNull { it.id == open }
    val models get() = config.models
}

/**
 * Native T3 Code client for one paired server. It keeps a single socket and follows only the list and
 * the chat on screen. All mutable state belongs to [scope], which runs one task at a time.
 */
internal class Work(private val app: Application, settings: Settings, private val shown: () -> Boolean,
    private val keepAlive: () -> Boolean) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val store = WorkStore(app, settings)
    private val cache = File(app.noBackupFilesDir, "work-v1")
    private val seal = settings::seal
    private val unseal = settings::unseal
    private val changes = MutableStateFlow(WorkState(link = store.link))
    val state = changes.asStateFlow()

    private val live = MutableStateFlow<WorkSocket?>(null)
    private val opened = MutableStateFlow<String?>(null)
    private val foreground = MutableStateFlow(false)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val poke = Channel<Unit>(Channel.CONFLATED)
    private var connection: Job? = null
    private var idle: Job? = null
    private var shell = WorkShell()
    private var options: JSONObject? = null
    private var savedAt = 0L

    /** Recent chats reopen at once while the server sends what changed. */
    private val timelines = object : LinkedHashMap<String, WorkTimeline>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WorkTimeline>) = size > 6
    }

    init {
        if (state.value.link != null) scope.launch {
            val saved = runCatching { JSONObject(requireNotNull(unseal(cache.readText()))) }.getOrNull()
            if (saved != null && !state.value.listed) {
                options = saved.optJSONObject("config")
                publishConfig()
                runCatching { shell.apply(saved) }
                publishShell(listed = false)
            }
        }
    }

    fun onForeground() {
        foreground.value = true
        scope.launch {
            idle?.cancel()
            connect()
            wake.trySend(Unit)
            poke.trySend(Unit)
        }
    }

    fun onNetwork() {
        wake.trySend(Unit)
        poke.trySend(Unit)
    }

    /** The service also runs without a screen, such as after Android ends the app. */
    fun onService() {
        scope.launch { if (keepAlive()) connect() }
    }

    /** Hidden or turned off, it keeps the pairing and stops using the network. */
    fun onVisibility() {
        scope.launch {
            if (shown()) connect() else {
                stopConnection()
                clearAlerts()
                changes.update { it.copy(phase = if (it.phase == WorkPhase.Expired) it.phase else WorkPhase.Connecting) }
            }
        }
    }

    private fun clearAlerts() {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter { it.id == ALERT }.forEach { manager.cancel(it.tag, ALERT) }
    }

    fun onBackground() {
        foreground.value = false
        scope.launch {
            saveShell()
            idle?.cancel()
            // The bridge service keeps the process awake. Without it, Android freezes the socket anyway.
            if (!keepAlive()) idle = scope.launch {
                delay(60_000)
                connection?.cancelAndJoin()
                connection = null
                changes.update { it.copy(phase = if (it.phase == WorkPhase.Expired) it.phase else WorkPhase.Connecting) }
            }
        }
    }

    fun pair(invite: WorkInvite) {
        if (state.value.pairing) return
        changes.update { it.copy(pairing = true, error = null, reason = null) }
        scope.launch {
            try {
                val key = WorkKey()
                val remote = WorkRemote(invite.origin, key)
                val server = remote.describe()
                val capabilities = server.optJSONObject("capabilities")
                if (server.optInt("orchestrationProtocolVersion") != WorkProtocol ||
                    capabilities?.optBoolean("accessTokenRenewal") != true) {
                    changes.update { it.copy(error = R.string.work_unsupported) }
                    return@launch
                }
                val token = remote.exchange(invite.code, invitation = true)
                stopConnection()
                val link = WorkLink(invite.origin, server.textOrNull("label") ?: invite.origin.substringAfter("://"))
                store.save(link, token)
                forgetData()
                changes.value = WorkState(link = link)
                connect()
            } catch (error: CancellationException) {
                if (error !is TimeoutCancellationException) throw error
                changes.update { it.copy(error = R.string.work_unreachable) }
            } catch (error: WorkHttpException) {
                changes.update { it.copy(error = if (error.denied) R.string.work_refused else R.string.work_unreachable) }
            } catch (_: IOException) {
                changes.update { it.copy(error = R.string.work_unreachable) }
            } catch (_: Exception) {
                changes.update { it.copy(error = R.string.work_unsupported) }
            } finally {
                changes.update { it.copy(pairing = false) }
            }
        }
    }

    fun disconnect() {
        scope.launch {
            stopConnection()
            store.clear()
            runCatching { WorkKey().delete() }
            forgetData()
            clearAlerts()
            changes.value = WorkState()
        }
    }

    private suspend fun stopConnection() {
        connection?.cancelAndJoin()
        connection = null
    }

    private fun forgetData() {
        shell = WorkShell()
        options = null
        timelines.clear()
        pictures.evictAll()
        opened.value = null
        cache.delete()
    }

    private fun connect() {
        val link = store.link ?: return
        if (!shown()) return
        if (connection?.isActive == true || state.value.phase == WorkPhase.Expired) return
        connection = scope.launch {
            var failures = 0
            while (isActive) {
                try {
                    session(WorkRemote(link.origin, WorkKey())) { failures = 0 }
                } catch (error: WorkHttpException) {
                    if (error.denied) {
                        changes.update { it.copy(phase = WorkPhase.Expired) }
                        return@launch
                    }
                } catch (error: CancellationException) {
                    if (error !is TimeoutCancellationException) throw error
                } catch (_: Exception) {
                    // Every other failure is retried. The banner already says the server is out of reach.
                }
                if (failures++ > 0) changes.update { it.copy(phase = WorkPhase.Offline) }
                else changes.update { it.copy(phase = WorkPhase.Connecting) }
                val limit = if (foreground.value) 15_000L else 120_000L
                val wait = (500L shl failures.coerceAtMost(8)).coerceAtMost(limit) + Random.nextLong(400)
                if (withTimeoutOrNull(wait) { wake.receive() } != null) failures = 0
            }
        }
    }

    private suspend fun token(remote: WorkRemote): WorkToken {
        val saved = store.token ?: throw WorkHttpException(401, true)
        if (saved.expiresAt - System.currentTimeMillis() > RENEW_BEFORE) return saved
        return remote.exchange(saved.value, invitation = false).also { store.token = it }
    }

    private suspend fun session(remote: WorkRemote, ready: () -> Unit) {
        val socket = remote.open(token(remote).value)
        try {
            coroutineScope {
                live.value = socket
                launch { heartbeat(socket) }
                launch {
                    while (true) {
                        val left = (store.token?.expiresAt ?: 0L) - System.currentTimeMillis() - RENEW_BEFORE
                        delay(left.coerceAtLeast(30_000))
                        try {
                            token(remote)
                        } catch (error: WorkHttpException) {
                            if (error.denied) throw error
                        } catch (_: IOException) {
                            // The socket stays valid while the next attempt waits.
                        }
                    }
                }
                launch {
                    // Without the model list a chat still works with the model it already uses.
                    options = try {
                        WorkConfig.slim(socket.call("server.getConfig", JSONObject()))
                    } catch (_: WorkRpcException) {
                        return@launch
                    }
                    publishConfig()
                }
                launch { followShell(socket, ready) }
                launch {
                    // A chat nobody is looking at should not use radio or battery.
                    combine(opened, foreground) { id, visible -> id.takeIf { visible } }.distinctUntilChanged()
                        .collectLatest { id -> if (id != null) followThread(socket, id) }
                }
                socket.closed.await()
                throw IOException("Disconnected")
            }
        } finally {
            live.value = null
            socket.close()
        }
    }

    private suspend fun heartbeat(socket: WorkSocket) {
        while (true) {
            withTimeoutOrNull(if (foreground.value) 20_000L else 50_000L) { poke.receive() }
            val sent = System.nanoTime()
            socket.ping()
            // Reopening the app also lands here, so a dead connection is noticed within seconds.
            if (withTimeoutOrNull(8_000) { while (socket.lastSeen < sent) delay(100) } == null) throw IOException("Silent")
        }
    }

    private suspend fun followShell(socket: WorkSocket, ready: () -> Unit) {
        val request = JSONObject().put("omitOlderSettled", true).put("omitIdleSubagents", true)
            .put("requestCompletionMarker", true)
        while (true) {
            socket.stream("orchestration.subscribeShell", request) { events ->
                val next = WorkShell()
                for (event in events) {
                    val first = event.optString("kind") == "snapshot"
                    if (first) shell = next
                    if (!shell.apply(event)) return@stream
                    // Several rows can change at once. Draw them together.
                    while (true) if (!shell.apply(events.tryReceive().getOrNull() ?: break)) return@stream
                    publishShell(listed = true)
                    if (first) {
                        ready()
                        changes.update { it.copy(phase = WorkPhase.Online) }
                    }
                }
            }
            delay(500)
        }
    }

    private fun publishConfig() {
        val config = runCatching { WorkConfig.parse(options ?: return) }.getOrNull() ?: return
        changes.update { it.copy(config = config) }
    }

    private fun publishShell(listed: Boolean) {
        val before = state.value
        val threads = shell.threads()
        changes.update { it.copy(listed = it.listed || listed, threads = threads, projects = shell.projects(), older = shell.olderCounts()) }
        if (before.threads.isNotEmpty() && !foreground.value) notifyChanges(before.threads, threads)
        if (System.currentTimeMillis() - savedAt > 60_000 && listed) saveShell()
    }

    private fun saveShell() {
        if (!state.value.listed || state.value.link == null) return
        savedAt = System.currentTimeMillis()
        runCatching { cache.writeText(seal(shell.save().put("config", options).toString())) }
    }

    private suspend fun followThread(socket: WorkSocket, id: String) {
        val request = JSONObject().put("threadId", id)
        for (name in listOf("acceptBoundedSnapshot", "acceptDeferredWork", "acceptDeferredTurns", "acceptCompactTurnItems",
            "acceptTextDeltas", "acceptCompactItemBodies", "acceptPrunedOffWindowMessages")) request.put(name, true)
        while (true) {
            try {
                socket.stream("orchestration.subscribeThread", request) { events ->
                    val timeline = timelines.getOrPut(id) { WorkTimeline(id) }
                    for (event in events) {
                        if (!timeline.apply(event)) return@stream
                        while (true) if (!timeline.apply(events.tryReceive().getOrNull() ?: break)) return@stream
                        publishChat(timeline)
                        // Streaming text can arrive faster than a frame. A short pause joins the next chunks.
                        delay(32)
                    }
                }
            } catch (error: WorkRpcException) {
                changes.update { it.copy(reason = error.message, error = R.string.work_thread_failed) }
                return
            }
            delay(500)
        }
    }

    private fun publishChat(timeline: WorkTimeline) {
        if (!timeline.loaded) return
        val chat = timeline.chat()
        changes.update { state ->
            if (state.open != timeline.id) state else state.copy(chat = chat.copy(loadingOlder = state.chat?.loadingOlder == true),
                pending = state.pending.filterNot { it.thread == timeline.id && it.message in chat.messages })
        }
        if (foreground.value) markSeen(timeline.id)
    }

    private val seen = HashMap<String, Long>()
    private fun markSeen(id: String) {
        val thread = state.value.threads.firstOrNull { it.id == id } ?: return
        if (thread.completedAt <= thread.visitedAt || seen[id] == thread.completedAt) return
        seen[id] = thread.completedAt
        val socket = live.value ?: return
        scope.launch {
            runCatching {
                socket.call(DISPATCH, command("thread.visit", id).put("visitedAt", now()).put("opened", true))
            }
        }
    }

    /** A tapped notification asks the activity to bring this tab forward. */
    val attention = Channel<Unit>(Channel.CONFLATED)

    fun openFromNotification(id: String) {
        open(id)
        attention.trySend(Unit)
    }

    fun open(id: String) {
        opened.value = id
        changes.update { it.copy(open = id, chat = WorkChat(id), error = null, reason = null) }
        scope.launch {
            timelines[id]?.let(::publishChat)
            app.getSystemService(NotificationManager::class.java).cancel(id, ALERT)
        }
    }

    fun close() {
        opened.value = null
        changes.update { it.copy(open = null, chat = null, error = null, reason = null) }
    }

    fun dismissError() = changes.update { it.copy(error = null, reason = null) }

    fun draft(key: String, text: String) = changes.update {
        it.copy(drafts = if (text.isEmpty()) it.drafts - key else it.drafts + (key to text))
    }

    /** Pictures already seen, kept by name because a sent image changes its id. */
    private val pictures = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val WorkImage.key get() = "$name:$bytes"

    fun savedPicture(image: WorkImage): ImageBitmap? = pictures.get(image.key)

    suspend fun picture(image: WorkImage, edge: Int): ImageBitmap? {
        if (edge <= ThumbEdge) pictures.get(image.key)?.let { return it }
        val origin = store.link?.origin ?: return null
        return try {
            val socket = withTimeout(15_000) { live.filterNotNull().first() }
            val asset = socket.call("assets.createUrl", JSONObject().put("resource",
                JSONObject().put("_tag", "attachment").put("attachmentId", image.id)))
            val data = WorkRemote(origin, WorkKey()).download(asset.getString("relativeUrl"))
            withContext(Dispatchers.Default) { decodePicture(data, edge)?.asImageBitmap() }
                ?.also { if (edge <= ThumbEdge) pictures.put(image.key, it) }
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
            null
        } catch (_: Exception) {
            null // The tile offers another try.
        }
    }

    private fun photos(key: String, change: (List<WorkPhoto>) -> List<WorkPhoto>) = changes.update {
        val next = change(it.photos[key].orEmpty())
        it.copy(photos = if (next.isEmpty()) it.photos - key else it.photos + (key to next))
    }

    /** Images upload while the message is still being written. */
    fun attach(key: String, sources: List<Uri>) {
        val room = MAX_PHOTOS - state.value.photos[key].orEmpty().size
        for (source in sources.take(room)) {
            val photo = WorkPhoto(id())
            photos(key) { it + photo }
            scope.launch {
                try {
                    val origin = store.link?.origin ?: throw IOException("Disconnected")
                    val (preview, data) = withContext(Dispatchers.IO) {
                        val bytes = app.contentResolver.openInputStream(source)?.use { it.readBytes() }
                        val bitmap = bytes?.let { decodePicture(it, PhotoEdge) } ?: throw IOException("Unreadable image")
                        val data = bitmap.photo()
                        decodePicture(data, ThumbEdge)!!.asImageBitmap() to data
                    }
                    photos(key) { list -> list.map { if (it.key == photo.key) it.copy(preview = preview) else it } }
                    val name = "image-${photo.key.take(8)}.jpg"
                    val slot = run("attachments.createUploadUrl", JSONObject().put("name", name)
                        .put("mimeType", "image/jpeg").put("sizeBytes", data.size))
                    WorkRemote(origin, WorkKey()).upload(slot.getString("relativeUrl"), data, "image/jpeg")
                    val image = WorkImage(slot.getString("attachmentId"), name, "image/jpeg", data.size.toLong())
                    pictures.put(image.key, preview)
                    photos(key) { list -> list.map { if (it.key == photo.key) it.copy(image = image) else it } }
                } catch (error: Exception) {
                    photos(key) { list -> list.filterNot { it.key == photo.key } }
                    if (error is CancellationException && error !is TimeoutCancellationException) throw error
                    changes.update { it.copy(error = R.string.work_photo_failed, reason = (error as? WorkRpcException)?.message?.ifBlank { null }) }
                }
            }
        }
    }

    fun detach(key: String, photo: WorkPhoto) {
        photos(key) { list -> list.filterNot { it.key == photo.key } }
        val image = photo.image ?: return
        val socket = live.value ?: return
        // The server also discards an upload that no message uses.
        scope.launch { runCatching { socket.call("attachments.delete", JSONObject().put("attachmentId", image.id)) } }
    }

    private fun now() = java.time.Instant.now().toString()
    private fun id() = UUID.randomUUID().toString()
    private fun command(type: String, thread: String) =
        JSONObject().put("type", type).put("commandId", id()).put("threadId", thread)

    /**
     * Runs a command once. A lost socket leaves the outcome unknown, so the same command id is sent
     * again after reconnecting and the server ignores it if it already took effect.
     */
    private suspend fun run(tag: String, payload: JSONObject): JSONObject = withTimeout(45_000) {
        while (true) {
            val socket = live.filterNotNull().first()
            try {
                return@withTimeout socket.call(tag, payload)
            } catch (_: IOException) {
                live.first { it !== socket }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private fun act(tag: String, payload: JSONObject, failed: () -> Unit = {}, done: (JSONObject) -> Unit = {}) {
        changes.update { it.copy(error = null, reason = null) }
        scope.launch {
            try {
                done(run(tag, payload))
            } catch (error: WorkRpcException) {
                failed()
                changes.update { it.copy(error = R.string.work_action_failed, reason = error.message?.ifBlank { null }) }
            } catch (_: TimeoutCancellationException) {
                failed()
                changes.update { it.copy(error = R.string.work_action_timeout, reason = null) }
            }
        }
    }

    fun send(queue: Boolean) {
        val thread = state.value.open ?: return
        val text = state.value.drafts[thread]?.trim().orEmpty()
        val photos = state.value.photos[thread].orEmpty()
        val images = photos.mapNotNull(WorkPhoto::image)
        if (images.size < photos.size || text.isEmpty() && images.isEmpty()) return
        val message = id()
        val payload = command("message.dispatch", thread).put("createdBy", "user").put("creationSource", "mobile")
            .put("messageId", message).put("text", text).put("attachments", JSONArray(images.map(WorkImage::json)))
            .put("dispatchMode", JSONObject().put("type", if (queue) "queue_after_active" else "start_immediately"))
        if (!queue) payload.put("deliveryIntent", "auto")
        changes.update {
            it.copy(drafts = it.drafts - thread, photos = it.photos - thread,
                pending = it.pending + WorkPending(thread, message, text, queue, images))
        }
        act(DISPATCH, payload, failed = {
            changes.update { state ->
                val restored = listOfNotNull(text, state.drafts[thread]).joinToString("\n")
                state.copy(pending = state.pending.filterNot { it.message == message }, drafts = state.drafts + (thread to restored),
                    photos = state.photos + (thread to photos + state.photos[thread].orEmpty()))
            }
        })
    }

    fun stop() { state.value.open?.let { act(DISPATCH, command("thread.stop", it)) } }

    fun cancelQueued(run: String) {
        state.value.open?.let { act(DISPATCH, command("queued-run.cancel", it).put("runId", run)) }
    }

    fun decide(request: String, decision: String) = respond(request) { put("decision", decision) }

    fun answer(request: String, answers: Map<String, List<String>>, multiple: Set<String>) = respond(request) {
        val values = JSONObject()
        for ((question, chosen) in answers) values.put(question,
            if (question in multiple) JSONArray(chosen) else chosen.joinToString(", "))
        put("answers", values)
    }

    private fun respond(request: String, fill: JSONObject.() -> Unit) {
        val thread = state.value.open ?: return
        if (request in state.value.responding) return
        changes.update { it.copy(responding = it.responding + request) }
        val finish = { changes.update { it.copy(responding = it.responding - request) } }
        act(DISPATCH, command("runtime-request.respond", thread).put("requestId", request).apply(fill), finish) { finish() }
    }

    fun setModel(selection: WorkSelection) {
        state.value.open?.let { act(DISPATCH, command("thread.model-selection.set", it).put("modelSelection", selection.json())) }
    }

    fun setMode(mode: String) {
        state.value.open?.let { act(DISPATCH, command("thread.runtime-mode.set", it).put("runtimeMode", mode)) }
    }

    fun settle(thread: WorkThread) = act(DISPATCH, command(if (thread.settled) "thread.unsettle" else "thread.settle", thread.id)
        .apply { if (thread.settled) put("reason", "user") })

    fun pin(thread: WorkThread) = act(DISPATCH, command(if (thread.pinned) "thread.unpin" else "thread.pin", thread.id))

    fun launch(project: String, text: String, selection: WorkSelection, mode: String, worktree: Boolean) {
        if (state.value.launching) return
        val photos = state.value.photos[NEW].orEmpty()
        val images = photos.mapNotNull(WorkPhoto::image)
        if (images.size < photos.size || text.isEmpty() && images.isEmpty()) return
        changes.update { it.copy(launching = true) }
        val thread = id()
        val payload = JSONObject().put("commandId", id()).put("creationSource", "mobile").put("threadId", thread)
            .put("projectId", project).put("title", text.lineSequence().first().take(80).ifBlank { images.firstOrNull()?.name.orEmpty() }).put("generateTitle", true)
            .put("modelSelection", selection.json()).put("runtimeMode", mode).put("interactionMode", "default")
            .put("workspaceStrategy", JSONObject().put("type", if (worktree) "worktree" else "root"))
            .put("initialMessage", JSONObject().put("messageId", id()).put("text", text).put("attachments", JSONArray(images.map(WorkImage::json))))
        act("orchestration.launchThread", payload, { changes.update { it.copy(launching = false) } }) {
            changes.update { it.copy(launching = false, drafts = it.drafts - NEW, photos = it.photos - NEW) }
            open(thread)
        }
    }

    fun loadSettled() {
        val before = shell.older ?: return
        if (state.value.loadingOlder) return
        changes.update { it.copy(loadingOlder = true) }
        val finish = { changes.update { it.copy(loadingOlder = false) } }
        act("orchestration.getOlderSettledThreads", JSONObject().put("before", before).put("limit", 30), finish) {
            shell.addOlder(it)
            publishShell(listed = true)
            finish()
        }
    }

    private fun page(thread: String, cursor: String, folded: Boolean, use: (WorkTimeline, JSONObject) -> Unit,
        finish: () -> Unit = {}) {
        val link = state.value.link ?: return
        scope.launch {
            try {
                val remote = WorkRemote(link.origin, WorkKey())
                val result = remote.history(token(remote).value, thread, cursor, folded)
                timelines[thread]?.let { use(it, result); publishChat(it) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                changes.update { it.copy(error = R.string.work_page_failed, reason = null) }
            } finally {
                finish()
            }
        }
    }

    fun loadOlder() {
        val chat = state.value.chat ?: return
        val cursor = chat.cursor ?: return
        if (chat.loadingOlder) return
        fun loading(value: Boolean) = changes.update { state ->
            if (state.chat?.id != chat.id) state else state.copy(chat = state.chat.copy(loadingOlder = value))
        }
        loading(true)
        page(chat.id, cursor, false, WorkTimeline::addOlder) { loading(false) }
    }

    fun expand(row: WorkRow.Steps) {
        val deferred = row.deferred ?: return
        page(state.value.open ?: return, deferred.cursor, true, { timeline, page -> timeline.expand(row.anchor, page) })
    }

    /** Command output stays on the server until someone opens the step. */
    fun loadDetail(item: WorkItem) {
        val thread = state.value.open ?: return
        val socket = live.value ?: return
        scope.launch {
            val full = runCatching {
                socket.call("orchestration.getTurnItem", JSONObject().put("threadId", thread).put("itemId", item.id))
            }.getOrNull()?.optJSONObject("item") ?: return@launch
            timelines[thread]?.let { it.replace(full); publishChat(it) }
        }
    }

    private fun notifyChanges(before: List<WorkThread>, after: List<WorkThread>) {
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val old = before.associateBy(WorkThread::id)
        for (thread in after) {
            val previous = old[thread.id] ?: continue
            val text = when {
                thread.asks && !previous.asks -> R.string.work_needs_you
                thread.failed && !previous.failed -> R.string.work_failed
                previous.busy && !thread.busy && !thread.asks && !thread.failed && thread.completedAt > thread.visitedAt -> R.string.work_finished
                else -> continue
            }
            val manager = app.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "T3 Code", NotificationManager.IMPORTANCE_DEFAULT))
            val intent = PendingIntent.getActivity(app, thread.id.hashCode(),
                Intent(app, NotificationEntryActivity::class.java).putExtra("work", thread.id),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            manager.notify(thread.id, ALERT, Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_code)
                .setContentTitle(thread.title).setContentText(app.getString(text))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(intent).setAutoCancel(true).build())
        }
    }

    companion object {
        const val NEW = "new"
        const val MAX_PHOTOS = 8
        private const val DISPATCH = "orchestration.dispatchCommand"
        private const val RENEW_BEFORE = 5 * 60_000L
        private const val CHANNEL = "work"
        private const val ALERT = 31
    }
}

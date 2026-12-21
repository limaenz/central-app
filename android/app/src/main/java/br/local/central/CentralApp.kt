package br.local.central

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.annotation.StringRes
import java.net.SocketTimeoutException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class Connection { Paused, Connecting, Connected, Unreachable, InvalidPairing }

data class Detail(
    val item: InboxItem,
    val messages: List<Message> = emptyList(),
    val before: String? = null,
    val loading: Boolean = true,
    val cached: Boolean = false,
    @get:StringRes val error: Int? = null,
)
data class ReplyView(
    val itemId: String,
    val result: ReplyResult,
    @get:StringRes val message: Int? = null,
    val draftEdited: Boolean = false,
) {
    val unresolved get() = result.delivery == Delivery.Pending || result.delivery == Delivery.Uncertain
}

data class CentralState(
    val pairing: Paired? = null,
    val editingPairing: Boolean = false,
    val pairingBusy: Boolean = false,
    @get:StringRes val pairingError: Int? = null,
    val connection: Connection = Connection.Paused,
    @get:StringRes val connectionMessage: Int? = null,
    val items: List<InboxItem> = emptyList(),
    val sources: Map<Source, String> = emptyMap(),
    val sourceDetails: Map<Source, SourceDetail> = emptyMap(),
    val capabilities: Set<String> = emptySet(),
    val bindings: Map<Source, String> = emptyMap(),
    val bindingRevision: Int = 0,
    val refreshRevision: Int = 0,
    val refreshing: Boolean = false,
    @get:StringRes val refreshMessage: Int? = null,
    val savedInboxViews: List<SavedInboxView> = emptyList(),
    val checkedAt: Long = 0L,
    val detail: Detail? = null,
    val sending: Boolean = false,
    val reply: ReplyView? = null,
    val drafts: Map<String, String> = emptyMap(),
)

internal const val DraftLimit = 2_000

internal fun CentralState.withDraft(id: String, text: String): CentralState {
    val draft = text.take(DraftLimit).dropLastWhile { it.isHighSurrogate() }
    if (draft == drafts[id].orEmpty()) return this
    val next = if (draft.isEmpty()) drafts - id else drafts + (id to draft)
    val edited = if (reply?.itemId == id && reply.unresolved) reply.copy(draftEdited = true) else reply
    return copy(drafts = next, reply = edited)
}

internal fun CentralState.withReply(id: String, result: ReplyResult, @StringRes message: Int? = null): CentralState {
    // A confirmation can arrive after another edit, even across reconnects.
    val pending = reply?.takeIf { it.itemId == id && it.unresolved }
    val clear = result.delivery == Delivery.Sent && pending?.draftEdited == false
    return copy(sending = false, drafts = if (clear) drafts - id else drafts,
        reply = ReplyView(id, result, message, pending?.draftEdited == true))
}

class CentralApp : Application() {
    lateinit var central: Central
        private set
    override fun onCreate() {
        super.onCreate()
        central = Central(this)
    }
}

class Central(private val app: Application) {
    private val settings = Settings(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val changes = MutableStateFlow(CentralState(
        pairing = settings.pairing(),
        connection = if (settings.enabled) Connection.Connecting else Connection.Paused,
        bindings = settings.sourceBindings,
        savedInboxViews = settings.savedInboxViews,
        reply = settings.pending?.let {
            ReplyView(it.itemId, ReplyResult(Delivery.Uncertain, null), R.string.reply_waiting_confirmation)
        },
    ))
    val state = changes.asStateFlow()

    private var current
        get() = changes.value
        set(value) { changes.value = value }

    private var sync: Job? = null
    private var refresh: Job? = null
    private val inboxSync = Mutex()
    private val chatHistory = ChatHistory()
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val offline = OfflineChats(app.noBackupFilesDir.resolve("teams-v1"), settings::key)
    private var savedTeams: List<InboxItem> = emptyList()
    private var historyId = settings.historyId
    private var foreground = false
    private val wakeSync = Channel<Unit>(Channel.CONFLATED)
    private var recoverAfter = 0L
    private var retries = 0
    private var view: Job? = null
    private var send: Job? = null
    private var notificationItem: Pair<String, String?>? = null
    private var pollingFailures = 0

    init {
        val binding = current.bindings[Source.Teams]
        val id = historyId
        if (id != null && binding != null && current.pairing != null) scope.launch {
            val saved = withContext(disk) { offline.items("$id:$binding") }
            if (historyId == id && current.bindings[Source.Teams] == binding) {
                val items = current.items.withSavedChats(saved, binding)
                if (current.items.isEmpty()) savedTeams = saved else saveIndex(items, binding)
                current = current.copy(items = items)
            }
        }
    }

    private fun clearHistory() {
        chatHistory.clear()
        savedTeams = emptyList()
        if (historyId == null) return
        historyId = null
        settings.historyId = null
        scope.launch(disk) { offline.clear() }
    }

    private fun saveIndex(items: List<InboxItem>, binding: String?) {
        if (binding == null) return
        val next = items.filter { it.source == Source.Teams && it.binding == binding }.take(200)
        if (next == savedTeams) return
        val id = historyId ?: UUID.randomUUID().toString().also {
            settings.historyId = it
            historyId = it
        }
        savedTeams = next
        scope.launch(disk) {
            runCatching { offline.saveItems("$id:$binding", next) }.onFailure {
                scope.launch {
                    if (historyId == id && savedTeams === next) savedTeams = emptyList()
                }
            }
        }
    }

    private fun saveHistory(detail: Detail) {
        val page = chatHistory.remember(detail) ?: return
        val item = detail.item
        val binding = item.binding ?: return
        if (savedTeams.none { it.id == item.id }) {
            saveIndex(listOf(item) + savedTeams, binding)
            current = current.copy(items = current.items.withSavedChats(listOf(item), binding))
        }
        val id = historyId ?: return
        scope.launch(disk) {
            runCatching { offline.savePage("$id:$binding", item, page) }.onFailure {
                scope.launch {
                    if (historyId == id) {
                        chatHistory.retrySave(item)
                        val active = current.detail
                        if (active?.item?.id == item.id) current = current.copy(
                            detail = active.copy(error = R.string.chat_storage_failed))
                    }
                }
            }
        }
    }

    fun onBackground() {
        foreground = false
    }

    fun pair(rawUrl: String, rawCode: String, tailscale: Boolean) {
        if (current.pairingBusy) return
        if (settings.pending != null) {
            current = current.copy(pairingError = R.string.pair_pending_reply)
            return
        }
        val endpoint = try {
            Endpoint.parse(rawUrl, tailscale)
        } catch (error: EndpointInputError) {
            current = current.copy(pairingError = error.reason)
            return
        }
        val code = pairingCode(rawCode)
        if (code == null) {
            current = current.copy(pairingError = R.string.pair_code_required)
            return
        }
        if (tailscale && !hasTailscale()) {
            current = current.copy(pairingError = R.string.pair_tailscale_required)
            return
        }
        current = current.copy(pairingError = null, pairingBusy = true)
        if (tailscale) requestVpn(true)
        scope.launch {
            try {
                val token = pairWithRetry(endpoint, code)
                settings.savePairing(endpoint, token)
                clearHistory()
                stopTasks()
                notificationItem = null
                app.getSystemService(NotificationManager::class.java).cancel(ALERT)
                current = CentralState(pairing = Paired(endpoint, token))
                connect(startVpn = false)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message = if (tailscale && error is java.io.IOException && error !is BridgeError &&
                    error !is javax.net.ssl.SSLException) {
                    R.string.pair_tailscale_network
                } else describe(error)
                current = current.copy(pairingBusy = false, pairingError = message)
            }
        }
    }

    fun resetPairingError() {
        current = current.copy(pairingError = null)
    }

    fun editPairing(editing: Boolean) {
        if (!current.pairingBusy) current = current.copy(editingPairing = editing, pairingError = null)
    }

    fun openTailscale() {
        val launch = app.packageManager.getLaunchIntentForPackage(TAILSCALE)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://tailscale.com/download/android"))
        try {
            app.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: android.content.ActivityNotFoundException) {
            current = current.copy(pairingError = R.string.pair_tailscale_open_error)
        }
    }

    private suspend fun pairWithRetry(endpoint: Endpoint, code: String): String {
        val bridge = Bridge(endpoint)
        repeat(if (endpoint.tailscale) 3 else 1) { attempt ->
            try {
                return bridge.pair(code)
            } catch (error: BridgeError) {
                throw error
            } catch (error: java.io.IOException) {
                if (!endpoint.tailscale || attempt == 2) throw error
                delay(1_000L)
            }
        }
        error("Pareamento indisponível")
    }

    fun connect(startVpn: Boolean = true) {
        val pairing = current.pairing ?: return
        if (current.connection == Connection.InvalidPairing) return
        if (pairing.endpoint.tailscale && !hasTailscale()) {
            current = current.copy(connection = Connection.Unreachable,
                connectionMessage = R.string.pair_tailscale_required)
            return
        }
        if (sync?.isActive == true && current.connection != Connection.Unreachable) return
        pollingFailures = 0
        settings.enabled = true
        current = current.copy(connection = Connection.Connecting, connectionMessage = null)
        if (startVpn && pairing.endpoint.tailscale) requestVpn(true)
        try {
            app.startForegroundService(Intent(app, ConnectionService::class.java))
        } catch (_: IllegalStateException) {
            current = current.copy(connection = Connection.Unreachable,
                connectionMessage = R.string.connection_open_retry)
        }
    }

    fun resumeIfEnabled() {
        foreground = true
        retries = 0
        if (settings.enabled && sync?.isActive != true && current.pairing != null) {
            connect(startVpn = false)
        } else if (settings.enabled) {
            wakeSync.trySend(Unit)
            val active = current.detail
            if (current.connection == Connection.Connected && active != null && !active.loading &&
                active.item.source == Source.Teams && current.sources[Source.Teams] == "ready" && chatHistory.open(active.item).loading) {
                loadHistory(active.item)
            }
        }
    }

    fun disconnect() {
        settings.enabled = false
        stopTasks()
        app.stopService(Intent(app, ConnectionService::class.java))
        val tailscale = current.pairing?.endpoint?.tailscale == true && hasTailscale()
        if (tailscale) requestVpn(false)
        app.getSystemService(NotificationManager::class.java).cancelAll()
        notificationItem = null
        val detail = current.detail?.copy(loading = false)
        val paused = settings.pending?.let {
            current.withReply(it.itemId, ReplyResult(Delivery.Uncertain, null), R.string.reply_check_after_reconnect)
        } ?: current
        val message = if (tailscale) R.string.connection_vpn_paused else null
        current = paused.copy(connection = Connection.Paused, connectionMessage = message,
            detail = detail, sending = false,
            refreshing = false, refreshMessage = null)
    }

    fun forget() {
        disconnect()
        clearHistory()
        settings.erasePairing()
        current = CentralState()
    }

    fun onServiceStart() {
        if (!settings.enabled || sync?.isActive == true) return
        val pairing = current.pairing ?: return
        val bridge = Bridge(pairing.endpoint, pairing.token)
        sync = scope.launch {
            while (isActive && settings.enabled && current.pairing == pairing) {
                try {
                    syncInbox(pairing, bridge)
                    if (!settings.enabled) break
                    try { checkReply(bridge) } catch (error: CancellationException) { throw error }
                    catch (_: Exception) { /* The original operation stays pending for a later check. */ }
                    pollingFailures = 0
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (!settings.enabled) break
                    if (error is BridgeError && error.status == 401) {
                        invalidatePairing()
                        break
                    }
                    val delayDuringTailscaleStartup = current.connection == Connection.Connecting &&
                        current.pairing?.endpoint?.tailscale == true && pollingFailures++ < 1
                    if (!delayDuringTailscaleStartup) {
                        current = current.copy(connection = Connection.Unreachable,
                            connectionMessage = describe(error))
                    }
                }
                val interval = when {
                    current.connection == Connection.Connecting -> 2_000L
                    !foreground && current.connection == Connection.Unreachable -> 60_000L
                    !foreground && current.reply?.unresolved != true -> 20_000L
                    else -> 8_000L
                }
                withTimeoutOrNull(interval) { wakeSync.receive() }
            }
        }
    }

    fun refreshSources(source: Source?) {
        val pairing = current.pairing ?: return
        if (current.refreshing || current.connection != Connection.Connected || "refresh" !in current.capabilities) return
        val bindings = current.bindings
        val bindingRevision = current.bindingRevision
        val bridge = Bridge(pairing.endpoint, pairing.token)
        current = current.copy(refreshing = true, refreshMessage = null)
        refresh = scope.launch {
            try {
                val results = bridge.refresh(source, bindings)
                syncInbox(pairing, bridge)
                if (settings.enabled && current.pairing == pairing && current.bindingRevision == bindingRevision) {
                    val message = when {
                        results.values.all { it } -> R.string.inbox_refresh_success
                        results.values.any { it } -> R.string.inbox_refresh_partial
                        else -> R.string.inbox_refresh_failed
                    }
                    current = current.copy(refreshRevision = current.refreshRevision + 1, refreshMessage = message)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (current.pairing == pairing && current.bindingRevision == bindingRevision) {
                    current = current.copy(refreshMessage = R.string.inbox_refresh_failed)
                }
            } finally {
                if (isActive && current.pairing == pairing) current = current.copy(refreshing = false)
            }
        }
    }

    private suspend fun syncInbox(pairing: Paired, bridge: Bridge) = inboxSync.withLock {
        if (!settings.enabled || current.pairing != pairing) return@withLock
        val page = bridge.inbox(settings.cursor)
        if (settings.enabled && current.pairing == pairing) acceptPage(page)
    }

    fun onServiceStop() {
        sync?.cancel()
        sync = null
        if (settings.enabled && current.connection != Connection.InvalidPairing) {
            current = current.copy(connection = Connection.Unreachable,
                connectionMessage = R.string.connection_interrupted)
        }
    }

    private fun invalidatePairing() {
        settings.enabled = false
        stopTasks()
        clearHistory()
        notificationItem = null
        current = current.copy(connection = Connection.InvalidPairing, items = emptyList(), detail = null,
            sending = false, refreshing = false, drafts = emptyMap(), bindingRevision = current.bindingRevision + 1,
            connectionMessage = R.string.connection_pairing_expired)
        app.stopService(Intent(app, ConnectionService::class.java))
    }

    private fun acceptPage(page: InboxPage) {
        val previous = current
        val previousBindings = settings.sourceBindings
        val observedBindings = page.sourceDetails.mapNotNull { (source, detail) ->
            detail.binding?.let { source to it }
        }.toMap()
        val mergedBindings = previousBindings + observedBindings
        val bindingChanged = observedBindings.any { (source, value) ->
            previousBindings[source]?.let { it != value } ?: settings.hasSynced
        }
        if (mergedBindings != previousBindings) settings.sourceBindings = mergedBindings
        if (mergedBindings[Source.Teams] != previousBindings[Source.Teams] ||
            page.sources[Source.Teams] == "signed_out") clearHistory()
        if (bindingChanged) {
            view?.cancel()
            send?.cancel()
            notificationItem = null
            settings.pending = null
            settings.savedInboxViews = emptyList()
            app.getSystemService(NotificationManager::class.java).cancel(ALERT)
            current = current.copy(detail = null, sending = false, reply = null, drafts = emptyMap(),
                savedInboxViews = emptyList(), bindingRevision = current.bindingRevision + 1, refreshMessage = null)
        } else if (current.detail?.item?.source?.let { page.sources[it] == "signed_out" } == true) {
            close()
        }
        val inboxItems = page.items.filter { item ->
            item.binding == mergedBindings[item.source] && page.sources[item.source] != "signed_out"
        }
        val teamsBinding = mergedBindings[Source.Teams]
        val items = inboxItems.withSavedChats(savedTeams, teamsBinding)
        if (page.sources[Source.Teams] != "signed_out") saveIndex(items, teamsBinding)
        current = current.copy(connection = Connection.Connected, connectionMessage = null,
            items = items, sources = page.sources, sourceDetails = page.sourceDetails,
            capabilities = page.capabilities, bindings = mergedBindings, checkedAt = System.currentTimeMillis())
        if (!bindingChanged && settings.hasSynced && (page.teams > 0 || page.outlook > 0)) {
            val item = inboxItems.find { it.id == page.itemId && it.binding == page.itemBinding }
            if (item == null || current.detail?.item?.id != item.id) {
                sendNotification(page, item)
            }
        }
        if (!settings.hasSynced || settings.cursor != page.cursor) settings.saveProgress(page.cursor)
        notificationItem?.let { (id, binding) ->
            notificationItem = null
            inboxItems.find { it.id == id && it.binding == binding }?.let(::open)
        }
        val active = current.detail
        if (active != null && active.item.source == Source.Teams) {
            val item = inboxItems.find { it.id == active.item.id && it.binding == active.item.binding } ?: active.item
            if (!foreground || active.loading) return
            if (item != active.item) current = current.copy(detail = active.copy(item = item))
            if (page.sources[Source.Teams] in setOf("stale", "unavailable") && teamsBinding != null &&
                "refresh" in page.capabilities && !current.refreshing && SystemClock.elapsedRealtime() >= recoverAfter) {
                recoverAfter = SystemClock.elapsedRealtime() + 60_000L
                refreshSources(Source.Teams)
            } else if (active.needsSync(previous, page)) {
                retries = 0
                loadHistory(item)
            } else if (active.error == R.string.chat_sync_paused && page.sources[Source.Teams] == "ready" &&
                retries < 2 && inboxItems.any { it.id == item.id }) {
                retries++
                loadHistory(item)
            }
        } else if (active != null && !active.loading && previous.connection != Connection.Connected &&
            active.error == R.string.connection_needed) {
            loadHistory(active.item)
        }
    }

    fun showNotificationItem(id: String, binding: String?) {
        val item = current.items.find { it.id == id && it.binding == binding }
        if (item != null) open(item) else notificationItem = id to binding
    }

    fun open(item: InboxItem) {
        val knownBinding = settings.sourceBindings[item.source]
        if (current.connection == Connection.InvalidPairing || current.sources[item.source] == "signed_out" ||
            item.binding != knownBinding) return
        view?.cancel()
        retries = 0
        val detail = chatHistory.open(item)
        current = current.copy(detail = detail)
        val id = historyId
        if (item.source == Source.Teams && !detail.cached && id != null && item.binding != null) {
            view = scope.launch {
                val page = withContext(disk) { offline.page("$id:${item.binding}", item) }
                if (id != historyId || current.detail?.item != item) return@launch
                if (page != null) {
                    val local = detail.copy(messages = page.messages, before = page.before, cached = true)
                    chatHistory.remember(local, fromDisk = true)
                    current = current.copy(detail = local)
                }
                loadHistory(item)
            }
        } else if (detail.loading) loadHistory(item)
    }

    fun close() {
        view?.cancel()
        current = current.copy(detail = null)
    }

    fun saveInboxView(name: String, filters: InboxFilters) {
        val key = name.trim().take(50)
        if (key.isEmpty() || current.pairing == null) return
        val views = current.savedInboxViews.filterNot { it.name.equals(key, ignoreCase = true) }
            .plus(SavedInboxView(key, filters)).takeLast(20)
        settings.savedInboxViews = views
        current = current.copy(savedInboxViews = views)
    }

    fun removeInboxView(name: String) {
        val views = current.savedInboxViews.filterNot { it.name == name }
        settings.savedInboxViews = views
        current = current.copy(savedInboxViews = views)
    }

    fun loadOlder() {
        val details = current.detail ?: return
        val before = details.before ?: return
        if (!details.loading) loadHistory(details.item, before = before)
    }

    fun retryHistory() {
        val details = current.detail ?: return
        if (details.loading || current.refreshing) return
        val source = details.item.source
        when {
            current.connection != Connection.Connected -> connect()
            source == Source.Teams && current.sources[source] != "ready" &&
                "refresh" in current.capabilities -> refreshSources(source)
            else -> loadHistory(details.item)
        }
    }

    private fun loadHistory(item: InboxItem, before: String? = null) {
        val details = current.detail ?: return
        val pairing = current.pairing ?: return
        val teams = item.source == Source.Teams
        view?.cancel()
        if (current.connection != Connection.Connected || teams && current.sources[item.source] != "ready") {
            current = current.copy(detail = details.copy(loading = false,
                error = if (teams) R.string.chat_sync_paused else R.string.connection_needed))
            return
        }
        current = current.copy(detail = details.copy(loading = true, error = null))
        view = scope.launch {
            try {
                val page = Bridge(pairing.endpoint, pairing.token).history(item.id, before, item.binding)
                val active = current.detail?.takeIf { it.item.id == item.id && it.item.binding == item.binding }
                    ?: return@launch
                val loaded = active.withPage(page, older = before != null)
                retries = 0
                saveHistory(loaded)
                current = current.copy(detail = loaded)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val active = current.detail?.takeIf { it.item.id == item.id && it.item.binding == item.binding }
                    ?: return@launch
                if (error is BridgeError && error.status == 401) {
                    invalidatePairing()
                    return@launch
                }
                if (error is BridgeError && error.code == "binding_changed") {
                    clearHistory()
                    close()
                    return@launch
                }
                val temporary = when (error) {
                    is BridgeError -> error.code == "browser_unavailable" ||
                        (error.code == "item_unknown" && active.messages.isNotEmpty())
                    is javax.net.ssl.SSLException -> false
                    else -> error is java.io.IOException
                }
                val reason = if (teams && temporary) R.string.chat_sync_paused else describe(error)
                current = current.copy(detail = active.copy(loading = false, error = reason))
            }
        }
    }

    fun draft(item: InboxItem, text: String) {
        current = current.withDraft(item.id, text)
    }

    fun sendReply(item: InboxItem) {
        val pairing = current.pairing ?: return
        if (item.source != Source.Teams || current.connection != Connection.Connected || current.pairingBusy ||
            current.sending || settings.pending != null) return
        val knownBinding = settings.sourceBindings[item.source]
        if (knownBinding != null && item.binding != knownBinding) return
        val text = current.drafts[item.id]?.trim().orEmpty()
        if (text.isEmpty()) return
        val request = StoredReply(item.id, UUID.randomUUID().toString())
        settings.pending = request
        current = current.copy(sending = true, reply = ReplyView(item.id, ReplyResult(Delivery.Pending, null)))
        send = scope.launch {
            try {
                val result = Bridge(pairing.endpoint, pairing.token).reply(item.id, text, request.requestId, item.binding)
                applyReply(request, result)
            } catch (error: CancellationException) {
                throw error
            } catch (error: BridgeError) {
                if (error.status in setOf(400, 401, 403, 404, 409, 422)) {
                    applyReply(request, ReplyResult(Delivery.Failed, null), describe(error))
                } else {
                    applyReply(request, ReplyResult(Delivery.Uncertain, null), R.string.reply_checking)
                }
            } catch (_: Exception) {
                applyReply(request, ReplyResult(Delivery.Uncertain, null), R.string.reply_checking)
            }
        }
    }

    private suspend fun checkReply(bridge: Bridge) {
        val pending = settings.pending ?: return
        if (send?.isActive == true) return
        val result = try {
            bridge.status(pending.requestId)
        } catch (error: BridgeError) {
            if (error.status != 404) throw error
            ReplyResult(Delivery.Uncertain, null)
        }
        applyReply(pending, result)
    }

    private fun applyReply(pending: StoredReply, result: ReplyResult, @StringRes message: Int? = null) {
        if (settings.pending != pending) return
        if (result.delivery == Delivery.Sent || result.delivery == Delivery.Failed) {
            settings.pending = null
        }
        current = current.withReply(pending.itemId, result, message)
        if (result.delivery == Delivery.Sent) {
            current.detail?.item?.takeIf { it.id == pending.itemId }?.let { loadHistory(it) }
        }
    }

    fun dismissUncertain(itemId: String) {
        if (current.reply?.itemId != itemId || current.reply?.result?.delivery != Delivery.Uncertain) return
        if (settings.pending?.itemId != itemId) return
        settings.pending = null
        current = current.copy(reply = null)
    }

    private fun stopTasks() {
        sync?.cancel()
        sync = null
        refresh?.cancel()
        refresh = null
        view?.cancel()
        view = null
        send?.cancel()
        send = null
    }

    private fun requestVpn(connect: Boolean) {
        val action = if (connect) "com.tailscale.ipn.CONNECT_VPN" else "com.tailscale.ipn.DISCONNECT_VPN"
        app.sendBroadcast(Intent(action).setPackage(TAILSCALE))
    }

    private fun hasTailscale() = try {
        app.packageManager.getApplicationInfo(TAILSCALE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun sendNotification(page: InboxPage, item: InboxItem?) {
        if (!settings.enabled) return
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return
        val counts = buildList {
            if (page.teams > 0) add(app.getString(R.string.notification_teams_count, page.teams))
            if (page.outlook > 0) add(app.getString(R.string.notification_outlook_count, page.outlook))
        }.joinToString(" · ")
        val launch = Intent(app, NotificationEntryActivity::class.java).apply {
            item?.let { putExtra("item", it.id); putExtra("binding", it.binding) }
        }
        val pendingIntent = PendingIntent.getActivity(app, ALERT, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(app, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(app.getString(R.string.notification_activity))
            .setContentText(counts)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        app.getSystemService(NotificationManager::class.java).notify(ALERT, notification)
    }

    companion object {
        private const val TAILSCALE = "com.tailscale.ipn"
        private const val ALERT = 21
        const val ALERT_CHANNEL = "activity"
        const val CONNECTION_CHANNEL = "connection"
    }
}

@StringRes
private fun describe(error: Exception): Int = when (error) {
    is BridgeError -> when (error.code) {
        "invalid_code" -> R.string.pair_code_invalid
        "unauthorized" -> R.string.error_authorization
        "browser_unavailable" -> R.string.error_browser_unavailable
        "item_unknown" -> R.string.error_item_unknown
        "binding_changed" -> R.string.inbox_binding_changed
        "reply_conflict" -> R.string.error_reply_conflict
        "read_only" -> R.string.error_outlook_read_only
        else -> when (error.status) {
            401 -> R.string.error_authorization
            429 -> R.string.error_rate_limit
            else -> R.string.error_computer_rejected
        }
    }
    is SocketTimeoutException -> R.string.error_computer_timeout
    is javax.net.ssl.SSLException -> R.string.error_computer_https
    else -> R.string.error_communication
}

class ConnectionService : Service() {
    private val central: Central get() = (application as CentralApp).central

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        showConnectionNotification()
        central.onServiceStart()
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        showConnectionNotification()
    }

    private fun showConnectionNotification() {
        createChannels()
        val launch = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        startForeground(20, Notification.Builder(this, Central.CONNECTION_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_connection))
            .setContentIntent(launch)
            .setOngoing(true)
            .build())
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        central.onServiceStop()
        super.onDestroy()
    }

    private fun createChannels() {
        getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(Central.ALERT_CHANNEL, getString(R.string.notification_activity_channel), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(Central.CONNECTION_CHANNEL, getString(R.string.notification_connection_channel), NotificationManager.IMPORTANCE_LOW),
        ))
    }
}

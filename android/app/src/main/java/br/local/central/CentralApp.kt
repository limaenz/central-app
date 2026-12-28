package br.local.central

import android.net.Network
import android.net.ConnectivityManager
import android.Manifest
import android.app.Activity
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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
    val monitored: Boolean = false,
    val syncedAt: Long = 0L,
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
    val power: Power = Power.Off,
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
    val hiddenServices: Set<AppService> = emptySet(),
) {
    /** The mail and chat services this person uses. */
    val services: List<Source> get() = Source.entries.filter { source -> hiddenServices.none { it.source == source } }
}

/** One of the two sources always stays, so a paired inbox never ends up without content. */
internal fun Set<AppService>.toggled(service: AppService): Set<AppService> = when {
    service in this -> this - service
    service.source != null && any { it.source != null } -> this
    else -> this + service
}

internal const val DraftLimit = 2_000

internal fun String.ellipsis(limit: Int): String =
    if (length <= limit) this else take(limit).dropLastWhile { it.isHighSurrogate() }.trimEnd() + "…"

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
        bindings = settings.sourceBindings,
        savedInboxViews = settings.savedInboxViews,
        hiddenServices = settings.hiddenServices,
        reply = settings.pending?.let {
            ReplyView(it.itemId, ReplyResult(Delivery.Uncertain, null), R.string.reply_waiting_confirmation)
        },
    ))
    val state = changes.asStateFlow()

    internal val lock = AppLock(app, settings)

    /** The person turned the connection on. The copy on disk only tells a service that Android restarts what it was doing. */
    private var enabled = false
        set(value) {
            field = value
            if (settings.enabled != value) settings.enabled = value
        }

    /** T3 Code keeps its own server, credential and connection, and follows the same switch. */
    internal val work = Work(app, settings, {
        changes.value.run { power != Power.Off && AppService.Code !in hiddenServices }
    }) {
        enabled && changes.value.pairing != null
    }

    private var current
        get() = changes.value
        set(value) { changes.value = value }

    private var starting: Job? = null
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
    private val recovery = SourceRecovery()
    private var probeAfter = 0L
    private var retries = 0
    private var view: Job? = null
    private var send: Job? = null
    private var notificationItem: Pair<String, String?>? = null
    private var pollingFailures = 0

    init {
        // With nothing paired there is nothing to turn on, and the person needs the pairing screens.
        if (current.pairing == null && work.state.value.link == null) current = current.copy(power = Power.On)
        // A network that comes back is worth a try right away, not at the end of the wait.
        app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wakeSync.trySend(Unit)
                work.onNetwork()
            }
        })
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

    internal fun toggleService(service: AppService) {
        val hidden = current.hiddenServices.toggled(service)
        if (hidden == current.hiddenServices) return
        settings.hiddenServices = hidden
        current = current.copy(hiddenServices = hidden)
        if (service == AppService.Code) work.onVisibility()
    }

    fun showWork(thread: String) {
        close()
        work.openFromNotification(thread)
    }

    fun onBackground() {
        foreground = false
        work.onBackground()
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
                current = CentralState(Power.On, Paired(endpoint, token), hiddenServices = current.hiddenServices)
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

    /** The one button. It opens every connection, and the app appears when they are ready. */
    fun start() {
        if (current.power != Power.Off) return
        current = current.copy(power = Power.Starting, connectionMessage = null)
        connect()
        work.onVisibility()
        starting = scope.launch {
            // A server that takes long keeps trying behind the app, where the saved chats can be read.
            val network = app.getSystemService(ConnectivityManager::class.java).activeNetwork != null
            withTimeoutOrNull(if (network) 12_000 else 800) { combine(state, work.state, ::settled).first { it } }
            current = current.copy(power = Power.On)
        }
    }

    /** Android restarted the service of a connection the person had left on. A phone restart does not come here. */
    fun resume(): Boolean {
        if (!settings.enabled || current.pairing == null) return false
        if (!enabled) {
            enabled = true
            lock.close()
            current = current.copy(power = Power.On, connection = Connection.Connecting, connectionMessage = null)
        }
        return true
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
        enabled = true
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
        work.onForeground()
        if (current.power == Power.Off) {
            app.getSystemService(NotificationManager::class.java).cancelAll()
            return
        }
        retries = 0
        if (enabled && sync?.isActive != true && current.pairing != null) {
            connect(startVpn = false)
        } else if (enabled) {
            wakeSync.trySend(Unit)
            val active = current.detail
            if (current.connection == Connection.Connected && active != null && !active.loading &&
                active.item.source == Source.Teams && current.sources[Source.Teams] == "ready" && chatHistory.open(active.item).loading) {
                loadHistory(active.item)
            }
        }
    }

    /** Turns everything off, T3 Code included. */
    fun disconnect() {
        starting?.cancel()
        pause()
        current = current.copy(power = Power.Off)
        work.onVisibility()
    }

    private fun pause() {
        enabled = false
        stopTasks()
        app.stopService(Intent(app, ConnectionService::class.java))
        val tailscale = current.pairing?.endpoint?.tailscale == true && hasTailscale()
        if (tailscale) requestVpn(false)
        app.getSystemService(NotificationManager::class.java).cancel(ALERT)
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
        pause()
        clearHistory()
        settings.erasePairing()
        current = CentralState(Power.On, hiddenServices = current.hiddenServices)
    }

    fun onServiceStart() {
        work.onService()
        if (!enabled || sync?.isActive == true) return
        val pairing = current.pairing ?: return
        val bridge = Bridge(pairing.endpoint, pairing.token)
        sync = scope.launch {
            while (isActive && enabled && current.pairing == pairing) {
                try {
                    syncInbox(pairing, bridge)
                    if (!enabled) break
                    try { checkReply(bridge) } catch (error: CancellationException) { throw error }
                    catch (_: Exception) { /* The original operation stays pending for a later check. */ }
                    pollingFailures = 0
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (!enabled) break
                    if (error is BridgeError && error.status == 401) {
                        invalidatePairing()
                        break
                    }
                    val delayDuringTailscaleStartup = current.connection == Connection.Connecting &&
                        current.pairing?.endpoint?.tailscale == true && pollingFailures == 0
                    if (delayDuringTailscaleStartup) pollingFailures++ else {
                        current = current.copy(connection = Connection.Unreachable,
                            connectionMessage = describe(error))
                    }
                }
                val interval = when {
                    current.connection == Connection.Connecting || current.power == Power.Starting -> 2_000L
                    current.connection == Connection.Unreachable -> {
                        pollingFailures = minOf(pollingFailures + 1, 5)
                        minOf(if (foreground) 4_000L else 16_000L, 500L shl pollingFailures)
                    }
                    !foreground && current.reply?.unresolved != true -> 20_000L
                    else -> 8_000L
                }
                if (current.connection == Connection.Connected && interval >= 8_000L) {
                    bridge.awaitChange(wakeSync, (interval / 1000).toInt())
                } else withTimeoutOrNull(interval) { wakeSync.receive() }
            }
        }
    }

    fun refreshSources(source: Source?, automatic: Boolean = false) {
        val pairing = current.pairing ?: return
        if (current.refreshing || refresh?.isActive == true || current.connection != Connection.Connected || "refresh" !in current.capabilities) return
        val bindings = current.bindings
        val bindingRevision = current.bindingRevision
        val bridge = Bridge(pairing.endpoint, pairing.token)
        if (!automatic) current = current.copy(refreshing = true, refreshMessage = null)
        refresh = scope.launch {
            try {
                val results = bridge.refresh(source, bindings, automatic)
                syncInbox(pairing, bridge)
                if (!automatic && enabled && current.pairing == pairing && current.bindingRevision == bindingRevision) {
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
                if (!automatic && current.pairing == pairing && current.bindingRevision == bindingRevision) {
                    current = current.copy(refreshMessage = R.string.inbox_refresh_failed)
                }
            } finally {
                if (isActive && current.pairing == pairing) current = current.copy(refreshing = false)
            }
        }
    }

    private suspend fun syncInbox(pairing: Paired, bridge: Bridge) = inboxSync.withLock {
        if (!enabled || current.pairing != pairing) return@withLock
        val page = bridge.inbox(settings.cursor)
        if (enabled && current.pairing == pairing) acceptPage(page)
    }

    fun onServiceStop() {
        sync?.cancel()
        sync = null
        if (enabled && current.connection != Connection.InvalidPairing) {
            current = current.copy(connection = Connection.Unreachable,
                connectionMessage = R.string.connection_interrupted)
        }
    }

    private fun invalidatePairing() {
        enabled = false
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
            refreshMessage = current.refreshMessage?.takeUnless { current.services.all { page.sources[it] == "ready" } },
            capabilities = page.capabilities, bindings = mergedBindings, checkedAt = System.currentTimeMillis())
        // What arrived while the app was off is already on the screen that opens now.
        if (current.power == Power.On && !bindingChanged && settings.hasSynced && page.newIn(current.services).isNotEmpty()) {
            val item = inboxItems.find { it.id == page.itemId && it.binding == page.itemBinding && it.source in current.services }
            if (!foreground || item == null || current.detail?.item?.id != item.id) {
                sendNotification(page, item)
            }
        }
        if (!settings.hasSynced || settings.cursor != page.cursor) settings.saveProgress(page.cursor)
        notificationItem?.let { (id, binding) ->
            notificationItem = null
            inboxItems.find { it.id == id && it.binding == binding }?.let(::open)
        }
        val active = current.detail
        if (refresh?.isActive != true && view?.isActive != true && !current.sending &&
            current.reply?.unresolved != true && !bindingChanged) {
            recovery.next(page.copy(sourceDetails = page.sourceDetails.filterKeys { it in current.services }),
                active?.item?.source?.takeIf { foreground }, SystemClock.elapsedRealtime())?.let {
                refreshSources(it, automatic = true)
            }
        }
        if (active != null) {
            val item = inboxItems.find { it.id == active.item.id && it.binding == active.item.binding } ?: active.item
            if (!foreground || current.sending) return
            if (active.loading || view?.isActive == true) {
                // A response in flight can predate a second arrival. Recheck once after it finishes.
                if (item != active.item) view?.invokeOnCompletion { wakeSync.trySend(Unit) }
                return
            }
            if (item != active.item) current = current.copy(detail = active.copy(item = item))
            if (active.needsSync(previous, page)) {
                retries = 0
                loadHistory(item)
            } else if (item.source == Source.Outlook) {
                if (active.error == R.string.connection_needed && previous.connection != Connection.Connected) loadHistory(item)
            } else if (active.error == R.string.chat_sync_paused && page.sources[Source.Teams] == "ready" &&
                (retries < 2 || SystemClock.elapsedRealtime() >= probeAfter) &&
                inboxItems.any { it.id == item.id && it.binding == item.binding }) {
                retries++
                loadHistory(item)
            } else if (active.monitored && active.error == null && page.sources[Source.Teams] == "ready" &&
                !current.refreshing && SystemClock.elapsedRealtime() >= probeAfter) {
                // Reuse the foreground inbox tick. An unchanged tail costs no message payload.
                val latest = active.messages.lastOrNull() ?: return
                loadHistory(item, probe = latest.id)
            }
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
        } else loadHistory(item)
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

    private fun loadHistory(item: InboxItem, before: String? = null, probe: String? = null) {
        val details = current.detail ?: return
        val pairing = current.pairing ?: return
        val teams = item.source == Source.Teams
        view?.cancel()
        if (current.connection != Connection.Connected || teams && current.sources[item.source] != "ready") {
            current = current.copy(detail = details.copy(loading = false,
                error = if (teams) R.string.chat_sync_paused else R.string.connection_needed))
            return
        }
        if (probe == null) current = current.copy(detail = details.copy(loading = true, error = null))
        probeAfter = SystemClock.elapsedRealtime() + if (retries >= 2) 120_000L else 8_000L
        view = scope.launch {
            try {
                val page = Bridge(pairing.endpoint, pairing.token).history(item.id, before, item.binding, probe)
                val active = current.detail?.takeIf { it.item.id == item.id && it.item.binding == item.binding }
                    ?: return@launch
                if (probe != null && page.messages.isEmpty()) {
                    if (page.monitored && active.messages.lastOrNull()?.id == probe) {
                        current = current.copy(detail = active.copy(cached = false, syncedAt = System.currentTimeMillis()))
                    }
                    return@launch
                }
                val loaded = active.withPage(page, older = before != null).let {
                    if (before != null || it.cached || page.messages.isEmpty()) it else it.copy(syncedAt = System.currentTimeMillis())
                }
                retries = 0
                probeAfter = SystemClock.elapsedRealtime() + 8_000L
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
                if (probe != null) {
                    current = current.copy(detail = active.copy(cached = true))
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

    // Only the viewer owns the larger bitmap. Never save it in the offline history.
    suspend fun imageDetail(item: InboxItem, message: Message, index: Int, edge: Int): String? {
        val pairing = current.pairing ?: return null
        val binding = item.binding ?: return null
        fun stillOpen() = current.pairing == pairing && current.connection == Connection.Connected &&
            current.sources[Source.Teams] == "ready" && current.detail?.let { detail ->
                detail.item.id == item.id && detail.item.binding == binding &&
                    detail.messages.any { it.id == message.id && it.images == message.images }
            } == true
        if (!message.expandable || item.source != Source.Teams || current.sending || !stillOpen()) return null
        return try {
            val data = Bridge(pairing.endpoint, pairing.token).image(item.id, binding, message.id, index, edge)
            data?.takeIf { stillOpen() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // A switched tab or offline bridge leaves the existing preview usable.
        }
    }

    fun draft(item: InboxItem, text: String) {
        current = current.withDraft(item.id, text)
    }

    /** The only way to write in Teams. The person sees who receives what, and proves who they are. */
    fun sendReply(activity: Activity, item: InboxItem) {
        val text = current.drafts[item.id]?.trim().orEmpty()
        if (text.isEmpty() || current.sending || settings.pending != null) return
        lock.verify(activity, activity.getString(R.string.reply_confirm, item.title), text.ellipsis(300)) { deliver(item, text) }
    }

    private fun deliver(item: InboxItem, text: String) {
        val pairing = current.pairing ?: return
        if (item.source != Source.Teams || current.connection != Connection.Connected || current.pairingBusy ||
            current.sending || settings.pending != null) return
        val knownBinding = settings.sourceBindings[item.source]
        if (knownBinding != null && item.binding != knownBinding) return
        // What leaves is what was approved.
        if (current.drafts[item.id]?.trim() != text) return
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
        recovery.clear()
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
        if (!enabled) return
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return
        val counts = page.newIn(current.services).map { (source, count) ->
            app.getString(if (source == Source.Teams) R.string.notification_teams_count
                else R.string.notification_outlook_count, count)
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
            // The private network answers, but nothing listens behind it.
            502, 503, 504 -> R.string.error_bridge_off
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
        if (intent?.action == OFF) {
            central.disconnect()
            return START_NOT_STICKY
        }
        if (intent == null && !central.resume()) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Android may refuse a service it restarts by itself. The app then waits for the next opening.
        if (runCatching(::showConnectionNotification).isFailure) {
            stopSelf()
            return START_NOT_STICKY
        }
        central.onServiceStart()
        // After a crash or a lack of memory a connection left on comes back alone.
        return START_STICKY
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
            .addAction(Notification.Action.Builder(null, getString(R.string.disconnect), PendingIntent.getService(this, 2,
                Intent(this, ConnectionService::class.java).setAction(OFF), PendingIntent.FLAG_IMMUTABLE)).build())
            .build())
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private companion object { const val OFF = "off" }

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

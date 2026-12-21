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
import android.os.Build
import android.os.IBinder
import java.net.SocketTimeoutException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class Connection { Paused, Connecting, Connected, Unreachable, InvalidPairing }

data class Detail(
    val item: InboxItem,
    val messages: List<Message> = emptyList(),
    val before: String? = null,
    val loading: Boolean = true,
    val error: String? = null,
)
data class ReplyView(val itemId: String, val result: ReplyResult)

data class CentralState(
    val pairing: Paired? = null,
    val pairingBusy: Boolean = false,
    val pairingError: String? = null,
    val connection: Connection = Connection.Paused,
    val connectionMessage: String? = null,
    val items: List<InboxItem> = emptyList(),
    val sources: Map<Source, String> = emptyMap(),
    val checkedAt: Long = 0L,
    val detail: Detail? = null,
    val sending: Boolean = false,
    val reply: ReplyView? = null,
    val drafts: Map<String, String> = emptyMap(),
)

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
        reply = settings.pending?.let {
            ReplyView(it.itemId, ReplyResult(Delivery.Uncertain, "Aguardando confirmação do Fedora."))
        },
    ))
    val state = changes.asStateFlow()

    private var current
        get() = changes.value
        set(value) { changes.value = value }

    private var sync: Job? = null
    private var view: Job? = null
    private var send: Job? = null
    private var notificationItem: String? = null
    private var firstPollOfConnection = true
    private var pollingFailures = 0

    fun pair(rawUrl: String, rawCode: String, tailscale: Boolean) {
        if (current.pairingBusy) return
        val endpoint = try {
            Endpoint.parse(rawUrl, tailscale)
        } catch (error: IllegalArgumentException) {
            current = current.copy(pairingError = error.message)
            return
        }
        val code = pairingCode(rawCode)
        if (code == null) {
            current = current.copy(pairingError = "Informe os oito dígitos do código exibido no Fedora.")
            return
        }
        if (tailscale && !hasTailscale()) {
            current = current.copy(pairingError = "Instale e configure o Tailscale neste Android.")
            return
        }
        current = current.copy(pairingError = null, pairingBusy = true)
        if (tailscale) requestVpn(true)
        scope.launch {
            try {
                val token = pairWithRetry(endpoint, code)
                settings.savePairing(endpoint, token)
                current = CentralState(pairing = Paired(endpoint, token))
                connect(startVpn = false)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                current = current.copy(pairingBusy = false, pairingError = describe(error))
            }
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
                connectionMessage = "Instale e configure o Tailscale neste Android.")
            return
        }
        if (sync?.isActive == true && current.connection != Connection.Unreachable) return
        firstPollOfConnection = true
        pollingFailures = 0
        settings.enabled = true
        current = current.copy(connection = Connection.Connecting, connectionMessage = null)
        if (startVpn && pairing.endpoint.tailscale) requestVpn(true)
        try {
            app.startForegroundService(Intent(app, ConnectionService::class.java))
        } catch (_: IllegalStateException) {
            current = current.copy(connection = Connection.Unreachable,
                connectionMessage = "Abra a central e tente conectar novamente.")
        }
    }

    fun resumeIfEnabled() {
        if (settings.enabled && sync?.isActive != true && current.pairing != null) {
            connect(startVpn = false)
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
        val unresolved = settings.pending?.let {
            ReplyView(it.itemId, ReplyResult(Delivery.Uncertain, "A confirmação será consultada ao reconectar."))
        }
        val message = if (tailscale) "Desconexão solicitada ao Tailscale. A Central está pausada." else null
        current = current.copy(connection = Connection.Paused, connectionMessage = message,
            detail = detail, sending = false, reply = unresolved ?: current.reply)
    }

    fun forget() {
        disconnect()
        settings.erasePairing()
        current = CentralState()
    }

    fun onServiceStart() {
        if (!settings.enabled || sync?.isActive == true) return
        sync = scope.launch {
            while (isActive && settings.enabled) {
                val pairing = current.pairing ?: break
                val bridge = Bridge(pairing.endpoint, pairing.token)
                try {
                    val page = bridge.inbox(settings.cursor)
                    if (!settings.enabled) break
                    acceptPage(page)
                    try { checkReply(bridge) } catch (error: CancellationException) { throw error }
                    catch (_: Exception) { /* The original operation stays pending for a later check. */ }
                    pollingFailures = 0
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (!settings.enabled) break
                    if (error is BridgeError && error.status == 401) {
                        settings.enabled = false
                        current = current.copy(connection = Connection.InvalidPairing,
                            connectionMessage = "O pareamento expirou ou foi revogado.")
                        app.stopService(Intent(app, ConnectionService::class.java))
                        break
                    }
                    val delayDuringTailscaleStartup = current.connection == Connection.Connecting &&
                        current.pairing?.endpoint?.tailscale == true && pollingFailures++ < 1
                    if (!delayDuringTailscaleStartup) {
                        current = current.copy(connection = Connection.Unreachable,
                            connectionMessage = describe(error))
                    }
                }
                delay(if (current.connection == Connection.Connecting) 2_000L else 8_000L)
            }
        }
    }

    fun onServiceStop() {
        sync?.cancel()
        sync = null
        if (settings.enabled && current.connection != Connection.InvalidPairing) {
            current = current.copy(connection = Connection.Unreachable,
                connectionMessage = "Conexão interrompida. Toque em Conectar para retomar.")
        }
    }

    private fun acceptPage(page: InboxPage) {
        val wasConnected = current.connection == Connection.Connected
        val previous = current.items
        current = current.copy(connection = Connection.Connected, connectionMessage = null,
            items = page.items, sources = page.sources, checkedAt = System.currentTimeMillis())
        if (settings.hasSynced && (page.teams > 0 || page.outlook > 0)) {
            val resumed = firstPollOfConnection || !wasConnected
            val item = if (!resumed && page.teams.toLong() + page.outlook == 1L) {
                val source = if (page.teams > 0) Source.Teams else Source.Outlook
                page.items.filter { it.source == source }
                    .firstOrNull { candidate -> previous.none { it == candidate } }
            } else null
            if (item == null || current.detail?.item?.id != item.id) {
                sendNotification(page, item)
            }
        }
        firstPollOfConnection = false
        settings.saveProgress(page.cursor)
        notificationItem?.let { id ->
            page.items.firstOrNull { it.id == id }?.let {
                notificationItem = null
                open(it)
            }
        }
        val active = current.detail
        if (active != null && !active.loading && active.item.source == Source.Teams &&
            (page.teams > 0 || !wasConnected) && active.error == null
        ) {
            loadHistory(active.item, refresh = true)
        }
    }

    fun showNotificationItem(id: String) {
        val item = current.items.firstOrNull { it.id == id }
        if (item != null) open(item) else notificationItem = id
    }

    fun open(item: InboxItem) {
        view?.cancel()
        current = current.copy(detail = Detail(item))
        loadHistory(item)
    }

    fun close() {
        view?.cancel()
        current = current.copy(detail = null)
    }

    fun loadOlder() {
        val details = current.detail ?: return
        val before = details.before ?: return
        if (!details.loading) loadHistory(details.item, before = before)
    }

    fun retryHistory() {
        val details = current.detail ?: return
        if (!details.loading) loadHistory(details.item, refresh = details.messages.isNotEmpty())
    }

    private fun loadHistory(item: InboxItem, before: String? = null, refresh: Boolean = false) {
        val details = current.detail ?: return
        val pairing = current.pairing ?: return
        if (current.connection != Connection.Connected) {
            current = current.copy(detail = details.copy(loading = false,
                error = "Conecte ao Fedora para acessar a conversa ou o e-mail."))
            return
        }
        view?.cancel()
        current = current.copy(detail = details.copy(loading = !refresh, error = null))
        view = scope.launch {
            try {
                val page = Bridge(pairing.endpoint, pairing.token).history(item.id, before)
                val active = current.detail?.takeIf { it.item.id == item.id } ?: return@launch
                val history = when {
                    before != null -> (page.messages + active.messages).distinctBy(Message::id)
                    refresh && active.messages.isNotEmpty() && page.messages.any { newer ->
                        active.messages.any { it.id == newer.id }
                    } -> (active.messages + page.messages).distinctBy(Message::id)
                    else -> page.messages
                }
                val cursor = if (refresh && history.size > page.messages.size) active.before else page.before
                current = current.copy(detail = active.copy(messages = history, before = cursor,
                    loading = false, error = null))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val active = current.detail?.takeIf { it.item.id == item.id } ?: return@launch
                current = current.copy(detail = active.copy(loading = false, error = describe(error)))
            }
        }
    }

    fun draft(item: InboxItem, text: String) {
        current = current.copy(drafts = current.drafts + (item.id to text.take(2_000)))
    }

    fun sendReply(item: InboxItem) {
        val pairing = current.pairing ?: return
        if (item.source != Source.Teams || current.connection != Connection.Connected ||
            current.sending || settings.pending != null) return
        val text = current.drafts[item.id]?.trim().orEmpty()
        if (text.isEmpty()) return
        val request = StoredReply(item.id, UUID.randomUUID().toString())
        settings.pending = request
        current = current.copy(sending = true, reply = ReplyView(item.id, ReplyResult(Delivery.Pending, null)))
        send = scope.launch {
            try {
                val result = Bridge(pairing.endpoint, pairing.token).reply(item.id, text, request.requestId)
                applyReply(request, result)
            } catch (error: CancellationException) {
                throw error
            } catch (error: BridgeError) {
                if (error.status in setOf(400, 401, 403, 404, 409, 422)) {
                    applyReply(request, ReplyResult(Delivery.Failed, describe(error)))
                } else {
                    applyReply(request, ReplyResult(Delivery.Uncertain, "Tentando confirmar o envio."))
                }
            } catch (_: Exception) {
                applyReply(request, ReplyResult(Delivery.Uncertain, "Tentando confirmar o envio."))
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
            ReplyResult(Delivery.Uncertain, "O Fedora ainda não confirmou o envio.")
        }
        applyReply(pending, result)
    }

    private fun applyReply(pending: StoredReply, result: ReplyResult) {
        if (settings.pending != pending) return
        var drafts = current.drafts
        if (result.delivery == Delivery.Sent || result.delivery == Delivery.Failed) {
            settings.pending = null
        }
        if (result.delivery == Delivery.Sent) drafts = drafts - pending.itemId
        current = current.copy(sending = false, drafts = drafts, reply = ReplyView(pending.itemId, result))
        if (result.delivery == Delivery.Sent) {
            current.detail?.item?.takeIf { it.id == pending.itemId }?.let { loadHistory(it, refresh = true) }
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
            if (page.teams > 0) add("${page.teams} no Teams")
            if (page.outlook > 0) add("${page.outlook} no Outlook")
        }.joinToString(" · ")
        val launch = Intent(app, NotificationEntryActivity::class.java).apply {
            item?.let { putExtra("item", it.id) }
        }
        val pendingIntent = PendingIntent.getActivity(app, ALERT, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(app, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle("Nova atividade de trabalho")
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

private fun describe(error: Exception): String = when (error) {
    is BridgeError -> when (error.status) {
        401 -> "A autorização é inválida ou expirou."
        429 -> "Muitas tentativas. Aguarde e tente novamente."
        else -> error.message ?: "O Fedora não aceitou a operação."
    }
    is SocketTimeoutException -> "O Fedora demorou para responder."
    is javax.net.ssl.SSLException -> "O Android não conseguiu validar o HTTPS do Fedora."
    else -> "Não foi possível comunicar com o Fedora."
}

class ConnectionService : Service() {
    private val central: Central get() = (application as CentralApp).central

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannels()
        val launch = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        startForeground(20, Notification.Builder(this, Central.CONNECTION_CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle("Central")
            .setContentText("Conexão com o Fedora ativada")
            .setContentIntent(launch)
            .setOngoing(true)
            .build())
        central.onServiceStart()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        central.onServiceStop()
        super.onDestroy()
    }

    private fun createChannels() {
        getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(Central.ALERT_CHANNEL, "Mensagens e e-mails", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(Central.CONNECTION_CHANNEL, "Conexão", NotificationManager.IMPORTANCE_LOW),
        ))
    }
}

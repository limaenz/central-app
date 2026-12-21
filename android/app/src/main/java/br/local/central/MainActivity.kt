package br.local.central

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val central: Central get() = (application as CentralApp).central

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by central.state.collectAsState()
            val permission = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) {}
            val requestNotifications: () -> Unit = {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light) {
                BackHandler(enabled = state.detail != null) { central.close() }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                        contentAlignment = Alignment.TopCenter) {
                        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                            val detail = state.detail
                            when {
                                state.pairing == null -> PairScreen(state) { url, code, tailscale ->
                                    central.pair(url, code, tailscale)
                                }
                                detail != null -> DetailScreen(state, detail, central)
                                else -> InboxScreen(state, central, requestNotifications)
                            }
                        }
                    }
                }
            }
            LaunchedEffect(state.pairing, state.connection) {
                if (state.pairing != null && state.connection == Connection.Connected &&
                    Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                    !getPreferences(MODE_PRIVATE).getBoolean("asked_notifications", false)
                ) {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply()
                    requestNotifications()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        central.resumeIfEnabled()
    }

}

private val Light = lightColorScheme(
    primary = Color(0xFF285D52), onPrimary = Color.White,
    secondary = Color(0xFF4B635D), primaryContainer = Color(0xFFCEE9E1),
    onPrimaryContainer = Color(0xFF103F35), background = Color(0xFFF6F8F4),
    surface = Color(0xFFFCFDF9), onSurface = Color(0xFF19211D),
    surfaceVariant = Color(0xFFEBF0EB), onSurfaceVariant = Color(0xFF45544C),
    outline = Color(0xFF6F7D72),
)
private val Dark = darkColorScheme(
    primary = Color(0xFFA4D6C8), onPrimary = Color(0xFF153D34),
    primaryContainer = Color(0xFF27463D), onPrimaryContainer = Color(0xFFD4F0E5),
    background = Color(0xFF101A16), surface = Color(0xFF17221D),
    onSurface = Color(0xFFEDF3EC), surfaceVariant = Color(0xFF26352E),
    onSurfaceVariant = Color(0xFFC4D1C6),
)

@Composable
private fun PairScreen(state: CentralState, onPair: (String, String, Boolean) -> Unit) {
    var endpoint by rememberSaveable { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var tailscale by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Central", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        Text("Conectar ao Fedora", style = MaterialTheme.typography.headlineSmall)
        Text("Use o endereço do serviço e o código de pareamento exibido no computador.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!tailscale, { tailscale = false }, { Text("Rede local") }, enabled = !state.pairingBusy)
            FilterChip(tailscale, { tailscale = true }, { Text("Tailscale") }, enabled = !state.pairingBusy)
        }
        OutlinedTextField(endpoint, { endpoint = it }, label = { Text("Endereço do Fedora") },
            placeholder = { Text(if (tailscale) "https://fedora.rede.ts.net" else "https://fedora.local") },
            singleLine = true, enabled = !state.pairingBusy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(code, { code = it }, label = { Text("Código de pareamento") },
            singleLine = true, enabled = !state.pairingBusy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth())
        state.pairingError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button({ onPair(endpoint, code, tailscale) }, enabled = !state.pairingBusy &&
            endpoint.isNotBlank() && code.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(if (state.pairingBusy) "Conectando…" else "Parear e conectar")
        }
    }
}

@Composable
private fun InboxScreen(state: CentralState, central: Central, requestNotifications: () -> Unit) {
    var source by rememberSaveable { mutableStateOf<Source?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val visible = state.items.filter { source == null || it.source == source }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, top = 15.dp, end = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Central", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            TextButton({ showSettings = true }) { Text("Configurações") }
        }
        ConnectionCard(state, central)
        Row(Modifier.padding(start = 20.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(source == null, { source = null }, { Text("Todos") })
            Source.entries.forEach { option ->
                FilterChip(source == option, { source = option }, { Text(option.title) })
            }
        }
        if (visible.isEmpty()) {
            val message = when (state.connection) {
                Connection.Paused -> "Conecte ao Fedora para atualizar a lista."
                Connection.Connecting -> "Aguardando o Fedora…"
                Connection.Connected -> "Nenhuma atividade recente" + (source?.let { " no ${it.title}." } ?: ".")
                else -> "A atividade aparece quando a conexão voltar."
            }
            Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
                Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(visible, key = { it.id }) { item -> InboxRow(item) { central.open(item) } }
            }
        }
    }
    if (showSettings) {
        AlertDialog(onDismissRequest = { showSettings = false },
            title = { Text("Configurações") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Fedora: ${state.pairing?.endpoint?.url.orEmpty()}")
                    Text(if (state.pairing?.endpoint?.tailscale == true) "Tailscale" else "Rede local")
                    if (Build.VERSION.SDK_INT >= 33) TextButton(requestNotifications) { Text("Ativar notificações") }
                }
            },
            confirmButton = { TextButton({ showSettings = false }) { Text("Fechar") } },
            dismissButton = {
                TextButton({ showSettings = false; central.forget() }) { Text("Remover pareamento") }
            })
    }
}

@Composable
private fun ConnectionCard(state: CentralState, central: Central) {
    val status = when (state.connection) {
        Connection.Paused -> "Pausado"
        Connection.Connecting -> "Conectando ao Fedora…"
        Connection.Connected -> "Conectado ao Fedora"
        Connection.Unreachable -> "Fedora indisponível"
        Connection.InvalidPairing -> "Pareamento inválido"
    }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(status, fontWeight = FontWeight.SemiBold)
                    val line = state.connectionMessage ?: when {
                        state.checkedAt > 0L && state.connection != Connection.Connected ->
                            "Última atualização: ${formatTime(state.checkedAt)}"
                        state.connection == Connection.Paused -> "Sem novos avisos até reconectar"
                        else -> if (state.pairing?.endpoint?.tailscale == true) "Tailscale" else "Rede local"
                    }
                    Text(line, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when (state.connection) {
                    Connection.Paused -> Button({ central.connect() }) { Text("Conectar") }
                    Connection.Unreachable -> Column(horizontalAlignment = Alignment.End) {
                        TextButton({ central.connect() }) { Text("Tentar de novo") }
                        TextButton(central::disconnect) { Text("Desconectar") }
                    }
                    Connection.InvalidPairing -> TextButton(central::forget) { Text("Parear novamente") }
                    else -> OutlinedButton(central::disconnect) { Text("Desconectar") }
                }
            }
            if (state.connection == Connection.Connected) {
                Source.entries.forEach { source ->
                    if (state.sources[source] != "ready") {
                        val description = if (state.sources[source] == "signed_out")
                            "entre novamente no navegador do Fedora" else "aguardando a aba no Fedora"
                        Text("${source.title}: $description", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun InboxRow(item: InboxItem, open: () -> Unit) {
    Card(onClick = open, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(13.dp), horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            val teams = item.source == Source.Teams
            Surface(color = if (teams) Color(0xFFE7E5F3) else Color(0xFFDDEBF0),
                shape = RoundedCornerShape(10.dp), modifier = Modifier.size(37.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text(if (teams) "T" else "O", fontWeight = FontWeight.Bold,
                        color = if (teams) Color(0xFF4B3677) else Color(0xFF154957))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (item.timestamp > 0) Text(formatTime(item.timestamp),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (item.preview.isNotBlank()) Text(item.preview, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DetailScreen(state: CentralState, detail: Detail, central: Central) {
    val item = detail.item
    val isTeams = item.source == Source.Teams
    val list = rememberLazyListState()
    var initialScroll by remember(item.id) { mutableStateOf(false) }
    var confirmDiscard by remember(item.id) { mutableStateOf(false) }
    val reply = state.reply?.takeIf { it.itemId == item.id }?.result
    LaunchedEffect(item.id, detail.messages.isEmpty()) {
        if (isTeams && detail.messages.isNotEmpty() && !initialScroll) {
            list.scrollToItem(detail.messages.lastIndex + if (detail.before == null) 0 else 1)
            initialScroll = true
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 15.dp)) {
            TextButton(central::close) { Text("Voltar") }
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(item.source.title, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (detail.loading && detail.messages.isEmpty()) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
        HorizontalDivider()
        detail.error?.let {
            Row(Modifier.fillMaxWidth().padding(horizontal = 15.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(it, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error)
                TextButton(central::retryHistory) { Text("Tentar novamente") }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (detail.before != null) item(key = "older") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextButton(central::loadOlder, enabled = !detail.loading &&
                        state.connection == Connection.Connected) {
                        Text(if (detail.loading) "Carregando…" else "Carregar anteriores")
                    }
                }
            }
            items(detail.messages, key = { "message:${it.id}" }) { message ->
                MessageRow(message, isTeams)
            }
            if (detail.messages.isEmpty() && !detail.loading && detail.error == null) {
                item { Text("Nenhum conteúdo disponível.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        if (isTeams) {
            HorizontalDivider()
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val text = state.drafts[item.id].orEmpty()
                reply?.let {
                    val label = when (it.delivery) {
                        Delivery.Pending -> "Enviando…"
                        Delivery.Sent -> "Enviada"
                        Delivery.Failed -> it.error ?: "O Teams recusou o envio."
                        Delivery.Uncertain -> it.error ?: "Envio a confirmar."
                    }
                    Text(label, style = MaterialTheme.typography.bodySmall,
                        color = if (it.delivery == Delivery.Failed) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (it.delivery == Delivery.Uncertain && state.connection == Connection.Connected) {
                        TextButton({ confirmDiscard = true }) { Text("Liberar novo envio") }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(text, { central.draft(item, it) },
                        label = { Text("Mensagem") }, maxLines = 5, modifier = Modifier.weight(1f))
                    val unresolved = state.reply?.result?.delivery in setOf(Delivery.Pending, Delivery.Uncertain)
                    Button({ central.sendReply(item) }, enabled = text.isNotBlank() && !state.sending &&
                        !unresolved && state.connection == Connection.Connected &&
                        state.sources[Source.Teams] == "ready") { Text("Enviar") }
                }
            }
        }
    }
    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text("O envio ainda é incerto") },
        text = { Text("Confira se a mensagem já apareceu no chat antes de enviar novamente.") },
        confirmButton = {
            TextButton({ confirmDiscard = false; central.dismissUncertain(item.id) }) { Text("Já conferi") }
        },
        dismissButton = { TextButton({ confirmDiscard = false }) { Text("Aguardar") } },
    )
}

@Composable
private fun MessageRow(message: Message, teams: Boolean) {
    Column(Modifier.fillMaxWidth(),
        horizontalAlignment = if (teams && message.own) Alignment.End else Alignment.Start) {
        val author = if (message.own) "Você" else message.author
        val caption = listOf(author, formatTime(message.timestamp)).filter(String::isNotBlank).joinToString(" · ")
        if (caption.isNotBlank()) Text(caption, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 3.dp))
        Surface(
            color = if (teams && message.own) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surface,
            shape = if (teams) RoundedCornerShape(14.dp) else RoundedCornerShape(8.dp),
            modifier = if (teams) Modifier.fillMaxWidth(0.88f) else Modifier.fillMaxWidth(),
        ) {
            Text(message.text, modifier = Modifier.padding(12.dp),
                style = MaterialTheme.typography.bodyLarge)
        }
    }
}

private fun formatTime(value: Long): String =
    if (value <= 0L) "" else DateTimeFormatter.ofPattern("dd/MM HH:mm", Locale.forLanguageTag("pt-BR"))
        .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(value))

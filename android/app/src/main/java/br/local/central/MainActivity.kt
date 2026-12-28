package br.local.central

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val central: Central get() = (application as CentralApp).central

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableCentralEdgeToEdge()
        setContent {
            val current by central.state.collectAsState()
            // While the app closes into the button it still shows what was there.
            val last = remember { arrayOf(current) }
            if (current.power == Power.On) last[0] = current
            val state = if (current.power == Power.Off) last[0] else current
            var inboxFilters by remember(state.pairing, state.bindingRevision) { mutableStateOf(InboxFilters()) }
            // Keep a few rows on both sides ready for a change of direction.
            val inboxWindow = remember { LazyLayoutCacheWindow(ahead = 180.dp, behind = 240.dp) }
            val inboxList = rememberLazyListState(cacheWindow = inboxWindow)
            // Someone who only uses T3 Code starts there, not on the computer pairing form.
            var work by rememberSaveable { mutableStateOf(state.pairing == null && central.work.state.value.link != null) }
            var creating by rememberSaveable { mutableStateOf(false) }
            var panel by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(current.power) { if (current.power != Power.On) panel = false }
            val workState by central.work.state.collectAsState()
            LaunchedEffect(state.detail?.item?.id) { if (state.detail != null) work = false }
            LaunchedEffect(Unit) { for (request in central.work.attention) work = true }
            val permission = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) {}
            val requestNotifications: () -> Unit = {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            LaunchedEffect(central.lock.enabled) { central.lock.protect(this@MainActivity) }
            CentralTheme {
                if (central.lock.locked && current.power != Power.Off) Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LockScreen(central.lock, this@MainActivity)
                } else Box(Modifier.background(MaterialTheme.colorScheme.background)) {
                    PowerGate(current.power == Power.On && !panel, current.power == Power.On, {
                        PowerScreen(current, workState, central.lock.available, ::press) { panel = false }
                    }) {
                        BackHandler(enabled = state.editingPairing) { central.editPairing(false) }
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                                contentAlignment = Alignment.TopCenter) {
                                val detail = state.detail
                                // Half the screen belongs to the keyboard, so the tabs give their space back.
                                val density = LocalDensity.current
                                val ime = WindowInsets.ime
                                val typing by remember { derivedStateOf { ime.getBottom(density) > 0 } }
                                val showWork = work && detail == null && !state.editingPairing && AppService.Code !in state.hiddenServices
                                val tabs = remember(state.hiddenServices) {
                                    WorkTab.entries.filter { it != WorkTab.Code || AppService.Code !in state.hiddenServices }
                                }
                                // Keep the list and bottom bar at their normal height during navigation.
                                // The detail occupies a separate layer over both, including on the way back.
                                val cover = remember { Cover(retained = true) }
                                val clock = rememberShortClock()
                                val hidden = detail != null && state.pairing != null && !state.editingPairing
                                val focus = LocalFocusManager.current
                                LaunchedEffect(hidden) { if (hidden) focus.clearFocus(force = true) }
                                // Keep the render node placed. Restoring it on back only changes
                                // layer visibility, without measuring the entire inbox on that frame.
                                val underlay = if (hidden) Modifier.clearAndSetSemantics {} else Modifier
                                Column(Modifier.fillMaxSize().graphicsLayer {
                                    alpha = if (!hidden || cover.clear) 1f else 0f
                                }.then(underlay), horizontalAlignment = Alignment.CenterHorizontally) {
                                    val contentWidth = if (showWork) Modifier else Modifier.widthIn(max = 640.dp)
                                    Box(contentWidth.weight(1f).fillMaxWidth()) {
                                        if (showWork) {
                                            WorkScreen(workState, central.work, creating, { creating = it }, { panel = true }) { work = false }
                                        } else if (state.pairing == null || state.editingPairing) {
                                            PairScreen(state, central)
                                        } else {
                                            // The remembered projection must read observable state, not
                                            // capture the first inbox shown after connecting.
                                            val latestState = rememberUpdatedState(state)
                                            val inbox by remember {
                                                derivedStateOf(structuralEqualityPolicy()) {
                                                    latestState.value.copy(detail = null, drafts = emptyMap(), reply = null, sending = false)
                                                }
                                            }
                                            InboxScreen(inbox, central, requestNotifications, inboxFilters, inboxList,
                                                { inboxFilters = it }, rememberUpdatedState(hidden), clock) { panel = true }
                                        }
                                    }
                                    // A chat uses the whole height, like the Teams reader.
                                    if (tabs.size > 1 && !state.editingPairing && (hidden || !typing) && !(showWork && (creating || workState.open != null))) {
                                        val selected = if (showWork) WorkTab.Code else WorkTab.Central
                                        Box(Modifier.widthIn(max = 640.dp)) {
                                            Column {
                                                WorkTabs(selected, tabs, workState.threads.any(WorkThread::asks)) { tab ->
                                                    work = tab == WorkTab.Code
                                                }
                                            }
                                        }
                                    }
                                }
                                if (hidden) key(detail.item.id, detail.item.binding) {
                                    Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                                        CoverPage(cover, central::close) { back ->
                                            // Give the tap its own frame before composing the reader.
                                            var mounted by remember { mutableStateOf(false) }
                                            LaunchedEffect(Unit) { withFrameNanos { mounted = true } }
                                            if (mounted) DetailScreen(state, detail, central, clock, back)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // Added when the panel opens, so it goes before the handlers of the page behind it.
                    if (panel) BackHandler { panel = false }
                }
            }
            LaunchedEffect(state.hiddenServices) {
                if (inboxFilters.source?.let { it !in state.services } == true) inboxFilters = inboxFilters.copy(source = null)
            }
            LaunchedEffect(inboxFilters) { inboxList.scrollToItem(0) }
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

    /** Turning on asks for the person. Turning off is one tap and never waits. */
    private fun press() {
        if (central.state.value.power == Power.On) central.disconnect()
        else if (central.lock.available) central.lock.authorize(this, central::start)
        else runCatching { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
    }

    @Deprecated("Android 10 and older answer the credential screen here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == AppLock.CREDENTIAL) central.lock.answered(resultCode == RESULT_OK)
    }

    override fun onStart() {
        super.onStart()
        central.lock.onStart()
        central.resumeIfEnabled()
    }

    override fun onStop() {
        central.lock.onStop()
        central.onBackground()
        super.onStop()
    }

}

/** Something the person can act on. A working connection only needs the dot beside the title. */
internal val CentralState.needsAttention get() = when (connection) {
    Connection.Connecting -> false
    Connection.Connected -> connectionMessage != null || services.any { (sourceDetails[it]?.state ?: sources[it]) != "ready" }
    else -> true
}

@Composable
internal fun connectionLabel(connection: Connection) = stringResource(when (connection) {
    Connection.Paused -> R.string.connection_paused
    Connection.Connecting -> R.string.connection_connecting
    Connection.Connected -> R.string.connection_connected
    Connection.Unreachable -> R.string.connection_unreachable
    Connection.InvalidPairing -> R.string.connection_invalid
})

@Composable
internal fun ConnectionDetails(state: CentralState, central: Central, problemsOnly: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val linked = state.connection == Connection.Connected
        if (!problemsOnly || !linked || state.connectionMessage != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(connectionLabel(state.connection), style = MaterialTheme.typography.titleSmall)
                val line = state.connectionMessage?.let { stringResource(it) } ?: when {
                    state.connection == Connection.Connected -> null
                    state.checkedAt > 0L -> stringResource(R.string.last_update, formatTime(state.checkedAt))
                    state.connection == Connection.Paused -> stringResource(R.string.connection_no_alerts)
                    else -> null
                }
                if (line != null) Text(line, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            when (state.connection) {
                Connection.Paused -> Button({ central.connect() }) { Text(stringResource(R.string.connect)) }
                Connection.Unreachable -> Column(horizontalAlignment = Alignment.End) {
                    TextButton({ central.connect() }) { Text(stringResource(R.string.reconnect)) }
                    TextButton(central::disconnect) { Text(stringResource(R.string.disconnect)) }
                }
                Connection.InvalidPairing -> TextButton(central::forget) { Text(stringResource(R.string.pair_again)) }
                else -> if (!problemsOnly) OutlinedButton(central::disconnect) { Text(stringResource(R.string.disconnect)) }
            }
        }
        if (state.connection == Connection.Connected) {
            state.services.forEach { source ->
                val detail = state.sourceDetails[source]
                val description = when (detail?.state ?: state.sources[source]) {
                    "ready" -> R.string.source_ready
                    "signed_out" -> R.string.source_sign_in
                    "frozen" -> R.string.source_frozen
                    "discarded" -> R.string.source_discarded
                    "stale" -> R.string.source_stale
                    else -> R.string.source_waiting
                }
                if (description != R.string.source_ready || detail != null && !problemsOnly) {
                    val statusText = stringResource(description)
                    val lastUpdate = formatTime(detail?.lastSnapshot ?: 0L)
                    val summary = if (lastUpdate.isEmpty()) statusText else
                        stringResource(R.string.source_state_refresh, statusText, lastUpdate)
                    Text(stringResource(R.string.source_status, source.title, summary),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
internal fun formatTime(value: Long): String {
    if (value <= 0L) return ""
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val use24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val zone = ZoneId.systemDefault()
    val formatter = remember(locale, use24Hour, zone) {
        val pattern = DateFormat.getBestDateTimePattern(locale, if (use24Hour) "MdHm" else "Mdhm")
        DateTimeFormatter.ofPattern(pattern, locale).withZone(zone)
    }
    return remember(formatter, value) { formatter.format(Instant.ofEpochMilli(value)) }
}

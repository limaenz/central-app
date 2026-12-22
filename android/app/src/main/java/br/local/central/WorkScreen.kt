package br.local.central

import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.Animatable
import android.content.ClipboardManager
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.zxing.client.android.Intents
import kotlin.math.abs
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.delay

@Composable
internal fun WorkScreen(state: WorkState, work: Work, creating: Boolean, create: (Boolean) -> Unit,
    power: () -> Unit, leave: () -> Unit) {
    BackHandler(onBack = leave)
    // The list keeps its place while a chat covers it.
    val list = rememberLazyListState()
    val cover = remember { Cover() }
    val home = rememberSaveableStateHolder()
    if (state.link == null || state.phase == WorkPhase.Expired) WorkSetup(state, work) else Box {
        val page = state.open ?: if (creating) Work.NEW else null
        if (page == null || cover.clear) home.SaveableStateProvider("home") { WorkHome(state, work, list, power) { create(true) } }
        if (page != null) key(page) {
            CoverPage(cover, { if (page == Work.NEW) create(false) else work.close() }) { back ->
                if (page == Work.NEW) WorkCompose(state, work, back) else WorkThreadScreen(state, page, work, back)
            }
        }
    }
    LaunchedEffect(state.open) { if (state.open != null) create(false) }
}

@Composable
private fun WorkSetup(state: WorkState, work: Work) {
    val context = LocalContext.current
    var address by remember { mutableStateOf(state.link?.origin.orEmpty()) }
    var code by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var pending by remember { mutableStateOf<WorkInvite?>(null) }
    fun check(invite: WorkInvite?) {
        pending = invite
        error = if (invite == null) R.string.work_invalid else null
        if (invite != null) code = ""
    }
    fun typed() = check(WorkInvite.parse(address, code))
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        if (result.contents != null) check(WorkInvite.parse(result.contents))
        else if (result.originalIntent?.getBooleanExtra(Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true)
            error = R.string.pair_camera_denied
    }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 460.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = CircleShape, color = colors.surfaceVariant) {
                Glyph(R.drawable.ic_code, Modifier.padding(15.dp).size(32.dp))
            }
            Text("T3 Code", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Text(stringResource(if (state.link != null) R.string.work_expired else R.string.work_hint), color = colors.onSurfaceVariant)
            Surface(shape = RoundedCornerShape(18.dp), color = colors.surface) {
                Text(stringResource(R.string.work_steps), Modifier.fillMaxWidth().padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
            Button({
                scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt("T3 Code").setBeepEnabled(false).setOrientationLocked(false))
            }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !state.pairing) {
                if (state.pairing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Text(stringResource(R.string.pair_scan))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({
                    val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                    check(WorkInvite.parse(clip?.getItemAt(0)?.text?.toString()))
                }, enabled = !state.pairing) { Text(stringResource(R.string.pair_paste)) }
                TextButton({ manual = !manual }, enabled = !state.pairing) { Text(stringResource(R.string.pair_manual)) }
            }
            AnimatedVisibility(manual) {
                Column {
                    OutlinedTextField(address, { address = it.take(4097); error = null },
                        Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.work_address)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                        // A whole link typed here carries its code, which stays off the screen.
                        visualTransformation = if ("token=" in address) PasswordVisualTransformation() else VisualTransformation.None)
                    OutlinedTextField(code, { code = it.take(512); error = null },
                        Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text(stringResource(R.string.pair_code)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { if (address.isNotBlank()) typed() }),
                        visualTransformation = PasswordVisualTransformation())
                    Button({ typed() }, Modifier.fillMaxWidth().padding(top = 8.dp), enabled = address.isNotBlank()) {
                        Text(stringResource(R.string.connect))
                    }
                }
            }
            (error ?: state.error)?.let { Text(stringResource(it), color = colors.error) }
            if (state.link != null) TextButton(work::disconnect) { Text(stringResource(R.string.disconnect)) }
        }
    }
    pending?.let { invite ->
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text(invite.origin.substringAfter("://")) }, text = { Text(stringResource(R.string.work_verify)) },
            confirmButton = { TextButton({ pending = null; work.pair(invite) }) { Text(stringResource(R.string.connect)) } },
            dismissButton = { TextButton({ pending = null }) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable
private fun WorkHome(state: WorkState, work: Work, list: androidx.compose.foundation.lazy.LazyListState,
    power: () -> Unit, create: () -> Unit) {
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var project by rememberSaveable { mutableStateOf<String?>(null) }
    var closed by rememberSaveable { mutableStateOf(listOf(WorkShelf.Snoozed.name, WorkShelf.Settled.name)) }
    var disconnect by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<WorkThread?>(null) }
    val colors = MaterialTheme.colorScheme
    val now by minute()
    val projects = remember(state.projects) { state.projects.associateBy(WorkProject::id) }
    val shelves = remember(state.threads, projects, query, project, now) {
        val words = query.trim().lowercase().split(' ').filter(String::isNotEmpty)
        workSections(state.threads.filter { thread ->
            (project == null || thread.project == project) && words.all {
                it in thread.title.lowercase() || it in projects[thread.project]?.title.orEmpty().lowercase() ||
                    it == thread.pull?.number?.toString()
            }
        }, now)
    }
    // Every project of a large server would bury the few in use.
    val used = remember(state.threads, state.projects) {
        val order = state.threads.map(WorkThread::project).distinct()
        state.projects.filter { it.id in order }.sortedBy { order.indexOf(it.id) }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("T3 Code", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PulseDot(state.phase == WorkPhase.Connecting, state.phase == WorkPhase.Online)
                        Text(when (state.phase) {
                            WorkPhase.Online -> state.link?.name.orEmpty()
                            WorkPhase.Offline -> stringResource(R.string.work_offline, state.link?.name.orEmpty())
                            else -> stringResource(R.string.work_connecting, state.link?.name.orEmpty())
                        }, Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                    }
                }
                ActionIcon(R.drawable.ic_search, stringResource(R.string.work_search)) {
                    searching = !searching
                    if (!searching) query = ""
                }
                ActionIcon(R.drawable.ic_power, stringResource(R.string.power), power)
                Box {
                    var options by remember { mutableStateOf(false) }
                    ActionIcon(R.drawable.ic_more, stringResource(R.string.work_options)) { options = true }
                    DropdownMenu(options, { options = false }, containerColor = colors.surfaceContainerHigh) {
                        DropdownMenuItem({ Text(stringResource(R.string.disconnect)) }, { options = false; disconnect = true })
                    }
                }
            }
            Unfold(searching) {
                SearchField(query, { query = it.take(120) }, stringResource(R.string.work_search),
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
            }
            if (used.size > 1) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "all") { Pick(stringResource(R.string.work_all), project == null) { project = null } }
                items(used, key = WorkProject::id) { entry ->
                    Pick(entry.title, project == entry.id) { project = entry.id.takeIf { project != it } }
                }
            }
            WorkNotice(state, work)
            if (state.threads.isEmpty() && !state.listed && state.phase != WorkPhase.Offline) {
                Skeleton(7, Modifier.padding(horizontal = 12.dp))
            } else LazyColumn(Modifier.weight(1f).fadingEdges(list).refreshed(project), state = list, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 96.dp)) {
                for (shelf in WorkShelf.entries) {
                    val threads = shelves[shelf].orEmpty()
                    val older = if (shelf != WorkShelf.Settled || query.isNotBlank()) 0
                        else project?.let { state.older[it] ?: 0 } ?: state.older.values.sum()
                    if (threads.isEmpty() && older == 0) continue
                    val open = shelf.name !in closed || query.isNotBlank()
                    // The list starts with the active chats, so they need a name only below pinned ones.
                    if (shelf != WorkShelf.Active || WorkShelf.Pinned in shelves) item(key = shelf.name, contentType = "shelf") {
                        ShelfTitle(shelf, threads.size + older, open) {
                            closed = if (shelf.name in closed) closed - shelf.name else closed + shelf.name
                        }
                    }
                    if (!open) continue
                    items(threads, key = WorkThread::id, contentType = { "thread" }) { thread ->
                        ThreadRow(thread, projects[thread.project], state.config, shelf, now,
                            Modifier.animateItem(fadeInSpec = tween(160), placementSpec = tween(220, easing = CentralEase), fadeOutSpec = tween(100)),
                            { menu = thread }) { work.open(thread.id) }
                    }
                    if (older > 0) item(key = "older") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(work::loadSettled, enabled = !state.loadingOlder && state.phase == WorkPhase.Online) {
                                Text(stringResource(if (state.loadingOlder) R.string.thread_loading else R.string.work_older))
                            }
                        }
                    }
                }
                if (shelves.isEmpty() && (state.older.isEmpty() || query.isNotBlank())) item(key = "empty") {
                    Text(stringResource(if (query.isBlank()) R.string.work_empty else R.string.work_no_match),
                        Modifier.fillMaxWidth().padding(24.dp), color = colors.onSurfaceVariant)
                }
            }
        }
        val newLabel = stringResource(R.string.work_new)
        FloatingActionButton(create, Modifier.align(Alignment.BottomEnd).padding(16.dp).semantics { contentDescription = newLabel },
            shape = RoundedCornerShape(20.dp), containerColor = colors.primary, contentColor = colors.onPrimary) { Glyph(R.drawable.ic_plus) }
    }
    menu?.let { thread ->
        AlertDialog(onDismissRequest = { menu = null }, title = { Text(thread.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    MenuLine(if (thread.pinned) R.string.work_unpin else R.string.work_pin) { work.pin(thread); menu = null }
                    MenuLine(if (thread.settled) R.string.work_reopen else R.string.work_settle) { work.settle(thread); menu = null }
                }
            }, confirmButton = { TextButton({ menu = null }) { Text(stringResource(R.string.close)) } })
    }
    if (disconnect) AlertDialog(onDismissRequest = { disconnect = false },
        title = { Text(stringResource(R.string.work_remove)) }, text = { Text(stringResource(R.string.work_remove_hint)) },
        confirmButton = { TextButton({ disconnect = false; work.disconnect() }) { Text(stringResource(R.string.disconnect)) } },
        dismissButton = { TextButton({ disconnect = false }) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun MenuLine(label: Int, action: () -> Unit) = TextButton(action, Modifier.fillMaxWidth()) {
    Text(stringResource(label), Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
}

@Composable
internal fun Pick(label: String, selected: Boolean, action: () -> Unit) = FilterChip(selected, action,
    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.widthIn(max = 240.dp))

/** A clock that only ticks once a minute, for relative times and snoozed threads. */
@Composable
internal fun minute(): State<Long> = produceState(System.currentTimeMillis()) {
    while (true) {
        delay(60_000 - System.currentTimeMillis() % 60_000)
        value = System.currentTimeMillis()
    }
}

/** Shows seconds for the first minute only, so a long run redraws once a minute. */
@Composable
internal fun elapsed(since: Long): String {
    val text by produceState(duration(System.currentTimeMillis() - since), since) {
        while (true) {
            val passed = (System.currentTimeMillis() - since).coerceAtLeast(0)
            value = duration(passed)
            val step = if (passed < DateUtils.MINUTE_IN_MILLIS) 1_000 else DateUtils.MINUTE_IN_MILLIS
            delay(step - passed % step)
        }
    }
    return text
}

@Composable
internal fun PulseDot(pulsing: Boolean, solid: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val fill = if (solid || pulsing) colors.primary else colors.outline
    // One ring marks the moment a connection comes back.
    val ring = remember { Animatable(1f) }
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(pulsing, solid) {
        if (pulsing) waited = true
        else if (solid && waited) {
            waited = false
            ring.snapTo(0f)
            ring.animateTo(1f, tween(700, easing = CentralEase))
        }
    }
    if (!pulsing) {
        Box(modifier.size(8.dp).drawBehind {
            val spread = ring.value
            if (spread < 1f) drawCircle(fill, size.minDimension * (0.5f + 1.1f * spread), alpha = 0.5f * (1f - spread))
        }.background(fill, CircleShape))
        return
    }
    val phase = slowPhase(1_700)
    Box(modifier.size(8.dp).graphicsLayer { alpha = 0.25f + 0.75f * abs(1f - 2f * phase.value) }.background(fill, CircleShape))
}

@Composable
private fun ShelfTitle(shelf: WorkShelf, count: Int, open: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val folds = shelf != WorkShelf.Pinned && shelf != WorkShelf.Active
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .then(if (folds) Modifier.toggleable(open, role = Role.Button) { toggle() } else Modifier)
        .padding(start = 8.dp, end = 8.dp, top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(when (shelf) {
            WorkShelf.Pinned -> R.string.work_pinned
            WorkShelf.Active -> R.string.work_active
            WorkShelf.Working -> R.string.work_working
            WorkShelf.Snoozed -> R.string.work_snoozed
            WorkShelf.Settled -> R.string.work_settled
        }), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
        Text("$count", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        if (folds) {
            val angle by animateFloatAsState(if (open) 180f else 0f, tween(180, easing = CentralEase))
            Glyph(R.drawable.ic_expand, Modifier.padding(start = 6.dp).size(18.dp).graphicsLayer { rotationZ = angle })
        }
    }
}

@Composable
private fun ThreadRow(thread: WorkThread, project: WorkProject?, config: WorkConfig, shelf: WorkShelf, now: Long, modifier: Modifier,
    menu: () -> Unit, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // Rows that need the reader stand out. Busy and read ones step back.
    val settled = shelf == WorkShelf.Settled
    val strong = !settled && (thread.asks || thread.failed || thread.state == WorkStatus.Done)
    // A settled row fades as one layer. A busy one keeps its status readable, so its parts fade alone.
    val dim = Modifier.graphicsLayer(alpha = 0.62f, compositingStrategy = CompositingStrategy.ModulateAlpha)
    val fade = if (thread.busy && !settled) dim else Modifier
    Row((if (settled) modifier.then(dim) else modifier).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(if (thread.asks) colors.surface else colors.background)
        .combinedClickable(interactionSource = null, indication = Sink, onLongClick = menu, onClick = open).padding(horizontal = 8.dp, vertical = 9.dp)) {
        ProjectMark(project, project == null || project.scratch || project.root == config.scratch, fade.padding(top = 1.dp))
        Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(thread.title, fade.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal, color = if (strong) colors.onSurface else colors.tertiary)
                Box(Modifier.padding(start = 10.dp)) {
                    if (settled || thread.state == WorkStatus.Ready) Text(ago(if (settled && thread.settledAt > 0) thread.settledAt else thread.activeAt, now),
                        fade, maxLines = 1, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    else StatusLabel(thread)
                }
            }
            Row(fade.heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                val provider = config.providers[thread.selection?.instance]
                // The icon beside it already names the provider: "Claude Opus" reads "Opus".
                val model = thread.selection?.let { config.names[it.instance to it.model]?.let { name ->
                    if (provider?.driver == "claudeAgent") name.removePrefix("Claude ") else name } ?: it.model }
                Text(listOfNotNull(project?.title, model).joinToString(" · "), Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium, color = colors.outline)
                thread.pull?.let { PullLabel(it) }
                provider?.let { ProviderMark(it, Modifier.padding(start = 10.dp)) }
            }
        }
    }
}

@Composable
internal fun ago(time: Long, now: Long): String =
    if (now - time < DateUtils.MINUTE_IN_MILLIS) stringResource(R.string.work_now) else duration(now - time, short = true)

@Composable
private fun PullLabel(pull: WorkPull) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val label = stringResource(R.string.work_pull, pull.number)
    Row(Modifier.padding(start = 10.dp).clearAndSetSemantics { contentDescription = label }, verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_pull), null, Modifier.size(13.dp), tint = if (pull.ready) StatusGreen else color)
        Text("${pull.number}", Modifier.padding(start = 4.dp), maxLines = 1, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
internal fun WorkNotice(state: WorkState, work: Work) {
    val error = state.error ?: return
    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(stringResource(error), style = MaterialTheme.typography.bodyMedium)
                state.reason?.let { Text(it, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            ActionIcon(R.drawable.ic_close, stringResource(R.string.close), work::dismissError)
        }
    }
}

internal val WorkModes = listOf("approval-required" to R.string.work_mode_ask, "auto-accept-edits" to R.string.work_mode_edits,
    "auto" to R.string.work_mode_auto, "full-access" to R.string.work_mode_full)

@Composable
internal fun modeLabel(mode: String) = WorkModes.firstOrNull { it.first == mode }?.let { stringResource(it.second) } ?: mode

@Composable
private fun WorkCompose(state: WorkState, work: Work, back: () -> Unit) {
    val recent = remember { state.threads.maxByOrNull(WorkThread::activeAt) }
    var project by rememberSaveable { mutableStateOf(recent?.project ?: state.projects.firstOrNull()?.id) }
    val last = state.threads.firstOrNull { it.project == project } ?: recent
    var chosen by remember { mutableStateOf<WorkSelection?>(null) }
    val selection = chosen ?: last?.selection ?: state.models.let { models -> models.firstOrNull(WorkModel::default) ?: models.firstOrNull() }
        ?.let { WorkSelection(it.instance, it.slug) }
    // Asking first is the only default that cannot surprise. A previous choice in the project wins.
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val mode = picked ?: last?.mode?.ifEmpty { null } ?: "approval-required"
    var worktree by rememberSaveable { mutableStateOf(false) }
    // With many projects, the ones in use come first and the model stays within reach.
    var all by rememberSaveable { mutableStateOf(false) }
    val recents = remember(state.projects, project) {
        val used = state.threads.map(WorkThread::project).distinct()
        state.projects.sortedBy { entry ->
            if (entry.id == project) -1 else used.indexOf(entry.id).let { if (it < 0) Int.MAX_VALUE else it }
        }.take(6)
    }
    var choosing by remember { mutableStateOf(false) }
    val text = state.drafts[Work.NEW].orEmpty()
    val photos = state.photos[Work.NEW].orEmpty()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
            ActionIcon(R.drawable.ic_back, stringResource(R.string.back), back)
            Text(stringResource(R.string.work_new), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        HorizontalDivider()
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Section(R.string.work_project)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val shown = if (all || state.projects.size <= 8) state.projects else recents
                shown.forEach { Pick(it.title, project == it.id) { project = it.id; chosen = null; picked = null } }
                if (shown.size < state.projects.size) Pick(stringResource(R.string.work_all_projects, state.projects.size), false) { all = true }
            }
            if (state.projects.isEmpty()) Text(stringResource(R.string.work_no_project), color = colors.onSurfaceVariant)
            Section(R.string.work_model)
            AssistChip({ choosing = true }, { Text(selection?.let { modelLabel(state.models, it) } ?: "—", maxLines = 1) })
            Section(R.string.work_access)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WorkModes.forEach { (id, label) -> Pick(stringResource(label), mode == id) { picked = id } }
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).toggleable(worktree, role = Role.Switch) { worktree = it }
                .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(stringResource(R.string.work_worktree))
                    Text(stringResource(R.string.work_worktree_hint), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                Switch(worktree, null)
            }
        }
        WorkNotice(state, work)
        WorkInput(text, { work.draft(Work.NEW, it) }, stringResource(R.string.work_ask), busy = state.launching,
            enabled = (text.isNotBlank() || photos.isNotEmpty()) && project != null && selection != null && state.phase == WorkPhase.Online, running = false, stop = {}, photos = photos,
            attach = { work.attach(Work.NEW, it) }, detach = { work.detach(Work.NEW, it) }) {
            work.launch(project ?: return@WorkInput, text.trim(), selection ?: return@WorkInput, mode, worktree)
        }
    }
    if (choosing) ModelSheet(state.models, selection, { choosing = false }) { chosen = it }
}

@Composable
private fun Section(label: Int) = Text(stringResource(label), Modifier.padding(top = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

internal fun modelLabel(models: List<WorkModel>, selection: WorkSelection, fallback: String? = null): String {
    val model = models.firstOrNull { it.instance == selection.instance && it.slug == selection.model } ?: return fallback ?: selection.model
    val extra = model.settings.firstOrNull()?.let { setting ->
        val value = selection.options[setting.id]?.toString() ?: setting.default
        setting.choices.firstOrNull { it.id == value }?.label
    }
    return listOfNotNull(model.name, extra).joinToString(" · ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelSheet(models: List<WorkModel>, selection: WorkSelection?, close: () -> Unit, choose: (WorkSelection) -> Unit) {
    var current by remember { mutableStateOf(selection) }
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet({ close() }, containerColor = colors.surface) {
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            val active = models.firstOrNull { it.instance == current?.instance && it.slug == current?.model }
            active?.settings?.forEach { setting ->
                item(key = "setting:${setting.id}") {
                    Column {
                        Text(setting.label, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                        val value = current?.options?.get(setting.id)?.toString() ?: setting.default
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            setting.choices.forEach { choice ->
                                Pick(choice.label, choice.id == value) {
                                    current = current?.let { it.copy(options = it.options + (setting.id to choice.id)) }?.also(choose)
                                }
                            }
                        }
                    }
                }
            }
            models.groupBy(WorkModel::instance).forEach { (instance, entries) ->
                item(key = "provider:$instance") {
                    Text(entries.first().provider, Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                }
                items(entries, key = { "$instance:${it.slug}" }) { model ->
                    val selected = model == active
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .toggleable(selected, role = Role.RadioButton) {
                            if (!selected) current = WorkSelection(model.instance, model.slug).also(choose)
                        }.padding(vertical = 13.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(model.name, Modifier.weight(1f), fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                        if (selected) Glyph(R.drawable.ic_check, Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

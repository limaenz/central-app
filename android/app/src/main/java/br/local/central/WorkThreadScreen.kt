package br.local.central

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun WorkThreadScreen(state: WorkState, id: String, work: Work, back: () -> Unit) {
    val thread = state.thread
    val chat = state.chat ?: WorkChat(id)
    val list = rememberLazyListState()
    val rows = remember(chat.rows) { chat.rows.asReversed() }
    val pending = state.pending.filter { it.thread == id }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val running = chat.running
    val colors = MaterialTheme.colorScheme
    var choosing by remember { mutableStateOf(false) }

    // Follow new text only when the reader is already at the end.
    DisposableEffect(rows.firstOrNull()?.key, rows.size, pending.size) {
        if (!list.canScrollBackward && !list.isScrollInProgress) list.requestScrollToItem(0)
        onDispose { }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        ThreadBar(state, thread, work, back) { choosing = true }
        Box(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize().fadingEdges(list, reversed = true), state = list, reverseLayout = true,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                if (running != null || thread?.state == WorkStatus.Waiting) item(key = "running") {
                    Row(Modifier.padding(top = 14.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        verticalAlignment = Alignment.CenterVertically) {
                        val asks = thread?.asks == true
                        val parked = thread?.takeIf { it.state == WorkStatus.Waiting }
                        PulseDot(!asks && parked == null, asks)
                        Text(if (asks) stringResource(R.string.work_needs_you)
                            else if (parked != null) stringResource(R.string.work_waiting) + if (parked.since > 0) " · " + elapsed(parked.since) else ""
                            else if (running != null && running.startedAt > 0) stringResource(R.string.work_running_for, elapsed(running.startedAt))
                            else stringResource(R.string.work_starting), Modifier.padding(start = 10.dp),
                            style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                    }
                }
                items(pending.asReversed(), key = { "pending:${it.message}" }) {
                    UserBubble(it.text, emptyList(), it.images, work, stringResource(if (it.queued) R.string.work_queued else R.string.sending))
                }
                items(rows, key = WorkRow::key, contentType = { (it as? WorkRow.Entry)?.item?.type ?: "steps" }) { row ->
                    when (row) {
                        is WorkRow.Steps -> StepsRow(row, expanded, work)
                        is WorkRow.Entry -> EntryRow(row.item, state, work)
                    }
                }
                if (chat.cursor != null) item(key = "older") {
                    // Reaching the top asks for the next page once; the button remains for a retry.
                    LaunchedEffect(chat.cursor) { work.loadOlder() }
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton(work::loadOlder, enabled = !chat.loadingOlder) {
                            Text(stringResource(if (chat.loadingOlder) R.string.thread_loading else R.string.thread_load_older))
                        }
                    }
                }
                if (chat.loading) item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        if (state.phase == WorkPhase.Offline) Text(stringResource(R.string.work_offline, state.link?.name.orEmpty()),
                            color = colors.onSurfaceVariant)
                        else CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }
            }
            JumpToLatest(list, Modifier.align(Alignment.BottomEnd).padding(12.dp))
        }
        Column(Modifier.widthIn(max = 720.dp)) {
            if (state.phase == WorkPhase.Offline && !chat.loading) Text(stringResource(R.string.work_offline, state.link?.name.orEmpty()),
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            WorkNotice(state, work)
            // A long queue scrolls in its own space and never pushes the composer off the screen.
            if (chat.queued.isNotEmpty()) LazyColumn(Modifier.heightIn(max = 170.dp)) {
                items(chat.queued, key = { it.run }) { queued ->
                    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp), shape = RoundedCornerShape(16.dp), color = colors.surface) {
                        Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.work_queued), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                                Text(queued.text.ifBlank { stringResource(R.string.chat_image) }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            }
                            ActionIcon(R.drawable.ic_close, stringResource(R.string.work_unqueue)) { work.cancelQueued(queued.run) }
                        }
                    }
                }
            }
            val text = state.drafts[id].orEmpty()
            val photos = state.photos[id].orEmpty()
            val ready = text.isNotBlank() || photos.isNotEmpty()
            var queue by remember { mutableStateOf(false) }
            AnimatedVisibility(running != null && ready) {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pick(stringResource(R.string.work_steer), !queue) { queue = false }
                    Pick(stringResource(R.string.work_queue), queue) { queue = true }
                }
            }
            WorkInput(text, { work.draft(id, it) }, stringResource(R.string.message), busy = false,
                enabled = ready, running = running != null && !ready, stop = work::stop, photos = photos,
                attach = { work.attach(id, it) }, detach = { work.detach(id, it) }) {
                work.send(queue && running != null)
                queue = false
            }
        }
    }
    if (choosing) ModelSheet(state.models, thread?.selection, { choosing = false }, work::setModel)
}

@Composable
private fun ThreadBar(state: WorkState, thread: WorkThread?, work: Work, back: () -> Unit, chooseModel: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var modes by remember { mutableStateOf(false) }
    val project = state.projects.firstOrNull { it.id == thread?.project }?.title
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        ActionIcon(R.drawable.ic_back, stringResource(R.string.back), back)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(thread?.title ?: "T3 Code", maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(listOfNotNull(project, thread?.selection?.let { modelLabel(state.models, it, state.config.names[it.instance to it.model]) }).joinToString(" · "),
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (thread != null) Box {
            ActionIcon(R.drawable.ic_more, stringResource(R.string.work_options)) { menu = true }
            DropdownMenu(menu, { menu = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
                @Composable
                fun line(label: String, action: () -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; action() })
                line(stringResource(R.string.work_model), chooseModel)
                line("${stringResource(R.string.work_access)}: ${modeLabel(thread.mode)}") { modes = true }
                line(stringResource(if (thread.pinned) R.string.work_unpin else R.string.work_pin)) { work.pin(thread) }
                line(stringResource(if (thread.settled) R.string.work_reopen else R.string.work_settle)) { work.settle(thread) }
            }
        }
    }
    if (modes && thread != null) AlertDialog({ modes = false }, title = { Text(stringResource(R.string.work_access)) }, text = {
        Column {
            WorkModes.forEach { (id, label) ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { modes = false; work.setMode(id) }
                    .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(thread.mode == id, null)
                    Text(stringResource(label), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }, confirmButton = { TextButton({ modes = false }) { Text(stringResource(R.string.close)) } })
}

@Composable
private fun EntryRow(item: WorkItem, state: WorkState, work: Work) {
    val colors = MaterialTheme.colorScheme
    when (item.type) {
        "user_message" -> UserBubble(item.text, item.files, item.images, work, null)
        "assistant_message" -> SelectionContainer(Modifier.padding(top = 16.dp)) {
            Column {
                WorkMarkdown(item.text)
                WorkPictures(item.images, work)
                Attached(item.files)
            }
        }
        "proposed_plan" -> Panel(R.string.work_plan) { SelectionContainer { WorkMarkdown(item.text) } }
        "todo_list" -> Panel(R.string.work_todo) {
            item.steps.forEach { step ->
                Row(Modifier.padding(vertical = 4.dp)) {
                    Box(Modifier.padding(top = 3.dp).size(18.dp), contentAlignment = Alignment.Center) {
                        if (step.status == "completed") Glyph(R.drawable.ic_check, Modifier.size(16.dp))
                        else PulseDot(step.status == "running", false)
                    }
                    Text(step.text, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium,
                        color = if (step.status == "completed") colors.onSurfaceVariant else colors.onSurface,
                        fontWeight = if (step.status == "running") FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
        "checkpoint" -> Panel(R.string.work_files, "+${item.added} −${item.removed}") {
            item.files.take(12).forEach {
                Text(it, maxLines = 1, overflow = TextOverflow.StartEllipsis, fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp, color = colors.onSurfaceVariant)
            }
            if (item.files.size > 12) Text("+${item.files.size - 12}", style = MaterialTheme.typography.labelMedium)
        }
        "approval_request" -> ApprovalCard(item, item.request in state.responding, work)
        "user_input_request" -> QuestionCard(item, item.request in state.responding, work)
        "error" -> Panel(R.string.work_failed) { SelectionContainer { Text(item.text, style = MaterialTheme.typography.bodyMedium) } }
        "secret_request", "link_request", "handoff_request", "feedback_request" ->
            if (item.active) Panel(R.string.work_needs_you) { Text(stringResource(R.string.work_unsupported_request)) }
        else -> Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            HorizontalDivider(Modifier.weight(1f))
            Text(when (item.type) {
                "compaction" -> stringResource(R.string.work_compacted)
                "run_interrupt_result" -> stringResource(R.string.work_stopped)
                else -> item.text
            }, Modifier.padding(horizontal = 12.dp).widthIn(max = 280.dp), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            HorizontalDivider(Modifier.weight(1f))
        }
    }
}

@Composable
private fun Panel(title: Int, trailing: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(top = 14.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.padding(bottom = 6.dp)) {
                Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                if (trailing != null) Text(trailing, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}

@Composable
private fun Attached(files: List<String>) {
    if (files.isNotEmpty()) Text(files.joinToString(" · "), Modifier.padding(top = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun UserBubble(text: String, files: List<String>, images: List<WorkImage>, work: Work, status: String?) {
    val colors = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    var long by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalAlignment = Alignment.End) {
        Surface(Modifier.fillMaxWidth(0.88f).wrapContentWidth(Alignment.End), shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
            color = colors.surfaceContainerHigh, border = BorderStroke(1.dp, colors.outlineVariant)) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                WorkPictures(images, work)
                if (text.isNotBlank()) SelectionContainer {
                    Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = if (open) Int.MAX_VALUE else 12,
                        overflow = TextOverflow.Ellipsis, onTextLayout = { if (it.hasVisualOverflow) long = true })
                }
                Attached(files)
                if (long) Text(stringResource(if (open) R.string.work_less else R.string.work_more), Modifier.clickable { open = !open }
                    .heightIn(min = 44.dp).wrapContentHeight(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
        }
        if (status != null) Text(status, Modifier.padding(top = 4.dp, end = 4.dp), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun StepsRow(row: WorkRow.Steps, expanded: MutableMap<String, Boolean>, work: Work) {
    val colors = MaterialTheme.colorScheme
    val open = expanded[row.key] == true
    val current = row.items.lastOrNull().takeIf { row.live }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).animateContentSize(tween(200, easing = CentralEase))) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
            expanded[row.key] = !open
            if (!open && row.deferred != null) work.expand(row)
        }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.ic_code, Modifier.size(18.dp).graphicsLayer { alpha = 0.7f })
            // A running step replaces the previous one in place instead of growing the chat.
            AnimatedContent(current?.let { stepTitle(it) } ?: androidx.compose.ui.res.pluralStringResource(R.plurals.work_step_count, row.count, row.count),
                Modifier.weight(1f).padding(horizontal = 12.dp), label = "step",
                transitionSpec = { androidx.compose.animation.fadeIn(tween(140)) togetherWith androidx.compose.animation.fadeOut(tween(90)) }) {
                Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            val angle by animateFloatAsState(if (open) 180f else 0f, tween(180, easing = CentralEase))
            Glyph(R.drawable.ic_expand, Modifier.size(18.dp).graphicsLayer { rotationZ = angle })
        }
        if (open) {
            row.items.forEach { item -> key(item.id) { StepLine(item, expanded, work) } }
            if (row.deferred != null) TextButton({ work.expand(row) }) {
                Text(stringResource(if (row.items.isEmpty()) R.string.thread_loading else R.string.work_more_steps))
            }
        }
    }
}

private infix fun androidx.compose.animation.EnterTransition.togetherWith(exit: androidx.compose.animation.ExitTransition) =
    androidx.compose.animation.ContentTransform(this, exit, sizeTransform = null)

@Composable
private fun stepTitle(item: WorkItem): String = when (item.type) {
    "reasoning" -> item.text.lineSequence().firstOrNull { it.isNotBlank() }?.replace("**", "")?.trim() ?: stringResource(R.string.work_thinking)
    "file_change" -> item.text.substringAfterLast('/').substringAfterLast('\\') +
        if (item.added + item.removed > 0) "  +${item.added} −${item.removed}" else ""
    "user_input_request" -> item.questions.firstOrNull()?.text.orEmpty()
    else -> item.text
}

@Composable
private fun StepLine(item: WorkItem, expanded: MutableMap<String, Boolean>, work: Work) {
    val colors = MaterialTheme.colorScheme
    val key = "step:${item.id}"
    val open = expanded[key] == true
    val detail = if (item.type == "reasoning") item.text else if (item.type == "file_change") listOfNotNull(item.text, item.detail).joinToString("\n\n") else item.detail
    val title = stepTitle(item)
    val more = item.omitted || (detail != null && detail != title)
    Column(Modifier.fillMaxWidth().padding(start = 30.dp)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).then(if (!more) Modifier else Modifier.clickable {
            expanded[key] = !open
            if (!open && item.omitted) work.loadDetail(item)
        }).padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            if (item.active) PulseDot(true, false, Modifier.padding(end = 8.dp))
            Text(title, Modifier.weight(1f), maxLines = if (open) 6 else 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = if (item.status == "failed") colors.onSurface else colors.onSurfaceVariant,
                fontWeight = if (item.status == "failed") FontWeight.SemiBold else FontWeight.Normal)
        }
        if (open && detail != null) SelectionContainer(Modifier.padding(bottom = 8.dp)) {
            if (item.type == "reasoning") WorkMarkdown(detail) else CodeBlock(detail)
        }
    }
}

@Composable
private fun ApprovalCard(item: WorkItem, busy: Boolean, work: Work) {
    val request = item.request ?: return
    val colors = MaterialTheme.colorScheme
    Panel(R.string.work_approval) {
        // Nobody should approve a command with part of it off screen.
        SelectionContainer { CodeBlock(item.text, wrap = true) }
        item.detail?.let { Text(it, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
        val choices = item.options.ifEmpty { listOf(WorkOption("accept", ""), WorkOption("decline", "")) }
        item.options.mapNotNull(WorkOption::detail).distinct().forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { choice ->
                // Known decisions are translated. A decision added later keeps the server's label.
                val label = when (choice.id) {
                    "accept" -> stringResource(R.string.work_allow)
                    "acceptForSession" -> stringResource(R.string.work_allow_session)
                    "acceptAlways" -> stringResource(R.string.work_allow_always)
                    "decline" -> stringResource(R.string.work_deny)
                    "cancel" -> stringResource(R.string.work_deny_stop)
                    else -> choice.label.ifEmpty { choice.id }
                }
                if (choice.id == "accept") Button({ work.decide(request, choice.id) }, enabled = !busy) { Text(label) }
                else OutlinedButton({ work.decide(request, choice.id) }, enabled = !busy) { Text(label) }
            }
        }
    }
}

@Composable
private fun QuestionCard(item: WorkItem, busy: Boolean, work: Work) {
    val request = item.request ?: return
    val picked = remember(request) { mutableStateMapOf<String, List<String>>() }
    val typed = remember(request) { mutableStateMapOf<String, String>() }
    Panel(R.string.work_question) {
        item.questions.forEach { question ->
            Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(question.text, style = MaterialTheme.typography.titleMedium)
                question.options.forEach { option ->
                    val chosen = option.id in picked[question.id].orEmpty()
                    OutlinedCard({
                        val now = picked[question.id].orEmpty()
                        picked[question.id] = if (!question.multiple) listOf(option.id) else if (chosen) now - option.id else now + option.id
                        if (!question.multiple) typed.remove(question.id)
                    }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(if (chosen) 2.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(option.label, fontWeight = FontWeight.SemiBold)
                            option.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
                if (question.custom || question.options.isEmpty()) OutlinedTextField(typed[question.id].orEmpty(), {
                    typed[question.id] = it
                    if (!question.multiple && it.isNotBlank()) picked.remove(question.id)
                }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.work_other_answer)) }, maxLines = 5)
            }
        }
        val answers = item.questions.associate { question ->
            question.id to (picked[question.id].orEmpty() + listOfNotNull(typed[question.id]?.trim()?.ifEmpty { null }))
        }
        Button({ work.answer(request, answers, item.questions.filter(WorkQuestion::multiple).mapTo(HashSet(), WorkQuestion::id)) },
            enabled = !busy && answers.values.all(List<String>::isNotEmpty)) { Text(stringResource(R.string.work_answer)) }
    }
}

@Composable
internal fun WorkInput(text: String, update: (String) -> Unit, hint: String, busy: Boolean, enabled: Boolean, running: Boolean,
    stop: () -> Unit, photos: List<WorkPhoto>, attach: (List<Uri>) -> Unit, detach: (WorkPhoto) -> Unit, send: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val input = remember { MutableInteractionSource() }
    val focused by input.collectIsFocusedAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Work.MAX_PHOTOS), attach)
    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), shape = RoundedCornerShape(28.dp), color = colors.surface,
        border = BorderStroke(1.dp, if (focused) colors.outline else colors.outlineVariant)) {
        Column {
        if (photos.isNotEmpty()) PhotoStrip(photos, detach)
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.Bottom) {
            ActionIcon(R.drawable.ic_plus, stringResource(R.string.work_add_photo)) {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            BasicTextField(text, update, Modifier.weight(1f).padding(end = 8.dp).heightIn(min = 48.dp), interactionSource = input,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), maxLines = 8, decorationBox = { field ->
                    Box(Modifier.padding(vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) Text(hint, color = colors.onSurfaceVariant)
                        field()
                    }
                })
            val label = stringResource(if (running) R.string.work_stop else R.string.send)
            FilledIconButton({ if (running) stop() else send() }, Modifier.size(48.dp).semantics { contentDescription = label },
                enabled = running || (enabled && !busy && photos.all { it.image != null }), shape = CircleShape) {
                Crossfade(if (busy) 0 else if (running) R.drawable.ic_stop else R.drawable.ic_send, animationSpec = tween(140, easing = CentralEase)) {
                    if (it == 0) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Glyph(it)
                }
            }
        }
        }
    }
}

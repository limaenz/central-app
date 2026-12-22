package br.local.central

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

internal data class WorkOption(val id: String, val label: String, val detail: String? = null)

internal data class WorkSetting(val id: String, val label: String, val choices: List<WorkOption>, val default: String?)
internal data class WorkModel(val instance: String, val provider: String, val slug: String, val name: String,
    val default: Boolean, val settings: List<WorkSetting>)

/** [options] keeps the server's ids, so an option this app does not show survives a new message. */
internal data class WorkSelection(val instance: String, val model: String, val options: Map<String, Any> = emptyMap()) {
    fun json(): JSONObject = JSONObject().put("instanceId", instance).put("model", model).apply {
        if (options.isNotEmpty()) put("options", JSONArray(options.map { (id, value) ->
            JSONObject().put("id", id).put("value", value)
        }))
    }

    companion object {
        fun parse(json: JSONObject?): WorkSelection? {
            val model = json?.textOrNull("model") ?: return null
            return WorkSelection(json.textOrNull("instanceId") ?: return null, model,
                json.optJSONArray("options").objects().mapNotNull { option ->
                    option.opt("value")?.let { option.optString("id") to it }
                }.toMap())
        }
    }
}

internal data class WorkQuestion(val id: String, val header: String, val text: String, val options: List<WorkOption>,
    val multiple: Boolean, val custom: Boolean)
internal data class WorkStep(val text: String, val status: String)
internal data class WorkDeferred(val cursor: String, val count: Int)

internal data class WorkItem(
    val id: String, val run: String?, val ordinal: Long, val type: String, val status: String, val text: String,
    val at: Long = 0, val detail: String? = null, val streaming: Boolean = false, val omitted: Boolean = false,
    val request: String? = null, val message: String? = null, val intent: String? = null,
    val options: List<WorkOption> = emptyList(), val questions: List<WorkQuestion> = emptyList(),
    val steps: List<WorkStep> = emptyList(), val files: List<String> = emptyList(), val images: List<WorkImage> = emptyList(),
    val added: Int = 0, val removed: Int = 0, val deferred: WorkDeferred? = null, val local: Boolean = true,
    val folds: Boolean = deferred != null,
) {
    val active get() = status == "running" || status == "waiting" || status == "pending"

    companion object {
        fun parse(json: JSONObject, local: Boolean = true): WorkItem {
            val type = json.getString("type")
            val base = WorkItem(json.getString("id"), json.textOrNull("runId"), json.optLong("ordinal"), type,
                json.optString("status"), "", json.time("startedAt").takeIf { it > 0 } ?: json.time("updatedAt"),
                streaming = json.optBoolean("streaming"), local = local,
                omitted = json.optBoolean("outputOmitted") || json.optBoolean("textOmitted"),
                request = json.textOrNull("requestId"), message = json.textOrNull("messageId"),
                deferred = json.optJSONObject("deferredWork")?.let {
                    WorkDeferred(it.getString("cursor"), it.optInt("itemCount"))
                })
            return when (type) {
                "user_message", "assistant_message", "reasoning" -> base.copy(text = json.optString("text"),
                    intent = json.textOrNull("inputIntent"),
                    images = json.optJSONArray("attachments").objects().mapNotNull(WorkImage::parse),
                    files = json.optJSONArray("attachments").objects().filter { WorkImage.parse(it) == null }
                        .mapNotNull { it.textOrNull("name") ?: it.textOrNull("type") })
                "proposed_plan" -> base.copy(text = json.optString("markdown"))
                "todo_list" -> base.copy(text = json.optString("explanation"),
                    steps = json.optJSONArray("steps").objects().map { WorkStep(it.optString("text"), it.optString("status")) })
                "approval_request" -> base.copy(text = json.optString("prompt"), detail = json.textOrNull("reason"),
                    intent = json.textOrNull("requestKind"),
                    options = json.optJSONArray("options").objects().mapNotNull { option ->
                        option.textOrNull("decision")?.let {
                            WorkOption(it, option.optString("label"), option.textOrNull("warning"))
                        }
                    })
                "user_input_request" -> base.copy(text = "", questions = json.optJSONArray("questions").objects().map { q ->
                    WorkQuestion(q.getString("id"), q.optString("header"), q.optString("question"),
                        q.optJSONArray("options").objects().map {
                            WorkOption(it.textOrNull("value") ?: it.optString("label"), it.optString("label"), it.textOrNull("description"))
                        }, q.optBoolean("multiSelect"), q.optBoolean("allowCustomAnswer", true))
                })
                "command_execution" -> base.copy(
                    text = json.textOrNull("description") ?: json.optString("input").lineSequence().firstOrNull().orEmpty(),
                    detail = listOfNotNull(json.textOrNull("input"), json.textOrNull("output")).joinToString("\n\n").clip())
                "file_change" -> base.copy(text = json.optString("fileName"), added = json.optInt("additions"),
                    removed = json.optInt("deletions"), detail = json.textOrNull("diffStr")?.clip())
                "checkpoint" -> {
                    val files = json.optJSONArray("files").objects()
                    base.copy(text = "", files = files.map { it.optString("path") },
                        added = files.sumOf { it.optInt("additions") }, removed = files.sumOf { it.optInt("deletions") })
                }
                "error" -> base.copy(text = json.optJSONObject("failure")?.textOrNull("message") ?: json.optString("message"))
                "system_notice" -> base.copy(text = json.optString("message"))
                "subagent" -> base.copy(text = json.textOrNull("title") ?: json.optString("prompt").lineSequence().first(),
                    detail = (json.textOrNull("result") ?: json.textOrNull("progress") ?: json.textOrNull("prompt"))?.clip())
                "dynamic_tool" -> base.copy(text = json.textOrNull("title") ?: json.optString("toolName"),
                    detail = listOfNotNull(json.value("input"), json.value("output")).joinToString("\n\n").clip().ifEmpty { null })
                else -> base.copy(text = json.textOrNull("title") ?: json.textOrNull("pattern") ?: json.textOrNull("query")
                    ?: json.textOrNull("label") ?: json.textOrNull("summary") ?: "")
            }
        }

        private fun JSONObject.value(name: String): String? = when (val value = opt(name)) {
            null, JSONObject.NULL -> null
            is JSONObject -> value.toString(2)
            is JSONArray -> value.toString(2)
            else -> value.toString()
        }

        private fun String.clip() = if (length > 12_000) take(12_000) + "\n…" else this
    }
}

internal data class WorkRun(val id: String, val status: String, val message: String?, val startedAt: Long)
internal data class WorkQueued(val run: String, val text: String)

internal data class WorkChat(
    val id: String, val rows: List<WorkRow> = emptyList(), val queued: List<WorkQueued> = emptyList(),
    val messages: Set<String> = emptySet(), val running: WorkRun? = null, val cursor: String? = null,
    val loading: Boolean = true, val loadingOlder: Boolean = false,
)

/** What the chat draws, oldest first. */
internal sealed interface WorkRow {
    val key: String
    data class Entry(val item: WorkItem) : WorkRow { override val key get() = item.id }
    data class Steps(val items: List<WorkItem>, val deferred: WorkDeferred?, val anchor: String, val live: Boolean) : WorkRow {
        override val key get() = "steps:$anchor"
        val count get() = items.size + (deferred?.count ?: 0)
    }
}

/** Mutable history of one thread. It follows the ordering rules of the official client. */
internal class WorkTimeline(val id: String) {
    private val items = ArrayList<WorkItem>()
    private val runs = LinkedHashMap<String, WorkRun>()
    private val requests = HashMap<String, String>()
    private val prompts = HashMap<String, String>()
    private var floor = -1L
    var cursor: String? = null
        private set
    var loaded = false
        private set

    /** Returns false when the stream no longer matches and needs a fresh snapshot. */
    fun apply(event: JSONObject): Boolean {
        when (event.optString("kind")) {
            "snapshot" -> {
                items.clear(); runs.clear(); requests.clear(); prompts.clear()
                val projection = event.getJSONObject("projection")
                projection.optJSONArray("runs").objects().forEach(::run)
                projection.optJSONArray("runtimeRequests").objects().forEach(::request)
                projection.optJSONArray("messages").objects().forEach(::prompt)
                projection.optJSONArray("visibleTurnItems").objects().mapNotNullTo(items, ::row)
                cursor = event.textOrNull("historyCursor").takeIf { event.optBoolean("hasMoreHistory") }
                floor = if (event.isNull("latestLocalTurnOrdinal")) -1 else event.optLong("latestLocalTurnOrdinal", -1)
                loaded = true
            }
            "event" -> {
                val value = event.getJSONObject("event")
                val payload = value.optJSONObject("payload") ?: return true
                when (value.optString("type")) {
                    "turn-item.updated" -> parse(payload)?.let(::put)
                    "run.created", "run.updated" -> run(payload)
                    "runtime-request.updated" -> request(payload)
                    "message.updated" -> prompt(payload)
                }
            }
            "text-delta" -> return delta(event)
            "snapshot-required" -> return false
        }
        return true
    }

    /** A newer server can send an item this version cannot read. The rest of the chat still opens. */
    private fun parse(json: JSONObject?, local: Boolean = true): WorkItem? =
        json?.let { runCatching { WorkItem.parse(it, local) }.getOrNull() }

    private fun row(json: JSONObject) =
        parse(json.optJSONObject("item"), json.optString("visibility", "local") == "local")

    private fun run(json: JSONObject) {
        val id = json.getString("id")
        runs[id] = WorkRun(id, json.optString("status"), json.textOrNull("userMessageId"), json.time("startedAt"))
    }

    private fun request(json: JSONObject) { requests[json.getString("id")] = json.optString("status") }
    private fun prompt(json: JSONObject) {
        if (json.optString("role") == "user") prompts[json.getString("id")] = json.optString("text")
    }

    private fun put(next: WorkItem) {
        val index = items.indexOfLast { it.id == next.id }
        if (index >= 0 && items[index].ordinal == next.ordinal) {
            items[index] = next.copy(deferred = next.deferred ?: items[index].deferred, folds = next.folds || items[index].folds)
            return
        }
        // An update to history outside the loaded window stays out until its page is requested.
        if (index < 0 && runs[next.run]?.status !in Busy && next.ordinal <= floor &&
            items.none { it.local && it.run == next.run && it.run != null && it.ordinal <= next.ordinal }) return
        if (index >= 0) items.removeAt(index)
        val before = items.indexOfFirst { it.local && it.ordinal > next.ordinal }
        if (before < 0) items += next else items.add(before, next)
    }

    private fun delta(event: JSONObject): Boolean {
        val target = if (event.optString("target") == "turn-item") event.getString("id")
            else event.textOrNull("mirrorItemId") ?: return true
        val index = items.indexOfLast { it.id == target }
        // Text for an item outside the window has nothing to update.
        if (index < 0) return true
        val item = items[index]
        if (item.text.length != event.optInt("offset", -1)) return false
        val done = event.optBoolean("done")
        items[index] = item.copy(text = item.text + event.optString("chunk"), streaming = !done,
            status = if (done) "completed" else item.status)
        return true
    }

    fun addOlder(page: JSONObject) {
        val known = items.mapTo(HashSet(), WorkItem::id)
        items.addAll(0, page.optJSONArray("items").objects().mapNotNull(::row).filter { it.id !in known })
        cursor = page.textOrNull("nextCursor").takeIf { page.optBoolean("hasMoreHistory", true) }
    }

    /** Puts the steps the server had folded back before the item that announced them. */
    fun expand(anchor: String, page: JSONObject) {
        val index = items.indexOfFirst { it.id == anchor }
        val deferred = items.getOrNull(index)?.deferred ?: return
        val next = page.textOrNull("nextCursor")
        val known = items.mapTo(HashSet(), WorkItem::id)
        val rows = page.optJSONArray("items").objects().mapNotNull(::row).filter { it.id !in known }
        items[index] = items[index].copy(deferred = if (next == null || rows.isEmpty()) null else
            WorkDeferred(next, (deferred.count - rows.size).coerceAtLeast(1)))
        rows.forEach { row ->
            val at = items.indexOfFirst { it.local == row.local && it.ordinal > row.ordinal }
            if (at < 0) items += row else items.add(at, row)
        }
    }

    fun replace(json: JSONObject) {
        val next = parse(json) ?: return
        val index = items.indexOfFirst { it.id == next.id }
        if (index >= 0) items[index] = next.copy(omitted = false, deferred = items[index].deferred, folds = items[index].folds, local = items[index].local)
    }

    fun chat(): WorkChat {
        val running = runs.values.lastOrNull { it.status in Busy && it.status != "queued" }
        val visible = items.filter { item ->
            when (runs[item.run]?.status) {
                "rolled_back" -> false
                "queued", "cancelled" -> item.type != "user_message" || item.intent != "queued_turn"
                else -> true
            }
        }
        val queued = runs.values.filter { it.status == "queued" }.map { run ->
            WorkQueued(run.id, run.message?.let { id -> prompts[id] ?: items.firstOrNull { it.message == id }?.text }.orEmpty())
        }
        return WorkChat(id, workRows(visible, requests, running?.id), queued,
            prompts.keys + items.mapNotNull(WorkItem::message), running, cursor, loading = !loaded)
    }
}

private val Conversation = setOf("user_message", "assistant_message", "proposed_plan", "todo_list", "error",
    "system_notice", "compaction", "run_interrupt_result", "secret_request", "link_request", "handoff_request", "feedback_request")
private val Silent = setOf("run_interrupt_request", "thread_created", "handoff")

internal fun workRows(items: List<WorkItem>, requests: Map<String, String>, running: String?): List<WorkRow> {
    val rows = ArrayList<WorkRow>()
    val steps = ArrayList<WorkItem>()
    // The item that announces folded steps names the block, before and after they are loaded.
    var fold: WorkItem? = null
    fun flush() {
        val anchor = fold
        if (steps.isNotEmpty() || anchor?.deferred != null) rows += WorkRow.Steps(steps.toList(), anchor?.deferred,
            anchor?.id ?: steps.first().id, live = running != null && steps.lastOrNull()?.run == running)
        steps.clear()
        fold = null
    }
    for (item in items) {
        val waiting = item.request != null && requests[item.request] == "pending" && item.active
        val entry = when (item.type) {
            in Silent -> null
            "checkpoint" -> item.files.isNotEmpty()
            "approval_request", "user_input_request" -> waiting
            "assistant_message" -> if (item.text.isBlank() && item.files.isEmpty() && item.images.isEmpty()) null else true
            else -> item.type in Conversation
        }
        if (item.folds) {
            if (fold != null) flush()
            fold = item
        }
        if (entry == true) {
            flush()
            rows += WorkRow.Entry(item)
        // Empty checkpoints carry no information for the reader.
        } else if (entry == false && item.type != "checkpoint" && (item.text.isNotBlank() || item.questions.isNotEmpty())) {
            steps += item
        }
    }
    flush()
    // Work after the last visible message belongs to the current run.
    val last = rows.lastOrNull()
    if (last is WorkRow.Steps && !last.live && running != null && last.items.lastOrNull()?.run == running) {
        rows[rows.lastIndex] = last.copy(live = true)
    } else for (i in 0 until rows.lastIndex) (rows[i] as? WorkRow.Steps)?.let { if (it.live) rows[i] = it.copy(live = false) }
    // The list crashes on a repeated key. A server that repeats an item must not close the app.
    return rows.distinctBy(WorkRow::key)
}

internal fun parseModels(config: JSONObject): List<WorkModel> = config.optJSONArray("providers").objects()
    .filter { it.optBoolean("enabled", true) && it.optBoolean("installed", true) }
    .flatMap { provider ->
        val instance = provider.getString("instanceId")
        provider.optJSONArray("models").objects().filterNot { it.optBoolean("isLegacy") }.map { model ->
            WorkModel(instance, provider.textOrNull("displayName") ?: instance, model.getString("slug"),
                model.textOrNull("name") ?: model.getString("slug"), model.optBoolean("isDefault"),
                model.optJSONObject("capabilities")?.optJSONArray("optionDescriptors").objects()
                    .filter { it.optString("type") == "select" }.mapNotNull { option ->
                        val choices = option.optJSONArray("options").objects()
                        if (choices.size < 2) null else WorkSetting(option.getString("id"), option.optString("label"),
                            choices.map { WorkOption(it.getString("id"), it.optString("label")) },
                            option.textOrNull("currentValue") ?: choices.firstOrNull { it.optBoolean("isDefault") }?.getString("id"))
                    })
        }
    }

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

internal fun JSONObject.time(name: String): Long =
    textOrNull(name)?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L

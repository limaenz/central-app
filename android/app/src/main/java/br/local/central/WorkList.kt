package br.local.central

import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject

/** The letters and color that stand for a project, equal to the ones the official apps draw. */
internal data class WorkMark(val text: String, val color: Int) {
    companion object {
        val Colors = listOf("gray", "red", "orange", "amber", "yellow", "lime", "green", "emerald", "teal", "cyan", "sky",
            "blue", "indigo", "violet", "purple", "fuchsia", "pink", "rose")
        private val Word = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}\\p{M}]*")
        private val Letter = Regex("\\P{M}\\p{M}*")
        private val Single = Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}].*")

        fun of(name: String, icon: JSONObject? = null): WorkMark {
            val color = icon?.textOrNull("color")?.let(Colors::indexOf)?.takeIf { it >= 0 } ?: color(name)
            val text = when (icon?.optString("kind")) {
                "emoji" -> icon.textOrNull("emoji")
                "monogram" -> icon.textOrNull("text")
                else -> icon?.textOrNull("monogramText")
            }
            return WorkMark(text ?: letters(name), color)
        }

        private fun normal(name: String) = Normalizer.normalize(name, Normalizer.Form.NFKC).trim()

        fun letters(name: String): String {
            val words = Word.findAll(normal(name)).map { it.value }.toList()
            if (words.isEmpty()) return "PR"
            fun split(word: String) = Letter.findAll(word).map { it.value }.toList()
            val first = split(words.first())
            if (Single.matches(first.first())) return first.first()
            val second = first.drop(1).firstOrNull { letter -> letter.any(Char::isDigit) }
                ?: if (words.size > 1) split(words.last()).first() else first.last()
            // Some letters become two in upper case. One per slot keeps both initials.
            return split(first.first().uppercase()).first() + split(second.uppercase()).first()
        }

        private fun color(name: String): Int {
            val seed = normal(name).lowercase().ifEmpty { "project" }
            return seed.codePoints().toArray().fold(0) { index, code -> (index * 31 + code) % Colors.size }
        }
    }
}

internal data class WorkProject(val id: String, val title: String, val root: String = "", val mark: WorkMark = WorkMark.of(title),
    val scratch: Boolean = false)

/** In the order of precedence the official list uses. The first four wait for the reader. */
internal enum class WorkStatus { Approval, Input, Action, Request, Preparing, Working, Waiting, Failed, Limited, Done, Ready }

/** In the order they are shown. */
internal enum class WorkShelf { Pinned, Active, Working, Snoozed, Settled }

internal val Busy = setOf("preparing", "queued", "starting", "running", "waiting")

/** [ready] only when the server says it is open and not a draft. A pull request found by branch comes without a state. */
internal data class WorkPull(val number: Int, val ready: Boolean = false, val branch: Boolean = false)

internal data class WorkThread(
    val id: String, val project: String, val title: String, val state: WorkStatus, val working: Boolean, val mode: String,
    val selection: WorkSelection?, val pull: WorkPull?, val error: String?,
    /** Start of what [state] describes, or 0 when the server names none. */
    val since: Long,
    val activeAt: Long, val completedAt: Long, val visitedAt: Long, val settledAt: Long, val returnedAt: Long, val sentAt: Long,
    val pinned: Boolean, val pinKey: String?, val order: String, val settled: Boolean,
    val snoozedUntil: Long, val raised: Boolean, val coveredBy: String?,
) {
    val asks get() = state <= WorkStatus.Request
    val busy get() = state == WorkStatus.Preparing || state == WorkStatus.Working || state == WorkStatus.Waiting
    val failed get() = state == WorkStatus.Failed || state == WorkStatus.Limited

    fun shelf(now: Long) = when {
        snoozedUntil > now && !raised -> WorkShelf.Snoozed
        settled -> WorkShelf.Settled
        pinned -> WorkShelf.Pinned
        working -> WorkShelf.Working
        else -> WorkShelf.Active
    }

    /** A subagent's request shows on the chat the reader can open. */
    fun asked(status: WorkStatus) = if (asks && state <= status) this else copy(state = status, working = false, since = 0, raised = true)

    companion object {
        /** Returns null for rows the official list also leaves out, such as subagents. */
        fun parse(json: JSONObject): WorkThread? {
            if (!json.listed() || !json.isNull("archivedAt") || !json.isNull("deletedAt")) return null
            val status = json.optString("status", "idle")
            val run = json.textOrNull("latestRunId")
            val requested = json.time("latestRunRequestedAt")
            val started = json.time("latestRunStartedAt")
            val completed = json.time("latestRunCompletedAt")
            val visited = json.time("lastVisitedAt")
            val created = json.time("createdAt")
            // The agent's own turn ended, but work it waits on still runs.
            val parked = status != "failed" && json.optJSONArray("pendingBackgroundTasks").objects().any {
                it.optBoolean("awaited") || it.optString("kind") == "subagent" || it.optString("kind") == "background_task"
            }
            val runtime = if (parked) "idle" else json.textOrNull("activityRunStatus") ?: status.takeIf { run != null }
            val asks = json.asks()
            val seen = status == "failed" && run != null && visited > 0 && maxOf(completed, started.takeIf { completed == 0L } ?: 0) <= visited
            val state = asks ?: when (runtime) {
                "preparing" -> WorkStatus.Preparing
                "running" -> if (json.optBoolean("blockedOnThreadWait")) WorkStatus.Waiting else WorkStatus.Working
                in Busy -> WorkStatus.Working
                "idle" -> WorkStatus.Waiting
                "failed" -> when {
                    json.optString("lastErrorClass") == "usage_limit" -> WorkStatus.Limited
                    seen -> null
                    else -> WorkStatus.Failed
                }
                else -> null
            } ?: if (visited in 1..<completed && status != "interrupted" && status != "cancelled" && !json.optBoolean("latestRunQuiet"))
                WorkStatus.Done else WorkStatus.Ready
            val planned = json.optString("interactionMode") == "plan" && json.optBoolean("hasActionableProposedPlan") &&
                run != null && status !in Busy && json.textOrNull("activeRunId") != run
            val returned = maxOf(created, json.time("unsettledAt"), requested, completed)
            val snoozed = json.time("snoozedAt")
            return WorkThread(json.getString("id"), json.optString("projectId"), json.optString("title"), state,
                // A group keeps its place while its members work.
                working = asks == null && (runtime in Busy || runtime == "idle") && !planned && json.isNull("group"), json.optString("runtimeMode"),
                WorkSelection.parse(json.optJSONObject("modelSelection")), pull(json), json.textOrNull("lastError"),
                since = when (state) {
                    WorkStatus.Preparing, WorkStatus.Working -> if (json.has("activityRunStartedAt")) json.time("activityRunStartedAt")
                        else if (completed == 0L) maxOf(started, requested) else 0
                    WorkStatus.Waiting -> completed
                    else -> 0
                },
                activeAt = maxOf(json.time("latestUserMessageAt"), requested, started, completed).takeIf { it > 0 }
                    ?: json.time("updatedAt").takeIf { it > 0 } ?: created,
                completed, visited, json.time("settledAt"), returned,
                sentAt = maxOf(created, json.time(if (json.has("latestUserAuthoredMessageAt")) "latestUserAuthoredMessageAt" else "latestRunRequestedAt")),
                !json.isNull("pinnedAt"), json.textOrNull("pinOrderKey"), order(json, returned),
                json.optString("settledOverride") == "settled", json.time("snoozedUntil"),
                raised = when (asks) {
                    // Putting a question off means "ask me later". Only a newer one ends that.
                    WorkStatus.Input, WorkStatus.Action -> snoozed == 0L || json.askedAt().let { it == 0L || it > snoozed }
                    null -> status == "failed" && (snoozed == 0L || completed > snoozed)
                    else -> true
                },
                coveredBy = json.optJSONObject("handoff")?.takeIf { it.optString("state") == "departed" }?.textOrNull("threadId")
                    ?: json.optJSONObject("delegatedFrom")?.textOrNull("threadId"))
        }

        private fun pull(json: JSONObject): WorkPull? {
            val links = json.optJSONArray("pullRequests").objects()
            fun open(link: JSONObject) = link.optJSONObject("snapshot")?.optString("state").let { it == null || it == "open" }
            val own = links.filter { it.optString("source") != "stack" && it.optString("source") != "stack-dismissed" }
                .maxWithOrNull(compareBy<JSONObject> { open(it) }.thenBy { it.time("linkedAt") })
            if (own != null) return WorkPull(own.optInt("number"),
                own.optJSONObject("snapshot")?.let { it.optString("state") == "open" && !it.optBoolean("isDraft") } == true)
            json.optJSONObject("linkedPullRequest")?.let { return WorkPull(it.optInt("number")) }
            val branch = json.optJSONObject("branchPullRequest") ?: return null
            if (links.any { it.optString("source") == "stack-dismissed" && it.optString("url") == branch.optString("url") }) return null
            return WorkPull(branch.optInt("number"), branch = json.isNull("worktreePath"))
        }

        /** A place chosen by hand holds until the chat comes back with something newer. */
        private fun order(json: JSONObject, returned: Long): String {
            val key = json.textOrNull("activeOrderKey")
            val at = json.time("activeOrderAt")
            return if (key == null || at == 0L || returned > at) orderKey(returned) else maxOf(key, orderKey(at + 60_000))
        }

        /** Newer times sort first, in the same text form as the keys the server stores. */
        fun orderKey(time: Long): String {
            var value = MaxKey - time.coerceIn(0, MaxKey)
            val letters = CharArray(10)
            for (index in 9 downTo 0) { letters[index] = 'a' + (value % 26).toInt(); value /= 26 }
            return "0${String(letters)}n"
        }

        private const val MaxKey = 141_167_095_653_375L
    }
}

private fun JSONObject.listed() = optJSONObject("lineage").let {
    it?.optString("relationshipToParent") != "subagent" && it?.optBoolean("sideChat") != true && it?.optBoolean("workflowStep") != true
}

private fun JSONObject.asks(): WorkStatus? = when (optJSONObject("pendingRuntimeRequest")?.optString("kind")) {
    null, "auth_refresh" -> when {
        optJSONArray("pendingBackgroundTasks").objects().any { it.optBoolean("needsUserAction") } -> WorkStatus.Action
        optInt("pendingGuestMessageCount") > 0 -> WorkStatus.Request
        else -> null
    }
    "user_input" -> WorkStatus.Input
    else -> WorkStatus.Approval
}

private fun JSONObject.askedAt() = maxOf(optJSONObject("pendingRuntimeRequest")?.time("createdAt") ?: 0,
    optJSONArray("pendingBackgroundTasks").objects().maxOfOrNull { it.time("needsUserActionAt") } ?: 0)

/** Each section in the order of the official list. */
internal fun workSections(threads: List<WorkThread>, now: Long): Map<WorkShelf, List<WorkThread>> =
    threads.groupBy { it.shelf(now) }.mapValues { (shelf, rows) ->
        rows.sortedWith(when (shelf) {
            WorkShelf.Pinned -> compareBy<WorkThread, String?>(nullsLast()) { it.pinKey }.thenByDescending { it.returnedAt }
            WorkShelf.Active -> compareBy(WorkThread::order)
            WorkShelf.Working -> compareByDescending(WorkThread::sentAt)
            WorkShelf.Snoozed -> compareBy(WorkThread::snoozedUntil)
            WorkShelf.Settled -> compareByDescending { it.settledAt.takeIf { at -> at > 0 } ?: it.activeAt }
        }.thenBy(WorkThread::id))
    }

/** Mutable view of the thread list. One coroutine owns it. */
internal class WorkShell {
    private val threads = LinkedHashMap<String, JSONObject>()
    private val projects = LinkedHashMap<String, Pair<WorkProject, JSONObject>>()
    private val parsed = HashMap<String, WorkThread?>()
    private var before = 0L
    private var counts = emptyMap<String, Int>()
    var older: JSONObject? = null
        private set

    /** Returns false when the server asks for a fresh subscription. */
    fun apply(event: JSONObject): Boolean {
        when (event.optString("kind")) {
            // A second snapshot can only add repository details to the projects. It carries no thread rows.
            "snapshot" -> if (event.has("resolvedRepositoryIdentityRoots")) {
                event.getJSONObject("snapshot").optJSONArray("projects").objects().forEach(::project)
            } else {
                val snapshot = event.getJSONObject("snapshot")
                threads.clear(); projects.clear(); parsed.clear()
                snapshot.optJSONArray("threads").objects().forEach(::put)
                snapshot.optJSONArray("projects").objects().forEach(::project)
                val settled = snapshot.optJSONObject("olderSettled")
                counts = settled?.optJSONArray("counts").objects().associate { it.optString("projectId") to it.optInt("count") }
                before = settled?.time("before") ?: 0
                older = settled?.textOrNull("before")?.takeIf { olderCounts().isNotEmpty() }?.let { JSONObject().put("settledAt", it) }
            }
            "thread.updated" -> event.getJSONObject("thread").let {
                if (event.optString("location") == "archive") remove(it.getString("id")) else put(it)
            }
            "thread.removed" -> if (event.optString("location") != "archive") remove(event.getString("threadId"))
            "project.updated" -> project(event.getJSONObject("project"))
            "project.removed" -> projects.remove(event.getString("projectId"))
            "snapshot-required" -> return false
        }
        return true
    }

    fun addOlder(page: JSONObject) {
        val rows = page.optJSONArray("threads").objects()
        rows.forEach { if (it.getString("id") !in threads) put(it) }
        val last = rows.lastOrNull()
        older = if (last == null || olderCounts().isEmpty()) null else
            JSONObject().put("settledAt", last.opt("settledAt")).put("threadId", last.getString("id"))
        if (older == null) counts = emptyMap()
    }

    /** Settled chats still on the server, by project. The server also counts the ones it already sent. */
    fun olderCounts(): Map<String, Int> {
        if (counts.isEmpty()) return counts
        val held = threads.values.filter {
            it.listed() && it.isNull("delegatedFrom") && it.optString("settledOverride") == "settled" && it.time("settledAt") in 1..<before
        }.groupingBy { it.optString("projectId") }.eachCount()
        return counts.mapValues { (project, count) -> count - (held[project] ?: 0) }.filterValues { it > 0 }
    }

    private fun put(thread: JSONObject) {
        val id = thread.getString("id")
        threads[id] = thread
        parsed.remove(id)
    }

    private fun remove(id: String) { threads.remove(id); parsed.remove(id) }

    private fun project(json: JSONObject) {
        val id = json.getString("id")
        if (!json.isNull("deletedAt") || !json.isNull("archivedAt")) projects.remove(id)
        else {
            val root = folder(json.optString("workspaceRoot"))
            val title = json.textOrNull("title") ?: root.substringAfterLast('/')
            val scratch = json.optBoolean("isScratch")
            projects[id] = WorkProject(id, title, root, WorkMark.of(title, json.optJSONObject("projectIcon")), scratch) to
                JSONObject().put("id", id).put("title", title).put("workspaceRoot", root)
                    .put("projectIcon", json.opt("projectIcon")).put("isScratch", scratch)
        }
    }

    /** Latest activity first. */
    fun threads(): List<WorkThread> {
        val rows = threads.mapNotNull { (id, json) -> parsed.getOrPut(id) { WorkThread.parse(json) } }
        val asked = asked()
        val linked = rows.mapNotNullTo(HashSet()) { row -> row.pull?.takeIf { !it.branch }?.let { row.project to it.number } }
        val listed = rows.mapTo(HashSet(), WorkThread::id)
        return rows.mapNotNull { row ->
            val pull = row.pull
            when {
                // The chat it continues in, or the one that delegated it, already stands for this copy.
                row.coveredBy != null && row.coveredBy in listed -> null
                // Chats in the same folder share its branch. The pull request belongs to the one that linked it.
                pull != null && pull.branch && (row.project to pull.number) in linked -> row.copy(pull = null)
                else -> row
            }?.let { found -> asked[found.id]?.let(found::asked) ?: found }
        }.sortedByDescending(WorkThread::activeAt)
    }

    /** What running subagents ask, by the chat above them. */
    private fun asked(): Map<String, WorkStatus> {
        val result = HashMap<String, WorkStatus>()
        fun live(json: JSONObject) = json.textOrNull("activityRunStatus") != null ||
            !json.has("activityRunStatus") && json.optString("status").let { it in Busy && it != "queued" }
        for (child in threads.values) {
            if (child.optJSONObject("lineage")?.optString("relationshipToParent") != "subagent" ||
                child.optString("creationSource") == "provider" || !live(child)) continue
            val status = child.asks()?.takeIf { it == WorkStatus.Approval || it == WorkStatus.Input } ?: continue
            val seen = hashSetOf(child.getString("id"))
            var id = child.optJSONObject("lineage")?.textOrNull("parentThreadId")
            while (id != null && seen.add(id)) {
                val parent = threads[id]
                // A running chat can answer its subagent's question by itself.
                if (status == WorkStatus.Input && (parent == null || live(parent))) break
                result[id] = minOf(result[id] ?: status, status)
                id = parent?.optJSONObject("lineage")?.takeIf { it.optString("relationshipToParent") == "subagent" }?.textOrNull("parentThreadId")
            }
        }
        return result
    }

    /** Two checkouts can share a name, so those also show the folder they are in. */
    fun projects(): List<WorkProject> {
        val all = projects.values.map { it.first }
        val names = all.groupingBy { it.title.lowercase() }.eachCount()
        return all.map {
            val folder = it.root.substringBeforeLast('/', "").substringAfterLast('/')
            if (names[it.title.lowercase()] == 1 || folder.isEmpty()) it else it.copy(title = "${it.title} · $folder")
        }.sortedBy { it.title.lowercase() }
    }

    /** The same shape as the server snapshot, so the saved list needs no second parser. */
    fun save(): JSONObject = JSONObject().put("kind", "snapshot").put("snapshot", JSONObject()
        .put("threads", JSONArray(threads.values.filter { it.optString("settledOverride") != "settled" }))
        .put("projects", JSONArray(projects.values.map { it.second })))
}

internal fun folder(path: String) = path.replace('\\', '/').trimEnd('/')

/** One configured agent account. [accent] is a color the owner picked to tell accounts apart. */
internal data class WorkProvider(val driver: String, val name: String, val accent: Int?, val badge: String?)

/** The part of the server settings this app shows. */
internal data class WorkConfig(val models: List<WorkModel> = emptyList(), val providers: Map<String, WorkProvider> = emptyMap(),
    /** Models a chat may still use after the picker drops them. */
    val names: Map<Pair<String, String>, String> = emptyMap(), val scratch: String? = null) {
    companion object {
        fun parse(json: JSONObject): WorkConfig {
            val all = json.optJSONArray("providers").objects()
            val drivers = all.filter { it.optBoolean("enabled", true) }.groupingBy { it.optString("driver") }.eachCount()
            return WorkConfig(parseModels(json), all.associate { provider ->
                val driver = provider.optString("driver")
                val name = provider.textOrNull("displayName") ?: provider.getString("instanceId")
                val accent = provider.textOrNull("accentColor")?.trim()?.takeIf { Regex("#[0-9a-fA-F]{6}").matches(it) }
                    ?.let { (0xFF000000 or it.drop(1).toLong(16)).toInt() }
                provider.getString("instanceId") to WorkProvider(driver, name, accent,
                    initials(name).takeIf { accent != null || (drivers[driver] ?: 0) > 1 })
            }, all.flatMap { provider -> provider.optJSONArray("models").objects().mapNotNull { model ->
                model.textOrNull("name")?.let { (provider.getString("instanceId") to model.getString("slug")) to it }
            } }.toMap(), json.textOrNull("scratchWorkspaceRoot")?.let(::folder))
        }

        /** Punctuation parts words, and a single word parts at its inner capitals: "ClaudeProx" is CP. */
        fun initials(name: String): String {
            fun words(text: String) = text.split(' ').map { it.trim('\'', '’') }.filter(String::isNotBlank)
            var words = words(name.replace(Regex("[\\p{P}&&[^'’]]+"), " "))
            if (words.size == 1) words = words(words.single().replace(Regex("(\\p{Ll})(\\p{Lu})"), "$1 $2"))
            return if (words.size == 1) words.single().take(2).uppercase() else words.take(2).joinToString("") { it.take(1).uppercase() }
        }

        /** Keeps what [parse] reads. The full settings are twenty times larger. */
        fun slim(json: JSONObject): JSONObject = JSONObject().put("scratchWorkspaceRoot", json.opt("scratchWorkspaceRoot"))
            .put("providers", JSONArray(json.optJSONArray("providers").objects().map { provider ->
                JSONObject().apply {
                    for (name in listOf("instanceId", "driver", "displayName", "accentColor", "enabled", "installed", "models"))
                        put(name, provider.opt(name))
                }
            }))
    }
}

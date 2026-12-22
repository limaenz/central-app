package br.local.central

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WorkModelTest {
    private fun thread(id: String, extra: String = "") = """{"id":"$id","projectId":"p","title":"Title $id","status":"completed",
        "modelSelection":{"instanceId":"codex","model":"m","options":[{"id":"effort","value":"high"},{"id":"fast","value":true}]},
        "runtimeMode":"auto","lineage":{"parentThreadId":null,"relationshipToParent":null},"archivedAt":null,"deletedAt":null,
        "createdAt":"2026-01-01T00:00:00.000Z","latestRunCompletedAt":"2026-01-01T01:00:00.000Z"${if (extra.isEmpty()) "" else ",$extra"}}"""

    private fun shell(vararg threads: String, settled: String = "") = JSONObject("""{"kind":"snapshot","snapshot":{
        "threads":[${threads.joinToString(",")}],"projects":[{"id":"p","title":"Project"}]$settled}}""")

    @Test fun `groups the list like the official app`() {
        val shell = WorkShell()
        shell.apply(shell(thread("a"), thread("b", """"status":"running","pendingRuntimeRequest":{"id":"r","kind":"command"}""").replaceFirst(""""status":"completed",""", ""),
            thread("c", """"settledOverride":"settled""""), thread("d", """"pinnedAt":"2026-01-01T00:00:00.000Z""""),
            thread("e", """"snoozedUntil":"2026-02-01T00:00:00.000Z""""),
            thread("child").replace(""""relationshipToParent":null""", """"relationshipToParent":"subagent""""),
            thread("old").replace(""""archivedAt":null""", """"archivedAt":"2026-01-01T00:00:00.000Z"""")))
        val now = java.time.Instant.parse("2026-01-15T00:00:00Z").toEpochMilli()
        assertEquals(mapOf("a" to WorkShelf.Active, "b" to WorkShelf.Active, "c" to WorkShelf.Settled, "d" to WorkShelf.Pinned,
            "e" to WorkShelf.Snoozed), shell.threads().associate { it.id to it.shelf(now) })
        assertEquals(WorkStatus.Approval, shell.threads().first { it.id == "b" }.state)
    }

    @Test fun `follows list updates and keeps unknown model options`() {
        val shell = WorkShell()
        shell.apply(shell(thread("a")))
        shell.apply(JSONObject("""{"kind":"thread.updated","location":"active","thread":${thread("b")}}"""))
        shell.apply(JSONObject("""{"kind":"thread.updated","location":"archive","thread":${thread("a")}}"""))
        assertEquals(listOf("b"), shell.threads().map(WorkThread::id))
        val options = shell.threads().single().selection!!.json().getJSONArray("options")
        assertEquals(setOf("high", true), options.objects().map { it.get("value") }.toSet())
        shell.apply(JSONObject("""{"kind":"snapshot","snapshot":{"threads":[],"projects":[{"id":"p","title":"Project"}]},"resolvedRepositoryIdentityRoots":[]}"""))
        assertEquals(1, shell.threads().size)
        assertFalse(shell.apply(JSONObject("""{"kind":"snapshot-required"}""")))
        val restored = WorkShell().apply { apply(shell.save()) }
        assertEquals(shell.threads(), restored.threads())
        assertEquals("Project", restored.projects().single().title)
    }

    @Test fun `pages older settled threads until none are left`() {
        val shell = WorkShell()
        shell.apply(shell(thread("a"), settled = ""","olderSettled":{"before":"2026-01-01T00:00:00.000Z","counts":[{"projectId":"p","count":2}]}"""))
        assertEquals(mapOf("p" to 2), shell.olderCounts())
        assertEquals("2026-01-01T00:00:00.000Z", shell.older!!.getString("settledAt"))
        shell.addOlder(JSONObject().put("threads", JSONArray().put(JSONObject(thread("x", """"settledOverride":"settled","settledAt":"2025-01-01T00:00:00.000Z"""")))))
        assertEquals(mapOf("p" to 1), shell.olderCounts())
        assertEquals("x", shell.older!!.getString("threadId"))
        shell.addOlder(JSONObject().put("threads", JSONArray().put(JSONObject(thread("y", """"settledOverride":"settled","settledAt":"2024-01-01T00:00:00.000Z"""")))))
        assertNull(shell.older)
        assertTrue(shell.olderCounts().isEmpty())
    }

    @Test fun `does not count a settled chat twice`() {
        val shell = WorkShell()
        shell.apply(shell(thread("a", """"settledOverride":"settled","settledAt":"2025-12-01T00:00:00.000Z""""),
            settled = ""","olderSettled":{"before":"2026-01-01T00:00:00.000Z","counts":[{"projectId":"p","count":3},{"projectId":"q","count":1}]}"""))
        assertEquals(mapOf("p" to 2, "q" to 1), shell.olderCounts())
    }

    /** Fields in [extra] replace the ones every test chat has. */
    private fun row(extra: String): WorkThread {
        val json = JSONObject(thread("a", """"latestRunId":"run""""))
        val changes = JSONObject("{$extra}")
        changes.keys().forEach { json.put(it, changes.get(it)) }
        return WorkThread.parse(json)!!
    }

    @Test fun `reads the status the way the official list does`() {
        val now = java.time.Instant.parse("2026-01-15T00:00:00Z").toEpochMilli()
        val ended = java.time.Instant.parse("2026-01-01T01:00:00Z").toEpochMilli()
        val waiting = row(""""pendingBackgroundTasks":[{"taskId":"t","kind":"subagent"}]""")
        assertEquals(WorkStatus.Waiting, waiting.state)
        assertEquals(ended, waiting.since)
        assertEquals(WorkShelf.Working, waiting.shelf(now))
        // A dev server left running does not hold the chat.
        assertEquals(WorkStatus.Ready, row(""""pendingBackgroundTasks":[{"taskId":"t","kind":"command"}]""").state)
        assertEquals(WorkStatus.Waiting, row(""""pendingBackgroundTasks":[{"taskId":"t","kind":"monitor","awaited":true}]""").state)
        val action = row(""""pendingBackgroundTasks":[{"taskId":"t","kind":"command","awaited":true,"needsUserAction":true}]""")
        assertEquals(WorkStatus.Action, action.state)
        assertEquals(WorkShelf.Active, action.shelf(now))
        val working = row(""""activityRunStatus":"running","activityRunStartedAt":"2026-01-01T02:00:00.000Z"""")
        assertEquals(WorkStatus.Working to ended + 3_600_000, working.state to working.since)
        assertEquals(WorkStatus.Waiting, row(""""activityRunStatus":"running","blockedOnThreadWait":true""").state)
        assertEquals(WorkStatus.Preparing, row(""""status":"preparing"""").state)
        assertEquals(WorkStatus.Request, row(""""pendingGuestMessageCount":1""").state)
        assertEquals(WorkStatus.Done, row(""""lastVisitedAt":"2026-01-01T00:30:00.000Z"""").state)
        assertEquals(WorkStatus.Ready, row(""""lastVisitedAt":"2026-01-01T00:30:00.000Z","latestRunQuiet":true""").state)
        assertEquals(WorkStatus.Ready, row(""""lastVisitedAt":"2026-01-01T03:00:00.000Z"""").state)
        assertEquals(WorkStatus.Failed, row(""""status":"failed"""").state)
        assertEquals(WorkStatus.Ready, row(""""status":"failed","lastVisitedAt":"2026-01-01T03:00:00.000Z"""").state)
        assertEquals(WorkStatus.Limited, row(""""status":"failed","lastErrorClass":"usage_limit"""").state)
    }

    @Test fun `snooze ends early only for something new`() {
        val now = java.time.Instant.parse("2026-01-15T00:00:00Z").toEpochMilli()
        val snoozed = """"snoozedAt":"2026-01-10T00:00:00.000Z","snoozedUntil":"2026-02-01T00:00:00.000Z""""
        fun question(day: Int) = row("""$snoozed,"pendingRuntimeRequest":{"kind":"user_input","createdAt":"2026-01-${day}T00:00:00.000Z"}""")
        assertEquals(WorkShelf.Snoozed, question(10).shelf(now))
        assertEquals(WorkShelf.Active, question(12).shelf(now))
        assertEquals(WorkShelf.Active, row("""$snoozed,"pendingRuntimeRequest":{"kind":"command"}""").shelf(now))
    }

    @Test fun `orders each section like the official app`() {
        val shell = WorkShell()
        fun at(hour: Int) = "2026-01-02T%02d:00:00.000Z".format(hour)
        shell.apply(shell(
            thread("old", """"unsettledAt":"${at(1)}""""), thread("new", """"unsettledAt":"${at(9)}""""),
            // Moved below by hand, and nothing happened since.
            thread("moved", """"unsettledAt":"${at(10)}","activeOrderAt":"${at(11)}","activeOrderKey":"0zzzzzzzzzzn""""),
            // Moved to the top, but another chat returned later.
            thread("top", """"activeOrderAt":"${at(5)}","activeOrderKey":"0aaaaaaaaaan""""),
            thread("w1", """"latestRunId":"r","activityRunStatus":"running","latestUserAuthoredMessageAt":"${at(3)}""""),
            thread("w2", """"latestRunId":"r","activityRunStatus":"running","latestUserAuthoredMessageAt":"${at(4)}""""),
            thread("s1", """"settledOverride":"settled","settledAt":"${at(1)}""""), thread("s2", """"settledOverride":"settled","settledAt":"${at(2)}"""")))
        assertEquals(mapOf(WorkShelf.Active to listOf("new", "top", "old", "moved"), WorkShelf.Working to listOf("w2", "w1"),
            WorkShelf.Settled to listOf("s2", "s1")), workSections(shell.threads(), 0).mapValues { (_, rows) -> rows.map(WorkThread::id) })
    }

    @Test fun `shows what a subagent asks and hides copies of a chat`() {
        val shell = WorkShell()
        shell.apply(shell(thread("a", """"latestRunId":"r","activityRunStatus":"running""""), thread("b"),
            thread("child", """"activityRunStatus":"running","pendingRuntimeRequest":{"kind":"command"}""")
                .replace(""""parentThreadId":null,"relationshipToParent":null""", """"parentThreadId":"a","relationshipToParent":"subagent""""),
            thread("gone", """"handoff":{"state":"departed","threadId":"b"}"""), thread("task", """"delegatedFrom":{"threadId":"a"}"""),
            thread("far", """"delegatedFrom":{"threadId":"elsewhere"}""")))
        val rows = shell.threads().associateBy(WorkThread::id)
        assertEquals(setOf("a", "b", "far"), rows.keys)
        assertEquals(WorkStatus.Approval, rows.getValue("a").state)
        assertEquals(WorkShelf.Active, rows.getValue("a").shelf(0))
    }

    @Test fun `names the pull request of a chat`() {
        fun link(number: Int, state: String, source: String = "manual") =
            """{"number":$number,"url":"u$number","source":"$source","linkedAt":"2026-01-01T00:00:00.000Z","snapshot":{"state":"$state"}}"""
        assertEquals(WorkPull(2, true), row(""""pullRequests":[${link(1, "merged")},${link(2, "open")},${link(3, "open", "stack")}]""").pull)
        assertNull(row(""""pullRequests":[${link(4, "open", "stack-dismissed")}],"branchPullRequest":{"number":4,"url":"u4" }""").pull)
        assertEquals(WorkPull(9), row(""""worktreePath":"/w","branchPullRequest":{"number":9,"url":"u"}""").pull)
        val shell = WorkShell()
        shell.apply(shell(thread("owner", """"pullRequests":[${link(7, "open")}]"""),
            thread("same", """"worktreePath":null,"branchPullRequest":{"number":7,"url":"u7"}"""),
            thread("own", """"worktreePath":"/w","branchPullRequest":{"number":7,"url":"u7"}""")))
        assertEquals(mapOf("owner" to 7, "same" to null, "own" to 7), shell.threads().associate { it.id to it.pull?.number })
    }

    @Test fun `marks projects and accounts like the official app`() {
        assertEquals(listOf("CA", "CL", "V2", "PR", "日", "ÁB"), listOf("central app", "Colossal", "v2 tools", "--", "日本", "ágil b").map(WorkMark::letters))
        // Colors computed with the official function.
        assertEquals(listOf(1, 13, 7), listOf("central-app", "Demo", "Ágil").map { WorkMark.of(it).color })
        assertEquals(WorkMark("XY", 1), WorkMark.of("Demo", JSONObject("""{"kind":"monogram","text":"XY","color":"red"}""")))
        assertEquals(listOf("CL", "CP", "CW", "CH"), listOf("Claude", "ClaudeProx", "Claude Work", "Codex (hub)").map(WorkConfig::initials))
        val json = JSONObject("""{"scratchWorkspaceRoot":"C:\\t3\\scratch\\","noise":1,"providers":[
            {"instanceId":"claudeAgent","driver":"claudeAgent","displayName":"Claude","accentColor":"#00FF55","enabled":true,"installed":true,
             "models":[{"slug":"old","name":"Old","isLegacy":true}]},{"instanceId":"codex","driver":"codex","enabled":false}]}""")
        val config = WorkConfig.parse(json)
        assertEquals(WorkProvider("claudeAgent", "Claude", 0xFF00FF55.toInt(), "CL"), config.providers["claudeAgent"])
        assertNull(config.providers.getValue("codex").badge)
        assertEquals("Old", config.names["claudeAgent" to "old"])
        assertEquals("C:/t3/scratch", config.scratch)
        assertEquals(config, WorkConfig.parse(WorkConfig.slim(json)))
    }

    @Test fun `shortens times like the official app`() {
        assertEquals(listOf("42s", "8m", "1h 13m", "49h 0m"), listOf(42L, 499, 4_380, 176_400).map { duration(it * 1000) })
        assertEquals(listOf("19m", "2h", "3d"), listOf(1_140L, 9_000, 280_000).map { duration(it * 1000, short = true) })
    }

    private fun item(id: String, ordinal: Int, type: String, extra: String = "", run: String = "r1", status: String = "completed") =
        """{"id":"$id","runId":"$run","ordinal":$ordinal,"type":"$type","status":"$status","updatedAt":"2026-01-01T00:00:00.000Z"${if (extra.isEmpty()) "" else ",$extra"}}"""

    private fun update(item: String) = JSONObject("""{"kind":"event","event":{"type":"turn-item.updated","payload":$item}}""")
    private fun run(id: String, status: String, message: String = "m1") =
        JSONObject("""{"kind":"event","event":{"type":"run.updated","payload":{"id":"$id","status":"$status","userMessageId":"$message"}}}""")

    private fun timeline(vararg items: String, runs: String = """{"id":"r1","status":"running","userMessageId":"m1"}""", extra: String = "") =
        WorkTimeline("t").apply {
            assertTrue(apply(JSONObject("""{"kind":"snapshot","projection":{"runs":[$runs],"runtimeRequests":[],"messages":[],
                "visibleTurnItems":[${items.joinToString(",") { """{"visibility":"local","item":$it}""" }}]}$extra}""")))
        }

    private val hello = item("u", 1, "user_message", """"text":"Hello","messageId":"m1","inputIntent":"turn_start"""")

    @Test fun `streams an answer after collapsed steps`() {
        val timeline = timeline(hello)
        timeline.apply(update(item("s1", 2, "command_execution", """"input":"ls -la","description":"List files"""")))
        timeline.apply(update(item("s2", 3, "command_execution", """"input":"cat a"""", status = "running")))
        val live = timeline.chat().rows.last() as WorkRow.Steps
        assertTrue(live.live)
        assertEquals(listOf("List files", "cat a"), live.items.map(WorkItem::text))
        timeline.apply(update(item("a", 4, "assistant_message", """"text":"Do","messageId":"m2","streaming":true""", status = "running")))
        fun delta(offset: Int, chunk: String, done: Boolean) = JSONObject("""{"kind":"text-delta","target":"message","id":"m2","mirrorItemId":"a","offset":$offset,"chunk":"$chunk","done":$done}""")
        assertTrue(timeline.apply(delta(2, "ne", true)))
        assertFalse(timeline.apply(delta(2, "ne", true)))
        timeline.apply(run("r1", "completed"))
        val chat = timeline.chat()
        assertNull(chat.running)
        assertEquals(3, chat.rows.size)
        assertFalse((chat.rows[1] as WorkRow.Steps).live)
        assertEquals("Done", (chat.rows[2] as WorkRow.Entry).item.text)
        assertTrue("m1" in chat.messages)
    }

    @Test fun `shows a request only while the server waits for it`() {
        val timeline = timeline(hello)
        fun request(status: String) = JSONObject("""{"kind":"event","event":{"type":"runtime-request.updated","payload":{"id":"q","status":"$status"}}}""")
        timeline.apply(request("pending"))
        timeline.apply(update(item("p", 2, "approval_request", """"requestId":"q","prompt":"rm a","options":[{"decision":"accept","label":"Allow"}]""", status = "waiting")))
        val shown = (timeline.chat().rows.last() as WorkRow.Entry).item
        assertEquals("accept", shown.options.single().id)
        timeline.apply(request("resolved"))
        assertTrue(timeline.chat().rows.last() is WorkRow.Steps)
    }

    @Test fun `keeps queued messages out of the chat until they run`() {
        val timeline = timeline(hello)
        timeline.apply(JSONObject("""{"kind":"event","event":{"type":"message.updated","payload":{"id":"m9","role":"user","text":"Next"}}}"""))
        timeline.apply(run("r2", "queued", "m9"))
        timeline.apply(update(item("u2", 5, "user_message", """"text":"Next","messageId":"m9","inputIntent":"queued_turn"""", run = "r2")))
        assertEquals(1, timeline.chat().rows.size)
        assertEquals(listOf(WorkQueued("r2", "Next")), timeline.chat().queued)
        assertEquals("r1", timeline.chat().running?.id)
        timeline.apply(run("r2", "running", "m9"))
        assertEquals(2, timeline.chat().rows.size)
        timeline.apply(run("r2", "rolled_back", "m9"))
        assertEquals(1, timeline.chat().rows.size)
    }

    @Test fun `loads folded steps and older pages without duplicates`() {
        val timeline = timeline(hello, item("a", 9, "assistant_message", """"text":"Done","deferredWork":{"cursor":"c1","itemCount":2}"""),
            runs = """{"id":"r1","status":"completed"}""", extra = ""","historyCursor":"h1","hasMoreHistory":true,"latestLocalTurnOrdinal":9""")
        val folded = timeline.chat().rows[1] as WorkRow.Steps
        assertEquals(2, folded.count)
        timeline.expand(folded.anchor, JSONObject("""{"nextCursor":null,"items":[
            {"item":${item("s1", 3, "command_execution", """"input":"one"""")}},{"item":${item("s2", 4, "command_execution", """"input":"two"""")}},{"item":$hello}]}"""))
        val rows = timeline.chat().rows
        assertEquals(listOf("one", "two"), (rows[1] as WorkRow.Steps).items.map(WorkItem::text))
        assertEquals(3, rows.size)
        timeline.addOlder(JSONObject("""{"nextCursor":null,"hasMoreHistory":false,"items":[{"item":${item("u0", 0, "user_message", """"text":"First"""", run = "r0")}},{"item":$hello}]}"""))
        assertEquals(listOf("u0", "u"), timeline.chat().rows.take(2).map(WorkRow::key))
        assertNull(timeline.chat().cursor)
        // A late update to an unloaded item must not appear out of place.
        timeline.apply(update(item("lost", 2, "assistant_message", """"text":"Old"""", run = "rx")))
        assertEquals(4, timeline.chat().rows.size)
    }

    @Test fun `keeps one block when a step announces folded steps`() {
        fun fold(cursor: String) = ""","deferredWork":{"cursor":"$cursor","itemCount":2}"""
        val timeline = timeline(hello, item("t", 5, "reasoning", """"text":"Think"${fold("c1")}"""),
            item("x", 6, "command_execution", """"input":"six""""),
            item("y", 9, "command_execution", """"input":"nine"${fold("c2")}"""),
            item("a", 12, "assistant_message", """"text":"Done"${fold("c3")}"""),
            runs = """{"id":"r1","status":"completed"}""")
        fun rows() = timeline.chat().rows
        fun blocks() = rows().filterIsInstance<WorkRow.Steps>()
        fun keysAreUnique() = assertEquals(rows().size, rows().map(WorkRow::key).toSet().size)
        keysAreUnique()
        assertEquals(listOf(4, 3, 2), blocks().map { it.count })
        val before = blocks().first().key
        timeline.expand("t", JSONObject("""{"nextCursor":null,"items":[
            {"item":${item("s1", 3, "command_execution", """"input":"one"""")}},{"item":${item("s2", 4, "command_execution", """"input":"two"""")}}]}"""))
        keysAreUnique()
        // The block the reader opened stays open because its key does not change.
        assertEquals(before, blocks().first().key)
        assertEquals(listOf("s1", "s2", "t", "x"), blocks().first().items.map(WorkItem::id))
        timeline.expand("a", JSONObject("""{"nextCursor":null,"items":[{"item":${item("s3", 10, "command_execution", """"input":"ten"""")}}]}"""))
        keysAreUnique()
        assertEquals(1, rows().count { it is WorkRow.Entry && it.item.id == "a" })
    }

    @Test fun `a repeated item never reaches the list twice`() {
        val rows = timeline(hello, hello, item("a", 3, "assistant_message", """"text":"Hi"""")).chat().rows
        assertEquals(listOf("u", "a"), rows.map(WorkRow::key))
    }

    @Test fun `tells apart projects that share a name`() {
        val shell = WorkShell()
        shell.apply(JSONObject("""{"kind":"snapshot","snapshot":{"threads":[],"projects":[
            {"id":"1","title":"App","workspaceRoot":"C:\\Projects\\App"},{"id":"2","title":"App","workspaceRoot":"C:\\IA\\App"},
            {"id":"3","title":"Other","workspaceRoot":"/srv/Other"}]}}"""))
        assertEquals(listOf("App · IA", "App · Projects", "Other"), shell.projects().map(WorkProject::title))
        val saved = WorkShell().apply { apply(shell.save()) }
        assertEquals(shell.projects(), saved.projects())
    }

    @Test fun `survives items from a newer server`() {
        val timeline = timeline(hello, """{"type":"hologram"}""", item("n", 3, "hologram", """"title":"New thing""""))
        assertEquals(2, timeline.chat().rows.size)
    }

    @Test fun `parses the Markdown agents write`() {
        val blocks = parseMarkdown("# Title\n\nText **bold**\nsame\n\n- one\n  more\n  - two\n1. three\n\n> quote\n\n|a|b|\n|-|-|\n|1|2|\n\n---\n```kt\nval x = 1\n\n```\n```\nopen")
        assertEquals(listOf(MarkBlock.Heading(1, "Title"), MarkBlock.Paragraph("Text **bold**\nsame"), MarkBlock.Bullet(0, "•", "one more"),
            MarkBlock.Bullet(1, "•", "two"), MarkBlock.Bullet(0, "1.", "three"), MarkBlock.Quote("quote"),
            MarkBlock.Table(listOf(listOf("a", "b"), listOf("1", "2"))), MarkBlock.Rule, MarkBlock.Code("kt", "val x = 1\n"), MarkBlock.Code("", "open")), blocks)
        val text = markdownInline("**b** `c*d` [site](https://a.b/c) [file](/tmp/x.kt) snake_case_name 2*3*4", androidx.compose.ui.text.SpanStyle())
        assertEquals("b c*d site file snake_case_name 2*3*4", text.text)
        assertEquals(1, text.getLinkAnnotations(0, text.length).size)
    }

    @Test fun `lists usable models with their settings`() {
        val models = parseModels(JSONObject("""{"providers":[{"instanceId":"codex","displayName":"Codex","enabled":true,"installed":true,"models":[
            {"slug":"m","name":"M","isDefault":true,"capabilities":{"optionDescriptors":[{"id":"effort","label":"Reasoning","type":"select",
            "options":[{"id":"low","label":"Low","isDefault":true},{"id":"high","label":"High"}]}]}},{"slug":"old","isLegacy":true}]},
            {"instanceId":"off","enabled":false,"models":[{"slug":"x"}]}]}"""))
        assertEquals("low", models.single().settings.single().default)
        assertEquals("M · High", modelLabel(models, WorkSelection("codex", "m", mapOf("effort" to "high"))))
    }

    @Test
    fun imagesAreShownAndOtherFilesKeepTheirName() {
        val item = WorkItem.parse(JSONObject("""{"id":"1","type":"user_message","text":"","attachments":[
            {"type":"image","id":"a-1","name":"screen.png","mimeType":"image/png","sizeBytes":120},
            {"type":"file","id":"a-2","name":"notes.txt","mimeType":"text/plain","sizeBytes":9},
            {"type":"image","name":"without id"}]}"""))
        assertEquals(listOf(WorkImage("a-1", "screen.png", "image/png", 120)), item.images)
        assertEquals(listOf("notes.txt", "without id"), item.files)
        assertEquals("a-1", item.images.single().json().getString("id"))
    }

    @Test
    fun largePicturesAreSampledWithoutGoingBelowTheRequestedSize() {
        assertEquals(1, sampleSize(720, 500, 720))
        assertEquals(1, sampleSize(1400, 900, 720))
        assertEquals(4, sampleSize(4000, 3000, 720))
    }
}

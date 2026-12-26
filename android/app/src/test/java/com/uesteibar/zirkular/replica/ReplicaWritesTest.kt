package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ApiException
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.NewIssue
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.pickers.PropertyActions
import com.uesteibar.zirkular.ui.pickers.Toaster
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReplicaWritesTest {
    private val server = MockWebServer()
    private val ada = Member(id = "m_ada", kind = "human", name = "Ada", short = "ada", avatar = "AD")
    private val bot = Member(id = "a_bot", kind = "agent", name = "Bot", short = "bot", avatar = "orbit")
    private val project = Project(id = "p_1", key = "ZIR", name = "Zirkular", nextNumber = 2, createdAt = 100)
    private val issue = Issue(
        key = "ZIR-1",
        projectId = "p_1",
        number = 1,
        title = "Original",
        status = IssueStatus.Todo.wire,
        rank = "a0",
        creatorId = ada.id,
        createdAt = 100,
        updatedAt = 100,
    )
    private lateinit var baseUrl: String
    private lateinit var session: StoredSession

    @Before
    fun start() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
        session = StoredSession(baseUrl, "zkd_tok", ada)
    }

    @After
    fun stop() = server.close()

    private class MemoryCache(var saved: Replica? = null) : ReplicaCache {
        override suspend fun load(key: ReplicaKey): Replica? = saved
        override suspend fun save(key: ReplicaKey, replica: Replica) {
            saved = replica
        }

        override suspend fun drop(key: ReplicaKey) = clear()

        override suspend fun clear() {
            saved = null
        }
    }

    private fun makeStore(
        scope: kotlinx.coroutines.CoroutineScope,
        initial: Replica,
        eventsChannel: Channel<StreamItem>,
    ): ReplicaStore {
        val backend = object : ReplicaBackend {
            override suspend fun snapshot(credentials: Credentials) = Snapshot(seq = initial.seq)
            override suspend fun me(credentials: Credentials) = Unit
            override suspend fun issueHistory(credentials: Credentials, key: String) = emptyList<LogEvent>()
        }
        val stream = object : SyncStream {
            override fun follow(credentials: Credentials, after: Long): Flow<StreamItem> = flow {
                emit(StreamItem.Opened)
                for (item in eventsChannel) emit(item)
            }
        }
        return ReplicaStore(backend, stream, MemoryCache(initial), scope)
    }

    private fun baseReplica() = Replica(
        seq = 10,
        members = mapOf(ada.id to ada, bot.id to bot),
        projects = mapOf(project.id to project),
        issues = mapOf(issue.key to issue),
    )

    @Test
    fun optimisticOverlayShowsImmediatelyAndSettlesWhenLogPassesConfirmedSeq() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica(), events)
        store.start(session)
        runCurrent()

        val inFlight = CompletableDeferred<WrittenOutcome<Unit>>()
        val local = localEvent(
            actor = ada.id,
            kind = Kind.ISSUE_UPDATED,
            issueKey = "ZIR-1",
            payload = buildJsonObject {
                put("title", buildJsonObject { put("from", "Original"); put("to", "Optimistic") })
            },
        )

        val job = async { store.commit(listOf(local)) { inFlight.await() } }
        runCurrent()

        // While HTTP is still in flight, view already shows the optimistic title, base does not.
        assertEquals("Optimistic", store.state.value.view.issues["ZIR-1"]?.title)
        assertEquals("Original", store.state.value.base.issues["ZIR-1"]?.title)
        assertEquals(1, store.state.value.overlays.size)

        // Server confirms at seq 11. Overlay stays until stream delivers seq 11.
        val confirmedEvent = local.copy(seq = 11)
        inFlight.complete(WrittenOutcome(Unit, listOf(confirmedEvent)))
        val result = job.await()
        assertTrue(result is WriteResult.Ok)
        assertEquals(1, store.state.value.overlays.size)
        assertEquals(11L, store.state.value.overlays.single().confirmedSeq)

        // Stream delivers seq 11 -> base catches up and overlay is dropped.
        events.send(StreamItem.Events(listOf(confirmedEvent)))
        runCurrent()
        assertEquals("Optimistic", store.state.value.base.issues["ZIR-1"]?.title)
        assertEquals("Optimistic", store.state.value.view.issues["ZIR-1"]?.title)
        assertTrue(store.state.value.overlays.isEmpty())
    }

    @Test
    fun refusedWriteRollsBackOverlayAndSurfacesServerMessage() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica(), events)
        store.start(session)
        runCurrent()

        val local = localEvent(
            actor = ada.id,
            kind = Kind.ISSUE_UPDATED,
            issueKey = "ZIR-1",
            payload = buildJsonObject {
                put("status", buildJsonObject { put("from", "todo"); put("to", "done") })
            },
        )

        val result = store.commit<Unit>(listOf(local)) {
            throw ApiException(409, "owned", "Bot owns this issue. Reassign or unassign it first.")
        }

        assertTrue(result is WriteResult.Refused)
        val refused = result as WriteResult.Refused
        assertFalse(refused.offline)
        assertEquals("owned", refused.code)
        assertEquals("Bot owns this issue. Reassign or unassign it first.", refused.message)
        assertTrue(store.state.value.overlays.isEmpty())
        assertEquals("todo", store.state.value.view.issues["ZIR-1"]?.status)
    }

    @Test
    fun offlineRefusesImmediatelyWithoutStagingOrCallingNetwork() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica(), events)
        store.start(session)
        runCurrent()
        store.setSimulatedOffline(true)
        runCurrent()

        var networkCalled = false
        val local = localEvent(
            actor = ada.id,
            kind = Kind.LABEL_CREATED,
            payload = buildJsonObject { put("name", "nope") },
        )

        val result = store.commit(listOf(local)) {
            networkCalled = true
            WrittenOutcome(Unit, emptyList())
        }

        assertFalse(networkCalled)
        assertTrue(result is WriteResult.Refused)
        val refused = result as WriteResult.Refused
        assertTrue(refused.offline)
        assertEquals(OFFLINE_WRITE_REASON, refused.message)
        assertTrue(store.state.value.overlays.isEmpty())
        assertTrue(store.state.value.view.labels.isEmpty())
    }

    @Test
    fun replicaWritesMoveAndCommentRoundTripAgainstMockServer() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica(), events)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, ZirkularApi(OkHttpClient()))

        // Refused move on server rolls back cleanly with server message.
        server.enqueue(
            MockResponse.Builder()
                .code(409)
                .addHeader("Content-Type", "application/json")
                .body("""{"error":{"code":"owned","message":"Only Bot can move this issue"}}""")
                .build(),
        )
        val refused = writes.moveIssue("ZIR-1", Drop(status = IssueStatus.InProgress.wire))
        assertTrue(refused is WriteResult.Refused)
        assertEquals("Only Bot can move this issue", (refused as WriteResult.Refused).message)
        assertEquals(IssueStatus.Todo.wire, store.state.value.view.issues["ZIR-1"]?.status)

        // Successful comment stages local=true and settles on stream delivery.
        val commentEventJson =
            """{"seq":11,"at":2000,"actor":"m_ada","kind":"comment.created","issue_key":"ZIR-1","payload":{"id":"c_1","body":"Ship it","mentions":[]}}"""
        server.enqueue(
            MockResponse.Builder()
                .code(201)
                .addHeader("Content-Type", "application/json")
                .body("""{"events":[$commentEventJson]}""")
                .build(),
        )
        val commented = writes.addComment("ZIR-1", "Ship it")
        assertTrue(commented is WriteResult.Ok)
        val optimisticComments = store.state.value.view.comments["ZIR-1"].orEmpty()
        assertEquals(1, optimisticComments.size)
        assertEquals("Ship it", optimisticComments[0].body)
        assertTrue(optimisticComments[0].local)

        val confirmedEvent = (commented as WriteResult.Ok).events.single()
        events.send(StreamItem.Events(listOf(confirmedEvent)))
        runCurrent()
        val confirmedComments = store.state.value.view.comments["ZIR-1"].orEmpty()
        assertEquals(1, confirmedComments.size)
        assertFalse(confirmedComments[0].local)
        assertEquals("c_1", confirmedComments[0].id)
    }

    private val posted = LogEvent(
        seq = 11,
        at = 2000,
        actor = ada.id,
        kind = Kind.COMMENT_CREATED,
        issueKey = "ZIR-1",
        payload = buildJsonObject { put("id", "c_1"); put("body", "Ship it") },
    )

    /** A send that repeats one the server took is answered with that comment's event again. */
    private fun answerWithPosted() = server.enqueue(
        MockResponse.Builder().code(201).body("""{"events":[${ZkJson.encodeToString(LogEvent.serializer(), posted)}]}""").build(),
    )

    /** A create that was taken the first time, and what another did to its thing since. */
    private class Repeat(
        val original: LogEvent,
        val later: LogEvent,
        val answer: String,
        val write: suspend (ReplicaWrites) -> Unit,
        val shows: (Replica) -> Any?,
        val once: Any,
    )

    private fun repeated(kind: String, key: String?, seq: Long, payload: String) =
        LogEvent(seq = seq, at = seq * 100, actor = ada.id, kind = kind, issueKey = key, payload = ZkJson.parseToJsonElement(payload).jsonObject)

    private fun answered(name: String, thing: String, event: LogEvent) =
        """{"$name":$thing,"events":[${ZkJson.encodeToString(LogEvent.serializer(), event)}]}"""

    private fun repeats(): List<Repeat> {
        // The third of the project: another took the second, so the phone's guess is never the key it has.
        val created = repeated(Kind.ISSUE_CREATED, "ZIR-3", 11, """{"project_id":"p_1","number":3,"title":"Second","status":"todo","labels":[],"rank":"V"}""")
        val made = issue.copy(key = "ZIR-3", number = 3, title = "Second")
        val file = IssueFile("f_1", "ZIR-1", null, "a.txt", 1, "text/plain", "x", ada.id, 1)
        val fileJson = ZkJson.encodeToString(IssueFile.serializer(), file)
        val added = repeated(Kind.FILE_ADDED, "ZIR-1", 11, fileJson)
        val epic = Epic("e_1", "p_1", "Sync", createdAt = 1100)
        val epicAdded = repeated(Kind.EPIC_CREATED, null, 11, """{"id":"e_1","project_id":"p_1","name":"Sync","description":""}""")
        return listOf(
            Repeat(
                created,
                repeated(Kind.ISSUE_UPDATED, "ZIR-3", 12, """{"title":{"from":"Second","to":"Renamed since"}}"""),
                answered("issue", ZkJson.encodeToString(Issue.serializer(), made), created),
                { it.createIssue(NewIssue(projectId = "p_1", title = "Second")) },
                { r -> r.issues.values.filter { it.key != "ZIR-1" }.map { it.key to it.title } },
                listOf("ZIR-3" to "Renamed since"),
            ),
            Repeat(
                added,
                repeated(Kind.FILE_REMOVED, "ZIR-1", 12, fileJson),
                answered("file", fileJson, added),
                { it.uploadFile("ZIR-1", "a.txt", "text/plain", byteArrayOf(1)) },
                { r -> r.files.size + r.history["ZIR-1"].orEmpty().count { it.kind == Kind.FILE_ADDED } },
                1,
            ),
            Repeat(
                epicAdded,
                repeated(Kind.EPIC_UPDATED, null, 12, """{"id":"e_1","name":{"from":"Sync","to":"Renamed since"}}"""),
                answered("epic", ZkJson.encodeToString(Epic.serializer(), epic), epicAdded),
                { it.createEpic("p_1", "Sync") },
                { r -> r.epics.values.map { it.name } },
                listOf("Renamed since"),
            ),
        )
    }

    private suspend fun TestScope.repeatShowsOnce(repeat: Repeat, streamFirst: Boolean) {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica(), events)
        store.start(session)
        runCurrent()
        val stream = StreamItem.Events(listOf(repeat.original, repeat.later))
        if (streamFirst) events.trySend(stream)
        runCurrent()
        server.enqueue(MockResponse.Builder().code(201).body(repeat.answer).build())
        repeat.write(ReplicaWrites(store, ZirkularApi(OkHttpClient())))
        runCurrent()
        if (!streamFirst) events.trySend(stream)
        runCurrent()
        assertEquals(repeat.once, repeat.shows(store.state.value.view))
    }

    @Test
    fun `a repeated create shows once and keeps what came after, when the stream was first`() = runTest {
        repeats().forEach { repeatShowsOnce(it, streamFirst = true) }
    }

    @Test
    fun `a repeated create shows once and keeps what came after, when the answer was first`() = runTest {
        repeats().forEach { repeatShowsOnce(it, streamFirst = false) }
    }

    @Test
    fun `a repeated send shows once when the stream brought the comment first`() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica(), events)
        store.start(session)
        runCurrent()
        events.send(StreamItem.Events(listOf(posted)))
        runCurrent()
        answerWithPosted()

        ReplicaWrites(store, ZirkularApi(OkHttpClient())).addComment("ZIR-1", "Ship it", sendKey = "k1")
        runCurrent()

        assertEquals(listOf("c_1"), store.state.value.view.comments["ZIR-1"]?.map { it.id })
    }

    @Test
    fun `a repeated send shows once when the stream brings the comment after the answer`() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica(), events)
        store.start(session)
        runCurrent()
        answerWithPosted()

        ReplicaWrites(store, ZirkularApi(OkHttpClient())).addComment("ZIR-1", "Ship it", sendKey = "k1")
        runCurrent()
        assertEquals(1, store.state.value.view.comments["ZIR-1"]?.size)
        events.send(StreamItem.Events(listOf(posted)))
        runCurrent()

        assertEquals(listOf("c_1"), store.state.value.view.comments["ZIR-1"]?.map { it.id })
    }

    @Test
    fun issueUpdateAfterAnotherShowsAtOnceAndIsSentOnlyOnceThatOneLands() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica(), events)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, ZirkularApi(OkHttpClient()))
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/json")
                .body("""{"events":[]}""")
                .build(),
        )

        val prior = CompletableDeferred<WriteResult<Unit>>()
        val reopen = async {
            writes.updateIssue("ZIR-1", IssuePatch(status = IssueStatus.InProgress.wire), after = { prior.await() })
        }
        runCurrent()

        assertEquals(IssueStatus.InProgress.wire, store.state.value.view.issues["ZIR-1"]?.status)
        assertEquals(0, server.requestCount)

        prior.complete(WriteResult.Ok(Unit, emptyList()))
        assertTrue(reopen.await() is WriteResult.Ok)
        assertEquals(1, server.requestCount)
    }

    /** What the replica shows while a write is on its way, and the body it sends. */
    private suspend fun TestScope.inFlight(of: Issue, write: suspend ReplicaWrites.() -> WriteResult<*>): Pair<Replica, JsonObject> {
        val store = makeStore(backgroundScope, baseReplica().copy(issues = mapOf(of.key to of)), Channel(Channel.UNLIMITED))
        store.start(session)
        runCurrent()
        val writing = async { ReplicaWrites(store, ZirkularApi(OkHttpClient())).write() }
        runCurrent()
        val shown = store.state.value.view
        server.enqueue(MockResponse.Builder().code(400).body("{}").build())
        writing.await()
        return shown to Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
    }

    private fun Issue.due() = listOf(dueDate, dueTime, dueTz, dueAt)

    private val madrid = ZoneId.of("Europe/Madrid")
    private val unknownZone = "Mars/Olympus"
    private val timed = issue.copy(dueDate = "2026-12-24", dueTime = "15:00", dueTz = madrid.id, dueAt = localMoment("2026-12-24", "15:00", madrid))

    @Test
    fun `a due time shows its moment before the server answers, and is sent with its day and zone`() = runTest {
        val newYork = ZoneId.of("America/New_York")
        val (shown, sent) = inFlight(timed) { updateIssue("ZIR-1", dueWrite(Due("2026-12-23", "20:30"), hadTime = true, newYork)) }
        assertEquals(
            listOf("2026-12-23", "20:30", newYork.id, Instant.parse("2026-12-24T01:30:00Z").toEpochMilli()),
            shown.issues.getValue("ZIR-1").due(),
        )
        assertEquals(Json.parseToJsonElement("""{"due_date":"2026-12-23","due_time":"20:30","due_tz":"America/New_York"}"""), sent)
    }

    @Test
    fun `taking the time off keeps the day, and taking the day off clears it all`() = runTest {
        val (dayOnly, sentDay) = inFlight(timed) { updateIssue("ZIR-1", dueWrite(Due("2026-12-24"), hadTime = true, madrid)) }
        assertEquals(listOf("2026-12-24", null, null, null), dayOnly.issues.getValue("ZIR-1").due())
        assertEquals(Json.parseToJsonElement("""{"due_date":"2026-12-24","due_time":null}"""), sentDay)

        val (none, sentNone) = inFlight(timed) { updateIssue("ZIR-1", dueWrite(null, hadTime = true, madrid)) }
        assertEquals(listOf(null, null, null, null), none.issues.getValue("ZIR-1").due())
        assertEquals(Json.parseToJsonElement("""{"due_date":null}"""), sentNone)
    }

    @Test
    fun `an issue due in a zone this device does not know keeps its due time through another change`() = runTest {
        val abroad = timed.copy(dueTz = unknownZone)
        val (shown, sent) = inFlight(abroad) { updateIssue("ZIR-1", IssuePatch(title = "Call the bank")) }
        assertEquals("Call the bank", shown.issues.getValue("ZIR-1").title)
        assertEquals(abroad.due(), shown.issues.getValue("ZIR-1").due())
        assertEquals(Json.parseToJsonElement("""{"title":"Call the bank"}"""), sent)
    }

    @Test
    fun `a due time put back in a zone this device does not know shows its day until the server tells the moment`() = runTest {
        val abroad = timed.copy(dueTime = "09:00", dueTz = unknownZone)
        val (shown, sent) = inFlight(timed) { updateIssue("ZIR-1", dueRestore(abroad, hasTime = true)) }
        assertEquals(Due("2026-12-24"), dueOf(shown.issues.getValue("ZIR-1"), madrid))
        assertEquals(Json.parseToJsonElement("""{"due_date":"2026-12-24","due_time":"09:00","due_tz":"$unknownZone"}"""), sent)
    }

    @Test
    fun `a new issue shows its due time before the server answers`() = runTest {
        val body = NewIssue(title = "Call", projectId = "p_1", dueDate = "2026-12-24", dueTime = "15:00", dueTz = madrid.id)
        val (shown, _) = inFlight(issue) { createIssue(body) }
        assertEquals(timed.due(), shown.issues.getValue("ZIR-2").due())
    }

    @Test
    fun settledRequestReturnsNullWhileWriteIsInFlight() = runTest {
        val req = AgentRequest(id = "r_1", issueKey = "ZIR-1", from = bot.id, to = ada.id, title = "Pick", state = AgentRequest.PENDING, createdAt = 100)
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica().copy(requests = mapOf(req.id to req)), events)
        store.start(session)
        runCurrent()

        assertEquals(req, settledRequest(store.state.value, "r_1"))

        val gate = CompletableDeferred<WrittenOutcome<Unit>>()
        val local = localEvent(ada.id, Kind.REQUEST_ANSWERED, "ZIR-1", buildJsonObject { put("id", "r_1"); put("words", "ok") })
        val job = async { store.commit(listOf(local)) { gate.await() } }
        runCurrent()

        assertNull(settledRequest(store.state.value, "r_1"))
        gate.complete(WrittenOutcome(Unit, emptyList()))
        job.await()
        assertEquals(req, settledRequest(store.state.value, "r_1"))
    }

    private fun answer(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    @Test
    fun `a move to another project sends the project alone, its Undo restores the old key, and neither works offline`() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica(), events)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, ZirkularApi(OkHttpClient()))
        val copy = ZkJson.encodeToString(Issue.serializer(), issue.copy(key = "WEB-1", projectId = "p_2"))
        answer(200, """{"issue":$copy,"moved":{"issues":[{"from":"ZIR-1","to":"WEB-1","title":"Original"}],"removed":{"epics":[],"links":[],"assignees":[],"requests":[]}},"events":[]}""")

        val moved = (writes.moveToProject("ZIR-1", "p_2") as WriteResult.Ok).value
        assertEquals("WEB-1", moved.issue.key)
        // The new key is the server's to give, so nothing changes here before the log says so.
        assertEquals(setOf("ZIR-1"), store.state.value.view.issues.keys)
        val sent = server.takeRequest()
        assertEquals("POST /api/issues/ZIR-1/move", "${sent.method} ${sent.target}")
        assertEquals("""{"project":"p_2"}""", sent.body?.utf8())

        answer(201, """{"issue":${ZkJson.encodeToString(Issue.serializer(), issue)},"events":[]}""")
        assertTrue(writes.undoMove("ZIR-1") is WriteResult.Ok)
        val undone = server.takeRequest()
        assertEquals("POST /api/issues/ZIR-1/restore", "${undone.method} ${undone.target}")

        store.setSimulatedOffline(true)
        runCurrent()
        val refused = writes.moveToProject("ZIR-1", "p_2") as WriteResult.Refused
        assertEquals(OFFLINE_WRITE_REASON, refused.message)
        assertEquals(2, server.requestCount)
    }

    private fun labelsLogged(seq: Long, actor: String, from: List<String>, to: List<String>) = localEvent(
        actor = actor,
        kind = Kind.ISSUE_UPDATED,
        issueKey = "ZIR-1",
        payload = buildJsonObject {
            put("labels", buildJsonObject {
                put("from", JsonArray(from.map(::JsonPrimitive)))
                put("to", JsonArray(to.map(::JsonPrimitive)))
            })
        },
    ).copy(seq = seq)

    @Test
    fun aLabelWriteSendsAndShowsOnlyItsChange() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica().copy(issues = mapOf(issue.key to issue.copy(labels = listOf("docs")))), events)
        store.start(session)
        runCurrent()
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                release.await(5, TimeUnit.SECONDS)
                return MockResponse.Builder().body("""{"events":[]}""").build()
            }
        }
        val writes = ReplicaWrites(store, ZirkularApi(OkHttpClient()))
        fun shown() = store.state.value.view.issues["ZIR-1"]?.labels
        fun changes() = store.state.value.view.history["ZIR-1"].orEmpty().size

        val write = async { writes.updateIssue("ZIR-1", IssuePatch(addLabels = listOf("red"))) }
        runCurrent()
        assertEquals(listOf("docs", "red"), shown())

        // Someone else's label arrives, then this write's own event, both before the answer.
        events.send(StreamItem.Events(listOf(labelsLogged(11, bot.id, listOf("docs"), listOf("blue", "docs")))))
        runCurrent()
        assertEquals(listOf("blue", "docs", "red"), shown())
        events.send(StreamItem.Events(listOf(labelsLogged(12, ada.id, listOf("blue", "docs"), listOf("blue", "docs", "red")))))
        runCurrent()
        assertEquals(listOf("blue", "docs", "red"), shown())
        assertEquals(2, changes())

        release.countDown()
        assertTrue(write.await() is WriteResult.Ok)
        assertEquals("""{"add_labels":["red"]}""", server.takeRequest().body?.utf8())
        assertEquals(2, changes())
    }

    @Test
    fun `a claim that stops the Undo of a move is said in plain words, not with the tool the server names`() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = makeStore(backgroundScope, baseReplica(), events)
        store.start(session)
        runCurrent()
        val refusal = "WEB-1 is claimed by you (session s1), so the move cannot be undone: release it (release_issue), then undo"
        answer(409, """{"error":{"code":"claimed","message":"$refusal"}}""")

        val back = ReplicaWrites(store, ZirkularApi(OkHttpClient())).undoMove("ZIR-1") as WriteResult.Refused

        assertEquals("The move cannot be undone while an issue in it is claimed", back.message)
    }

    /** Taps Undo after [pick] on a Waiting issue and its Waiting sub-issue, with a server that refuses the way back. */
    private suspend fun TestScope.refusedUndo(pick: PropertyActions.() -> Unit): Pair<List<String>, List<String>> {
        val sent = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body?.utf8().orEmpty()
                sent += body
                val back = IssueStatus.Waiting.wire in body
                return MockResponse.Builder().code(if (back) 400 else 200).addHeader("Content-Type", "application/json")
                    .body(if (back) """{"error":{"code":"invalid","message":"Moving to waiting needs a `note`"}}""" else """{"events":[]}""")
                    .build()
            }
        }
        val parent = issue.copy(status = IssueStatus.Waiting.wire)
        val child = parent.copy(key = "ZIR-2", number = 2)
        val waiting = baseReplica().copy(
            issues = listOf(parent, child).associateBy { it.key },
            links = listOf(IssueLink(LinkKind.PARENT, child.key, parent.key)),
        )
        val store = makeStore(backgroundScope, waiting, Channel(Channel.UNLIMITED))
        store.start(session)
        runCurrent()
        val shown = mutableListOf<String>()
        var tapUndo: (() -> Unit)? = null
        val toasts = object : Toaster {
            override fun show(message: String, undo: (() -> Unit)?) {
                shown += message
                if (undo != null) tapUndo = undo
            }
        }
        val page = Job(coroutineContext.job)
        val actions = PropertyActions(ReplicaWrites(store, ZirkularApi(OkHttpClient())), toasts, CoroutineScope(coroutineContext + page))
        suspend fun answered() {
            runCurrent()
            page.children.toList().joinAll()
        }
        actions.pick()
        answered()
        shown.clear()

        tapUndo!!()
        answered()
        page.complete()

        return shown.sorted() to sent.drop(1).sorted()
    }

    private fun notBack(key: String) = "Could not put $key back in Waiting. Move it there with a note."

    @Test
    fun `an Undo the server refuses to put back in Waiting says so in plain words`() = runTest {
        val (shown, sent) = refusedUndo { setStatus("ZIR-1", IssueStatus.Done.wire, toast = "Done · ZIR-1") }

        assertEquals(listOf("""{"status":"waiting"}"""), sent)
        assertEquals(listOf(notBack("ZIR-1")), shown)
    }

    @Test
    fun `an Undo of closing a parent says which issues could not go back to Waiting`() = runTest {
        val (shown, sent) = refusedUndo { setStatus("ZIR-1", IssueStatus.Done.wire, closeSubIssues = true) }

        assertEquals(listOf("""{"status":"waiting"}""", """{"status":"waiting"}"""), sent)
        assertEquals(listOf(notBack("ZIR-1"), notBack("ZIR-2")), shown)
    }
}

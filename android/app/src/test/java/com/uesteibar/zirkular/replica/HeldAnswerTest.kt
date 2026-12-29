package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.AnswerDraft
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.drafts.AnswerDrafts
import com.uesteibar.zirkular.ui.drafts.DraftStore
import com.uesteibar.zirkular.ui.drafts.MapDisk
import com.uesteibar.zirkular.ui.inbox.BlockValue
import com.uesteibar.zirkular.ui.inbox.DecisionDraft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** An answer sent with `?hold=1`, and its Undo inside the window (ZKRL-7, upstream #50). */
@OptIn(ExperimentalCoroutinesApi::class)
class HeldAnswerTest {
    private val server = MockWebServer()
    private val api = ZirkularApi(OkHttpClient())
    private val ada = Member(id = "m_ada", kind = "human", name = "Ada", short = "Ada", avatar = "AD", createdAt = 1)
    private val bot = Member(id = "a_bot", kind = "agent", name = "Bot", short = "Bot", avatar = "orbit", createdAt = 2)
    private val project = Project(id = "p_1", key = "ZIR", name = "Zirkular", nextNumber = 2, createdAt = 10)
    private val issue = Issue(
        key = "ZIR-1", projectId = project.id, number = 1, title = "Task",
        status = IssueStatus.InProgress.wire, assigneeId = bot.id, rank = "a0",
        creatorId = ada.id, createdAt = 1, updatedAt = 1,
    )
    private val asked = AgentRequest(
        id = "r_1", issueKey = issue.key, from = bot.id, to = ada.id, title = "Pick",
        state = AgentRequest.PENDING, createdAt = 5,
    )
    private val draft = AnswerDraft(values = buildJsonObject { put("b1", "yes") })
    private val pendingJson =
        """{"request":{"id":"r_1","issue_key":"ZIR-1","from":"a_bot","to":"m_ada","title":"Pick","state":"pending","created_at":5},"events":[]"""
    private lateinit var session: StoredSession
    private val events = Channel<StreamItem>(Channel.UNLIMITED)

    @Before
    fun start() {
        server.start()
        val baseUrl = server.url("/").toString().trimEnd('/')
        session = StoredSession(baseUrl, "zkd_tok", ada)
    }

    @After
    fun stop() = server.close()

    private fun reply(body: String) =
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build())

    private fun makeStore(scope: CoroutineScope, others: List<AgentRequest> = emptyList()): ReplicaStore {
        val initial = Replica(
            seq = 10,
            members = mapOf(ada.id to ada, bot.id to bot),
            projects = mapOf(project.id to project),
            issues = mapOf(issue.key to issue),
            requests = listOf("r_1", "r_2", "r_3").associateWith { asked.copy(id = it) } + others.associateBy { it.id },
        )
        val backend = object : ReplicaBackend {
            override suspend fun snapshot(credentials: Credentials) = Snapshot(seq = initial.seq)
            override suspend fun me(credentials: Credentials) = Unit
            override suspend fun issueHistory(credentials: Credentials, key: String) = emptyList<LogEvent>()
        }
        val stream = object : SyncStream {
            override fun follow(credentials: Credentials, after: Long): Flow<StreamItem> = flow {
                emit(StreamItem.Opened)
                for (item in events) emit(item)
            }
        }
        val cache = object : ReplicaCache {
            override suspend fun load(key: ReplicaKey): Replica? = initial
            override suspend fun save(key: ReplicaKey, replica: Replica) = Unit
            override suspend fun drop(key: ReplicaKey) = Unit
            override suspend fun clear() = Unit
        }
        return ReplicaStore(backend, stream, cache, scope)
    }

    @Test
    fun aHeldAnswerGoesOutWithTheQueryFlagAndTheSameBody() = runTest {
        reply("$pendingJson,\"held_until\":16000}")
        val changed = api.answerRequest(Credentials(session.server, "zkd_tok"), "r_1", draft, hold = true)
        val req = server.takeRequest()
        assertEquals("/api/requests/r_1/answer?hold=1", req.target)
        val body = Json.parseToJsonElement(req.body!!.utf8()).jsonObject
        assertEquals(setOf("values"), body.keys)
        assertEquals(16000L, changed.heldUntil)
    }

    @Test
    fun aHeldAnswerStaysAnsweredHereAndUndoTakesItBackWithNoFlash() = runTest {
        val store = makeStore(backgroundScope)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, api, askHeldAfterMs = NOT_ASKED)

        reply("$pendingJson,\"held_until\":16000}")
        val sent = writes.answerRequest("r_1", draft, hold = true)
        assertTrue(sent is WriteResult.Ok)
        assertEquals("/api/requests/r_1/answer?hold=1", server.takeRequest().target)
        // Nothing is in the log yet, but the screen shows the answer that went out.
        assertEquals(AgentRequest.PENDING, store.state.value.base.requests["r_1"]?.state)
        assertEquals(AgentRequest.ANSWERED, store.state.value.view.requests["r_1"]?.state)

        // Undo inside the window: the server drops it, and the request is pending again here the
        // moment Undo returns, before anything else runs: it never shows answered again on its way back.
        reply(pendingJson + "}")
        val undone = writes.reopenRequest("r_1")
        assertTrue(undone is WriteResult.Ok)
        assertEquals(AgentRequest.PENDING, store.state.value.view.requests["r_1"]?.state)
        assertEquals("/api/requests/r_1/reopen", server.takeRequest().target)
        runCurrent()
        assertEquals(AgentRequest.PENDING, store.state.value.view.requests["r_1"]?.state)
        assertTrue(store.state.value.overlays.isEmpty())
    }

    @Test
    fun aHeldAnswerThatIsNeverAskedAfterSendsNoReadHoweverFarTheClockRuns() = runTest {
        val http = FakeHttp()
        // A read would stay out: only the answer is answered.
        http.onRequest = { if (it.method == "POST") it.answer("$pendingJson,\"held_until\":16000}") }
        val store = makeStore(backgroundScope)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, ZirkularApi(http), askHeldAfterMs = NOT_ASKED)

        assertTrue(writes.answerRequest("r_1", draft, hold = true) is WriteResult.Ok)
        // Where the clock of `runTest` goes while a real answer is out.
        advanceTimeBy(NOT_ASKED)
        runCurrent()
        assertEquals(listOf("POST"), http.sent.map { it.method })
        assertTrue(writes.heldAnswers.containsKey("r_1"))
    }

    @Test
    fun aHeldAnswerKeepsItsLocalCopyUntilTheLogHasIt() = runTest {
        val store = makeStore(backgroundScope)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, api, askHeldAfterMs = NOT_ASKED)

        reply("$pendingJson,\"held_until\":16000}")
        assertTrue(writes.answerRequest("r_1", draft, hold = true) is WriteResult.Ok)
        runCurrent()
        assertEquals(1, store.state.value.overlays.size)

        // The server writes it when it comes due; the log brings it.
        val answered = LogEvent(
            seq = 11, at = 16000, actor = ada.id, kind = Kind.REQUEST_ANSWERED, issueKey = issue.key,
            payload = buildJsonObject {
                put("id", "r_1")
                put("values", buildJsonObject { put("b1", "yes") })
            },
        )
        events.send(StreamItem.Events(listOf(answered)))
        runCurrent()
        assertEquals(AgentRequest.ANSWERED, store.state.value.base.requests["r_1"]?.state)
        assertTrue(store.state.value.overlays.isEmpty())
    }

    @Test
    fun whatCountsTheRequestsHearsOfMyHeldAnswersAndOfTheOnesThatCameToNothing() = runTest {
        val held = mutableMapOf<String, String>()
        val counts = object : HeldAnswers {
            override fun answerHeld(request: String, workspace: String) { held[request] = workspace }
            override fun answerTakenBack(request: String) { held -= request }
        }
        val work = Workspace("w_work", "work", "Work")
        val store = makeStore(backgroundScope, others = listOf(asked.copy(id = "r_bot", to = bot.id)))
        store.start(session.copy(workspaces = listOf(work), recent = listOf(work.id)))
        runCurrent()
        val writes = ReplicaWrites(store, api, counts, askHeldAfterMs = NOT_ASKED)

        reply("$pendingJson,\"held_until\":16000}")
        writes.answerRequest("r_1", draft, hold = true)
        assertEquals(mapOf("r_1" to "work"), held)

        reply(pendingJson + "}")
        writes.reopenRequest("r_1")
        assertEquals(emptyMap<String, String>(), held)

        server.enqueue(MockResponse.Builder().code(409).body("{}").build())
        assertTrue(writes.answerRequest("r_2", draft, hold = true) is WriteResult.Refused)
        assertEquals(emptyMap<String, String>(), held)

        // Asked of someone else: it was never in my count.
        reply(pendingJson.replace("r_1", "r_bot") + ",\"held_until\":16000}")
        writes.answerRequest("r_bot", draft, hold = true)
        assertEquals(emptyMap<String, String>(), held)
    }

    @Test
    fun aHeldAnswerIsForgottenOnceItSettlesHoweverItEnds() = runTest {
        val store = makeStore(backgroundScope)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, api, askHeldAfterMs = NOT_ASKED)

        // The log brings it.
        reply("$pendingJson,\"held_until\":16000}")
        assertTrue(writes.answerRequest("r_1", draft, hold = true) is WriteResult.Ok)
        assertTrue(writes.heldAnswers.containsKey("r_1"))
        events.send(StreamItem.Events(listOf(answeredInLog())))
        runCurrent()
        assertTrue(store.state.value.overlays.isEmpty())
        assertTrue(writes.heldAnswers.isEmpty())

        // A request this replica does not hold yet has no local copy to wait with.
        reply(pendingJson.replace("r_1", "r_9") + ",\"held_until\":16000}")
        assertTrue(writes.answerRequest("r_9", draft, hold = true) is WriteResult.Ok)
        runCurrent()
        assertTrue(writes.heldAnswers.isEmpty())
    }

    @Test
    fun aBundleUndoSendsEachReopenAsSoonAsItsOwnAnswerIsIn() = runTest {
        val store = makeStore(backgroundScope)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, api, askHeldAfterMs = NOT_ASKED)

        // The first answer of the bundle is slow: the server answers it only once the reopens of the
        // other two have reached it, or after 5 s. Waiting on it before sending them would put them
        // past the server's hold.
        val othersReopened = CountDownLatch(2)
        val othersCameFirst = AtomicBoolean(false)
        val reopened = ConcurrentLinkedQueue<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = request.target
                val id = target.split("/")[3]
                if (target.endsWith("/reopen")) {
                    reopened += id
                    if (id != "r_1") othersReopened.countDown()
                }
                if (target == "/api/requests/r_1/answer?hold=1") othersCameFirst.set(othersReopened.await(5, TimeUnit.SECONDS))
                val held = if (target.endsWith("?hold=1")) ",\"held_until\":16000" else ""
                return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                    .body(pendingJson.replace("r_1", id) + held + "}").build()
            }
        }
        val sent = linkedMapOf<String, Deferred<WriteResult<AgentRequest>>>()
        for (id in listOf("r_1", "r_2", "r_3")) {
            sent[id] = backgroundScope.async { writes.answerRequest(id, draft, hold = true) }
        }
        val refused = mutableListOf<String>()
        writes.takeBackAnswers(sent) { refused += it }

        assertTrue("the other reopens waited for the first answer", othersCameFirst.get())
        assertEquals(setOf("r_1", "r_2", "r_3"), reopened.toSet())
        assertEquals(emptyList<String>(), refused)
        runCurrent()
        for (id in listOf("r_1", "r_2", "r_3")) {
            assertEquals(AgentRequest.PENDING, store.state.value.view.requests[id]?.state)
        }
    }

    /** What the pages do with a draft: it is on disk, and follows the replica. */
    private fun TestScope.draftsOf(store: ReplicaStore, disk: MapDisk) =
        AnswerDrafts(DraftStore(disk), store.state.value.key!!).also { backgroundScope.launch { store.state.collect(it::settle) } }

    @Test
    fun anUndoneAnswerIsADraftAgainAsItWasSentAndOneThatStandsLeavesNone() = runTest {
        val store = makeStore(backgroundScope)
        store.start(session)
        advanceTimeBy(SETTLE_MS + 1)
        runCurrent()
        assertTrue(store.state.value.caughtUp)
        val writes = ReplicaWrites(store, api, askHeldAfterMs = NOT_ASKED)
        val disk = MapDisk()
        val drafts = draftsOf(store, disk)
        fun afterTheAppIsGone() = AnswerDrafts(DraftStore(disk), store.state.value.key!!)["r_1"]
        val typed = DecisionDraft(mapOf("why" to BlockValue.FreeText("Because")), "in my words")

        reply("$pendingJson,\"held_until\":16000}")
        assertTrue(drafts.send(writes, asked, typed) is WriteResult.Ok)
        runCurrent()
        reply(pendingJson + "}")
        assertTrue(writes.reopenRequest("r_1") is WriteResult.Ok)
        runCurrent()
        assertEquals(typed, drafts["r_1"])
        assertEquals(typed, afterTheAppIsGone())

        // Sent again, and this time the log brings it. An Undo that comes too late is refused, and brings nothing back.
        reply("$pendingJson,\"held_until\":16000}")
        assertTrue(drafts.send(writes, asked, typed) is WriteResult.Ok)
        events.send(StreamItem.Events(listOf(answeredInLog())))
        runCurrent()
        server.enqueue(MockResponse.Builder().code(409).body("{}").build())
        assertTrue(writes.reopenRequest("r_1") is WriteResult.Refused)
        runCurrent()
        assertEquals(null, drafts["r_1"])
        assertEquals(emptyMap<String, String>(), disk.entries)
    }

    @Test
    fun aDraftWaitsForAnUndoThatTheLogOvertakes() = runTest {
        val store = makeStore(backgroundScope)
        store.start(session)
        advanceTimeBy(SETTLE_MS + 1)
        runCurrent()
        val writes = ReplicaWrites(store, api, askHeldAfterMs = NOT_ASKED)
        val drafts = draftsOf(store, MapDisk())
        val typed = DecisionDraft(words = "in my words")
        reply("$pendingJson,\"held_until\":16000}")
        drafts.send(writes, asked, typed)

        // The Undo is on its way when the log brings the answer it takes back.
        val undone = backgroundScope.async { writes.reopenRequest("r_1") }
        runCurrent()
        events.send(StreamItem.Events(listOf(answeredInLog())))
        runCurrent()
        reply(pendingJson.replace("\"events\":[]", "\"events\":[{\"seq\":12,\"at\":16001,\"actor\":\"m_ada\",\"kind\":\"request.reopened\",\"issue_key\":\"ZIR-1\",\"payload\":{\"id\":\"r_1\"}}]") + "}")
        assertTrue(undone.await() is WriteResult.Ok)
        runCurrent()
        assertEquals(AgentRequest.PENDING, store.state.value.view.requests["r_1"]?.state)
        assertEquals(typed, drafts["r_1"])
    }

    private fun answeredInLog() = LogEvent(
        seq = 11, at = 16000, actor = ada.id, kind = Kind.REQUEST_ANSWERED, issueKey = issue.key,
        payload = buildJsonObject {
            put("id", "r_1")
            put("values", buildJsonObject { put("b1", "yes") })
        },
    )

}

/** The test's clock runs on while a real answer is out, so the server would be asked at once. */
private const val NOT_ASKED = NEVER_ASK_HELD

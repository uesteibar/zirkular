package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.NewRecurrence
import com.uesteibar.zirkular.api.RecurrencePatch
import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.api.RuleKind
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.session.StoredSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The cases of web/src/replica/recurrenceActions.test.ts, against a mock server. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecurrenceWritesTest {
    private val server = MockWebServer()
    private val ada = Member(id = "u1", kind = "human", name = "Ada", short = "ada", avatar = "AD")
    private val recurrence = newRecurrence("rec1", "p1", title = "Water the plants")
    private lateinit var session: StoredSession

    @Before
    fun start() {
        server.start()
        session = StoredSession(server.url("/").toString().trimEnd('/'), "zkd_tok", ada)
    }

    @After
    fun stop() = server.close()

    private fun reply(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    private fun base() = Replica(
        seq = 10,
        members = mapOf(ada.id to ada),
        projects = mapOf("p1" to newProject("p1")),
        labels = listOf("ops"),
        recurrences = mapOf(recurrence.id to recurrence),
    )

    private fun store(scope: CoroutineScope, events: Channel<StreamItem>): ReplicaStore {
        val initial = base()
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
            override suspend fun load(key: ReplicaKey) = initial
            override suspend fun save(key: ReplicaKey, replica: Replica) = Unit
            override suspend fun drop(key: ReplicaKey) = Unit
            override suspend fun clear() = Unit
        }
        return ReplicaStore(backend, stream, cache, scope)
    }

    private fun bodyOf(n: Int = 1): List<Pair<String, Map<String, Any?>>> = (1..n).map {
        val req = server.takeRequest()
        val raw = req.body?.utf8().orEmpty()
        "${req.method} ${req.target}" to if (raw.isBlank()) emptyMap() else Json.parseToJsonElement(raw).jsonObject
    }

    @Test
    fun `a new rule shows its sentence at once and sends only the text`() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = store(backgroundScope, events)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, ZirkularApi(OkHttpClient()))
        val updated = """{"seq":11,"at":2000,"actor":"u1","kind":"recurrence.updated","payload":{"id":"rec1","text":{"from":"every weekday at 9","to":"every monday"},"sentence":{"from":"Every weekday at 09:00","to":"Every Monday at 00:00"}}}"""
        reply(200, """{"recurrence":${read("every monday", "Every Monday at 00:00")},"events":[$updated]}""")

        val preview = RecurrencePreview("FREQ=WEEKLY;BYDAY=MO", RuleKind.RRULE, "Every Monday at 00:00", "Europe/Madrid", emptyList())
        val sent = writes.updateRecurrence("rec1", RecurrencePatch(text = "every monday"), preview)

        assertTrue(sent is WriteResult.Ok)
        assertEquals("Every Monday at 00:00", store.state.value.view.recurrences.getValue("rec1").sentence)
        val (target, body) = bodyOf().single()
        assertEquals("PATCH /api/recurrences/rec1", target)
        assertEquals(setOf("text"), body.keys)
    }

    @Test
    fun `a patch that changes nothing sends nothing`() = runTest {
        val store = store(backgroundScope, Channel(Channel.UNLIMITED))
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, ZirkularApi(OkHttpClient()))

        assertTrue(writes.updateRecurrence("rec1", RecurrencePatch(title = "Water the plants", paused = false)) is WriteResult.Ok)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `pausing shows at once, and a refused write puts it back and says why`() = runTest {
        val store = store(backgroundScope, Channel(Channel.UNLIMITED))
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, ZirkularApi(OkHttpClient()))
        reply(403, """{"error":{"code":"forbidden","message":"Not yours to change"}}""")

        val sent = writes.setRecurrencePaused("rec1", true)

        assertEquals("Not yours to change", (sent as WriteResult.Refused).message)
        assertFalse(store.state.value.view.recurrences.getValue("rec1").paused)
    }

    @Test
    fun `a label the replica does not know is made before the recurrence that uses it`() = runTest {
        val store = store(backgroundScope, Channel(Channel.UNLIMITED))
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, ZirkularApi(OkHttpClient()))
        reply(409, """{"error":{"code":"exists","message":"label exists"}}""")
        reply(201, """{"recurrence":${read("every day", "Every day")},"events":[]}""")

        val made = writes.createRecurrence("p1", NewRecurrence(text = "every day", title = "Report", labels = listOf("ops", "chores")))

        assertEquals("rec1", (made as WriteResult.Ok).value.id)
        val sent = bodyOf(2)
        assertEquals("POST /api/labels", sent[0].first)
        assertEquals("POST /api/projects/p1/recurrences", sent[1].first)
    }

    @Test
    fun `a delete takes it away at once, and Undo brings it back`() = runTest {
        val events = Channel<StreamItem>(Channel.UNLIMITED)
        val store = store(backgroundScope, events)
        store.start(session)
        runCurrent()
        val writes = ReplicaWrites(store, ZirkularApi(OkHttpClient()))
        reply(200, "")
        val restored = """{"seq":12,"at":3000,"actor":"u1","kind":"recurrence.restored","payload":${read("every weekday at 9", "Every weekday at 09:00")}}"""
        reply(200, """{"recurrence":${read("every weekday at 9", "Every weekday at 09:00")},"events":[$restored]}""")

        val deleting = writes.deleteRecurrence(backgroundScope, "rec1")!!
        runCurrent()
        assertNull(store.state.value.view.recurrences["rec1"])
        assertEquals("Recurring issue deleted", deleting.message)

        events.send(StreamItem.Events(listOf(LogEvent(11, 2000, "u1", Kind.RECURRENCE_DELETED, null, Json.parseToJsonElement(read("every weekday at 9", "Every weekday at 09:00")).jsonObject))))
        runCurrent()
        assertTrue(deleting.undo() is WriteResult.Ok)
        assertNotNull(store.state.value.view.recurrences["rec1"])
        assertEquals(listOf("DELETE /api/recurrences/rec1", "POST /api/recurrences/rec1/restore"), bodyOf(2).map { it.first })
    }

    private fun read(text: String, sentence: String) =
        """{"id":"rec1","project_id":"p1","text":"$text","rule":"FREQ=DAILY","rule_kind":"rrule","sentence":"$sentence",
        "tz":"Europe/Madrid","starts_at":900,"template":{"title":"Water the plants","description":"","labels":[]},
        "paused":false,"maker_id":"u1","created_at":900,"updated_at":900,"open_copy":null,"next_at":5000,"queued":0,"ended":false}"""
}

package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.session.StoredSession
import com.uesteibar.zirkular.ui.pickers.PropertyActions
import com.uesteibar.zirkular.ui.pickers.Toaster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import java.util.concurrent.CopyOnWriteArrayList

/** Two workspaces hold the same keys: what a page of one sends after a switch must still reach that one. */
@OptIn(ExperimentalCoroutinesApi::class)
class WritesAfterSwitchTest {
    private val server = MockWebServer()
    private val ada = Member(id = "m_ada", kind = "human", name = "Ada", short = "ada", avatar = "AD")
    private val home = Workspace(id = "w_home", slug = "home", name = "Home")
    private val work = Workspace(id = "w_work", slug = "work", name = "Work")
    private lateinit var atHome: StoredSession
    private lateinit var store: ReplicaStore

    /** What each request asked for, and what the screen showed while it was in flight. */
    private val sent = CopyOnWriteArrayList<String>()
    private val bodies = CopyOnWriteArrayList<String>()
    private var workStreamOpens = true
    private val shown = CopyOnWriteArrayList<Replica>()

    private val recurrence = Recurrence(
        id = "rc_1",
        projectId = "p_1",
        text = "every day",
        rule = "FREQ=DAILY",
        ruleKind = "rrule",
        sentence = "Every day",
        tz = "UTC",
        startsAt = 100,
        template = RecurrenceTemplate(title = "Water the plants"),
        makerId = ada.id,
        createdAt = 100,
        updatedAt = 100,
    )

    private fun replica(title: String) = Replica(
        seq = 10,
        members = mapOf(ada.id to ada),
        projects = mapOf("p_1" to Project(id = "p_1", key = "ACME", name = title, nextNumber = 2, createdAt = 100)),
        issues = mapOf(
            "ACME-1" to Issue(
                key = "ACME-1",
                projectId = "p_1",
                number = 1,
                title = title,
                status = IssueStatus.Todo.wire,
                rank = "a0",
                dueDate = "2026-12-30",
                creatorId = ada.id,
                createdAt = 100,
                updatedAt = 100,
            ),
        ),
        recurrences = mapOf(recurrence.id to recurrence),
    )

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                sent += "${request.method} ${request.target}"
                bodies += request.body?.utf8().orEmpty()
                shown += store.state.value.view
                val body = if (request.target.contains("/recurrences/")) {
                    val read = ZkJson.encodeToString(Recurrence.serializer(), recurrence)
                    """{"recurrence":$read,"events":[]}"""
                } else if (request.target.contains("/restore")) {
                    """{"issue":${ZkJson.encodeToString(Issue.serializer(), replica("x").issues.getValue("ACME-1"))},"events":[]}"""
                } else {
                    """{"events":[]}"""
                }
                return MockResponse.Builder().code(if (request.method == "DELETE") 204 else 200)
                    .addHeader("Content-Type", "application/json")
                    .body(if (request.method == "DELETE") "" else body)
                    .build()
            }
        }
        server.start()
        atHome = StoredSession(server.url("/").toString().trimEnd('/'), "zkd_tok", ada)
            .inWorkspaces(listOf(home, work))
            .opening(home)
    }

    @After
    fun stop() = server.close()

    private fun TestScope.openHome(): ReplicaWrites {
        val cache = object : ReplicaCache {
            override suspend fun load(key: ReplicaKey): Replica = replica(if (key.workspaceId == home.id) "Home" else "Work")
            override suspend fun save(key: ReplicaKey, replica: Replica) = Unit
            override suspend fun drop(key: ReplicaKey) = Unit
            override suspend fun clear() = Unit
        }
        val backend = object : ReplicaBackend {
            override suspend fun snapshot(credentials: Credentials) = Snapshot(seq = 10)
            override suspend fun me(credentials: Credentials) = Unit
            override suspend fun issueHistory(credentials: Credentials, key: String) = emptyList<LogEvent>()
        }
        val stream = object : SyncStream {
            override fun follow(credentials: Credentials, after: Long): Flow<StreamItem> = flow {
                if (workStreamOpens || credentials.workspace == home.slug) emit(StreamItem.Opened)
                awaitCancellation()
            }
        }
        store = ReplicaStore(backend, stream, cache, backgroundScope)
        store.start(atHome)
        runCurrent()
        return ReplicaWrites(store, ZirkularApi(OkHttpClient())).here()
    }

    private fun TestScope.switchToWork() {
        store.start(atHome.opening(work))
        runCurrent()
        assertEquals("Work", store.state.value.view.issues.getValue("ACME-1").title)
    }

    @Test
    fun `an Undo after a switch goes to the workspace of the change and shows nothing in the one on screen`() = runTest {
        val writes = openHome()
        writes.updateIssue("ACME-1", IssuePatch(status = IssueStatus.Done.wire))
        switchToWork()
        val there = store.state.value.view

        assertTrue(writes.updateIssue("ACME-1", IssuePatch(status = IssueStatus.Todo.wire, title = "Undone")) is WriteResult.Ok)

        assertEquals("PATCH /api/issues/ACME-1?workspace=home", sent.last())
        assertEquals("no flash of the other workspace's change", there, shown.last())
        assertEquals(there, store.state.value.view)
    }

    @Test
    fun `the Undo of a move or a delete after a switch does not wait for the screen to show it`() = runTest {
        val writes = openHome()
        switchToWork()
        val started = currentTime

        // The key moved away, so the screen's workspace never gets it back.
        assertTrue(writes.undoMove("ACME-9") is WriteResult.Ok)
        // And this one stays on screen there, as that workspace holds the same key.
        assertTrue(writes.deleteIssue("ACME-1") is WriteResult.Ok)

        assertEquals(listOf("POST /api/issues/ACME-9/restore?workspace=home", "DELETE /api/issues/ACME-1?workspace=home"), sent.toList())
        assertTrue("waited ${currentTime - started} ms", currentTime - started < ReplicaStore.CONFIRM_TIMEOUT_MS)
    }

    @Test
    fun `an Undo that waits for its write goes to that workspace too`() = runTest {
        val writes = openHome()
        val handle = writes.deleteRecurrence(this, recurrence.id)!!
        handle.await()
        switchToWork()
        val there = store.state.value.view

        handle.undo()

        assertEquals("POST /api/recurrences/rc_1/restore?workspace=home", sent.last())
        assertEquals(there, shown.last())
    }

    @Test
    fun `an Undo tapped while the next workspace still connects is sent`() = runTest {
        val writes = openHome()
        workStreamOpens = false
        store.start(atHome.opening(work))
        runCurrent()
        assertEquals(ConnectionState.Connecting, store.state.value.connection)

        assertTrue(writes.updateIssue("ACME-1", IssuePatch(status = IssueStatus.Todo.wire)) is WriteResult.Ok)

        assertEquals("PATCH /api/issues/ACME-1?workspace=home", sent.last())
    }

    @Test
    fun `the Undo of a due time takes the time off again after a switch`() = runTest {
        val writes = openHome()
        var tapUndo: (() -> Unit)? = null
        val toasts = object : Toaster {
            override fun show(message: String, undo: (() -> Unit)?) {
                tapUndo = undo
            }
        }
        val page = Job(coroutineContext.job)
        val actions = PropertyActions(writes, toasts, CoroutineScope(coroutineContext + page))
        suspend fun answered() {
            runCurrent()
            page.children.toList().joinAll()
        }
        // The issue has this day already, so the pick adds a time and nothing else.
        actions.setDue("ACME-1", Due("2026-12-30", "09:00"))
        answered()
        switchToWork()

        tapUndo!!()
        answered()
        page.complete()

        assertEquals("PATCH /api/issues/ACME-1?workspace=home", sent.last())
        assertTrue(bodies.last(), "\"due_time\":null" in bodies.last())
    }

    @Test
    fun `a new slug does not lose the workspace of the change`() = runTest {
        val writes = openHome()
        switchToWork()
        store.start(atHome.inWorkspaces(listOf(home.copy(slug = "house"), work)).opening(work))
        runCurrent()

        writes.updateIssue("ACME-1", IssuePatch(status = IssueStatus.Done.wire))

        assertEquals("PATCH /api/issues/ACME-1?workspace=house", sent.last())
    }
}

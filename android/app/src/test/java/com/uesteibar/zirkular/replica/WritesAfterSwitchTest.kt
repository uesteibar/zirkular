package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.NewIssue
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two workspaces hold the same keys: what a page of one sends after a switch must still reach that one. */
@OptIn(ExperimentalCoroutinesApi::class)
class WritesAfterSwitchTest {
    private val ada = Member(id = "m_ada", kind = "human", name = "Ada", short = "ada", avatar = "AD")
    private val home = Workspace(id = "w_home", slug = "home", name = "Home")
    private val work = Workspace(id = "w_work", slug = "work", name = "Work")
    private lateinit var store: ReplicaStore

    /** What each request asked for, and what the screen showed while it was in flight. */
    private val sent = mutableListOf<String>()
    private val bodies = mutableListOf<String>()
    private var workStreamOpens = true
    private val shown = mutableListOf<Replica>()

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

    /** The answers that wait for the test, the first one asked for first. Null: each request is answered as it arrives. */
    private var waiting: MutableList<() -> Unit>? = null

    private val http = FakeHttp().also {
        it.onRequest = { r ->
            sent += "${r.method} ${r.target}"
            bodies += r.body
            shown += store.state.value.view
            val body = if (r.method == "DELETE") {
                ""
            } else if (r.target.contains("/recurrences/")) {
                """{"recurrence":${ZkJson.encodeToString(Recurrence.serializer(), recurrence)},"events":[]}"""
            } else if (r.target.contains("/restore")) {
                """{"issue":${ZkJson.encodeToString(Issue.serializer(), replica("x").issues.getValue("ACME-1"))},"events":[]}"""
            } else {
                """{"events":[]}"""
            }
            val answer = { r.answer(body, if (r.method == "DELETE") 204 else 200) }
            waiting?.add(answer) ?: answer()
        }
    }

    private val atHome = StoredSession("http://acme.test", "zkd_tok", ada).inWorkspaces(listOf(home, work)).opening(home)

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
        return ReplicaWrites(store, ZirkularApi(http)).here()
    }

    /** Answers the first request that waits. */
    private fun TestScope.answer() {
        waiting!!.removeAt(0)()
        runCurrent()
    }

    private fun TestScope.change(writes: ReplicaWrites, status: IssueStatus) {
        backgroundScope.launch { writes.updateIssue("ACME-1", IssuePatch(status = status.wire)) }
        runCurrent()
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
        assertTrue("waited ${currentTime - started} ms", currentTime - started < ReplicaStore.OPEN_WAIT_MS)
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
    fun `the answer to a new issue whose workspace was left shows nothing in the one on screen`() = runTest {
        openHome()
        val made = replica("Mine").issues.getValue("ACME-1").copy(key = "ACME-2", number = 2)
        http.onRequest = { r ->
            backgroundScope.launch {
                delay(1)
                r.answer(answerWith(made, made(11, 2)))
            }
        }
        backgroundScope.launch { ReplicaWrites(store, ZirkularApi(http)).createIssue(NewIssue(projectId = "p_1", title = "Mine")) }
        runCurrent()
        switchToWork()
        val there = store.state.value.view

        advanceTimeBy(2)

        assertEquals(there, store.state.value.view)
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

    // The order of the writes about one thing: keys repeat between workspaces, so a write waits for those of its own.

    @Test
    fun `an Undo after a switch waits for the change of the same issue in its own workspace`() = runTest {
        waiting = mutableListOf()
        val writes = openHome()
        change(writes, IssueStatus.InProgress)
        switchToWork()
        change(writes, IssueStatus.Todo)
        assertEquals(1, sent.size)

        answer()

        assertEquals(List(2) { "PATCH /api/issues/ACME-1?workspace=home" }, sent)
        assertTrue(bodies.last(), "todo" in bodies.last())
    }

    @Test
    fun `an Undo after a switch neither waits for a change of the same key on screen nor holds it`() = runTest {
        waiting = mutableListOf()
        val writes = openHome()
        switchToWork()
        val here = ReplicaWrites(store, ZirkularApi(http)).here()
        change(here, IssueStatus.InProgress)
        change(writes, IssueStatus.Todo)
        assertEquals(listOf("work", "home").map { "PATCH /api/issues/ACME-1?workspace=$it" }, sent)

        answer()
        change(here, IssueStatus.InReview)

        assertEquals("PATCH /api/issues/ACME-1?workspace=work", sent.last())
        assertEquals(3, sent.size)
    }

    @Test
    fun `the Undo of a recurring issue's delete after a switch waits for that delete`() = runTest {
        waiting = mutableListOf()
        val handle = openHome().deleteRecurrence(backgroundScope, recurrence.id)!!
        runCurrent()
        switchToWork()
        backgroundScope.launch { handle.undo() }
        runCurrent()
        assertEquals(listOf("DELETE /api/recurrences/rc_1?workspace=home"), sent)

        answer()

        assertEquals("POST /api/recurrences/rc_1/restore?workspace=home", sent.last())
    }

    @Test
    fun `a change that waits while its workspace is left goes to the new slug of it`() = runTest {
        waiting = mutableListOf()
        val writes = openHome()
        change(writes, IssueStatus.InProgress)
        change(writes, IssueStatus.InReview)
        switchToWork()
        store.start(atHome.inWorkspaces(listOf(home.copy(slug = "house"), work)).opening(work))
        runCurrent()

        answer()

        assertEquals("PATCH /api/issues/ACME-1?workspace=house", sent.last())
    }

    @Test
    fun `a change still waits after a new slug came for the workspace on screen`() = runTest {
        waiting = mutableListOf()
        val writes = openHome()
        change(writes, IssueStatus.InProgress)
        store.start(atHome.inWorkspaces(listOf(home.copy(slug = "house"), work)).opening(home.copy(slug = "house")))
        runCurrent()
        change(writes, IssueStatus.InReview)
        assertEquals(1, sent.size)

        answer()

        assertEquals("PATCH /api/issues/ACME-1?workspace=house", sent.last())
    }
}

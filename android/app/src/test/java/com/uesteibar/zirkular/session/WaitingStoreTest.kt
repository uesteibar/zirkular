package com.uesteibar.zirkular.session

import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.WorkspaceRole
import com.uesteibar.zirkular.api.WorkspaceWaiting
import com.uesteibar.zirkular.replica.Kind
import com.uesteibar.zirkular.replica.LogEvent
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WaitingStoreTest {
    private val home = Workspace("w-home", "home", "Home")
    private val work = Workspace("w-work", "work", "Work")
    private val session = StoredSession("http://z.test", "t", Member("ada", "human", "Ada", "Ada", "AD"), listOf(home, work), listOf(home.id))

    private val sessions = MutableStateFlow<StoredSession?>(session)
    private val live = MutableStateFlow(true)
    private val events = MutableSharedFlow<List<LogEvent>>()
    private val asked = mutableListOf<Credentials>()
    private var answer: () -> List<WorkspaceWaiting> = { counts(home = 0, work = 0) }

    private fun counts(home: Int, work: Int) = listOf(
        WorkspaceWaiting("home", "Home", WorkspaceRole.OWNER, unread = home),
        WorkspaceWaiting("work", "Work", WorkspaceRole.MEMBER, unread = work - work / 2, pending = work / 2),
    )

    private fun TestScope.store() = WaitingStore({ asked += it; answer() }, backgroundScope).also {
        it.follow(sessions, live, events)
        settle()
    }

    private fun TestScope.settle() {
        advanceTimeBy(WAITING_REFETCH_MS + 1)
        runCurrent()
    }

    private fun event(kind: String, workspace: String?, id: String = "") =
        LogEvent(seq = 1, at = 1, actor = "bot", kind = kind, workspace = workspace, payload = buildJsonObject { put("id", id) })

    private fun WaitingStore.elsewhere() = elsewhere(state.value, sessions.value?.workspace).map { it.slug to it.count }

    @Test
    fun `a request in another workspace is counted once a burst is over`() = runTest {
        val store = store()
        assertEquals(emptyList<WorkspaceWaiting>(), elsewhere(store.state.value, session.workspace))
        asked.clear()
        answer = { counts(home = 0, work = 3) }

        repeat(3) { events.emit(listOf(event(Kind.REQUEST_CREATED, "work"))) }
        settle()

        assertEquals(1, asked.size)
        assertEquals(listOf("work" to 3), elsewhere(store.state.value, session.workspace).map { it.slug to it.count })
    }

    @Test
    fun `what happens in the open workspace asks nothing, for the inbox shows it`() = runTest {
        store()
        asked.clear()

        events.emit(listOf(event(Kind.REQUEST_CREATED, "home")))
        settle()

        assertEquals(0, asked.size)
    }

    @Test
    fun `switching asks again, and the workspace left behind counts nothing until the server says`() = runTest {
        answer = { counts(home = 2, work = 1) }
        val store = store()
        answer = { counts(home = 0, work = 1) }

        sessions.value = session.opening(work)
        runCurrent()
        assertEquals(emptyList<WorkspaceWaiting>(), elsewhere(store.state.value, work))

        answer = { counts(home = 4, work = 1) }
        settle()
        assertEquals(listOf("home" to 4), elsewhere(store.state.value, work).map { it.slug to it.count })
    }

    @Test
    fun `an answer the server still holds is not counted, until the log has it`() = runTest {
        sessions.value = session.opening(work)
        val store = store()
        // One request waits there, and it is the one just answered.
        answer = { counts(home = 0, work = 2) }

        store.answerHeld("r1", "work")
        sessions.value = session.opening(home)
        settle()
        assertEquals(listOf("work" to 1), store.elsewhere())

        // The log has it, and another request came in.
        events.emit(listOf(event(Kind.REQUEST_ANSWERED, "work", id = "r1")))
        settle()
        assertEquals(listOf("work" to 2), store.elsewhere())
    }

    @Test
    fun `an answer taken back counts again, and so does one the log never told of`() = runTest {
        answer = { counts(home = 0, work = 2) }
        val store = store()

        val ends = listOf<suspend () -> Unit>(
            { store.answerTakenBack("r1") },
            { advanceTimeBy(HELD_ANSWER_MS + 1) },
        )
        for (end in ends) {
            store.answerHeld("r1", "work")
            events.emit(listOf(event(Kind.COMMENT_CREATED, "work")))
            settle()
            assertEquals(listOf("work" to 1), store.elsewhere())

            end()
            settle()
            assertEquals(listOf("work" to 2), store.elsewhere())
        }
    }

    @Test
    fun `a stream that comes back asks again, for it may have missed something`() = runTest {
        store()
        asked.clear()

        live.value = false
        settle()
        assertEquals(0, asked.size)
        live.value = true
        settle()

        assertEquals(1, asked.size)
    }

    @Test
    fun `a server that is away keeps the last counts, and signing out forgets them`() = runTest {
        answer = { counts(home = 0, work = 1) }
        val store = store()
        answer = { throw IOException("away") }

        events.emit(listOf(event(Kind.COMMENT_CREATED, "work")))
        settle()
        assertEquals(1, elsewhere(store.state.value, session.workspace).size)

        sessions.value = null
        settle()
        assertEquals(emptyList<WorkspaceWaiting>(), store.state.value)
    }
}

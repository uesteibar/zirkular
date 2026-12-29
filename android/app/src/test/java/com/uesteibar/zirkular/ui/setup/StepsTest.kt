package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaKey
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.ui.shell.GetStartedMark
import com.uesteibar.zirkular.ui.shell.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 75_000L

/** Whether the steps are on for the person on this phone, what the menu says of them, and when the page opens. */
class StepsTest {
    private val key = ReplicaKey(Boards.address, Boards.reader, "w1")
    private val me = Person(Boards.reader, owner = true)
    private val empty = Boards.of("personal")

    private fun state(view: Replica, caughtUp: Boolean = true, base: Replica = view) =
        ReplicaState(key = key, ready = true, base = base, view = view, connection = if (caughtUp) ConnectionState.Live else ConnectionState.Offline, settled = caughtUp)

    private fun steps(
        replica: ReplicaState,
        person: Person = me,
        kept: Map<String, Kept>? = emptyMap(),
        marks: Map<String, GetStartedMark>? = emptyMap(),
    ) = stepsOf(replica, OnPhone(key, person, kept, marks), NOW)

    private fun mine(kept: Kept) = mapOf(setUpKey(key) to kept)
    private fun on(vararg board: String, way: Way = Way.Agent) = steps(state(Boards.of(*board)), kept = mine(Kept(way = way))) as Steps.On

    @Test
    fun `the owner of an empty workspace gets them once the board is here`() {
        assertEquals(Steps.Unknown, steps(state(empty, caughtUp = false)))
        assertEquals(At.Fork, (steps(state(empty)) as Steps.On).where)
    }

    @Test
    fun `nothing is known before the phone has read what it keeps, or of the workspace before`() {
        assertEquals(Steps.Unknown, steps(state(empty), kept = null))
        assertEquals(Steps.Unknown, steps(state(empty), marks = null))
        assertEquals(Steps.Unknown, steps(state(empty).copy(key = key.copy(workspaceId = "w2"))))
    }

    @Test
    fun `who began them goes on with no connection`() {
        val steps = steps(state(empty, caughtUp = false), kept = mine(Kept(way = Way.Self)))
        assertEquals(At.Name, (steps as Steps.On).where)
    }

    @Test
    fun `they are not for a member who owns nothing, nor once they are over`() {
        assertEquals(Steps.Off, steps(state(empty, caughtUp = false), person = me.copy(owner = false)))
        assertEquals(Steps.Off, steps(state(empty), kept = mine(Kept(over = true))))
        assertEquals(Steps.Off, steps(state(Boards.of("personal", "bike"))))
    }

    @Test
    fun `an answer that can still be taken back is not out`() {
        val asked = Boards.of("personal", "lark", "bike", "setup", "picks")
        val answered = Boards.of("personal", "lark", "bike", "setup", "picks_sent")
        val steps = steps(state(answered, base = asked), kept = mine(Kept())) as Steps.On
        assertEquals("r1", steps.s.held)
        assertEquals(null, (steps(state(answered), kept = mine(Kept())) as Steps.On).s.held)
    }

    @Test
    fun `the row of the menu says what is next, and how many are done`() {
        fun row(steps: Steps.On) = steps.next to steps.done
        assertEquals("Connect your agent" to 0, row(on("personal")))
        assertEquals("Should Lark pick up issues on its own?" to 2, row(on("personal", "lark", "bike", "setup", "picks_sent", "picks_heard", "backlog", "rule")))
        assertEquals("You are set up" to 4, row(on("personal", "lark", "bike", "setup", "picks_sent", "picks_heard", "backlog", "rule_yes", "rule_heard", "setup_done", "two_done")))
    }

    @Test
    fun `the dot is there only when it is the person's turn`() {
        assertTrue("to choose a way", on("personal").isTurn)
        assertFalse("the agent looks around", on("personal", "lark").isTurn)
        assertTrue("a question", on("personal", "lark", "bike", "setup", "picks").isTurn)
        assertFalse("all done", on("personal", "lark", "bike", "setup", "picks_sent", "picks_heard", "backlog", "rule_yes", "rule_heard", "setup_done", "two_done").isTurn)
    }

    @Test
    fun `the page opens by itself on the first visit only, and over nothing that is read`() {
        val first = steps(state(empty))
        assertTrue(opensByItself(first, kept = null, mark = null, isFree = true))
        assertFalse("something is being read", opensByItself(first, kept = null, mark = null, isFree = false))
        assertFalse("they closed it", opensByItself(first, kept = Kept(), mark = null, isFree = true))
        assertFalse("they hid the steps of before", opensByItself(first, kept = null, mark = GetStartedMark.Hidden, isFree = true))
        assertFalse(opensByItself(Steps.Unknown, kept = null, mark = null, isFree = true))
        assertFalse(opensByItself(Steps.Off, kept = null, mark = null, isFree = true))
    }
}

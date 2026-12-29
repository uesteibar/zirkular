package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.ui.shell.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val INBOX = "inbox"
private const val REQUEST = "request/{id}"

class SetUpMovesTest {
    private val asked = arrayOf("personal", "lark", "bike", "setup", "picks")
    private val answered = arrayOf("personal", "lark", "bike", "setup", "picks_sent")
    private val heard = answered + arrayOf("picks_heard", "backlog")

    private fun on(vararg board: String, held: String? = null) =
        read(Boards.of(*board), Reader(Boards.reader, Way.Agent, 75_000, Boards.address, held)).let { Steps.On(it, at(it)) }

    private val inbox = Screen(INBOX)
    private val issue = Screen("issue/{key}")

    /** One phone that is caught up, on its Inbox, with the first question open. */
    private fun moves() = SetUpMoves().apply { assertEquals(Move.None, look(on(*asked), caughtUp = true, asks = true, inbox)) }

    @Test
    fun `the project opens once the first answer cannot be taken back`() {
        val moves = moves()
        assertEquals("Undo is on", Move.None, moves.look(on(*answered, held = "r1"), caughtUp = true, asks = false, inbox))
        assertEquals(Move.Project, moves.look(on(*answered), caughtUp = true, asks = false, inbox))
        assertEquals("once", Move.None, moves.look(on(*answered), caughtUp = true, asks = false, inbox))
    }

    @Test
    fun `it waits for the page of the answer, a sheet and another question`() {
        for ((name, screen, asks) in listOf(
            Triple("the page of the answer", Screen(REQUEST, request = "r1"), false),
            Triple("a sheet", inbox.copy(isCovered = true), false),
            Triple("another question", inbox, true),
        )) {
            val moves = moves()
            assertEquals(name, Move.None, moves.look(on(*answered), caughtUp = true, asks = asks, screen))
            assertEquals("after $name", Move.Project, moves.look(on(*answered), caughtUp = true, asks = false, inbox))
        }
    }

    @Test
    fun `it never takes the place of an issue or of the steps, not even later`() {
        for (screen in listOf(issue, Screen(Place.GetStarted.route), Screen(REQUEST, request = "r9"), Screen("project/{id}"))) {
            val moves = moves()
            assertEquals(Move.None, moves.look(on(*answered), caughtUp = true, asks = false, screen))
            assertEquals(Move.None, moves.look(on(*answered), caughtUp = true, asks = false, inbox))
        }
    }

    @Test
    fun `what was on the board before the phone caught up moves nothing`() {
        val moves = SetUpMoves()
        assertEquals(Move.None, moves.look(on(*asked), caughtUp = false, asks = true, inbox))
        assertEquals(Move.None, moves.look(on(*answered), caughtUp = true, asks = false, inbox))
        assertEquals("the next one is news", Move.Project, moves.look(on(*heard, "rule_yes"), caughtUp = true, asks = false, inbox))
    }

    private val done = heard + arrayOf("rule_yes", "rule_heard", "setup_done", "two_done")
    private val project = Screen("project/{id}")

    @Test
    fun `the end shows over the project, once`() {
        val moves = moves()
        assertEquals("first the project", Move.Project, moves.look(on(*done), caughtUp = true, asks = false, inbox))
        assertEquals(Move.End, moves.look(on(*done), caughtUp = true, asks = false, project))
        assertEquals(Move.None, moves.look(on(*done), caughtUp = true, asks = false, project))
    }

    @Test
    fun `the end waits while something is read`() {
        for (screen in listOf(issue, Screen(REQUEST, request = "r9"), project.copy(isCovered = true))) {
            val moves = moves()
            assertEquals(Move.None, moves.look(on(*done), caughtUp = true, asks = false, screen))
            assertEquals(Move.End, moves.look(on(*done), caughtUp = true, asks = false, project))
        }
    }

    @Test
    fun `the end does not open for who saw it come on the page, nor on a first look`() {
        val watching = moves()
        assertEquals(Move.None, watching.look(on(*done), caughtUp = true, asks = false, Screen(Place.GetStarted.route)))
        assertEquals(Move.None, watching.look(on(*done), caughtUp = true, asks = false, project))
        assertEquals(Move.None, SetUpMoves().look(on(*done), caughtUp = true, asks = false, project))
    }

    @Test
    fun `the end that comes while the app is in use turns, once`() {
        val moves = moves()
        moves.look(on(*done), caughtUp = true, asks = false, project)
        assertTrue("the end came", moves.turnedToEnd)
        moves.look(on(*done), caughtUp = true, asks = false, project)
        assertFalse("not again", moves.turnedToEnd)
    }

    @Test
    fun `the end turns whatever is on the screen, the page of the steps included`() {
        val moves = moves()
        moves.look(on(*done), caughtUp = true, asks = false, Screen(Place.GetStarted.route))
        assertTrue(moves.turnedToEnd)
    }

    @Test
    fun `the end that is there when the phone catches up is no turn`() {
        val moves = SetUpMoves()
        moves.look(on(*done), caughtUp = false, asks = false, project)
        moves.look(on(*done), caughtUp = true, asks = false, project)
        assertFalse(moves.turnedToEnd)
    }
}

package com.uesteibar.zirkular.ui.setup

import com.uesteibar.zirkular.ui.shell.Place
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
    private fun moves() = SetUpMoves().apply { assertFalse(look(on(*asked), caughtUp = true, asks = true, inbox)) }

    @Test
    fun `the project opens once the first answer cannot be taken back`() {
        val moves = moves()
        assertFalse("Undo is on", moves.look(on(*answered, held = "r1"), caughtUp = true, asks = false, inbox))
        assertTrue(moves.look(on(*answered), caughtUp = true, asks = false, inbox))
        assertFalse("once", moves.look(on(*answered), caughtUp = true, asks = false, inbox))
    }

    @Test
    fun `it waits for the page of the answer, a sheet and another question`() {
        for ((name, screen, asks) in listOf(
            Triple("the page of the answer", Screen(REQUEST, request = "r1"), false),
            Triple("a sheet", inbox.copy(isCovered = true), false),
            Triple("another question", inbox, true),
        )) {
            val moves = moves()
            assertFalse(name, moves.look(on(*answered), caughtUp = true, asks = asks, screen))
            assertTrue("after $name", moves.look(on(*answered), caughtUp = true, asks = false, inbox))
        }
    }

    @Test
    fun `it never takes the place of an issue or of the steps, not even later`() {
        for (screen in listOf(issue, Screen(Place.GetStarted.route), Screen(REQUEST, request = "r9"), Screen("project/{id}"))) {
            val moves = moves()
            assertFalse(moves.look(on(*answered), caughtUp = true, asks = false, screen))
            assertFalse(moves.look(on(*answered), caughtUp = true, asks = false, inbox))
        }
    }

    @Test
    fun `what was on the board before the phone caught up moves nothing`() {
        val moves = SetUpMoves()
        assertFalse(moves.look(on(*asked), caughtUp = false, asks = true, inbox))
        assertFalse(moves.look(on(*answered), caughtUp = true, asks = false, inbox))
        assertTrue("the next one is news", moves.look(on(*heard, "rule_yes"), caughtUp = true, asks = false, inbox))
    }
}

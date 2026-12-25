package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.model.IssueStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A card goes straight to its final place, and Undo puts it back in the one it had (ZIR-293). */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaceTest {
    /** One board: the numbers of each column from top to bottom. The log has come to 100. */
    private fun TestScope.board(vararg columns: Pair<String, List<Int>>): WriteHarness {
        val cards = columns.flatMap { (status, numbers) -> numbers.mapIndexed { i, n -> Triple(status, n, RANKS[i]) } }
        val made = cards.mapIndexed { i, (status, n, rank) -> made(i + 1L, n, status, rank) }
        return WriteHarness(this, made + logged(100, Kind.LABEL_CREATED, null, """{"name":"board"}"""))
    }

    @Test
    fun `a status change shows on top of the new column, and stays there when the log brings the place`() = runTest {
        val h = board("todo" to listOf(1, 2), "in_review" to listOf(3, 4))
        val seen = h.orders("in_review")
        val events = listOf(movedTo(101, "ACME-2", "todo", "in_review"), ranked(102, "ACME-2", "A"))
        h.start { updateIssue("ACME-2", IssuePatch(status = "in_review")) }
        h.answer(0, answerWith(*events.toTypedArray()))
        events.forEach { h.receive(it) }
        assertEquals(listOf(listOf("ACME-3", "ACME-4"), listOf("ACME-2", "ACME-3", "ACME-4")), seen)
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a parent and its sub-issues close to the top, the parent first and then from the last number to the first`() = runTest {
        val h = board("todo" to listOf(1, 3, 2), "done" to listOf(9))
        h.receive(*subIssuesOf1(2, 3))
        val seen = h.orders("done")
        val events = arrayOf(
            movedTo(111, "ACME-1", "todo", "done"), movedTo(112, "ACME-2", "todo", "done"), movedTo(113, "ACME-3", "todo", "done"),
            ranked(114, "ACME-1", "3"), ranked(115, "ACME-2", "A"), ranked(116, "ACME-3", "5"),
        )
        h.properties.setStatus("ACME-1", "done", closeSubIssues = true)
        h.later(0)
        h.answer(0, answerWith(*events))
        h.receive(*events)
        assertEquals(listOf(listOf("ACME-9"), listOf("ACME-1", "ACME-3", "ACME-2", "ACME-9")), seen)
    }

    @Test
    fun `the place someone else gives it after mine shows while my answer is still out`() = runTest {
        val h = board("todo" to listOf(1), "in_review" to listOf(3, 4))
        h.start { updateIssue("ACME-1", IssuePatch(status = "in_review")) }
        h.receive(movedTo(101, "ACME-1", "todo", "in_review"), ranked(102, "ACME-1", "A"), ranked(103, "ACME-1", "z", SOMEONE))
        assertEquals(listOf("ACME-3", "ACME-4", "ACME-1"), h.column("in_review"))
    }

    // Undo.

    /** ACME-2 went from the middle of To do to Waiting, and the log has it. */
    private fun WriteHarness.toWaiting() {
        val events = arrayOf(movedTo(101, "ACME-2", "todo", "waiting"), ranked(102, "ACME-2", "V"))
        properties.setStatus("ACME-2", "waiting", note = "The parts, from Acme")
        later(0)
        answer(0, answerWith(*events))
        receive(*events)
    }

    @Test
    fun `Undo puts a card back under the one that was above it`() = runTest {
        val h = board("todo" to listOf(1, 2, 3))
        h.toWaiting()
        h.undo()
        assertEquals(listOf("ACME-1", "ACME-2", "ACME-3"), h.column("todo"))
        assertEquals(listOf("""POST /api/issues/ACME-2/move {"status":"todo","after":"ACME-1"}"""), h.sent.drop(1))
    }

    @Test
    fun `Undo puts a card back above the one that was below it, when the one above has left`() = runTest {
        val h = board("todo" to listOf(1, 2, 3))
        h.toWaiting()
        h.receive(movedTo(103, "ACME-1", "todo", "done", SOMEONE))
        h.undo()
        assertEquals(listOf("ACME-2", "ACME-3"), h.column("todo"))
        assertEquals(listOf("""POST /api/issues/ACME-2/move {"status":"todo","before":"ACME-3"}"""), h.sent.drop(1))
    }

    @Test
    fun `Undo puts a card on top, when both of its neighbours have left`() = runTest {
        val h = board("todo" to listOf(1, 2, 3), "backlog" to listOf(8))
        h.toWaiting()
        h.receive(
            movedTo(103, "ACME-1", "todo", "done", SOMEONE),
            movedTo(104, "ACME-3", "todo", "done", SOMEONE),
            movedTo(105, "ACME-8", "backlog", "todo", SOMEONE),
        )
        h.undo()
        assertEquals(listOf("ACME-2", "ACME-8"), h.column("todo"))
        assertEquals(listOf("""PATCH /api/issues/ACME-2 {"status":"todo"}"""), h.sent.drop(1))
    }

    @Test
    fun `Undo goes back without a place, when the server finds that the neighbour has just left`() = runTest {
        val h = board("todo" to listOf(1, 2, 3))
        h.toWaiting()
        h.undo()
        h.refuse(1, 422, "unprocessable", "ACME-1 is not in the todo column of this project")
        assertEquals("""PATCH /api/issues/ACME-2 {"status":"todo"}""", h.sent.last())
        assertTrue("ACME-2" in h.column("todo"))
    }

    @Test
    fun `Undo puts a closed parent and its sub-issues, neighbours of each other, each in its own place`() = runTest {
        val h = board("todo" to listOf(9, 3, 1))
        h.receive(*subIssuesOf1(3))
        val events = arrayOf(movedTo(111, "ACME-3", "todo", "done"), movedTo(112, "ACME-1", "todo", "done"))
        h.properties.setStatus("ACME-1", "done", closeSubIssues = true)
        h.later(0)
        h.answer(0, answerWith(*events))
        h.receive(*events)
        h.undo()
        assertEquals(listOf("ACME-9", "ACME-3", "ACME-1"), h.column("todo"))
        h.answer(1, answerWith(movedTo(113, "ACME-3", "done", "todo")))
        assertEquals(
            listOf(
                """POST /api/issues/ACME-3/move {"status":"todo","after":"ACME-9"}""",
                """POST /api/issues/ACME-1/move {"status":"todo","after":"ACME-3"}""",
            ),
            h.sent.drop(1),
        )
    }

    @Test
    fun `Undo says in plain words that Waiting wants a note`() = runTest {
        val h = board("waiting" to listOf(1, 2, 3))
        val events = arrayOf(movedTo(101, "ACME-2", "waiting", "done"), ranked(102, "ACME-2", "V"))
        h.properties.setStatus("ACME-2", "done", toast = "Marked Done")
        h.later(0)
        h.answer(0, answerWith(*events))
        h.receive(*events)
        h.undo()
        assertEquals(listOf("ACME-1", "ACME-2", "ACME-3"), h.column("waiting"))
        assertEquals(listOf("""POST /api/issues/ACME-2/move {"status":"waiting","after":"ACME-1"}"""), h.sent.drop(1))
        h.refuse(1, 400, "invalid", "Moving to waiting needs a `note`")
        assertEquals("Could not put ACME-2 back in Waiting. Move it there with a note.", h.toasts.last().message)
        assertEquals(IssueStatus.Done.wire, h.status("ACME-2"))
        assertEquals(2, h.sent.size)
    }

    @Test
    fun `the widget's Undo puts a card it knows no place for on top`() = runTest {
        val h = board("todo" to listOf(1, 3), "done" to listOf(2))
        h.start { undoStatus("ACME-2", CardPlace("todo")) }
        assertEquals(listOf("ACME-2", "ACME-1", "ACME-3"), h.column("todo"))
        assertEquals(listOf("""PATCH /api/issues/ACME-2 {"status":"todo"}"""), h.sent)
    }

    private fun subIssuesOf1(vararg numbers: Int) = numbers.mapIndexed { i, n ->
        logged(101L + i, Kind.ISSUE_LINKED, "ACME-$n", """{"kind":"${LinkKind.PARENT}","from":"ACME-$n","to":"ACME-1"}""")
    }.toTypedArray()

    private companion object {
        val RANKS = listOf("K", "R", "Z")
    }
}

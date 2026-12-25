package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.AnswerDraft
import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.ui.issue.IssueActions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server gets the writes about one thing in the order they were made, and the screen shows each at once (ZIR-293). */
@OptIn(ExperimentalCoroutinesApi::class)
class OrderTest {
    private fun TestScope.open(vararg more: LogEvent) =
        WriteHarness(this, listOf(made(1, 1, rank = "K"), made(2, 2, rank = "R"), made(3, 3, rank = "Z")) + more)

    private fun WriteHarness.change(status: IssueStatus, key: String = "ACME-1") =
        start { updateIssue(key, IssuePatch(status = status.wire)) }

    private fun patch(status: String, key: String = "ACME-1") = """PATCH /api/issues/$key {"status":"$status"}"""

    @Test
    fun `two changes show at once, and the second goes out when the first has its answer`() = runTest {
        val h = open()
        h.change(IssueStatus.InProgress)
        h.change(IssueStatus.InReview)
        assertEquals("in_review", h.status())
        assertEquals(listOf(patch("in_progress")), h.sent)
        h.answer(0)
        assertEquals(listOf(patch("in_progress"), patch("in_review")), h.sent)
        assertEquals("in_review", h.status())
    }

    @Test
    fun `the second goes out when the first is refused`() = runTest {
        val h = open()
        h.change(IssueStatus.InProgress)
        h.change(IssueStatus.InReview)
        h.refuse(0, 409, "conflict", "Not now")
        assertEquals(patch("in_review"), h.sent.last())
        assertEquals("in_review", h.status())
    }

    @Test
    fun `a delete waits for the change before it`() = runTest {
        val h = open()
        h.change(IssueStatus.InProgress)
        h.start { deleteIssue("ACME-1") }
        assertFalse(h.shown())
        assertEquals(1, h.sent.size)
        h.answer(0)
        assertEquals("DELETE /api/issues/ACME-1", h.sent.last())
    }

    // Behind a write with no answer.

    @Test
    fun `a change waits only so long for the one before it, and the screen stays as it is`() = runTest {
        val h = open()
        h.change(IssueStatus.InProgress)
        h.change(IssueStatus.InReview)
        h.later(TURN_LIMIT_MS - 1)
        assertEquals(1, h.sent.size)
        h.later(1)
        assertEquals(patch("in_review"), h.sent.last())
        assertEquals("in_review", h.status())
    }

    @Test
    fun `the limit counts from when a write goes out, not from when it was made`() = runTest {
        val h = open()
        h.change(IssueStatus.InProgress)
        h.change(IssueStatus.InReview)
        h.change(IssueStatus.Done)
        h.later(TURN_LIMIT_MS / 2)
        h.answer(0)
        h.later(TURN_LIMIT_MS - 1)
        assertEquals(listOf(patch("in_progress"), patch("in_review")), h.sent)
        h.later(1)
        assertEquals(patch("done"), h.sent.last())
    }

    @Test
    fun `the Undo of a delete with no answer goes out all the same, as the server may have it`() = runTest {
        val h = open()
        IssueActions(h.writes, h.toaster, backgroundScope).delete("ACME-1")
        h.later(0)
        h.undo()
        assertTrue(h.shown())
        assertEquals(listOf("DELETE /api/issues/ACME-1"), h.sent)
        h.later(TURN_LIMIT_MS)
        assertEquals("POST /api/issues/ACME-1/restore {}", h.sent.last())
        assertTrue(h.shown())
    }

    // A write that names another issue.

    @Test
    fun `a card dropped under one that still moves waits for it`() = runTest {
        val h = open()
        h.start { moveIssue("ACME-1", Drop(status = "in_progress")) }
        h.start { moveIssue("ACME-2", Drop(status = "in_progress", after = "ACME-1")) }
        assertEquals(1, h.sent.size)
        h.answer(0)
        assertEquals("""POST /api/issues/ACME-2/move {"status":"in_progress","after":"ACME-1"}""", h.sent.last())
    }

    @Test
    fun `the neighbour of a drop leaves only after the drop is in`() = runTest {
        val h = open()
        h.start { moveIssue("ACME-1", Drop(status = "todo", after = "ACME-2")) }
        h.change(IssueStatus.Done, "ACME-2")
        assertEquals(1, h.sent.size)
        h.answer(0)
        assertEquals(patch("done", "ACME-2"), h.sent.last())
    }

    @Test
    fun `a link waits for its other end`() = runTest {
        val h = open()
        h.change(IssueStatus.InProgress, "ACME-2")
        h.start { addLink("ACME-1", LinkKind.PARENT, "ACME-2") }
        assertEquals(1, h.sent.size)
        h.answer(0)
        assertEquals(2, h.sent.size)
    }

    // What waits for nothing.

    @Test
    fun `a change of another issue goes out at once`() = runTest {
        val h = open()
        h.change(IssueStatus.InProgress)
        h.change(IssueStatus.Done, "ACME-2")
        assertEquals(listOf(patch("in_progress"), patch("done", "ACME-2")), h.sent)
    }

    @Test
    fun `a change behind a decision whose answer is on its way goes out at once`() = runTest {
        val h = open(logged(4, Kind.REQUEST_CREATED, "ACME-1", """{"id":"q1","to":"$ME","title":"Which one?","blocks":[]}""", "a_bot"))
        h.start { answerRequest("q1", AnswerDraft(values = buildJsonObject { put("b1", "yes") }), hold = true) }
        h.change(IssueStatus.Done)
        assertEquals(2, h.sent.size)
    }

    // An Undo that waits for the write it takes back, as the widget's does.

    @Test
    fun `an Undo waits once for the write it takes back`() = runTest {
        val h = open()
        val done = h.change(IssueStatus.Done)
        h.start { undoStatus("ACME-1", CardPlace("todo", below = "ACME-2"), after = { done.await() }) }
        assertEquals("todo", h.status())
        assertEquals(1, h.sent.size)
        h.answer(0)
        assertEquals("""POST /api/issues/ACME-1/move {"status":"todo","before":"ACME-2"}""", h.sent.last())
    }

    @Test
    fun `an Undo of a refused write is not sent`() = runTest {
        val h = open()
        val done = h.change(IssueStatus.Done)
        val undo = h.start { undoStatus("ACME-1", CardPlace("todo"), after = { done.await() }) }
        h.refuse(0, 409, "conflict", "Not now")
        assertEquals(1, h.sent.size)
        assertTrue(undo.await() is WriteResult.Refused)
        assertEquals("todo", h.status())
    }

    @Test
    fun `an Undo of a write with no answer goes out when it had its time`() = runTest {
        val h = open()
        val done = h.change(IssueStatus.Done)
        h.start { undoStatus("ACME-1", CardPlace("todo"), after = { done.await() }) }
        h.later(TURN_LIMIT_MS - 1)
        assertEquals(1, h.sent.size)
        h.later(1)
        assertEquals(patch("todo"), h.sent.last())
        assertEquals("todo", h.status())
    }
}

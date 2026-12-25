package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.NewIssue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * A new issue shows at once under the next key this device knows of. The server may give it another one: then that one
 * is somebody else's issue (ZIR-293).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CreatedIssueTest {
    private fun TestScope.open() = WriteHarness(this, listOf(made(1, 1), made(2, 2)))
    private fun WriteHarness.create() = start { createIssue(NewIssue(projectId = "p1", title = TITLE)) }
    private fun WriteHarness.mine() = view.issues.values.filter { it.title == TITLE }.map { it.key }

    private fun madeAs(number: Int, seq: Long) =
        answerWith(newIssue("ACME-$number", projectId = "p1", number = number.toLong()), made(seq, number, title = TITLE))

    @Test
    fun `it shows once, under the key the server gave it, before the stream brings a thing`() = runTest {
        val h = open()
        h.create()
        assertEquals(listOf(GUESS), h.mine())
        h.answer(0, madeAs(4, seq = 4))
        assertEquals(listOf(GIVEN), h.mine())
        h.later(A_MINUTE)
        assertEquals(listOf(GIVEN), h.mine())
        h.receive(made(3, 3, title = "Somebody else's", actor = SOMEONE))
        assertEquals(listOf(GIVEN), h.mine())
        assertEquals("Somebody else's", h.view.issue(GUESS).title)
        h.receive(made(4, 4, title = TITLE))
        assertEquals(listOf(GIVEN), h.mine())
        assertEquals(4, h.view.issues.size)
    }

    @Test
    fun `it shows once when the stream has it before the answer`() = runTest {
        val h = open()
        h.create()
        h.receive(made(3, 3, title = "Somebody else's", actor = SOMEONE), made(4, 4, title = TITLE))
        assertEquals(listOf(GIVEN), h.mine())
        h.answer(0, madeAs(4, seq = 4))
        assertEquals(listOf(GIVEN), h.mine())
        assertEquals("Somebody else's", h.view.issue(GUESS).title)
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a change to it goes out once the server says that the key is right`() = runTest {
        val h = open()
        h.create()
        h.start { updateIssue(GUESS, IssuePatch(status = "done")) }
        assertEquals("done", h.status(GUESS))
        assertEquals(1, h.sent.size)
        h.answer(0, madeAs(3, seq = 3))
        assertEquals("""PATCH /api/issues/$GUESS {"status":"done"}""", h.sent.last())
        assertEquals("done", h.status(GUESS))
    }

    @Test
    fun `a change to it is not sent to the issue that has the key`() = runTest {
        val h = open()
        h.create()
        val change = h.start { updateIssue(GUESS, IssuePatch(status = "done")) }
        h.answer(0, madeAs(4, seq = 4))
        assertEquals(1, h.sent.size)
        assertEquals("ACME-3 is now ACME-4. Make the change again there.", (change.await() as WriteResult.Refused).message)
        assertEquals("todo", h.status(GIVEN))
        h.receive(made(3, 3, title = "Somebody else's", actor = SOMEONE))
        assertEquals("todo", h.status(GUESS))
    }

    @Test
    fun `a change to it is not sent when the server refuses the issue`() = runTest {
        val h = open()
        h.create()
        val change = h.start { updateIssue(GUESS, IssuePatch(status = "done")) }
        h.refuse(0, 409, "conflict", "Not now")
        assertEquals(1, h.sent.size)
        assertEquals("The issue is not created yet, so the change was not saved.", (change.await() as WriteResult.Refused).message)
        assertEquals(emptyList<String>(), h.mine())
    }

    @Test
    fun `a change under the key the server gave shows at once and goes to it`() = runTest {
        val h = open()
        h.create()
        h.answer(0, madeAs(4, seq = 4))
        h.start { updateIssue(GIVEN, IssuePatch(status = "done")) }
        assertEquals("done", h.status(GIVEN))
        assertEquals("""PATCH /api/issues/$GIVEN {"status":"done"}""", h.sent.last())
        assertNotNull(h.view.issues[GIVEN])
    }

    private companion object {
        const val TITLE = "Order the parts"
        const val GUESS = "ACME-3"
        const val GIVEN = "ACME-4"
    }
}

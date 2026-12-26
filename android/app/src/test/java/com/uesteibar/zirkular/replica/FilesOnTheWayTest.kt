package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.NewIssue
import com.uesteibar.zirkular.api.ZkJson
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

private val WITH_A_FILE = NewIssue(projectId = "p1", title = "Acme banner", files = listOf("a_1"))

/** Whatever asks for it: a create on its way must find the files it names. */
class FilesOnTheWayTest {
    private fun WriteHarness.deletes() = sent.filter { it.startsWith("DELETE") }

    private fun TestScope.held(): WriteHarness = WriteHarness(this, emptyList()).apply { start { createIssue(WITH_A_FILE) } }

    @Test
    fun `no DELETE goes out for it, also after the answer`() = runTest {
        val h = held()

        h.start { removeFile("a_1") }
        assertEquals(emptyList<String>(), h.deletes())

        h.answer(0, answerWith(newIssue("ACME-1", projectId = "p1", number = 1), made(1, 1)))
        h.start { removeFile("a_1") }
        assertEquals(emptyList<String>(), h.deletes())
    }

    @Test
    fun `a create with no answer may still be on its way`() = runTest {
        val h = held()

        h.http.sent[0].loseConnection()
        h.later(0)
        h.start { removeFile("a_1") }

        assertEquals(emptyList<String>(), h.deletes())
    }

    @Test
    fun `it is deleted again once the server has refused the create`() = runTest {
        val h = held()

        h.refuse(0, 422, "invalid", "no")
        h.start { removeFile("a_1") }

        assertEquals(listOf("DELETE /api/files/a_1"), h.deletes())
    }

    @Test
    fun `an issue's own file can still be taken off it`() = runTest {
        val h = held()
        val file = IssueFile("a_1", "ACME-1", null, "shot.png", 3, "image/png", "sha", ME, 1)
        h.receive(made(1, 1), logged(2, Kind.FILE_ADDED, "ACME-1", ZkJson.encodeToString(IssueFile.serializer(), file)))

        h.start { removeFile("a_1") }

        assertEquals(listOf("DELETE /api/files/a_1"), h.deletes())
    }
}

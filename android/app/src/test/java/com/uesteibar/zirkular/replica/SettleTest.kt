package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.AnswerDraft
import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.api.NewIssue
import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.model.IssueStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A write the server accepted stays on screen until the log has it: nothing but the log takes it away (ZIR-293). */
@OptIn(ExperimentalCoroutinesApi::class)
class SettleTest {
    private val done = IssuePatch(status = IssueStatus.Done.wire)
    private val draft = AnswerDraft(values = buildJsonObject { put("b1", "yes") })

    private fun TestScope.open(vararg more: LogEvent) = WriteHarness(
        this,
        listOf(
            made(1, 1), made(2, 2),
            logged(4, Kind.REQUEST_CREATED, KEY, """{"id":"q1","to":"$ME","title":"Which one?","blocks":[]}""", actor = "a_bot"),
        ) + more,
    )

    private fun removed(seq: Long, actor: String = ME) = logged(seq, Kind.ISSUE_DELETED, KEY, actor = actor)
    private fun WriteHarness.back(seq: Long, actor: String = ME): LogEvent =
        logged(seq, Kind.ISSUE_RESTORED, KEY, """{"issue":${answerWith(issue()).substringAfter("\"issue\":").substringBefore(",\"events\"")}}""", actor)

    /** The issue as the log first made it. */
    private fun issue() = applyEvents(Replica.EMPTY, listOf(made(1, 1))).issue(KEY)
    private fun WriteHarness.decision() = view.requests.getValue("q1").state

    // With no word from the stream for a minute.

    @Test
    fun `a status change stays`() = runTest {
        val h = open()
        h.start { updateIssue(KEY, done) }
        h.answer(0, answerWith(movedTo(5, KEY, "todo", "done")))
        h.later(A_MINUTE)
        assertEquals("done", h.status())
    }

    @Test
    fun `a deleted issue stays away, and the delete returns when the server has it`() = runTest {
        val h = open()
        val deleting = h.start { deleteIssue(KEY) }
        h.answer(0, "", code = 204)
        assertTrue("the delete waited for the stream", deleting.isCompleted)
        h.later(A_MINUTE)
        assertFalse(h.shown())
    }

    @Test
    fun `a restored issue shows at once and stays`() = runTest {
        val h = open()
        h.start { deleteIssue(KEY) }
        h.answer(0, "", code = 204)
        val back = h.start { restoreIssue(KEY) }
        assertTrue("before the server says so", h.shown())
        h.answer(1, answerWith(issue(), h.back(6)))
        assertTrue(back.isCompleted)
        h.later(A_MINUTE)
        assertTrue(h.shown())
        h.receive(removed(5))
        assertTrue(h.shown())
        h.receive(h.back(6))
        assertTrue(h.shown())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a status change of an issue made a moment ago stays`() = runTest {
        val h = open()
        h.start { createIssue(NewIssue(projectId = "p1", title = "Issue 3")) }
        h.answer(0, answerWith(newIssue("ACME-3", projectId = "p1", number = 3), made(5, 3)))
        h.start { updateIssue("ACME-3", done) }
        h.answer(1, answerWith(movedTo(6, "ACME-3", "todo", "done")))
        h.later(A_MINUTE)
        assertEquals("done", h.status("ACME-3"))
    }

    @Test
    fun `a delete of an issue made a moment ago stays`() = runTest {
        val h = open()
        h.start { createIssue(NewIssue(projectId = "p1", title = "Issue 3")) }
        h.answer(0, answerWith(newIssue("ACME-3", projectId = "p1", number = 3), made(5, 3)))
        h.start { deleteIssue("ACME-3") }
        h.answer(1, "", code = 204)
        h.later(A_MINUTE)
        assertFalse(h.shown("ACME-3"))
    }

    // A delete.

    @Test
    fun `a delete that someone takes back in the same batch shows the issue at once`() = runTest {
        val h = open()
        h.start { deleteIssue(KEY) }
        h.answer(0, "", code = 204)
        h.receive(removed(5), h.back(6, SOMEONE))
        assertTrue(h.shown())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a delete that someone takes back before its own answer is in shows the issue at once`() = runTest {
        val h = open()
        h.start { deleteIssue(KEY) }
        h.receive(removed(5))
        assertFalse(h.shown())
        h.receive(h.back(6, SOMEONE))
        assertTrue(h.shown())
        h.answer(0, "", code = 204)
        assertTrue(h.shown())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `an Undo that names no event keeps the issue on screen while the stream brings the delete and then the restore`() = runTest {
        val h = open()
        h.start { deleteIssue(KEY) }
        h.answer(0, "", code = 204)
        h.start { restoreIssue(KEY) }
        h.answer(1, answerWith(issue()))
        h.later(A_MINUTE)
        assertTrue(h.shown())
        h.receive(removed(5))
        assertTrue(h.shown())
        h.receive(h.back(6))
        assertTrue(h.shown())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a delete made again after its Undo is not taken for the first one`() = runTest {
        val h = open()
        h.start { deleteIssue(KEY) }
        h.answer(0, "", code = 204)
        h.start { restoreIssue(KEY) }
        h.answer(1, answerWith(issue(), h.back(6)))
        h.start { deleteIssue(KEY) }
        h.answer(2, "", code = 204)
        val seen = listOf(removed(5), h.back(6), removed(7)).map {
            h.receive(it)
            h.shown()
        }
        assertEquals(listOf(false, false, false), seen)
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a delete is not over because someone else deleted it first and it came back`() = runTest {
        val h = open()
        h.start { deleteIssue(KEY) }
        h.answer(0, "", code = 204)
        h.receive(removed(5, SOMEONE), h.back(6, SOMEONE))
        assertFalse(h.shown())
        h.receive(removed(7))
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a delete that someone else made first is over when the stream brings that one`() = runTest {
        val h = open()
        h.start { deleteIssue(KEY) }
        h.refuse(0, 404, "not_found", "issue ACME-1 not found")
        assertFalse(h.shown())
        h.receive(removed(5, SOMEONE))
        assertFalse(h.shown())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a delete that someone else made first shows the issue that came back in the same batch`() = runTest {
        val h = open()
        h.start { deleteIssue(KEY) }
        h.refuse(0, 404, "not_found", "issue ACME-1 not found")
        h.receive(removed(5, SOMEONE), h.back(6, SOMEONE))
        assertTrue(h.shown())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a deleted epic keeps its issues out of it until the log has it all`() = runTest {
        val h = open(
            logged(5, Kind.EPIC_CREATED, null, EPIC),
            logged(6, Kind.ISSUE_UPDATED, KEY, changedField("epic", null, "e1")),
        )
        fun epic() = ("e1" in h.view.epics) to h.view.issue(KEY).epicId
        assertEquals(true to "e1", epic())
        h.start { deleteEpic("e1") }
        h.answer(0, "", code = 204)
        h.later(A_MINUTE)
        assertEquals(false to null, epic())
        h.receive(logged(7, Kind.ISSUE_UPDATED, KEY, changedField("epic", "e1", null)))
        assertEquals(false to null, epic())
        h.receive(logged(8, Kind.EPIC_DELETED, null, """{"id":"e1"}"""))
        assertEquals(false to null, epic())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    // The other things that Undo brings back.

    @Test
    fun `a removed file is back at once with its Undo, and stays`() = runTest {
        val h = open(logged(5, Kind.FILE_ADDED, KEY, FILE))
        fun files() = h.view.files.values.map { it.id }
        h.start { removeFile("f1") }
        h.answer(0, "", code = 204)
        h.later(A_MINUTE)
        assertEquals(emptyList<String>(), files())
        h.start { restoreFile("f1") }
        assertEquals(listOf("f1"), files())
        h.answer(1, """{"file":$FILE,"events":[]}""")
        h.later(A_MINUTE)
        assertEquals(listOf("f1"), files())
        h.receive(logged(6, Kind.FILE_REMOVED, KEY, FILE), logged(7, Kind.FILE_RESTORED, KEY, FILE))
        assertEquals(listOf("f1"), files())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a deleted epic is back at once with its Undo, and its issues are in it again`() = runTest {
        val h = open(
            logged(5, Kind.EPIC_CREATED, null, EPIC),
            logged(6, Kind.ISSUE_UPDATED, KEY, changedField("epic", null, "e1")),
        )
        fun epic() = ("e1" in h.view.epics) to h.view.issue(KEY).epicId
        h.start { deleteEpic("e1") }
        h.answer(0, "", code = 204)
        h.start { restoreEpic("e1") }
        assertEquals(true to "e1", epic())
        h.answer(1, answerWith(logged(10, Kind.EPIC_RESTORED, null, EPIC), logged(11, Kind.ISSUE_UPDATED, KEY, changedField("epic", null, "e1"))))
        h.later(A_MINUTE)
        assertEquals(true to "e1", epic())
    }

    @Test
    fun `a deleted project is back at once with its Undo and its issues, and what the log says after it counts`() = runTest {
        val h = open()
        val contents = projectOf(h.view)
        fun shown() = ("p1" in h.view.projects) to h.view.issues.size
        h.start { deleteProject("p1") }
        h.answer(0, "", code = 204)
        h.later(A_MINUTE)
        assertEquals(false to 0, shown())
        h.start { restoreProject("p1") }
        assertEquals(true to 2, shown())
        h.later(A_MINUTE)
        assertEquals(true to 2, shown())
        h.receive(
            logged(10, Kind.PROJECT_DELETED, null, """{"id":"p1"}"""),
            logged(11, Kind.PROJECT_RESTORED, null, contents),
            movedTo(12, KEY, "todo", "done", SOMEONE),
        )
        assertEquals("done", h.status(KEY))
        h.answer(1, answerWith(logged(11, Kind.PROJECT_RESTORED, null, contents)))
        assertEquals("done", h.status(KEY))
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `an Undo of a refused delete is not sent, and the issue is back`() = runTest {
        val h = open()
        h.start { deleteIssue(KEY) }
        h.start { restoreIssue(KEY) }
        h.refuse(0, 409, "conflict", "Not now")
        assertTrue(h.shown())
        assertEquals(listOf("DELETE /api/issues/$KEY"), h.sent)
    }

    // A held answer.

    /** Answers the decision with an Undo window; each read of the issue then says the next of [reads]. */
    private fun WriteHarness.holdAnswer(vararg reads: String?) {
        val left = reads.toMutableList()
        http.onRequest = { r ->
            if (r.method == "GET") {
                val state = if (left.size > 1) left.removeAt(0) else left.single()
                if (state == null) r.loseConnection() else r.answer(answerWith(issue()).dropLast(1) + ""","requests":[${request(state)}]}""")
            } else {
                r.answer("""{"request":${request("pending")},"events":[],"held_until":6000}""")
            }
        }
        start { answerRequest("q1", draft, hold = true) }
    }

    private fun request(state: String) =
        """{"id":"q1","issue_key":"$KEY","from":"a_bot","to":"$ME","title":"Which one?","state":"$state","created_at":4000}"""
    private val WriteHarness.reads: Int get() = http.sent.count { it.method == "GET" }

    @Test
    fun `a held answer stays answered`() = runTest {
        val h = open()
        h.holdAnswer("answered")
        h.later(A_MINUTE)
        assertEquals(AgentRequest.ANSWERED, h.decision())
    }

    @Test
    fun `a held answer withdrawn on another device is pending again`() = runTest {
        val h = open()
        h.holdAnswer("pending")
        h.later(A_MINUTE)
        assertEquals(AgentRequest.PENDING, h.decision())
        assertEquals(emptyList<Overlay>(), h.overlays)
        assertTrue(h.writes.heldAnswers.isEmpty())
    }

    @Test
    fun `a held answer stays when the server says pending only once, as the log was late`() = runTest {
        val h = open()
        h.holdAnswer("pending", "answered")
        h.later(10_000)
        assertEquals(1, h.reads)
        assertEquals(AgentRequest.ANSWERED, h.decision())
        h.later(A_MINUTE)
        assertEquals(2, h.reads)
        assertEquals(AgentRequest.ANSWERED, h.decision())
    }

    @Test
    fun `a held answer is not asked about while the server still holds it`() = runTest {
        val h = open()
        h.holdAnswer("pending")
        h.later(7_000)
        assertEquals(0, h.reads)
        assertEquals(AgentRequest.ANSWERED, h.decision())
    }

    @Test
    fun `a held answer stays when the server cannot be asked, and is asked about again`() = runTest {
        val h = open()
        h.holdAnswer(null, "answered")
        h.later(2 * A_MINUTE)
        assertEquals(2, h.reads)
        assertEquals(AgentRequest.ANSWERED, h.decision())
    }

    @Test
    fun `a held answer is over when the log has it, even if it was taken back in the same batch`() = runTest {
        val h = open()
        h.holdAnswer("answered")
        h.receive(
            logged(5, Kind.REQUEST_ANSWERED, KEY, """{"id":"q1","values":{"b1":"yes"}}"""),
            logged(6, Kind.REQUEST_REOPENED, KEY, """{"id":"q1"}"""),
        )
        assertEquals(AgentRequest.PENDING, h.decision())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a held answer gives way when someone else answered first`() = runTest {
        val h = open()
        h.holdAnswer("answered")
        h.receive(logged(5, Kind.REQUEST_ANSWERED, KEY, """{"id":"q1","values":{"b1":"no"}}""", SOMEONE))
        assertEquals(SOMEONE, h.view.requests.getValue("q1").answer?.by)
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    // A write that found it done already: the answer names no event, and says how the issue is.

    @Test
    fun `a status that was there already stays until the stream brings the one who set it first`() = runTest {
        val h = open()
        h.start { updateIssue(KEY, done) }
        h.answer(0, answerWith(issue().copy(status = "done")))
        h.later(A_MINUTE)
        assertEquals("done", h.status())
        h.receive(movedTo(5, KEY, "todo", "done", SOMEONE))
        assertEquals("done", h.status())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a status that was there already gives way when it moved on in the same batch`() = runTest {
        val h = open()
        h.start { updateIssue(KEY, done) }
        h.answer(0, answerWith(issue().copy(status = "done")))
        h.receive(movedTo(5, KEY, "todo", "done", SOMEONE), movedTo(6, KEY, "done", "in_review", SOMEONE))
        assertEquals("in_review", h.status())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a label that is there in another spelling stays, and shows once`() = runTest {
        val h = open()
        h.start { updateIssue(KEY, IssuePatch(addLabels = listOf("urgent"))) }
        h.answer(0, answerWith(issue().copy(labels = listOf("Urgent"))))
        h.later(A_MINUTE)
        assertEquals(listOf("urgent"), h.view.issue(KEY).labels)
        h.receive(logged(5, Kind.ISSUE_UPDATED, KEY, """{"labels":{"from":[],"to":["Urgent"]}}""", SOMEONE))
        assertEquals(listOf("Urgent"), h.view.issue(KEY).labels)
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a text the server trimmed to what it was is not waited for`() = runTest {
        val h = open()
        h.start { updateIssue(KEY, IssuePatch(title = "Issue 1 ")) }
        h.answer(0, answerWith(issue()))
        assertEquals("Issue 1", h.view.issue(KEY).title)
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a link, and a link taken away, stay so until the stream brings them`() = runTest {
        val h = open()
        val link = """{"kind":"parent","from":"ACME-2","to":"$KEY"}"""
        h.start { addLink("ACME-2", LinkKind.PARENT, KEY) }
        h.answer(0, answerWith(issue()))
        h.later(A_MINUTE)
        assertEquals(1, h.view.links.size)
        h.receive(logged(5, Kind.ISSUE_LINKED, "ACME-2", link, SOMEONE))
        assertEquals(1 to 0, h.view.links.size to h.overlays.size)

        h.start { removeLink("ACME-2", LinkKind.PARENT, KEY) }
        h.answer(1, answerWith(issue()))
        h.later(A_MINUTE)
        assertEquals(0, h.view.links.size)
        h.receive(logged(6, Kind.ISSUE_UNLINKED, "ACME-2", link, SOMEONE))
        assertEquals(0 to 0, h.view.links.size to h.overlays.size)
    }

    @Test
    fun `a pause stays until the stream brings the one who paused first`() = runTest {
        val h = open()
        h.start { pauseIssue(KEY) }
        h.answer(0, answerWith(issue().copy(pausedBy = SOMEONE)))
        h.later(A_MINUTE)
        assertEquals(ME, h.view.issue(KEY).pausedBy)
        h.receive(logged(5, Kind.ISSUE_PAUSED, KEY, actor = SOMEONE))
        assertEquals(SOMEONE, h.view.issue(KEY).pausedBy)
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    // A snapshot read again.

    private fun WriteHarness.readAgain() {
        snapshot = Snapshot(
            seq = 12,
            issues = listOf(issue()),
            requests = listOf(AgentRequest(id = "q1", issueKey = KEY, from = "a_bot", to = ME, title = "Which one?", state = AgentRequest.PENDING, createdAt = 4_000)),
        )
        receive(logged(9, Kind.PROJECT_TRANSFERRED, null, actor = SOMEONE))
        later(0)
        assertEquals(12, store.state.value.base.seq)
    }

    @Test
    fun `a snapshot read again settles a delete the server had accepted, as what it shows is newer`() = runTest {
        val h = open()
        h.start { deleteIssue(KEY) }
        h.answer(0, "", code = 204)
        h.readAgain()
        assertTrue(h.shown())
        assertEquals(emptyList<Overlay>(), h.overlays)
    }

    @Test
    fun `a snapshot read again leaves an answer the server still holds, which it calls pending`() = runTest {
        val h = open()
        h.holdAnswer("answered")
        h.readAgain()
        assertEquals(AgentRequest.ANSWERED, h.decision())
    }

    /** What the log says of project p1 when it comes back. */
    private fun projectOf(r: Replica): String {
        val project = ZkJson.encodeToString(Project.serializer(), r.projects.getValue("p1"))
        val issues = r.issues.values.joinToString { """{"issue":${ZkJson.encodeToString(Issue.serializer(), it)}}""" }
        return """{"id":"p1","project":$project,"issues":[$issues]}"""
    }

    private companion object {
        const val KEY = "ACME-1"
        const val EPIC = """{"id":"e1","project_id":"p1","name":"Launch","created_at":5000}"""
        const val FILE = """{"id":"f1","issue_key":"$KEY","name":"plan.txt","type":"text/plain","size":4,"sha256":"00","by":"$ME","at":5000}"""
    }
}

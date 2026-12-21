package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.ZkJson
import com.uesteibar.zirkular.model.IssueStatus
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of web/src/replica/select.test.ts, with the same fixtures. */
class SelectTest {
    private fun issue(assignee: String?, pausedBy: String? = null) = newIssue(assigneeId = assignee, pausedBy = pausedBy)

    private fun replica(i: Issue) = Replica(
        issues = mapOf(i.key to i),
        members = mapOf("h" to newMember("h", HUMAN), "a" to newMember("a", AGENT)),
    )

    // pauseOffered

    @Test
    fun `is offered for an issue an agent has, and not for one a person has or nobody has`() {
        assertTrue(pauseOffered(replica(issue("a")), "ZIR-1"))
        assertFalse(pauseOffered(replica(issue("h")), "ZIR-1"))
        assertFalse(pauseOffered(replica(issue(null)), "ZIR-1"))
    }

    @Test
    fun `stays offered while the issue is paused, so a pause can always be lifted`() {
        assertTrue(pauseOffered(replica(issue("h", "h")), "ZIR-1"))
    }

    @Test
    fun `is not offered for an issue that does not exist`() {
        assertFalse(pauseOffered(replica(issue("a")), "ZIR-9"))
    }

    // waitingOn

    private fun request(id: String, issueKey: String, to: String, state: String = AgentRequest.PENDING, at: Long = 1) = AgentRequest(
        id = id,
        issueKey = issueKey,
        from = "a",
        to = to,
        title = "t",
        blocks = ZkJson.parseToJsonElement("""[{"type":"free_text","id":"free_text"}]""").jsonArray,
        state = state,
        answer = null,
        createdAt = at,
    )

    private fun withRequests(vararg rs: AgentRequest) = replica(issue("a")).copy(requests = rs.associateBy { it.id })

    @Test
    fun `is nothing while no request is pending on the issue`() {
        val r = withRequests(request("r1", "ZIR-1", "h", AgentRequest.ANSWERED), request("r2", "ZIR-2", "h"))
        assertNull(waitingOn(r, "ZIR-1", "h"))
    }

    @Test
    fun `is mine when a pending request is for me, even if another is for someone else`() {
        val r = withRequests(request("r1", "ZIR-1", "x", AgentRequest.PENDING, 1), request("r2", "ZIR-1", "h", AgentRequest.PENDING, 2))
        assertEquals(WaitingOn(mine = true, who = "h"), waitingOn(r, "ZIR-1", "h"))
    }

    @Test
    fun `names the person who has to answer when it is not me, the oldest request first`() {
        val r = withRequests(request("r1", "ZIR-1", "x", AgentRequest.PENDING, 5), request("r2", "ZIR-1", "y", AgentRequest.PENDING, 2))
        assertEquals(WaitingOn(mine = false, who = "y"), waitingOn(r, "ZIR-1", "h"))
    }

    // archived epics

    private fun epic(id: String, archived: Boolean, project: String = "p") =
        Epic(id = id, projectId = project, name = id, description = "", createdAt = id[0].code.toLong(), archived = archived)

    private val withEpics = Replica(
        epics = mapOf("a" to epic("a", false), "b" to epic("b", true), "c" to epic("c", true, "q"), "d" to epic("d", false)),
    )

    @Test
    fun `the pickable epics leave out the archived ones, which are listed on their own`() {
        assertEquals(listOf("a", "d"), projectEpics(withEpics, "p").map { it.id })
        assertEquals(listOf("b"), archivedEpics(withEpics, "p").map { it.id })
    }

    @Test
    fun `an epic cached before archiving counts as live`() {
        val cached = ZkJson.decodeFromString(Epic.serializer(), """{"id":"a","project_id":"p","name":"a","description":"","created_at":1}""")
        val old = Replica(epics = mapOf("a" to cached))
        assertEquals(1, projectEpics(old, "p").size)
    }

    // epicProgress

    private fun at(status: IssueStatus) = issue(null).copy(status = status.wire)

    @Test
    fun `counts finished issues, done and canceled, out of all of them`() {
        val issues = listOf(at(IssueStatus.Done), at(IssueStatus.Canceled), at(IssueStatus.Todo), at(IssueStatus.InProgress))
        assertEquals(EpicProgress(done = 2, total = 4, share = 0.5), epicProgress(issues))
    }

    @Test
    fun `an empty epic has no progress to show`() {
        assertEquals(EpicProgress(done = 0, total = 0, share = 0.0), epicProgress(emptyList()))
    }

    // recurrences

    private val withRecurrences = Replica(
        projects = mapOf("p" to newProject("p")),
        recurrences = listOf(
            newRecurrence("a", "p", createdAt = 1),
            newRecurrence("b", "p", createdAt = 3),
            newRecurrence("c", "gone", createdAt = 2),
        ).associateBy { it.id },
    )

    @Test
    fun `a project's recurrences are newest first`() {
        assertEquals(listOf("b", "a"), projectRecurrences(withRecurrences, "p").map { it.id })
    }

    @Test
    fun `the recurrences of a deleted project show nowhere until the project comes back`() {
        assertEquals(listOf("a", "b"), visibleRecurrences(withRecurrences).map { it.id }.sorted())
        assertEquals(emptyList<Recurrence>(), projectRecurrences(withRecurrences, "gone"))
    }
}

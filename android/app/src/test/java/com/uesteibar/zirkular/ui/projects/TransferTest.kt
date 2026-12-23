package com.uesteibar.zirkular.ui.projects

import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.WorkspaceRole
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferTest {

    private fun issue(number: Int, assignee: String?, projectId: String = "p1") = Issue(
        key = "$projectId-$number",
        projectId = projectId,
        number = number.toLong(),
        title = "Issue $number",
        status = "todo",
        rank = "a0",
        creatorId = "ana",
        assigneeId = assignee,
        createdAt = 1,
        updatedAt = 1,
    )

    private fun request(id: String, issueKey: String, to: String, state: String = AgentRequest.PENDING, from: String = "forge") =
        AgentRequest(id = id, issueKey = issueKey, from = from, to = to, title = id, state = state, createdAt = 1)

    private fun workspace(name: String, role: String) =
        Workspace(id = "w_$name", slug = name.lowercase(), name = name, role = role)

    @Test
    fun `it counts what people who are not in the target lose, in this project alone`() {
        val issues = listOf(
            issue(1, "ana"), issue(2, "bo"), issue(3, "forge"), issue(4, null), issue(5, "bo"),
            issue(1, "bo", projectId = "p2"),
        )
        val requests = listOf(
            request("r1", "p1-1", to = "bo"),
            request("r2", "p1-2", to = "ana"),
            request("r3", "p1-3", to = "bo", state = AgentRequest.ANSWERED),
            request("r4", "p2-1", to = "bo"),
        )
        val view = Replica(issues = issues.associateBy { it.key }, requests = requests.associateBy { it.id })

        assertEquals(LeftBehind(assigned = 2, requests = 1), leftBehind(view, "p1", there = setOf("ana", "forge")))
        assertEquals(LeftBehind(assigned = 0, requests = 0), leftBehind(view, "p1", there = setOf("ana", "bo", "forge")))
    }

    @Test
    fun `an open request counts once when who asked or who is asked is not there`() {
        val requests = listOf(
            request("r1", "p1-1", to = "ana", from = "rex"),
            request("r2", "p1-1", to = "bo", from = "rex"),
            request("r3", "p1-1", to = "ana", from = "rex", state = AgentRequest.ANSWERED),
        )
        val view = Replica(issues = listOf(issue(1, null)).associateBy { it.key }, requests = requests.associateBy { it.id })

        assertEquals(LeftBehind(assigned = 0, requests = 2), leftBehind(view, "p1", there = setOf("ana")))
    }

    @Test
    fun `the warning says what is lost, in the singular too, and nothing when nothing is`() {
        val cases = mapOf(
            LeftBehind(0, 0) to emptyList(),
            LeftBehind(1, 0) to listOf("1 issue is assigned to someone who is not in Home; it will be unassigned."),
            LeftBehind(3, 1) to listOf(
                "3 issues are assigned to people who are not in Home; they will be unassigned.",
                "1 open request from or to someone who is not there will be withdrawn.",
            ),
            LeftBehind(0, 2) to listOf("2 open requests from or to people who are not there will be withdrawn."),
        )

        cases.forEach { (lost, lines) -> assertEquals(lines, transferWarning(lost, target = "Home")) }
    }

    @Test
    fun `only an owner of both workspaces takes a project from one to the other`() {
        val owned = workspace("Zirkular", WorkspaceRole.OWNER)
        val home = workspace("Home", WorkspaceRole.OWNER)
        val guest = workspace("Studio", WorkspaceRole.MEMBER)
        val all = listOf(owned, home, guest)

        assertEquals(listOf(home), transferTargets(all, open = owned))
        assertEquals(emptyList<Workspace>(), transferTargets(all, open = guest))
        assertEquals(emptyList<Workspace>(), transferTargets(listOf(owned, guest), open = owned))
        assertEquals(emptyList<Workspace>(), transferTargets(all, open = null))
    }
}

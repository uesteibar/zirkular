package com.uesteibar.zirkular.ui.pickers

import com.uesteibar.zirkular.replica.AGENT
import com.uesteibar.zirkular.replica.HUMAN
import com.uesteibar.zirkular.replica.IssueLink
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.RelationKind
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.newIssue
import com.uesteibar.zirkular.replica.newMember
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerOptionsTest {
    private val me = "ana"
    private val members = listOf(newMember(me, HUMAN, "Ana"), newMember("tenex", AGENT, "Tenex")).associateBy { it.id }

    private fun replica(vararg issues: com.uesteibar.zirkular.replica.Issue, links: List<IssueLink> = emptyList()) =
        Replica.EMPTY.copy(members = members, issues = issues.associateBy { it.key }, links = links)

    @Test
    fun `every status is offered in the flow order and only the current one is ticked`() {
        val issue = newIssue("ZIR-1", status = "todo")
        val options = statusOptions(replica(issue), issue, me)
        assertEquals(listOf("backlog", "todo", "in_progress", "waiting", "in_review", "done", "canceled"), options.map { it.status })
        assertEquals(listOf("todo"), options.filter { it.selected }.map { it.status })
        assertTrue(options.all { it.refusal == null })
    }

    @Test
    fun `an issue of an agent can only be moved to Backlog by someone else, with the server's words`() {
        val issue = newIssue("ZIR-1", status = "in_progress", assigneeId = "tenex")
        val options = statusOptions(replica(issue), issue, me)
        val refused = options.filter { it.refusal != null }.map { it.status }
        assertEquals(listOf("todo", "waiting", "in_review", "done", "canceled"), refused)
        assertEquals("Assigned to Tenex", options.first { it.status == "done" }.refusal)
        assertNull(options.first { it.status == "backlog" }.refusal)
        assertEquals(
            "Assigned to Tenex. Only Tenex moves it; you can move it to Backlog, or from Backlog to Todo.",
            ownershipNote(replica(issue), issue, me),
        )
    }

    @Test
    fun `an agent's Backlog issue can also be moved to Todo by someone else`() {
        val issue = newIssue("ZIR-1", status = "backlog", assigneeId = "tenex")
        val options = statusOptions(replica(issue), issue, me)
        val refused = options.filter { it.refusal != null }.map { it.status }
        assertEquals(listOf("in_progress", "waiting", "in_review", "done", "canceled"), refused)
        assertNull(options.first { it.status == "todo" }.refusal)
    }

    @Test
    fun `the agent itself moves its own issue anywhere`() {
        val issue = newIssue("ZIR-1", status = "in_progress", assigneeId = "tenex")
        assertTrue(statusOptions(replica(issue), issue, "tenex").all { it.refusal == null })
        assertNull(ownershipNote(replica(issue), issue, "tenex"))
    }

    @Test
    fun `a move into Waiting asks for the note, any other move goes straight`() {
        val issue = newIssue("ZIR-1", status = "todo")
        assertEquals(StatusStep.AskNote, statusStep(replica(issue), issue, me, "waiting"))
        assertEquals(StatusStep.Send, statusStep(replica(issue), issue, me, "in_progress"))
        val waiting = newIssue("ZIR-1", status = "waiting")
        assertEquals(StatusStep.Send, statusStep(replica(waiting), waiting, me, "waiting"))
    }

    @Test
    fun `closing a parent with open sub-issues asks first, and names what stays open`() {
        val parent = newIssue("ZIR-1", status = "todo")
        val open = newIssue("ZIR-2", status = "todo")
        val agents = newIssue("ZIR-3", status = "in_progress", assigneeId = "tenex")
        val done = newIssue("ZIR-4", status = "done")
        val links = listOf("ZIR-2", "ZIR-3", "ZIR-4").map { IssueLink(LinkKind.PARENT, it, "ZIR-1") }
        val r = replica(parent, open, agents, done, links = links)
        val step = statusStep(r, parent, me, "done") as StatusStep.AskClose
        assertEquals(listOf("ZIR-2"), step.close.map { it.key })
        assertEquals(listOf("ZIR-3"), step.stay.map { it.key })
        assertEquals(StatusStep.Send, statusStep(r, parent, me, "in_progress"))
        assertEquals(StatusStep.Send, statusStep(r, open, me, "done"))
    }

    @Test
    fun `the parent picker lists other issues by recent change with why one cannot be the parent`() {
        val a = newIssue("ZIR-1", status = "todo").copy(updatedAt = 1)
        val b = newIssue("ZIR-2", status = "todo").copy(updatedAt = 3)
        val c = newIssue("ZIR-3", status = "todo", projectId = "other").copy(updatedAt = 2)
        val options = parentOptions(replica(a, b, c), "ZIR-1", query = "")
        assertEquals(listOf("ZIR-2", "ZIR-3"), options.map { it.issue.key })
        assertNull(options[0].problem)
        assertEquals("Other project", options[1].problem?.note)
    }

    @Test
    fun `the current parent is ticked and can be picked again to leave it`() {
        val child = newIssue("ZIR-1", status = "todo")
        val parent = newIssue("ZIR-2", status = "todo")
        val r = replica(child, parent, links = listOf(IssueLink(LinkKind.PARENT, "ZIR-1", "ZIR-2")))
        val option = parentOptions(r, "ZIR-1", query = "").single()
        assertTrue(option.current)
        assertNull(option.problem)
    }

    @Test
    fun `a query narrows by key or title, ignoring case`() {
        val a = newIssue("ZIR-1", status = "todo")
        val b = newIssue("ZIR-22", status = "todo").copy(title = "Fix the Login")
        val r = replica(a, b, newIssue("ZIR-3", status = "todo"))
        assertEquals(listOf("ZIR-22"), parentOptions(r, "ZIR-1", query = "login").map { it.issue.key })
        assertEquals(listOf("ZIR-22"), parentOptions(r, "ZIR-1", query = "zir-22").map { it.issue.key })
    }

    @Test
    fun `a new label name is trimmed and only offered when it is new`() {
        assertEquals("Fresh", newLabelName(listOf("a", "b"), "  Fresh "))
        assertNull(newLabelName(listOf("Fresh"), "fresh"))
        assertNull(newLabelName(listOf("a"), "   "))
    }

    @Test
    fun `relation candidates are the other issues of the project, newest first, with why one cannot be linked`() {
        val a = newIssue("ZIR-1").copy(title = "Sign in")
        val b = newIssue("ZIR-22").copy(title = "Fix login", updatedAt = 1)
        val c = newIssue("ZIR-3").copy(title = "Billing", updatedAt = 2)
        val d = newIssue("OPS-1", projectId = "other").copy(title = "Login server", updatedAt = 3)
        val r = replica(a, b, c, d, links = listOf(IssueLink(LinkKind.BLOCKS, "ZIR-1", "ZIR-3")))
        val options = relationOptions(r, RelationKind.BlockedBy, "ZIR-1", query = "")
        assertEquals(listOf("ZIR-3", "ZIR-22"), options.map { it.issue.key })
        assertEquals(listOf("Already linked", null), options.map { it.problem?.note })
        assertEquals(listOf("ZIR-22"), relationOptions(r, RelationKind.Related, "ZIR-1", query = "LOGIN").map { it.issue.key })
        assertEquals(listOf("ZIR-22"), relationOptions(r, RelationKind.Related, "ZIR-1", query = "zir-22").map { it.issue.key })
    }

    @Test
    fun `a candidate that would close a ring of blockers says so`() {
        val r = replica(newIssue("ZIR-1"), newIssue("ZIR-2"), links = listOf(IssueLink(LinkKind.BLOCKS, "ZIR-1", "ZIR-3"), IssueLink(LinkKind.BLOCKS, "ZIR-3", "ZIR-2")))
        assertEquals("Would loop", relationOptions(r, RelationKind.BlockedBy, "ZIR-1", query = "").single().problem?.note)
        assertNull(relationOptions(r, RelationKind.Blocks, "ZIR-1", query = "").single().problem)
    }
}

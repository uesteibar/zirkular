package com.uesteibar.zirkular.ui.daily

import com.uesteibar.zirkular.replica.AGENT
import com.uesteibar.zirkular.replica.HUMAN
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.IssueLink
import com.uesteibar.zirkular.replica.LinkKind
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.newIssue
import com.uesteibar.zirkular.replica.newMember
import com.uesteibar.zirkular.replica.ownedMessage
import com.uesteibar.zirkular.ui.pickers.StatusStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DoneToggleTest {
    private val me = "ana"
    private val members = listOf(newMember(me, HUMAN, "Ana"), newMember("tenex", AGENT, "Tenex")).associateBy { it.id }

    private fun replica(vararg issues: Issue, links: List<IssueLink> = emptyList()) =
        Replica.EMPTY.copy(members = members, issues = issues.associateBy { it.key }, links = links)

    @Test
    fun `an open issue is marked Done`() {
        val issue = newIssue("ZIR-1", status = "in_progress", assigneeId = me)
        assertEquals(DoneToggle.Send("done"), doneToggle(replica(issue), issue, me, previousStatus = null))
    }

    @Test
    fun `a done issue goes back to where it was, or to Todo when that is unknown`() {
        val issue = newIssue("ZIR-1", status = "done", assigneeId = me)
        assertEquals(DoneToggle.Send("in_progress"), doneToggle(replica(issue), issue, me, previousStatus = "in_progress"))
        assertEquals(DoneToggle.Send("todo"), doneToggle(replica(issue), issue, me, previousStatus = null))
    }

    @Test
    fun `a move that needs a sheet first asks instead of sending`() {
        val parent = newIssue("ZIR-1", status = "todo", assigneeId = me)
        val child = newIssue("ZIR-2", status = "todo")
        val withChild = replica(parent, child, links = listOf(IssueLink(LinkKind.PARENT, "ZIR-2", "ZIR-1")))
        val close = doneToggle(withChild, parent, me, previousStatus = null)
        assertTrue(close is DoneToggle.Ask && close.target == "done" && close.step is StatusStep.AskClose)

        val done = newIssue("ZIR-3", status = "done", assigneeId = me)
        assertEquals(DoneToggle.Ask("waiting", StatusStep.AskNote), doneToggle(replica(done), done, me, previousStatus = "waiting"))
    }

    @Test
    fun `an issue another agent owns is refused with the server's words`() {
        val issue = newIssue("ZIR-1", status = "todo", assigneeId = "tenex")
        assertEquals(DoneToggle.Refused(ownedMessage("Tenex")), doneToggle(replica(issue), issue, me, previousStatus = null))
    }
}

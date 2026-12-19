package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.model.IssueStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of web/src/replica/move.test.ts, with the same fixtures. */
class MoveTest {
    private val todo = IssueStatus.Todo.wire
    private val backlog = IssueStatus.Backlog.wire
    private val inProgress = IssueStatus.InProgress.wire
    private val done = IssueStatus.Done.wire

    private fun issue(key: String, status: String, rank: String) = newIssue(key = key, status = status, rank = rank)

    private fun replica(vararg issues: Issue) = Replica(issues = issues.associateBy { it.key })

    private val r = replica(
        issue("A", todo, "D"),
        issue("B", todo, "M"),
        issue("C", todo, "V"),
        issue("D", backlog, "M"),
        issue("E", backlog, "V").copy(epicId = "e1", assigneeId = "u1"),
    )

    @Test
    fun `moves into another status in one call, placed before the neighbor under the pointer`() {
        val plan = planMove(r, "D", Drop(status = todo, before = "B", after = "A"))!!
        assertEquals(MoveBody(status = todo, before = "B", after = "A"), plan.move)
        assertNull(plan.patch)
        assertTrue(plan.rank!! > "D" && plan.rank!! < "M")
    }

    @Test
    fun `drops into an empty column or onto a collapsed Done with only the status`() {
        assertEquals(MoveBody(status = done), planMove(r, "D", Drop(status = done))!!.move)
    }

    @Test
    fun `reorders inside a column without sending a status`() {
        val plan = planMove(r, "C", Drop(status = todo, before = "A"))!!
        assertEquals(MoveBody(before = "A"), plan.move)
        assertTrue(plan.rank!! < "D")
    }

    @Test
    fun `is a no-op when the issue is dropped where it already is`() {
        assertNull(planMove(r, "B", Drop(status = todo, before = "C", after = "A")))
        assertNull(planMove(r, "B", Drop(status = todo, before = "C")))
    }

    @Test
    fun `adds a PATCH when the lane changes the epic or the assignee, once`() {
        val plan = planMove(r, "D", Drop(status = todo, before = "A", lane = LanePatch(epicId = SetTo("e1"))))!!
        assertEquals(MoveBody(status = todo, before = "A"), plan.move)
        assertEquals(LanePatch(epicId = SetTo("e1")), plan.patch)
    }

    @Test
    fun `only patches when the drop stays in place in another lane`() {
        val plan = planMove(r, "E", Drop(status = backlog, lane = LanePatch(assigneeId = SetTo(null))))!!
        assertNull(plan.move)
        assertEquals(LanePatch(assigneeId = SetTo(null)), plan.patch)
        assertNull(plan.rank)
    }

    @Test
    fun `does not patch a lane the issue is already in`() {
        assertNull(planMove(r, "E", Drop(status = backlog, lane = LanePatch(epicId = SetTo("e1")))))
    }

    @Test
    fun `refuses a drop on the lane of another project`() {
        val two = replica(issue("A", todo, "D"), issue("Q", todo, "M").copy(projectId = "q"))
        assertNull(planMove(two, "A", Drop(status = inProgress, project = "q")))
        assertEquals(MoveBody(status = inProgress), planMove(two, "A", Drop(status = inProgress, project = "p"))!!.move)
        assertFalse(staysInProject(two.issue("A"), "q"))
        assertTrue(staysInProject(two.issue("A"), null))
    }

    @Test
    fun `ignores a neighbor that is not in the target column`() {
        assertEquals(MoveBody(status = todo), planMove(r, "D", Drop(status = todo, before = "E"))!!.move)
    }
}

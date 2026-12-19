package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.model.IssueStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of web/src/replica/ownership.test.ts, with the same fixtures under invented names. */
class OwnershipTest {
    private fun world(assignee: String?) = Replica(
        members = mapOf(
            "h1" to newMember("h1", HUMAN, "Ada"),
            "a1" to newMember("a1", AGENT, "Atlas"),
            "a2" to newMember("a2", AGENT, "Forge"),
        ),
        issues = mapOf("ZIR-1" to newIssue(assigneeId = assignee)),
    )

    private val todo = IssueStatus.Todo.wire
    private val backlog = IssueStatus.Backlog.wire
    private val inReview = IssueStatus.InReview.wire
    private val waiting = IssueStatus.Waiting.wire

    @Test
    fun `locks an agent-assigned issue for everyone but the agent`() {
        val r = world("a1")
        assertEquals("Atlas", lockOwner(r, r.issue(), "h1")?.name)
        assertEquals("Atlas", lockOwner(r, r.issue(), "a2")?.name)
        assertNull(lockOwner(r, r.issue(), "a1"))
    }

    @Test
    fun `leaves unassigned and human-assigned issues alone`() {
        assertNull(lockOwner(world(null), world(null).issue(), "h1"))
        assertNull(lockOwner(world("h1"), world("h1").issue(), "a2"))
    }

    @Test
    fun `lets a locked issue stay in its status or go to Backlog, nothing else`() {
        val r = world("a1")
        assertTrue(mayMoveTo(r, r.issue(), "h1", todo))
        assertTrue(mayMoveTo(r, r.issue(), "h1", backlog))
        assertFalse(mayMoveTo(r, r.issue(), "h1", inReview))
        assertTrue(mayMoveTo(r, r.issue(), "a1", inReview))
        assertFalse(mayMoveTo(r, r.issue(), "h1", waiting))
        assertTrue(mayMoveTo(r, r.issue(), "a1", waiting))
    }

    @Test
    fun `says what the server says`() {
        assertEquals("Assigned to Atlas. Only Atlas moves it; you can move it to Backlog.", ownedMessage("Atlas"))
    }

    @Test
    fun `says why a drop is refused, and nothing where it is allowed`() {
        val r = world("a1")
        assertEquals("Assigned to Atlas · Backlog only", dropRefusal(r, r.issue(), "h1", inReview))
        assertNull(dropRefusal(r, r.issue(), "h1", backlog))
        assertNull(dropRefusal(r, r.issue(), "h1", todo))
        assertNull(dropRefusal(r, r.issue(), "a1", inReview))
    }
}

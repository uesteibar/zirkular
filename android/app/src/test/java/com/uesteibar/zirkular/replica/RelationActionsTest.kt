package com.uesteibar.zirkular.replica

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Adding and removing a relation: what each choice means, what the toasts say, when a duplicate is canceled. */
class RelationActionsTest {
    private val members = mapOf("h" to newMember("h", HUMAN, "Ada"), "a" to newMember("a", AGENT, "Tenex"))

    private fun replica(vararg links: IssueLink) = Replica(members = members, links = links.toList())

    @Test
    fun `each kind reads from the side of the issue on screen`() {
        assertEquals(IssueLink(LinkKind.BLOCKS, "ACME-2", "ACME-1"), RelationKind.BlockedBy.link("ACME-1", "ACME-2"))
        assertEquals(IssueLink(LinkKind.BLOCKS, "ACME-1", "ACME-2"), RelationKind.Blocks.link("ACME-1", "ACME-2"))
        assertEquals(IssueLink(LinkKind.RELATES, "ACME-1", "ACME-2"), RelationKind.Related.link("ACME-1", "ACME-2"))
        assertEquals(IssueLink(LinkKind.DUPLICATE_OF, "ACME-1", "ACME-2"), RelationKind.Duplicate.link("ACME-1", "ACME-2"))
    }

    @Test
    fun `a related link is removed as it was written, from either side`() {
        val stored = IssueLink(LinkKind.RELATES, "ACME-2", "ACME-1")
        assertEquals(stored, storedLink(replica(stored), RelationKind.Related.link("ACME-1", "ACME-2")))
    }

    @Test
    fun `a removal is said from the side of the issue that is updated`() {
        assertEquals("ACME-1 no longer blocks ACME-2", unlinkedLine(IssueLink(LinkKind.BLOCKS, "ACME-1", "ACME-2")))
        assertEquals("ACME-1 is no longer a duplicate of ACME-2", unlinkedLine(IssueLink(LinkKind.DUPLICATE_OF, "ACME-1", "ACME-2")))
        assertEquals("ACME-1 no longer related to ACME-2", unlinkedLine(IssueLink(LinkKind.RELATES, "ACME-1", "ACME-2")))
        assertEquals("ACME-1 removed from ACME-2", unlinkedLine(IssueLink(LinkKind.PARENT, "ACME-1", "ACME-2")))
    }

    @Test
    fun `a duplicate is canceled unless it is finished or an agent's to move`() {
        val r = replica()
        assertTrue(duplicateCancels(r, newIssue("ACME-1", status = "todo"), "h"))
        assertFalse(duplicateCancels(r, newIssue("ACME-1", status = "done"), "h"))
        assertFalse(duplicateCancels(r, newIssue("ACME-1", status = "canceled"), "h"))
        assertFalse(duplicateCancels(r, newIssue("ACME-1", status = "todo", assigneeId = "a"), "h"))
        assertTrue(duplicateCancels(r, newIssue("ACME-1", status = "todo", assigneeId = "a"), "a"))
    }

    @Test
    fun `marking a duplicate says whether it was canceled, and who keeps it open`() {
        assertEquals(
            "ACME-1 is a duplicate of ACME-2 and was canceled",
            duplicateLine("ACME-1", "ACME-2", canceled = true, owner = null),
        )
        assertEquals(
            "ACME-1 is assigned to Tenex, so it stays open. Linked as a duplicate of ACME-2.",
            duplicateLine("ACME-1", "ACME-2", canceled = false, owner = "Tenex"),
        )
        assertEquals("ACME-1 linked as a duplicate of ACME-2", duplicateLine("ACME-1", "ACME-2", canceled = false, owner = null))
    }
}

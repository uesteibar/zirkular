package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.model.IssueStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of web/src/replica/relations.test.ts, with the same fixtures. */
class RelationsTest {
    private val todo = IssueStatus.Todo.wire
    private val inProgress = IssueStatus.InProgress.wire
    private val backlog = IssueStatus.Backlog.wire
    private val done = IssueStatus.Done.wire
    private val canceled = IssueStatus.Canceled.wire

    private fun issue(n: Int, status: String = todo, assignee: String? = null, project: String = "p") =
        newIssue(key = "ZIR-$n", status = status, projectId = project, number = n.toLong(), assigneeId = assignee)

    private fun replica(issues: List<Issue>, links: List<IssueLink> = emptyList(), mentions: List<Mention> = emptyList()) = Replica(
        issues = issues.associateBy { it.key },
        members = mapOf("h" to newMember("h", HUMAN), "a" to newMember("a", AGENT)),
        links = links,
        mentions = mentions,
    )

    /** `parent` has the sub-issue `child`: the link reads from the child. */
    private fun sub(parent: Int, child: Int) = IssueLink(kind = LinkKind.PARENT, from = "ZIR-$child", to = "ZIR-$parent")

    private fun blocks(from: Int, to: Int) = IssueLink(kind = LinkKind.BLOCKS, from = "ZIR-$from", to = "ZIR-$to")

    // sub-issues

    private val links = listOf(sub(1, 2), sub(1, 3), sub(9, 4))

    @Test
    fun `lists the children of a parent and finds the parent of a child`() {
        val r = replica(emptyList(), links)
        assertEquals(listOf("ZIR-2", "ZIR-3"), subIssues(r, "ZIR-1"))
        assertEquals("ZIR-1", parentOf(r, "ZIR-3"))
        assertNull(parentOf(r, "ZIR-1"))
    }

    @Test
    fun `counts Done and Canceled sub-issues as finished, and says nothing for an issue with none`() {
        val r = replica(listOf(issue(1), issue(2, done), issue(3, canceled), issue(5, todo)), links + sub(1, 5))
        assertEquals(Progress(done = 2, total = 3), progress(r, "ZIR-1"))
        assertNull(progress(r, "ZIR-7"))
    }

    @Test
    fun `leaves out sub-issues that no longer exist`() {
        val r = replica(listOf(issue(1), issue(2, done)), links)
        assertEquals(Progress(done = 1, total = 1), progress(r, "ZIR-1"))
    }

    // relationsOf

    @Test
    fun `reads each link from the side of the issue asking`() {
        val r = replica(
            emptyList(),
            listOf(
                blocks(1, 2),
                blocks(3, 1),
                IssueLink(kind = LinkKind.RELATES, from = "ZIR-4", to = "ZIR-1"),
                IssueLink(kind = LinkKind.DUPLICATE_OF, from = "ZIR-1", to = "ZIR-5"),
                IssueLink(kind = LinkKind.DUPLICATE_OF, from = "ZIR-6", to = "ZIR-1"),
            ),
        )
        assertEquals(
            Relations(
                blockedBy = listOf("ZIR-3"),
                blocks = listOf("ZIR-2"),
                related = listOf("ZIR-4"),
                duplicateOf = listOf("ZIR-5"),
                duplicatedBy = listOf("ZIR-6"),
            ),
            relationsOf(r, "ZIR-1"),
        )
    }

    // openBlockers

    @Test
    fun `goes away once every blocker is Done or Canceled`() {
        val links = listOf(blocks(2, 1), blocks(3, 1))
        assertEquals(listOf("ZIR-2"), openBlockers(replica(listOf(issue(1), issue(2, inProgress), issue(3, done)), links), "ZIR-1"))
        assertEquals(emptyList<String>(), openBlockers(replica(listOf(issue(1), issue(2, canceled), issue(3, done)), links), "ZIR-1"))
    }

    // linkProblem

    private val issues = listOf(issue(1), issue(2), issue(3), issue(4, todo, null, "other"))

    private fun problem(links: List<IssueLink>, kind: String, from: String, to: String): String? =
        linkProblem(replica(issues, links), kind, from, to)?.line

    private fun assertSays(words: String, line: String?, ignoreCase: Boolean = false) =
        assertTrue("\"$line\" does not say \"$words\"", line != null && line.contains(words, ignoreCase))

    @Test
    fun `refuses a link to itself and a pair that is already linked, whichever way round`() {
        assertSays("itself", problem(emptyList(), LinkKind.BLOCKS, "ZIR-1", "ZIR-1"))
        assertSays("already", problem(listOf(blocks(1, 2)), LinkKind.RELATES, "ZIR-2", "ZIR-1"), ignoreCase = true)
        assertNull(problem(emptyList(), LinkKind.BLOCKS, "ZIR-1", "ZIR-2"))
    }

    @Test
    fun `keeps sub-issues to one level, in one project, with one parent`() {
        assertSays("one level", problem(listOf(sub(1, 2)), LinkKind.PARENT, "ZIR-3", "ZIR-2"))
        assertSays("one level", problem(listOf(sub(1, 2)), LinkKind.PARENT, "ZIR-1", "ZIR-3"))
        assertSays("already", problem(listOf(sub(1, 2)), LinkKind.PARENT, "ZIR-2", "ZIR-3"), ignoreCase = true)
        assertSays("project", problem(emptyList(), LinkKind.PARENT, "ZIR-4", "ZIR-1"))
        assertNull(problem(emptyList(), LinkKind.PARENT, "ZIR-2", "ZIR-1"))
    }

    @Test
    fun `refuses a block that would close a loop, however long`() {
        assertSays("loop", problem(listOf(blocks(1, 2), blocks(2, 3)), LinkKind.BLOCKS, "ZIR-3", "ZIR-1"), ignoreCase = true)
        assertNull(problem(listOf(blocks(1, 2), blocks(2, 3)), LinkKind.BLOCKS, "ZIR-1", "ZIR-3"))
    }

    @Test
    fun `refuses another project for every kind`() {
        assertSays("project", problem(emptyList(), LinkKind.BLOCKS, "ZIR-1", "ZIR-4"))
    }

    // closePlan

    @Test
    fun `closes the open sub-issues and leaves finished ones alone`() {
        val r = replica(listOf(issue(1), issue(2, inProgress), issue(3, done), issue(4, backlog)), listOf(sub(1, 2), sub(1, 3), sub(1, 4)))
        val plan = closePlan(r, "ZIR-1", "h")
        assertEquals(listOf("ZIR-2", "ZIR-4"), plan.close.map { it.key })
        assertEquals(emptyList<Issue>(), plan.stay)
    }

    @Test
    fun `keeps an agent's sub-issues open, because a human cannot move them`() {
        val r = replica(listOf(issue(1), issue(2, todo, "a"), issue(3, todo, "h")), listOf(sub(1, 2), sub(1, 3)))
        val plan = closePlan(r, "ZIR-1", "h")
        assertEquals(listOf("ZIR-3"), plan.close.map { it.key })
        assertEquals(listOf("ZIR-2"), plan.stay.map { it.key })
    }

    @Test
    fun `lets an agent close its own sub-issues`() {
        val r = replica(listOf(issue(1), issue(2, todo, "a")), listOf(sub(1, 2)))
        assertEquals(listOf("ZIR-2"), closePlan(r, "ZIR-1", "a").close.map { it.key })
    }

    // mentionsOf

    private fun mention(from: String, to: String, at: Long, actor: String = "h", commentId: String? = null) =
        Mention(from = from, to = to, commentId = commentId, actor = actor, at = at)

    @Test
    fun `lists where an issue is named, oldest first, and leaves out issues that are gone`() {
        val r = replica(
            listOf(issue(1), issue(2), issue(3)),
            mentions = listOf(mention("ZIR-3", "ZIR-1", 9), mention("ZIR-2", "ZIR-1", 5), mention("ZIR-2", "ZIR-3", 1), mention("ZIR-8", "ZIR-1", 2)),
        )
        assertEquals(listOf("ZIR-2", "ZIR-3"), mentionsOf(r, "ZIR-1").map { it.from })
    }

    @Test
    fun `shows one entry per issue, with the latest mention`() {
        val r = replica(
            listOf(issue(1), issue(2), issue(3)),
            mentions = listOf(
                mention("ZIR-2", "ZIR-1", 5, "h"),
                mention("ZIR-3", "ZIR-1", 6),
                mention("ZIR-2", "ZIR-1", 9, "a", "c1"),
                mention("ZIR-2", "ZIR-1", 7, "h", "c2"),
            ),
        )
        val found = mentionsOf(r, "ZIR-1")
        assertEquals(listOf(Triple("ZIR-3", 6L, "h"), Triple("ZIR-2", 9L, "a")), found.map { Triple(it.from, it.at, it.actor) })
    }
}

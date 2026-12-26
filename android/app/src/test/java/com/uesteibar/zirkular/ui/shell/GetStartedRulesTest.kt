package com.uesteibar.zirkular.ui.shell

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.AGENT
import com.uesteibar.zirkular.replica.AgentAccess
import com.uesteibar.zirkular.replica.HUMAN
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.newIssue
import com.uesteibar.zirkular.replica.newMember
import com.uesteibar.zirkular.replica.newProject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ME = "me"

/** The cases of the web's `getStarted.test.ts`. */
class GetStartedRulesTest {
    private val invited = Person(ME, owner = false)
    private val owner = Person(ME, owner = true)

    private fun agent(id: String, connectedBy: String? = null, revoked: Boolean = false): Member =
        newMember(id, AGENT, revoked = revoked).copy(connectedBy = connectedBy)

    private fun shared(id: String, agentAccess: String? = null, agents: List<String>? = null) =
        newProject(id).copy(agentAccess = agentAccess, agents = agents)

    private fun personal(id: String, agentAccess: String? = null, agents: List<String>? = null) =
        newProject(id, ownerId = ME).copy(agentAccess = agentAccess, agents = agents)

    private fun issue(key: String, project: String, assignee: String?, status: String = IssueStatus.Todo.wire) =
        newIssue(key, projectId = project, assigneeId = assignee, status = status)

    private fun replica(members: List<Member> = emptyList(), projects: List<Project> = emptyList(), issues: List<Issue> = emptyList()) =
        Replica(
            members = (listOf(newMember(ME, HUMAN)) + members).associateBy { it.id },
            projects = projects.associateBy { it.id },
            issues = issues.associateBy { it.key },
        )

    private fun done(r: Replica, person: Person = invited) = getStartedSteps(r, person).filter { it.done }.map { it.id }

    @Test
    fun `my agents are the active ones I connected`() {
        val r = replica(listOf(agent("mine", ME), agent("theirs", "bea"), agent("old"), agent("gone", ME, revoked = true)))
        assertEquals(listOf("mine"), myAgents(r, invited).map { it.id })
    }

    @Test
    fun `include those nobody is known to have connected when I own the workspace`() {
        val r = replica(listOf(agent("mine", ME), agent("theirs", "bea"), agent("old"), agent("gone", ME, revoked = true)))
        assertEquals(listOf("mine", "old"), myAgents(r, owner).map { it.id })
    }

    @Test
    fun `the steps are all open for a new person, in order`() {
        val steps = getStartedSteps(replica(projects = listOf(personal("p"))), invited)
        assertEquals(listOf(Step.Connect, Step.Project, Step.Issue), steps.map { it.id })
        assertTrue(steps.none { it.done })
        assertEquals(Step.Connect, nextStep(steps))
    }

    @Test
    fun `someone invited where others have agents and projects starts at step one`() {
        val r = replica(listOf(agent("theirs", "bea")), listOf(shared("web")), listOf(issue("WEB-1", "web", "theirs")))
        assertEquals(Step.Connect, nextStep(getStartedSteps(r, invited)))
        assertEquals(listOf(Step.Project), done(r))
    }

    @Test
    fun `the second ticks without an agent only for a shared project open to all`() {
        assertEquals(emptyList<Step>(), done(replica(projects = listOf(shared("web", AgentAccess.SELECTED, emptyList())))))
        assertEquals(emptyList<Step>(), done(replica(projects = listOf(personal("p", AgentAccess.ALL)))))
    }

    @Test
    fun `the second ticks when a shared project can be used by one of my agents`() {
        val mine = listOf(agent("mine", ME))
        assertEquals(listOf(Step.Connect), done(replica(mine, listOf(shared("web", AgentAccess.SELECTED, emptyList())))))
        assertEquals(listOf(Step.Connect, Step.Project), done(replica(mine, listOf(shared("web", AgentAccess.SELECTED, listOf("mine"))))))
        assertEquals(listOf(Step.Connect), done(replica(mine, listOf(personal("p", AgentAccess.SELECTED, listOf("mine"))))))
    }

    @Test
    fun `the third ticks for an issue in any status assigned to one of my agents`() {
        val members = listOf(agent("mine", ME), agent("theirs", "bea"))
        val projects = listOf(personal("p", agents = listOf("mine")))
        val others = listOf(issue("P-1", "p", "theirs"), issue("P-2", "p", ME), issue("P-3", "p", null))
        assertEquals(listOf(Step.Connect), done(replica(members, projects, others)))
        val canceled = listOf(issue("P-1", "p", "mine", IssueStatus.Canceled.wire))
        assertEquals(listOf(Step.Connect, Step.Issue), done(replica(members, projects, canceled)))
    }

    private val open = getStartedSteps(replica(), invited)
    private val all = getStartedSteps(
        replica(listOf(agent("mine", ME)), listOf(shared("web")), listOf(issue("WEB-1", "web", "mine", IssueStatus.Done.wire))),
        invited,
    )

    @Test
    fun `it shows while a step is open and the replica is caught up`() {
        assertTrue(showsGetStarted(open, mark = null, caughtUp = true))
        assertFalse(showsGetStarted(open, mark = null, caughtUp = false))
        assertFalse(showsGetStarted(all, mark = null, caughtUp = true))
    }

    @Test
    fun `it stays away once hidden or finished`() {
        assertFalse(showsGetStarted(open, GetStartedMark.Hidden, caughtUp = true))
        assertFalse(showsGetStarted(open, GetStartedMark.Finished, caughtUp = true))
    }

    @Test
    fun `the first issue goes to a shared project one of my agents can use, before a personal one`() {
        val agents = listOf(agent("a", ME), agent("b", ME))
        val r = replica(agents, listOf(personal("p", agents = listOf("a")), shared("web", AgentAccess.SELECTED, listOf("b"))))
        assertEquals(IssuePicks(assignee = "b", project = "web"), firstIssuePicks(r, myAgents(r, invited)))
    }

    @Test
    fun `it goes to the personal project that lists the agent when no shared one does`() {
        val r = replica(listOf(agent("a", ME)), listOf(personal("p", agents = listOf("a"))))
        assertEquals(IssuePicks(assignee = "a", project = "p"), firstIssuePicks(r, myAgents(r, invited)))
    }

    @Test
    fun `there is nothing to pick when no project takes an agent of mine`() {
        val mine = listOf(agent("a", ME))
        val alone = replica(mine, listOf(personal("p")))
        assertNull(firstIssuePicks(alone, myAgents(alone, invited)))
        val closed = replica(mine, listOf(shared("web", AgentAccess.SELECTED)))
        assertNull(firstIssuePicks(closed, myAgents(closed, invited)))
    }

    private val joined = agent("new", ME)

    @Test
    fun `the offer to a joined agent is a shared project while it can use none`() {
        val alone = replica(listOf(joined), listOf(personal("p")))
        assertEquals(Step.Project, joinedOffer(alone, invited, joined))
        val closed = replica(listOf(joined, agent("a", ME)), listOf(shared("web", AgentAccess.SELECTED, listOf("a"))))
        assertEquals(Step.Project, joinedOffer(closed, invited, joined))
    }

    @Test
    fun `the offer is its first issue once a shared project takes it`() {
        assertEquals(Step.Issue, joinedOffer(replica(listOf(joined), listOf(shared("web"))), invited, joined))
    }

    @Test
    fun `there is no offer when no step is open`() {
        val r = replica(listOf(joined, agent("a", ME)), listOf(shared("web")), listOf(issue("WEB-1", "web", "a")))
        assertNull(joinedOffer(r, invited, joined))
    }

    @Test
    fun `the steps are finished only by what is all done in a caught-up replica`() {
        assertTrue(finishesGetStarted(all, mark = null, caughtUp = true))
        assertFalse(finishesGetStarted(all, mark = null, caughtUp = false))
        assertFalse(finishesGetStarted(open, mark = null, caughtUp = true))
        assertFalse(finishesGetStarted(all, GetStartedMark.Hidden, caughtUp = true))
    }

    @Test
    fun `no group shows until the mark is read from the phone`() {
        val r = replica(projects = listOf(personal("p")))
        assertNull(shownSteps(r, caughtUp = true, invited, marks = null, key = "here"))
        assertEquals(getStartedSteps(r, invited), shownSteps(r, caughtUp = true, invited, emptyMap(), "here"))
        assertNull(shownSteps(r, caughtUp = true, invited, mapOf("here" to GetStartedMark.Hidden), "here"))
        assertNull(shownSteps(r, caughtUp = false, invited, emptyMap(), "here"))
    }
}

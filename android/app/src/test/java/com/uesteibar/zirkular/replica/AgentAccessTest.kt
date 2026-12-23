package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ProjectPatch
import com.uesteibar.zirkular.model.IssueStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentAccessTest {
    private val ada = Member(id = "m_ada", kind = "human", name = "Ada", short = "Ada", avatar = "AD", createdAt = 1)
    private val bob = Member(id = "m_bob", kind = "human", name = "Bob", short = "Bob", avatar = "BO", createdAt = 2)
    private val tenex = Member(id = "a_tenex", kind = "agent", name = "Tenex", short = "Tenex", avatar = "orbit", createdAt = 3)
    private val pixel = Member(id = "a_pixel", kind = "agent", name = "Pixel", short = "Pixel", avatar = "grid", createdAt = 4)
    private val moss = Member(id = "a_moss", kind = "agent", name = "Moss", short = "Moss", avatar = "stack", createdAt = 5)
    private val revoked = Member(id = "a_old", kind = "agent", name = "Old", short = "Old", avatar = "star", createdAt = 6, revokedAt = 99)

    private val shared = Project(id = "p_zir", key = "ZIR", name = "Zirkular", nextNumber = 10, createdAt = 10)
    private val restricted = Project(
        id = "p_and",
        key = "AND",
        name = "Android app",
        nextNumber = 10,
        createdAt = 11,
        agentAccess = AgentAccess.SELECTED,
        agents = listOf(tenex.id, pixel.id, revoked.id),
    )
    private val personal = Project(
        id = "p_me",
        key = "ADA",
        name = "Ada's notes",
        nextNumber = 1,
        createdAt = 12,
        ownerId = ada.id,
    )

    private fun replica(issues: List<Issue> = emptyList()) = Replica(
        members = listOf(ada, bob, tenex, pixel, moss, revoked).associateBy { it.id },
        projects = listOf(shared, restricted, personal).associateBy { it.id },
        issues = issues.associateBy { it.key },
    )

    @Test
    fun defaultsAndPermissionsMatchWeb() {
        assertTrue(isOpenToAllAgents(shared))
        assertFalse(isOpenToAllAgents(restricted))
        assertFalse(isOpenToAllAgents(personal))

        assertTrue(choosesAgents(shared, ada))
        assertTrue(choosesAgents(shared, bob))
        assertFalse(choosesAgents(shared, tenex))
        assertTrue(choosesAgents(personal, ada))
        assertFalse(choosesAgents(personal, bob))
    }

    @Test
    fun pickerSelectionShowsAllAndEveryAgentWhenOpen() {
        val r = replica()
        assertEquals(listOf(ALL_AGENTS_ROW, tenex.id, pixel.id, moss.id), pickerSelection(r, shared))
        assertEquals(listOf(tenex.id, pixel.id, revoked.id), pickerSelection(r, restricted))
        assertEquals(listOf(tenex, pixel), listedAgents(r, restricted))
    }

    @Test
    fun untickingAllAgentsSwitchesToSelectedWithoutRemovingCurrentAgents() {
        val r = replica()
        val plan = planAgentPick(r, shared, ALL_AGENTS_ROW)
        assertEquals(AgentAccess.SELECTED, plan.access)
        assertEquals(listOf(tenex.id, pixel.id, moss.id), plan.agents)
        assertEquals(ProjectPatch(agentAccess = AgentAccess.SELECTED, agents = listOf(tenex.id, pixel.id, moss.id)), plan.body)
        assertEquals(ProjectPatch(agentAccess = AgentAccess.ALL), plan.undo)
        assertTrue(plan.lost.isEmpty())
        assertEquals("New agents will not see Zirkular", agentPickMessage(r, shared, plan))
    }

    @Test
    fun tickingAllAgentsReopensAndUndoRestoresPreviousList() {
        val r = replica()
        val plan = planAgentPick(r, restricted, ALL_AGENTS_ROW)
        assertEquals(AgentAccess.ALL, plan.access)
        assertEquals(ProjectPatch(agentAccess = AgentAccess.ALL), plan.body)
        assertEquals(ProjectPatch(agentAccess = AgentAccess.SELECTED, agents = listOf(tenex.id, pixel.id)), plan.undo)
        assertEquals(listOf(moss), plan.gained)
        assertEquals("Every agent can use Android app", agentPickMessage(r, restricted, plan))
    }

    @Test
    fun untickingOneAgentFromOpenProjectSendsRemoveAndUndoReopens() {
        val r = replica()
        val plan = planAgentPick(r, shared, pixel.id)
        assertEquals(AgentAccess.SELECTED, plan.access)
        assertEquals(listOf(tenex.id, moss.id), plan.agents)
        assertEquals(ProjectPatch(remove = listOf(pixel.id)), plan.body)
        assertEquals(ProjectPatch(agentAccess = AgentAccess.ALL), plan.undo)
        assertEquals(listOf(pixel), plan.lost)
        assertEquals("Pixel can no longer use Zirkular", agentPickMessage(r, shared, plan))
    }

    @Test
    fun togglingAgentInRestrictedProjectSendsInviteAndRemoveWithLostWorkSummary() {
        val i1 = Issue(
            key = "AND-1", projectId = restricted.id, number = 1, title = "One",
            status = IssueStatus.InProgress.wire, assigneeId = tenex.id, rank = "a0",
            creatorId = ada.id, createdAt = 1, updatedAt = 1,
            claim = Claim(member = tenex.id, session = "s1", expiresAt = 9999, renewedAt = 100),
        )
        val i2 = Issue(
            key = "AND-2", projectId = restricted.id, number = 2, title = "Two",
            status = IssueStatus.Todo.wire, assigneeId = ada.id, rank = "a1",
            creatorId = ada.id, createdAt = 1, updatedAt = 1,
            claim = Claim(member = tenex.id, session = "s1", expiresAt = 9999, renewedAt = 100),
        )
        val r = replica(listOf(i1, i2))

        val removePlan = planAgentPick(r, restricted, tenex.id)
        assertEquals(ProjectPatch(remove = listOf(tenex.id)), removePlan.body)
        assertEquals(ProjectPatch(invite = listOf(tenex.id)), removePlan.undo)
        assertEquals(
            "Tenex can no longer use Android app. AND-1 unassigned, AND-2 released",
            agentPickMessage(r, restricted, removePlan),
        )

        fun asked(id: String, from: String, state: String = AgentRequest.PENDING, issueKey: String = "AND-1") =
            AgentRequest(id = id, issueKey = issueKey, from = from, to = ada.id, title = id, state = state, createdAt = 1)
        fun toast(vararg requests: AgentRequest) =
            agentPickMessage(r.copy(requests = requests.associateBy { it.id }), restricted, removePlan)
        val others = arrayOf(asked("q2", tenex.id, AgentRequest.ANSWERED), asked("q3", pixel.id), asked("q4", tenex.id, issueKey = "ZIR-1"))
        assertEquals(
            "Tenex can no longer use Android app. AND-1 unassigned, AND-2 released, 1 question withdrawn",
            toast(asked("q1", tenex.id), *others),
        )
        assertEquals(
            "Tenex can no longer use Android app. AND-1 unassigned, AND-2 released, 2 questions withdrawn",
            toast(asked("q1", tenex.id), asked("q5", tenex.id, issueKey = "AND-2"), *others),
        )

        val invitePlan = planAgentPick(r, restricted, moss.id)
        assertEquals(ProjectPatch(invite = listOf(moss.id)), invitePlan.body)
        assertEquals(ProjectPatch(remove = listOf(moss.id)), invitePlan.undo)
        assertEquals("Moss can use Android app", agentPickMessage(r, restricted, invitePlan))
    }
}

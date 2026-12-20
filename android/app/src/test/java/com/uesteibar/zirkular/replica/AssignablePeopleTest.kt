package com.uesteibar.zirkular.replica

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssignablePeopleTest {
    private fun project(id: String, owner: String? = null, access: String? = null, agents: List<String>? = null) =
        Project(id = id, key = id.uppercase(), name = id, nextNumber = 1, createdAt = 0, ownerId = owner, agentAccess = access, agents = agents)

    private val r = Replica.EMPTY.copy(
        members = listOf(
            newMember("ana", HUMAN), newMember("dan", HUMAN),
            newMember("tenex", AGENT), newMember("moss", AGENT), newMember("scout", AGENT), newMember("gone", AGENT, revoked = true),
        ).mapIndexed { i, m -> m.copy(createdAt = i + 1L) }.associateBy { it.id },
        projects = listOf(
            project("ops", access = AgentAccess.ALL),
            project("lab", access = AgentAccess.SELECTED, agents = listOf("moss", "gone")),
            project("mine", owner = "ana", access = AgentAccess.SELECTED, agents = listOf("tenex")),
            project("open", owner = "ana", access = AgentAccess.ALL),
        ).associateBy { it.id },
    )

    private fun ids(members: List<com.uesteibar.zirkular.api.Member>?) = members?.map { it.id }

    @Test
    fun `an issue goes to every human and only the agents that can use its project`() {
        assertNull(assignablePeople(r, "ops"))
        assertEquals(listOf("ana", "dan", "moss"), ids(assignablePeople(r, "lab")))
        assertEquals(listOf("ana", "tenex"), ids(assignablePeople(r, "mine")))
        assertEquals(listOf("ana", "tenex", "moss", "scout"), ids(assignablePeople(r, "open")))
    }
}

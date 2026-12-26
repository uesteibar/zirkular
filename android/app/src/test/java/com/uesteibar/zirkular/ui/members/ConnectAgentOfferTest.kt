package com.uesteibar.zirkular.ui.members

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.AGENT
import com.uesteibar.zirkular.replica.HUMAN
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.newMember
import com.uesteibar.zirkular.replica.newProject
import com.uesteibar.zirkular.ui.shell.Person
import com.uesteibar.zirkular.ui.shell.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val ME = "me"

class ConnectAgentOfferTest {
    private val person = Person(ME, owner = false)
    private val agent: Member = newMember("lark", AGENT).copy(name = "Lark", connectedBy = ME)

    private fun replica(vararg projects: Project) = Replica(
        members = listOf(newMember(ME, HUMAN), agent).associateBy { it.id },
        projects = projects.associateBy { it.id },
    )

    @Test
    fun `the agent that joined is one that was not there, once who was there is known`() {
        val members = listOf(newMember(ME, HUMAN), agent, newMember("gone", AGENT, revoked = true)).associateBy { it.id }
        assertNull("the replica is not caught up yet", newAgent(members, known = null))
        assertEquals(agent, newAgent(members, known = listOf(ME)))
        assertNull(newAgent(members, known = listOf(ME, "lark")))
    }

    @Test
    fun `it offers a shared project while the agent can use none`() {
        val says = joinedSays(replica(newProject("p", ownerId = ME)), person, agent, "Acme", writing = false)
        assertEquals(
            JoinedSays("Lark is connected", "It does not see your personal project. Create one to share with it.", Step.Project, "New project"),
            says,
        )
    }

    @Test
    fun `it offers the first issue once a shared project takes the agent`() {
        val says = joinedSays(replica(newProject("web")), person, agent, "Acme", writing = false)
        assertEquals(JoinedSays("Lark is connected", "Give it an issue to start with.", Step.Issue, "New issue"), says)
    }

    @Test
    fun `over a New issue being written it offers nothing and names the workspace`() {
        val says = joinedSays(replica(newProject("web")), person, agent, "Acme", writing = true)
        assertEquals(JoinedSays("Lark is connected to Acme", "It reads its feed from now on."), says)
    }

    @Test
    fun `the sheet names the workspace the agent joins when there are several`() {
        assertEquals("Connect an agent", connectTitle("Acme", several = false))
        assertEquals("Connect an agent to Acme", connectTitle("Acme", several = true))
    }
}

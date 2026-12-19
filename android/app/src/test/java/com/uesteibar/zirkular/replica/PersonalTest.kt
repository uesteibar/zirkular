package com.uesteibar.zirkular.replica

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of web/src/replica/personal.test.ts. */
class PersonalTest {
    private fun project(id: String, createdAt: Long = 0, ownerId: String? = null, agents: List<String>? = null) =
        Project(id = id, key = id.uppercase(), name = id, nextNumber = 1, createdAt = createdAt, ownerId = ownerId, agents = agents)

    private fun world(sharedAt: Long = 0, mineAt: Long = 0) = Replica(
        members = listOf(
            newMember("ana", HUMAN),
            newMember("dan", HUMAN),
            newMember("forge", AGENT),
            newMember("atlas", AGENT),
            newMember("gone", AGENT, revoked = true),
        ).associateBy { it.id },
        projects = mapOf(
            "shared" to project("shared", createdAt = sharedAt),
            "mine" to project("mine", createdAt = mineAt, ownerId = "ana", agents = listOf("forge", "gone")),
        ),
    )

    @Test
    fun `tells a personal project from a shared one`() {
        val r = world()
        assertTrue(isPersonal(r.projects["mine"]))
        assertFalse(isPersonal(r.projects["shared"]))
        assertFalse(isPersonal(null))
    }

    @Test
    fun `finds the project of the person signed in, not one they were let into`() {
        val r = world()
        assertEquals("mine", personalProject(r.projects, "ana")?.id)
        assertNull(personalProject(r.projects, "forge"))
    }

    @Test
    fun `lists the person's own project ahead of the shared ones, whenever it was made`() {
        val r = world(sharedAt = 1, mineAt = 9)
        assertEquals(listOf("mine", "shared"), projectsPersonalFirst(r, "ana").map { it.id })
    }
}

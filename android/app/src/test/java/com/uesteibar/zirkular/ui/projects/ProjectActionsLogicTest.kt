package com.uesteibar.zirkular.ui.projects

import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.uesteibar.zirkular.replica.newRecurrence

class ProjectActionsLogicTest {
    private val human = Member(
        id = "u1",
        kind = "human",
        name = "Ada Lovelace",
        short = "Ada",
        avatar = "AL",
        role = "Member",
        createdAt = 1,
    )
    private val agent = Member(
        id = "a1",
        kind = Member.KIND_AGENT,
        name = "Lark",
        short = "Lark",
        avatar = "LK",
        role = "Agent",
        createdAt = 2,
    )
    private val shared = Project(id = "p1", key = "OPS", name = "Ops", nextNumber = 1, createdAt = 10)
    private val personal = Project(id = "p_me", key = "ADA", name = "Ada's", nextNumber = 1, createdAt = 5, ownerId = "u1")

    private fun issue(key: String, projectId: String, epicId: String? = null, status: String = "todo") = Issue(
        key = key,
        projectId = projectId,
        number = 1,
        epicId = epicId,
        title = key,
        status = status,
        rank = "a0",
        creatorId = "u1",
        createdAt = 1,
        updatedAt = 1,
    )

    @Test
    fun sharedProjectMenuOffersIconAgentAccessAndDeleteToHuman() {
        val replica = Replica(
            members = mapOf(human.id to human, agent.id to agent),
            projects = mapOf(shared.id to shared),
        )
        val humanLabels = projectMenuEntries(replica, shared, human).map { it.label }
        assertEquals(listOf("Rename", "Change icon…", "Agent access", "New epic", "Recurring (0)", "Delete project…"), humanLabels)

        val agentLabels = projectMenuEntries(replica, shared, agent).map { it.label }
        assertEquals(listOf("Rename", "Change icon…", "New epic", "Recurring (0)", "Delete project…"), agentLabels)
    }

    @Test
    fun sharedProjectOffersTransferOnlyWhenThereIsSomewhereToTakeIt() {
        fun actions(project: Project, canTransfer: Boolean) =
            projectMenuEntries(Replica(), project, human, canTransfer).map { it.action }

        assertEquals(listOf(ProjectMenuAction.Transfer, ProjectMenuAction.Delete), actions(shared, canTransfer = true).takeLast(2))
        assertFalse(ProjectMenuAction.Transfer in actions(shared, canTransfer = false))
        assertFalse(ProjectMenuAction.Transfer in actions(personal, canTransfer = true))
    }

    @Test
    fun personalProjectMenuOmitsChangeIconAndDelete() {
        val replica = Replica(
            members = mapOf(human.id to human),
            projects = mapOf(personal.id to personal),
        )
        val labels = projectMenuEntries(replica, personal, human).map { it.label }
        assertEquals(listOf("Rename", "Agent access", "New epic", "Recurring (0)"), labels)
        assertFalse("Change icon…" in labels)
        assertFalse("Delete project…" in labels)
    }

    @Test
    fun projectMenuShowsArchivedEpicsWithCountOnlyWhenPresent() {
        val activeEpic = Epic(id = "e1", projectId = shared.id, name = "Active", createdAt = 1, archived = false)
        val archivedEpic = Epic(id = "e2", projectId = shared.id, name = "Old", createdAt = 2, archived = true)

        val withoutArchived = Replica(projects = mapOf(shared.id to shared), epics = mapOf(activeEpic.id to activeEpic))
        assertFalse(projectMenuEntries(withoutArchived, shared, human).any { it.action == ProjectMenuAction.ArchivedEpics })

        val withArchived = Replica(
            projects = mapOf(shared.id to shared),
            epics = mapOf(activeEpic.id to activeEpic, archivedEpic.id to archivedEpic),
        )
        val item = projectMenuEntries(withArchived, shared, human).first { it.action == ProjectMenuAction.ArchivedEpics }
        assertEquals("Archived epics (1)", item.label)
    }

    @Test
    fun projectMenuCountsItsRecurringIssuesEvenAtZero() {
        val replica = Replica(
            projects = mapOf(shared.id to shared),
            recurrences = mapOf("r1" to newRecurrence("r1", shared.id), "r2" to newRecurrence("r2", "elsewhere")),
        )
        val item = projectMenuEntries(replica, shared, human).first { it.action == ProjectMenuAction.Recurring }
        assertEquals("Recurring (1)", item.label)
        assertFalse(item.requiresWrite)
    }

    @Test
    fun epicMenuTogglesArchiveLabel() {
        val open = Epic(id = "e1", projectId = shared.id, name = "V1", createdAt = 1, archived = false)
        val archived = open.copy(archived = true)
        assertTrue("Archive epic" in epicMenuEntries(open).map { it.label })
        assertTrue("Unarchive epic" in epicMenuEntries(archived).map { it.label })
    }

    @Test
    fun deleteConfirmMessagesMatchWebCopy() {
        assertEquals(
            "OPS has no issues. The key OPS cannot be used again.",
            deleteProjectMessage(shared, 0),
        )
        assertEquals(
            "OPS and its 1 issue will be deleted, with their comments and requests. The key OPS cannot be used again.",
            deleteProjectMessage(shared, 1),
        )
        assertEquals(
            "OPS and its 3 issues will be deleted, with their comments and requests. The key OPS cannot be used again.",
            deleteProjectMessage(shared, 3),
        )
        assertEquals(
            "Its 1 issue stays in Ops without an epic.",
            deleteEpicMessage("Ops", 1),
        )
        assertEquals(
            "Its 4 issues stay in Ops without an epic.",
            deleteEpicMessage("Ops", 4),
        )
    }

    @Test
    fun projectAndEpicCountsExcludeFinishedFromOpen() {
        val eShared = Epic(id = "es", projectId = shared.id, name = "Shared old", createdAt = 2, archived = true)
        val replica = Replica(
            projects = mapOf(shared.id to shared, personal.id to personal),
            epics = mapOf(eShared.id to eShared),
            issues = mapOf("OPS-1" to issue("OPS-1", shared.id, eShared.id, "done"), "OPS-2" to issue("OPS-2", shared.id, null, "todo")),
        )
        assertEquals(1, projectOpenCount(replica, shared.id))
        assertEquals(2, projectIssueCount(replica, shared.id))
        assertEquals(1, epicIssueCount(replica, eShared.id))
    }

    @Test
    fun navigationPlacesDoNotIncludeGlobalArchivedEpics() {
        val routes = com.uesteibar.zirkular.ui.shell.Place.entries.map { it.route }
        assertFalse("archived-epics" in routes)
    }
}

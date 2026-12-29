package com.uesteibar.zirkular.ui.projects

import kotlinx.coroutines.async
import com.uesteibar.zirkular.api.EpicPatch
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.api.ProjectPatch
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.projectEpics
import com.uesteibar.zirkular.replica.projectRecurrences
import com.uesteibar.zirkular.replica.choosesAgents
import com.uesteibar.zirkular.replica.isPersonal
import com.uesteibar.zirkular.replica.projectIssues
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.icons.ZkIcons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private val FINISHED_STATUSES = setOf(IssueStatus.Done.wire, IssueStatus.Canceled.wire)

/** Items offered by a project's `⋯` menu, matching `web/src/shell/projectMenu.tsx` and `personalProject.tsx`. */
enum class ProjectMenuAction {
    Rename,
    ChangeIcon,
    AgentAccess,
    Epics,
    Recurring,
    Transfer,
    Delete,
}

data class ProjectMenuEntry(
    val action: ProjectMenuAction,
    val label: String,
    val requiresWrite: Boolean,
    val destructive: Boolean = false,
)

/** Items offered by an epic's `⋯` menu, matching `web/src/shell/EpicUi.tsx`. */
enum class EpicMenuAction {
    ShowOnly,
    Rename,
    EditDescription,
    ToggleArchive,
    Delete,
}

data class EpicMenuEntry(
    val action: EpicMenuAction,
    val label: String,
    val destructive: Boolean = false,
    val requiresWrite: Boolean = true,
)

/** [canTransfer]: there is another workspace to take a project to ([transferTargets]). */
fun projectMenuEntries(replica: Replica, project: Project, me: Member?, canTransfer: Boolean = false): List<ProjectMenuEntry> {
    val personal = isPersonal(project)
    return buildList {
        add(ProjectMenuEntry(ProjectMenuAction.Rename, "Rename", requiresWrite = true))
        if (!personal) {
            add(ProjectMenuEntry(ProjectMenuAction.ChangeIcon, "Change icon…", requiresWrite = true))
        }
        if (choosesAgents(project, me)) {
            add(ProjectMenuEntry(ProjectMenuAction.AgentAccess, "Agent access", requiresWrite = false))
        }
        // Both are shown at 0 too, so a member finds where epics and recurring issues live.
        add(ProjectMenuEntry(ProjectMenuAction.Epics, "Epics (${projectEpics(replica, project.id).size})", requiresWrite = false))
        add(ProjectMenuEntry(ProjectMenuAction.Recurring, "Recurring (${projectRecurrences(replica, project.id).size})", requiresWrite = false))
        if (!personal && canTransfer) {
            add(ProjectMenuEntry(ProjectMenuAction.Transfer, "Transfer to workspace…", requiresWrite = true))
        }
        if (!personal) {
            add(ProjectMenuEntry(ProjectMenuAction.Delete, "Delete project…", requiresWrite = true, destructive = true))
        }
    }
}

/** [inAList]: the menu is on the epic's group in a list of issues, which can be narrowed to it. */
fun epicMenuEntries(epic: Epic, inAList: Boolean = false): List<EpicMenuEntry> = listOfNotNull(
    EpicMenuEntry(EpicMenuAction.ShowOnly, "Show only this epic", requiresWrite = false).takeIf { inAList },
    EpicMenuEntry(EpicMenuAction.Rename, "Rename"),
    EpicMenuEntry(EpicMenuAction.EditDescription, "Edit description"),
    EpicMenuEntry(
        EpicMenuAction.ToggleArchive,
        if (epic.archived) "Unarchive epic" else "Archive epic",
    ),
    EpicMenuEntry(EpicMenuAction.Delete, "Delete epic…", destructive = true),
)

fun projectIssueCount(replica: Replica, projectId: String): Int =
    projectIssues(replica, projectId).size

fun projectOpenCount(replica: Replica, projectId: String): Int =
    projectIssues(replica, projectId).count { it.status !in FINISHED_STATUSES }

fun epicIssueCount(replica: Replica, epicId: String): Int =
    replica.issues.values.count { it.epicId == epicId }

fun deleteProjectMessage(project: Project, issueCount: Int): String {
    val head = if (issueCount == 0) {
        "${project.key} has no issues."
    } else {
        val noun = if (issueCount == 1) "issue" else "issues"
        "${project.key} and its $issueCount $noun will be deleted, with their comments and requests."
    }
    return "$head The key ${project.key} cannot be used again."
}

fun deleteEpicMessage(projectName: String?, issueCount: Int): String {
    val verb = if (issueCount == 1) "issue stays" else "issues stay"
    val target = projectName ?: "the project"
    return "Its $issueCount $verb in $target without an epic."
}

/** The server's limit, in Unicode characters of the trimmed Markdown (`MAX_EPIC_DESCRIPTION_CHARS`). */
private const val EPIC_DESCRIPTION_MAX = 1_000

/** What the server would answer to this description, in its words, or null when it takes it. */
fun descriptionRefusal(markdown: String): String? {
    val text = markdown.trim()
    if (text.codePointCount(0, text.length) <= EPIC_DESCRIPTION_MAX) return null
    return "description must have at most $EPIC_DESCRIPTION_MAX characters"
}

/**
 * Optimistic project and epic mutations with real inverse Undo writes.
 * Uses a shell-scoped [scope] so Undo outlives screens popped after delete.
 */
class ProjectActions(
    private val writes: ReplicaWrites,
    /** Where refusals and Undo show. A sheet that covers the page shows it too. */
    val toastState: ZkToastState,
    private val scope: CoroutineScope,
) {
    fun createProject(
        name: String,
        key: String,
        onCreated: (Project) -> Unit,
        onRefused: (String) -> Unit,
    ) {
        scope.launch {
            when (val res = writes.createProject(name.trim(), key)) {
                is WriteResult.Ok -> {
                    toastState.show("${res.value.key} created", icon = ZkIcons.Check)
                    onCreated(res.value)
                }
                is WriteResult.Refused -> onRefused(res.message)
            }
        }
    }

    fun renameProject(project: Project, newName: String) {
        val next = newName.trim()
        if (next.isEmpty() || next == project.name) return
        scope.launch {
            val res = writes.updateProject(project.id, ProjectPatch(name = next))
            if (res is WriteResult.Refused) toastState.show(res.message, icon = ZkIcons.X)
        }
    }

    fun setProjectIcon(project: Project, iconName: String) {
        val wire = if (iconName == DEFAULT_PROJECT_ICON) "" else iconName
        if (wire == project.icon.orEmpty()) return
        scope.launch {
            val res = writes.updateProject(project.id, ProjectPatch(icon = wire))
            if (res is WriteResult.Refused) toastState.show(res.message, icon = ZkIcons.X)
        }
    }

    /** Deletes immediately and offers a real `restoreProject` Undo write. */
    fun deleteProject(project: Project, onAfterStart: () -> Unit = {}) {
        val deleting = scope.async {
            val res = writes.deleteProject(project.id)
            if (res is WriteResult.Refused) toastState.show(res.message, icon = ZkIcons.X)
            res !is WriteResult.Refused
        }
        onAfterStart()
        val withdraw = toastState.show(
            message = "${project.key} deleted",
            actionLabel = "Undo",
            icon = ZkIcons.Trash2,
            onAction = {
                scope.launch {
                    val restored = writes.restoreProject(project.id)
                    if (restored is WriteResult.Refused) toastState.show(restored.message, icon = ZkIcons.X)
                }
            },
        )
        scope.launch { if (!deleting.await()) withdraw() }
    }

    /** Whether the server takes this description. One that is too long says so and is not to be sent. */
    fun takesDescription(markdown: String): Boolean {
        val refusal = descriptionRefusal(markdown) ?: return true
        toastState.show(refusal, icon = ZkIcons.X)
        return false
    }

    fun createEpic(
        projectId: String,
        name: String,
        description: String,
        sendKey: String,
        onCreated: (Epic) -> Unit,
        onRefused: (String) -> Unit,
    ) {
        scope.launch {
            val desc = description.trim().ifEmpty { null }
            when (val res = writes.createEpic(projectId, name.trim(), desc, sendKey)) {
                is WriteResult.Ok -> onCreated(res.value)
                is WriteResult.Refused -> onRefused(res.message)
            }
        }
    }

    fun renameEpic(epic: Epic, newName: String) {
        val next = newName.trim()
        if (next.isEmpty() || next == epic.name) return
        scope.launch {
            val res = writes.updateEpic(epic.id, EpicPatch(name = next))
            if (res is WriteResult.Refused) toastState.show(res.message, icon = ZkIcons.X)
        }
    }

    fun describeEpic(epic: Epic, newDescription: String) {
        val next = newDescription.trim()
        if (next == epic.description) return
        scope.launch {
            val res = writes.updateEpic(epic.id, EpicPatch(description = next))
            if (res is WriteResult.Refused) toastState.show(res.message, icon = ZkIcons.X)
        }
    }

    /** Archives or unarchives immediately; Undo sends the opposite PATCH. */
    fun toggleEpicArchived(epic: Epic) {
        val target = !epic.archived
        val first = scope.async {
            val res = writes.updateEpic(epic.id, EpicPatch(archived = target))
            if (res is WriteResult.Refused) toastState.show(res.message, icon = ZkIcons.X)
            res !is WriteResult.Refused
        }
        val withdraw = toastState.show(
            message = if (target) "Epic archived" else "Epic unarchived",
            actionLabel = "Undo",
            icon = if (target) ZkIcons.Archive else ZkIcons.ArchiveRestore,
            onAction = {
                scope.launch {
                    val undone = writes.updateEpic(epic.id, EpicPatch(archived = !target))
                    if (undone is WriteResult.Refused) toastState.show(undone.message, icon = ZkIcons.X)
                }
            },
        )
        scope.launch { if (!first.await()) withdraw() }
    }

    /** Deletes immediately and offers a real `restoreEpic` Undo write. */
    fun deleteEpic(epic: Epic) {
        val deleting = scope.async {
            val res = writes.deleteEpic(epic.id)
            if (res is WriteResult.Refused) toastState.show(res.message, icon = ZkIcons.X)
            res !is WriteResult.Refused
        }
        val withdraw = toastState.show(
            message = "Epic deleted",
            actionLabel = "Undo",
            icon = ZkIcons.Trash2,
            onAction = {
                scope.launch {
                    val restored = writes.restoreEpic(epic.id)
                    if (restored is WriteResult.Refused) toastState.show(restored.message, icon = ZkIcons.X)
                }
            },
        )
        scope.launch { if (!deleting.await()) withdraw() }
    }
}

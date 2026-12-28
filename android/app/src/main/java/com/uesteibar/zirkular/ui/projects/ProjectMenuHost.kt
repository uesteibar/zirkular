package com.uesteibar.zirkular.ui.projects

import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkIcons

private const val MENU_DISABLED_ALPHA = 0.4f
private const val PROJECT_NAME_MAX = 80
private const val EPIC_NAME_MAX_LEN = 80
private const val EPIC_DESC_MAX_LEN = 200

/**
 * Shared overlay state for project & epic management actions (used on both [ProjectsScreen] and
 * [com.uesteibar.zirkular.ui.lists.ProjectScreen]).
 */
@Stable
class ProjectManagementState {
    var renamingProjectId by mutableStateOf<String?>(null)
    var pickingIconProjectId by mutableStateOf<String?>(null)
    var deletingProjectId by mutableStateOf<String?>(null)
    var creatingEpicProjectId by mutableStateOf<String?>(null)
    var renamingEpicId by mutableStateOf<String?>(null)
    var describingEpicId by mutableStateOf<String?>(null)
    var deletingEpicId by mutableStateOf<String?>(null)

    fun startDeleteEpic(replica: Replica, epic: Epic, actions: ProjectActions) {
        if (epicIssueCount(replica, epic.id) == 0) {
            actions.deleteEpic(epic)
        } else {
            deletingEpicId = epic.id
        }
    }
}

@Composable
fun rememberProjectManagementState(): ProjectManagementState =
    rememberSaveable(saver = PROJECT_MANAGEMENT_SAVER) { ProjectManagementState() }

/** Which of the management sheets is open survives process death; each sheet keeps what was typed in it. */
private val PROJECT_MANAGEMENT_SAVER = listSaver<ProjectManagementState, String?>(
    save = {
        listOf(
            it.renamingProjectId, it.pickingIconProjectId, it.deletingProjectId, it.creatingEpicProjectId,
            it.renamingEpicId, it.describingEpicId, it.deletingEpicId,
        )
    },
    restore = { saved ->
        ProjectManagementState().apply {
            renamingProjectId = saved[0]
            pickingIconProjectId = saved[1]
            deletingProjectId = saved[2]
            creatingEpicProjectId = saved[3]
            renamingEpicId = saved[4]
            describingEpicId = saved[5]
            deletingEpicId = saved[6]
        }
    },
)

/**
 * Whether the icon picker was left open on [pickedId]. No projects means the replica is not back yet, which
 * is not a closed picker: after a restore the search text must outlast it. A deleted project closes it.
 */
internal fun iconPickerOpen(pickedId: String?, projects: Map<String, Project>): Boolean =
    pickedId != null && (projects.isEmpty() || pickedId in projects)

/**
 * Popover `⋯` menu for a project (`web/src/shell/projectMenu.tsx` + `personalProject.tsx`).
 */
@Composable
fun ProjectMenuPopover(
    expanded: Boolean,
    onDismiss: () -> Unit,
    replica: Replica,
    project: Project,
    me: Member?,
    writeRefusedReason: String?,
    canTransfer: Boolean,
    onAction: (ProjectMenuAction) -> Unit,
    /** The items of the view that is open on the project's page, above the project's own. */
    above: (@Composable () -> Unit)? = null,
) {
    val entries = remember(replica, project, me, canTransfer) { projectMenuEntries(replica, project, me, canTransfer) }
    val canWrite = writeRefusedReason == null
    ZkPopoverMenu(expanded = expanded, onDismiss = onDismiss) {
        if (writeRefusedReason != null) {
            ZkWriteDisabledNote(
                reason = writeRefusedReason,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        above?.let {
            it()
            ZkPopoverDivider()
        }
        entries.forEach { entry ->
            if (entry.destructive) ZkPopoverDivider()
            val enabled = canWrite || !entry.requiresWrite
            ZkPopoverItem(
                label = entry.label,
                icon = projectMenuIcon(entry.action),
                strong = entry.destructive,
                modifier = if (enabled) Modifier else Modifier.alpha(MENU_DISABLED_ALPHA),
                onClick = {
                    if (!enabled) return@ZkPopoverItem
                    onDismiss()
                    onAction(entry.action)
                },
            )
        }
    }
}

/**
 * Popover `⋯` menu for an epic (`web/src/shell/EpicUi.tsx`).
 */
@Composable
fun EpicMenuPopover(
    expanded: Boolean,
    onDismiss: () -> Unit,
    epic: Epic,
    inAList: Boolean,
    writeRefusedReason: String?,
    onAction: (EpicMenuAction) -> Unit,
) {
    val entries = remember(epic, inAList) { epicMenuEntries(epic, inAList) }
    ZkPopoverMenu(expanded = expanded, onDismiss = onDismiss) {
        if (writeRefusedReason != null) {
            ZkWriteDisabledNote(
                reason = writeRefusedReason,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        entries.forEach { entry ->
            if (entry.destructive) ZkPopoverDivider()
            val enabled = writeRefusedReason == null || !entry.requiresWrite
            ZkPopoverItem(
                label = entry.label,
                icon = epicMenuIcon(entry.action, epic.archived),
                strong = entry.destructive,
                modifier = if (enabled) Modifier else Modifier.alpha(MENU_DISABLED_ALPHA),
                onClick = {
                    if (!enabled) return@ZkPopoverItem
                    onDismiss()
                    onAction(entry.action)
                },
            )
        }
    }
}

/**
 * Renders all dialogs & pickers driven by [ProjectManagementState].
 */
@Composable
fun ProjectManagementOverlays(
    state: ProjectManagementState,
    replica: Replica,
    writeRefusedReason: String?,
    actions: ProjectActions,
    onProjectDeleted: (Project) -> Unit = {},
    onEpicCreated: (Epic) -> Unit = {},
) {
    val renameProject = state.renamingProjectId?.let { replica.projects[it] }
    TextEditCardSheet(
        visible = renameProject != null,
        title = "Rename project",
        fieldLabel = "Project name",
        initialValue = renameProject?.name.orEmpty(),
        placeholder = "Project name",
        required = true,
        maxLength = PROJECT_NAME_MAX,
        writeRefusedReason = writeRefusedReason,
        onSave = { next -> renameProject?.let { actions.renameProject(it, next) } },
        onDismiss = { state.renamingProjectId = null },
    )

    val iconProject = state.pickingIconProjectId?.let { replica.projects[it] }
    ProjectIconPicker(
        visible = iconProject != null,
        open = iconPickerOpen(state.pickingIconProjectId, replica.projects),
        project = iconProject,
        writeRefusedReason = writeRefusedReason,
        onPick = { iconName -> iconProject?.let { actions.setProjectIcon(it, iconName) } },
        onDismiss = { state.pickingIconProjectId = null },
    )

    val deleteProject = state.deletingProjectId?.let { replica.projects[it] }
    DeleteProjectConfirmSheet(
        project = deleteProject,
        issueCount = deleteProject?.let { projectIssueCount(replica, it.id) } ?: 0,
        onConfirm = { project ->
            state.deletingProjectId = null
            actions.deleteProject(project) { onProjectDeleted(project) }
        },
        onDismiss = { state.deletingProjectId = null },
    )

    val epicProject = state.creatingEpicProjectId?.let { replica.projects[it] }
    NewEpicSheet(
        visible = epicProject != null,
        project = epicProject,
        writeRefusedReason = writeRefusedReason,
        actions = actions,
        onCreated = onEpicCreated,
        onDismiss = { state.creatingEpicProjectId = null },
    )

    val renameEpic = state.renamingEpicId?.let { replica.epics[it] }
    TextEditCardSheet(
        visible = renameEpic != null,
        title = "Rename epic",
        fieldLabel = "Epic name",
        initialValue = renameEpic?.name.orEmpty(),
        placeholder = "Epic name",
        required = true,
        maxLength = EPIC_NAME_MAX_LEN,
        writeRefusedReason = writeRefusedReason,
        onSave = { next -> renameEpic?.let { actions.renameEpic(it, next) } },
        onDismiss = { state.renamingEpicId = null },
    )

    val describeEpic = state.describingEpicId?.let { replica.epics[it] }
    TextEditCardSheet(
        visible = describeEpic != null,
        title = "Epic description",
        fieldLabel = "Description",
        initialValue = describeEpic?.description.orEmpty(),
        placeholder = "Description (optional)",
        required = false,
        maxLength = EPIC_DESC_MAX_LEN,
        writeRefusedReason = writeRefusedReason,
        onSave = { next -> describeEpic?.let { actions.describeEpic(it, next) } },
        onDismiss = { state.describingEpicId = null },
    )

    val deleteEpic = state.deletingEpicId?.let { replica.epics[it] }
    val deleteEpicProject = deleteEpic?.let { replica.projects[it.projectId] }
    DeleteEpicConfirmSheet(
        epic = deleteEpic,
        projectName = deleteEpicProject?.name,
        issueCount = deleteEpic?.let { epicIssueCount(replica, it.id) } ?: 0,
        onConfirm = { epic ->
            state.deletingEpicId = null
            actions.deleteEpic(epic)
        },
        onDismiss = { state.deletingEpicId = null },
    )
}

private fun projectMenuIcon(action: ProjectMenuAction): ImageVector = when (action) {
    ProjectMenuAction.Rename -> ZkIcons.Pencil
    ProjectMenuAction.ChangeIcon -> ZkIcons.Shapes
    ProjectMenuAction.AgentAccess -> ZkIcons.Plug
    ProjectMenuAction.Epics -> ZkIcons.Layers
    ProjectMenuAction.Recurring -> ZkIcons.Repeat
    ProjectMenuAction.Transfer -> ZkIcons.ArrowRight
    ProjectMenuAction.Delete -> ZkIcons.Trash2
}

private fun epicMenuIcon(action: EpicMenuAction, archived: Boolean): ImageVector = when (action) {
    EpicMenuAction.ShowOnly -> ZkIcons.Funnel
    EpicMenuAction.Rename -> ZkIcons.Pencil
    EpicMenuAction.EditDescription -> ZkIcons.AlignLeft
    EpicMenuAction.ToggleArchive -> if (archived) ZkIcons.ArchiveRestore else ZkIcons.Archive
    EpicMenuAction.Delete -> ZkIcons.Trash2
}

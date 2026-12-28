package com.uesteibar.zirkular.ui.projects

import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.Clamp
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.markdown.Markdown
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

private const val MENU_DISABLED_ALPHA = 0.4f
private const val PROJECT_NAME_MAX = 80
private const val EPIC_NAME_MAX_LEN = 80
/** Longest an epic's description shows on its page before it is cut. */
private const val EPIC_DESCRIPTION_LINES = 4
/** The share of the screen's height it takes at most when it is open. The web keeps the same number. */
private const val EPIC_DESCRIPTION_SHARE = 0.3f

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

    fun startDeleteEpic(replica: Replica, epic: Epic, actions: ProjectActions, onDeleted: () -> Unit = {}) {
        if (epicIssueCount(replica, epic.id) == 0) {
            actions.deleteEpic(epic, onAfterStart = onDeleted)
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
    writeRefusedReason: String?,
    onAction: (EpicMenuAction) -> Unit,
) {
    val entries = remember(epic) { epicMenuEntries(epic) }
    val canWrite = writeRefusedReason == null
    ZkPopoverMenu(expanded = expanded, onDismiss = onDismiss) {
        if (writeRefusedReason != null) {
            ZkWriteDisabledNote(
                reason = writeRefusedReason,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        entries.forEach { entry ->
            if (entry.destructive) ZkPopoverDivider()
            ZkPopoverItem(
                label = entry.label,
                icon = epicMenuIcon(entry.action, epic.archived),
                strong = entry.destructive,
                modifier = if (canWrite) Modifier else Modifier.alpha(MENU_DISABLED_ALPHA),
                onClick = {
                    if (!canWrite) return@ZkPopoverItem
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
    credentials: Credentials?,
    writeRefusedReason: String?,
    actions: ProjectActions,
    onProjectDeleted: (Project) -> Unit = {},
    onEpicCreated: (Epic) -> Unit = {},
    onEpicDeleted: (Epic) -> Unit = {},
) {
    val renameProject = state.renamingProjectId?.let { replica.projects[it] }
    TextEditCardSheet(
        visible = renameProject != null,
        title = "Rename project",
        fieldLabel = "Project name",
        initialValue = renameProject?.name.orEmpty(),
        placeholder = "Project name",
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
        replica = replica,
        credentials = credentials,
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
        maxLength = EPIC_NAME_MAX_LEN,
        writeRefusedReason = writeRefusedReason,
        onSave = { next -> renameEpic?.let { actions.renameEpic(it, next) } },
        onDismiss = { state.renamingEpicId = null },
    )

    val describeEpic = state.describingEpicId?.let { replica.epics[it] }
    EpicDescriptionSheet(
        epic = describeEpic,
        replica = replica,
        credentials = credentials,
        writeRefusedReason = writeRefusedReason,
        actions = actions,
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
            actions.deleteEpic(epic) { onEpicDeleted(epic) }
        },
        onDismiss = { state.deletingEpicId = null },
    )
}

/**
 * Quiet archived banner and optional epic description shown on an epic page (`web/src/shell/EpicUi.tsx`).
 */
@Composable
fun EpicPageBanner(
    epic: Epic,
    replica: Replica,
    credentials: Credentials?,
    links: MarkdownLinks,
    writeRefusedReason: String?,
    onUnarchive: () -> Unit,
    onEditDescription: () -> Unit,
) {
    if (!epic.archived && epic.description.isBlank()) return
    val c = Zk.colors
    val canWrite = writeRefusedReason == null
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = ZkDimens.page)
            .padding(bottom = 8.dp),
    ) {
        if (epic.archived) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ZkText("Archived", style = Zk.type.secondary, color = c.t3)
                Spacer(Modifier.width(6.dp))
                ZkText("·", style = Zk.type.secondary, color = c.t4)
                Spacer(Modifier.width(6.dp))
                ZkText(
                    text = "Unarchive",
                    modifier = Modifier
                        .then(if (canWrite) Modifier else Modifier.alpha(MENU_DISABLED_ALPHA))
                        .clickable(enabled = canWrite, role = Role.Button, onClick = onUnarchive),
                    style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium),
                    color = c.t1,
                )
            }
            if (epic.description.isNotBlank()) Spacer(Modifier.height(4.dp))
        }
        if (epic.description.isNotBlank()) {
            val style = Zk.type.secondary.copy(color = c.t2)
            // Another epic's description starts cut again.
            key(epic.id) {
                // Open, it scrolls inside itself: the tabs and the issues under it stay on the screen.
                val tallest = (LocalConfiguration.current.screenHeightDp * EPIC_DESCRIPTION_SHARE).dp
                Clamp(EPIC_DESCRIPTION_LINES, lineHeight = style.lineHeight, openHeight = tallest) {
                    Box(Modifier.fillMaxWidth().clickable(enabled = canWrite, role = Role.Button, onClick = onEditDescription)) {
                        Markdown(epic.description, replica, credentials, links, style = style)
                    }
                }
            }
        }
    }
}

private fun projectMenuIcon(action: ProjectMenuAction): ImageVector = when (action) {
    ProjectMenuAction.Rename -> ZkIcons.Pencil
    ProjectMenuAction.ChangeIcon -> ZkIcons.Shapes
    ProjectMenuAction.AgentAccess -> ZkIcons.Plug
    ProjectMenuAction.NewEpic -> ZkIcons.Layers
    ProjectMenuAction.Recurring -> ZkIcons.Repeat
    ProjectMenuAction.ArchivedEpics -> ZkIcons.Archive
    ProjectMenuAction.Transfer -> ZkIcons.ArrowRight
    ProjectMenuAction.Delete -> ZkIcons.Trash2
}

private fun epicMenuIcon(action: EpicMenuAction, archived: Boolean): ImageVector = when (action) {
    EpicMenuAction.Rename -> ZkIcons.Pencil
    EpicMenuAction.EditDescription -> ZkIcons.AlignLeft
    EpicMenuAction.ToggleArchive -> if (archived) ZkIcons.ArchiveRestore else ZkIcons.Archive
    EpicMenuAction.Delete -> ZkIcons.Trash2
}

/**
 * Single attach point for `ProjectScreen`'s top-bar `⋯` menu (handles both project and epic views).
 */
@Composable
fun ProjectPageMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    replica: Replica,
    project: Project,
    epic: Epic?,
    me: Member?,
    writeRefusedReason: String?,
    mgmt: ProjectManagementState,
    actions: ProjectActions,
    onOpenProjectAgents: (String) -> Unit,
    onOpenArchivedEpics: (String) -> Unit,
    onOpenRecurring: (String) -> Unit,
    onTransferProject: ((String) -> Unit)?,
    onLeaveEpic: () -> Unit,
) {
    if (epic != null) {
        EpicMenuPopover(
            expanded = expanded,
            onDismiss = onDismiss,
            epic = epic,
            writeRefusedReason = writeRefusedReason,
            onAction = { action ->
                handleEpicMenuAction(action, epic, replica, mgmt, actions, onDeleted = onLeaveEpic)
            },
        )
    } else {
        ProjectMenuPopover(
            expanded = expanded,
            onDismiss = onDismiss,
            replica = replica,
            project = project,
            me = me,
            writeRefusedReason = writeRefusedReason,
            canTransfer = onTransferProject != null,
            onAction = { action ->
                handleProjectMenuAction(
                    action, project, mgmt, onOpenProjectAgents, onOpenArchivedEpics, onOpenRecurring, onTransferProject,
                )
            },
        )
    }
}

package com.uesteibar.zirkular.ui.projects

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.Member
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.epicProgress
import com.uesteibar.zirkular.replica.isPersonal
import com.uesteibar.zirkular.replica.personalProject
import com.uesteibar.zirkular.replica.projectEpics
import com.uesteibar.zirkular.replica.projectIssues
import com.uesteibar.zirkular.replica.projectsPersonalFirst
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkRow
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.shell.PillClearance
import com.uesteibar.zirkular.ui.shell.pillContentPadding
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Projects tab (`projects`): every project in the web's order (personal first, then shared by
 * creation), each with its ZIR-91 icon, open count, active epics, and `⋯` management menu.
 */
@Composable
fun ProjectsScreen(
    meId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    toastState: ZkToastState,
    writeScope: CoroutineScope,
    onOpenAllProjects: () -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenEpic: (projectId: String, epicId: String) -> Unit,
    onOpenProjectAgents: (String) -> Unit,
    onOpenArchivedEpics: (String) -> Unit,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val localScope = rememberCoroutineScope()
    val actions = remember(writes, toastState, writeScope) { ProjectActions(writes, toastState, writeScope) }
    val mgmt = rememberProjectManagementState()
    var newProjectOpen by rememberSaveable { mutableStateOf(false) }
    var openProjectMenuId by remember { mutableStateOf<String?>(null) }
    var openEpicMenuId by remember { mutableStateOf<String?>(null) }

    val view = state.view
    val me = view.members[meId]
    val writeRefused = state.writeRefusedReason

    Box(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        Column(Modifier.fillMaxSize()) {
            ZkTopBar(
                title = "Projects",
                actions = listOf(
                    ZkAction(ZkIcons.Plus, "New project") { newProjectOpen = true },
                ),
            )

            when {
                !state.ready && state.connection == ConnectionState.Offline -> {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ZkReplicaOfflineState(state = state, onRetry = { localScope.launch { replica.catchUp() } })
                    }
                    PillClearance()
                }
                !state.ready -> {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ZkSpinner()
                    }
                }
                else -> {
                    val ordered = remember(view, meId) { projectsPersonalFirst(view, meId) }
                    val personal = remember(view, meId) { personalProject(view.projects, meId) }
                    val shared = remember(ordered, personal) {
                        if (personal != null) ordered.filter { it.id != personal.id } else ordered
                    }

                    if (ordered.isEmpty()) {
                        ZkWriteDisabledNote(writeRefused, Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp))
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ZkEmptyState(
                                icon = ZkIcons.Box,
                                title = "No projects yet",
                                message = "Create a project to organize issues and epics.",
                                actionLabel = if (writeRefused == null) "New project" else null,
                                onAction = if (writeRefused == null) ({ newProjectOpen = true }) else null,
                            )
                        }
                        PillClearance()
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentPadding = pillContentPadding(top = 4.dp, extraBottom = 12.dp),
                        ) {
                            if (writeRefused != null) {
                                item(key = "offline-note") {
                                    ZkWriteDisabledNote(
                                        reason = writeRefused,
                                        modifier = Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp),
                                    )
                                }
                            }

                            item(key = "all-projects") {
                                val count = ordered.size
                                val countLabel = "$count ${if (count == 1) "project" else "projects"}"
                                ZkRow(
                                    title = "All projects",
                                    subtitle = countLabel,
                                    leading = { ZkIcon(ZkIcons.Kanban, tint = Zk.colors.t2, size = 20.dp) },
                                    trailing = { ZkIcon(ZkIcons.ChevronRight, tint = Zk.colors.t4, size = 16.dp) },
                                    onClick = onOpenAllProjects,
                                )
                            }

                            item(key = "div-all") {
                                Spacer(Modifier.height(4.dp))
                                ZkDivider()
                            }

                            if (personal != null) {
                                item(key = "sec-personal") {
                                    ZkSectionHeader(title = "Personal")
                                }
                                projectBlock(
                                    project = personal,
                                    view = view,
                                    me = me,
                                    writeRefused = writeRefused,
                                    menuOpen = openProjectMenuId == personal.id,
                                    openEpicMenuId = openEpicMenuId,
                                    onOpenMenu = { openProjectMenuId = personal.id },
                                    onDismissMenu = { openProjectMenuId = null },
                                    onOpenEpicMenu = { openEpicMenuId = it },
                                    onDismissEpicMenu = { openEpicMenuId = null },
                                    onOpenProject = { onOpenProject(personal.id) },
                                    onOpenEpic = { epicId -> onOpenEpic(personal.id, epicId) },
                                    onProjectAction = { action ->
                                        handleProjectMenuAction(
                                            action = action,
                                            project = personal,
                                            mgmt = mgmt,
                                            onOpenProjectAgents = onOpenProjectAgents,
                                            onOpenArchivedEpics = onOpenArchivedEpics,
                                        )
                                    },
                                    onEpicAction = { epic, action ->
                                        handleEpicMenuAction(
                                            action = action,
                                            epic = epic,
                                            replica = view,
                                            mgmt = mgmt,
                                            actions = actions,
                                        )
                                    },
                                )
                                if (shared.isNotEmpty()) {
                                    item(key = "div-shared") {
                                        Spacer(Modifier.height(6.dp))
                                        ZkDivider()
                                    }
                                }
                            }

                            if (shared.isNotEmpty()) {
                                item(key = "sec-shared") {
                                    ZkSectionHeader(
                                        title = if (personal != null) "Shared" else "Projects",
                                        count = shared.size,
                                    )
                                }
                                shared.forEach { project ->
                                    projectBlock(
                                        project = project,
                                        view = view,
                                        me = me,
                                        writeRefused = writeRefused,
                                        menuOpen = openProjectMenuId == project.id,
                                        openEpicMenuId = openEpicMenuId,
                                        onOpenMenu = { openProjectMenuId = project.id },
                                        onDismissMenu = { openProjectMenuId = null },
                                        onOpenEpicMenu = { openEpicMenuId = it },
                                        onDismissEpicMenu = { openEpicMenuId = null },
                                        onOpenProject = { onOpenProject(project.id) },
                                        onOpenEpic = { epicId -> onOpenEpic(project.id, epicId) },
                                        onProjectAction = { action ->
                                            handleProjectMenuAction(
                                                action = action,
                                                project = project,
                                                mgmt = mgmt,
                                                onOpenProjectAgents = onOpenProjectAgents,
                                                onOpenArchivedEpics = onOpenArchivedEpics,
                                            )
                                        },
                                        onEpicAction = { epic, action ->
                                            handleEpicMenuAction(
                                                action = action,
                                                epic = epic,
                                                replica = view,
                                                mgmt = mgmt,
                                                actions = actions,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        NewProjectSheet(
            visible = newProjectOpen,
            writeRefusedReason = writeRefused,
            actions = actions,
            onCreated = { created -> onOpenProject(created.id) },
            onDismiss = { newProjectOpen = false },
        )

        ProjectManagementOverlays(
            state = mgmt,
            replica = view,
            writeRefusedReason = writeRefused,
            actions = actions,
            onEpicCreated = { epic -> onOpenEpic(epic.projectId, epic.id) },
        )
    }
}

private fun LazyListScope.projectBlock(
    project: Project,
    view: Replica,
    me: Member?,
    writeRefused: String?,
    menuOpen: Boolean,
    openEpicMenuId: String?,
    onOpenMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onOpenEpicMenu: (String) -> Unit,
    onDismissEpicMenu: () -> Unit,
    onOpenProject: () -> Unit,
    onOpenEpic: (String) -> Unit,
    onProjectAction: (ProjectMenuAction) -> Unit,
    onEpicAction: (Epic, EpicMenuAction) -> Unit,
) {
    val epics = projectEpics(view, project.id)
    val openCount = projectOpenCount(view, project.id)

    item(key = "proj-${project.id}") {
        ProjectListRow(
            project = project,
            openCount = openCount,
            epicCount = epics.size,
            menuOpen = menuOpen,
            view = view,
            me = me,
            writeRefused = writeRefused,
            onClick = onOpenProject,
            onOpenMenu = onOpenMenu,
            onDismissMenu = onDismissMenu,
            onAction = onProjectAction,
        )
    }

    epics.forEach { epic ->
        item(key = "epic-${epic.id}") {
            val epicIssues = remember(view, project.id, epic.id) {
                projectIssues(view, project.id, epic.id)
            }
            val progress = remember(epicIssues) { epicProgress(epicIssues) }
            EpicNestedRow(
                epic = epic,
                done = progress.done,
                total = progress.total,
                menuOpen = openEpicMenuId == epic.id,
                writeRefused = writeRefused,
                onClick = { onOpenEpic(epic.id) },
                onOpenMenu = { onOpenEpicMenu(epic.id) },
                onDismissMenu = onDismissEpicMenu,
                onAction = { onEpicAction(epic, it) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectListRow(
    project: Project,
    openCount: Int,
    epicCount: Int,
    menuOpen: Boolean,
    view: Replica,
    me: Member?,
    writeRefused: String?,
    onClick: () -> Unit,
    onOpenMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onAction: (ProjectMenuAction) -> Unit,
) {
    val c = Zk.colors
    val subtitle = remember(project, openCount, epicCount) {
        val parts = buildList {
            if (isPersonal(project)) add("Only you") else add(project.key)
            if (epicCount > 0) add("$epicCount ${if (epicCount == 1) "epic" else "epics"}")
            add("$openCount open")
        }
        parts.joinToString(" · ")
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ZkDimens.row)
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = onOpenMenu,
            )
            .padding(start = ZkDimens.page, end = ZkDimens.page - 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
            ZkProjectIcon(project = project, size = 20.dp, tint = c.t1)
        }
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            ZkText(project.name)
            ZkText(subtitle, style = Zk.type.secondary, color = c.t3)
        }
        Box {
            ZkIconButton(
                icon = ZkIcons.Ellipsis,
                contentDescription = "${project.name} menu",
                onClick = onOpenMenu,
                look = ZkButtonLook.Plain,
                size = 36.dp,
                iconSize = 18.dp,
            )
            ProjectMenuPopover(
                expanded = menuOpen,
                onDismiss = onDismissMenu,
                replica = view,
                project = project,
                me = me,
                writeRefusedReason = writeRefused,
                onAction = onAction,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpicNestedRow(
    epic: Epic,
    done: Int,
    total: Int,
    menuOpen: Boolean,
    writeRefused: String?,
    onClick: () -> Unit,
    onOpenMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onAction: (EpicMenuAction) -> Unit,
) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = onOpenMenu,
            )
            .padding(start = ZkDimens.page + 32.dp, end = ZkDimens.page - 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ZkIcon(ZkIcons.Layers, tint = c.t3, size = 15.dp)
        ZkText(
            text = epic.name,
            modifier = Modifier.weight(1f),
            style = Zk.type.label,
            color = c.t2,
        )
        if (total > 0) {
            ZkText("$done/$total", style = Zk.type.caption, color = c.t4)
        }
        Box {
            ZkIconButton(
                icon = ZkIcons.Ellipsis,
                contentDescription = "${epic.name} menu",
                onClick = onOpenMenu,
                look = ZkButtonLook.Plain,
                size = 32.dp,
                iconSize = 15.dp,
            )
            EpicMenuPopover(
                expanded = menuOpen,
                onDismiss = onDismissMenu,
                epic = epic,
                writeRefusedReason = writeRefused,
                onAction = onAction,
            )
        }
    }
}

internal fun handleProjectMenuAction(
    action: ProjectMenuAction,
    project: Project,
    mgmt: ProjectManagementState,
    onOpenProjectAgents: (String) -> Unit,
    onOpenArchivedEpics: (String) -> Unit,
) {
    when (action) {
        ProjectMenuAction.Rename -> mgmt.renamingProjectId = project.id
        ProjectMenuAction.ChangeIcon -> mgmt.pickingIconProjectId = project.id
        ProjectMenuAction.AgentAccess -> onOpenProjectAgents(project.id)
        ProjectMenuAction.NewEpic -> mgmt.creatingEpicProjectId = project.id
        ProjectMenuAction.ArchivedEpics -> onOpenArchivedEpics(project.id)
        ProjectMenuAction.Delete -> mgmt.deletingProjectId = project.id
    }
}

internal fun handleEpicMenuAction(
    action: EpicMenuAction,
    epic: Epic,
    replica: Replica,
    mgmt: ProjectManagementState,
    actions: ProjectActions,
    onDeleted: () -> Unit = {},
) {
    when (action) {
        EpicMenuAction.Rename -> mgmt.renamingEpicId = epic.id
        EpicMenuAction.EditDescription -> mgmt.describingEpicId = epic.id
        EpicMenuAction.ToggleArchive -> actions.toggleEpicArchived(epic)
        EpicMenuAction.Delete -> mgmt.startDeleteEpic(replica, epic, actions, onDeleted)
    }
}

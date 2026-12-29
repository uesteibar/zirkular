package com.uesteibar.zirkular.ui.projects

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.ReplicaState
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.archivedEpics
import com.uesteibar.zirkular.replica.projectEpics
import com.uesteibar.zirkular.ui.components.Clamp
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkLargeTitleScaffold
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkToastState
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.markdown.Markdown
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.markdown.codeCopier
import com.uesteibar.zirkular.ui.shell.PillClearance
import com.uesteibar.zirkular.ui.shell.pillContentPadding
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val DISABLED_ALPHA = 0.4f
private const val EPICS = "Epics"
private const val NEW_EPIC = "New epic"
/** Longest a description shows before it is cut. */
private const val DESCRIPTION_LINES = 4

/** Where the Epics page leads. */
class EpicsNav(
    val back: () -> Unit,
    val project: (String) -> Unit,
    val epic: (projectId: String, epicId: String) -> Unit,
    val member: (String) -> Unit,
    val issue: (String) -> Unit,
)

/**
 * The epics of one project (`project/{id}/epics`): the live ones with how far along they are, then the archived ones.
 * An epic has no page: opening one shows the project's issues that are in it.
 */
@Composable
fun EpicsScreen(
    projectId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    toastState: ZkToastState,
    writeScope: CoroutineScope,
    nav: EpicsNav,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val actions = remember(writes, toastState, writeScope) { ProjectActions(writes, toastState, writeScope) }
    val mgmt = rememberProjectManagementState()
    val project = state.view.projects[projectId]
    if (project == null) {
        val local = rememberCoroutineScope()
        ProjectMissing(state.caughtUp, state, onRetry = { local.launch { replica.catchUp() } }, onBack = nav.back)
        return
    }
    val credentials = replica.activeSession()?.credentials
    val links = descriptionLinks(nav, toastState)
    val events = remember(replica, project, actions, mgmt, nav, credentials, links) {
        EpicRowEvents(
            onOpen = { nav.epic(project.id, it.id) },
            onAction = { epic, action -> handleEpicMenuAction(action, epic, replica.state.value.view, mgmt, actions) },
            onUnarchive = actions::toggleEpicArchived,
            description = { epic, view -> EpicDescription(epic.description, view, credentials, links) },
        )
    }
    EpicList(project, state, nav, onNew = { mgmt.creatingEpicProjectId = project.id }, events)
    ProjectManagementOverlays(
        state = mgmt,
        replica = state.view,
        credentials = credentials,
        writeRefusedReason = state.writeRefusedReason,
        actions = actions,
        onEpicCreated = { nav.epic(it.projectId, it.id) },
    )
}

private class EpicRowEvents(
    val onOpen: (Epic) -> Unit,
    val onAction: (Epic, EpicMenuAction) -> Unit,
    val onUnarchive: (Epic) -> Unit,
    /** Reads the description in the row: what is not a link in it opens the epic, as the rest of the row does. */
    val description: @Composable (Epic, Replica) -> Unit,
)

/** Files belong to issues, so a description has no picture to open. */
@Composable
private fun descriptionLinks(nav: EpicsNav, toasts: ZkToastState): MarkdownLinks {
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    return remember(nav, toasts, uri, context) {
        MarkdownLinks(nav.member, nav.project, nav.issue, { runCatching { uri.openUri(it) } }, {}, codeCopier(context) { toasts.show(it) })
    }
}

@Composable
private fun EpicDescription(text: String, view: Replica, credentials: Credentials?, links: MarkdownLinks) {
    val style = Zk.type.secondary.copy(color = Zk.colors.t3)
    Clamp(DESCRIPTION_LINES, lineHeight = style.lineHeight) { Markdown(text, view, credentials, links, style = style) }
}

@Composable
private fun EpicList(project: Project, state: ReplicaState, nav: EpicsNav, onNew: () -> Unit, on: EpicRowEvents) {
    val view = state.view
    val live = remember(view, project.id) { projectEpics(view, project.id) }
    val archived = remember(view, project.id) { archivedEpics(view, project.id) }
    val refused = state.writeRefusedReason
    ZkLargeTitleScaffold(
        compactTitle = { ZkText(EPICS, style = Zk.type.heading, color = Zk.colors.t1) },
        largeTitle = { EpicsHeader(project, onOpenProject = { nav.project(project.id) }) },
        onBack = nav.back,
        contentPadding = pillContentPadding(extraBottom = 12.dp),
    ) {
        item("note") { ZkWriteDisabledNote(state.pageWriteNote, Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp)) }
        if (live.isEmpty() && archived.isEmpty()) {
            item("empty") {
                Box(Modifier.fillParentMaxHeight(0.65f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZkEmptyState(ZkIcons.Layers, "No epics yet", actionLabel = NEW_EPIC.takeIf { refused == null }, onAction = onNew)
                }
            }
        } else {
            epicRows(live, archived, view, refused, onNew, on)
        }
    }
}

private fun LazyListScope.epicRows(live: List<Epic>, archived: List<Epic>, view: Replica, refused: String?, onNew: () -> Unit, on: EpicRowEvents) {
    item("new") { NewEpicRow(enabled = refused == null, onNew) }
    items(live, key = { it.id }) { epic ->
        LiveEpicRow(epic, view, refused, on.description, onOpen = { on.onOpen(epic) }, onAction = { on.onAction(epic, it) })
    }
    if (archived.isEmpty()) return
    item("archived") { ZkSectionHeader("Archived") }
    items(archived, key = { it.id }) { epic ->
        ArchivedEpicRow(epic, epicIssueCount(view, epic.id), canWrite = refused == null, onOpen = { on.onOpen(epic) }, onUnarchive = { on.onUnarchive(epic) })
    }
}

/** A page of a project whose [what] is not in the replica: on its way, out of reach or, once known, [gone]. */
@Composable
fun ProjectMissing(gone: Boolean, state: ReplicaState, onRetry: () -> Unit, onBack: () -> Unit, what: String = "Project") {
    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        ZkTopBar(onBack = onBack)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                gone -> ZkEmptyState(
                    icon = ZkIcons.Box,
                    title = "$what not found",
                    message = "It may have been deleted or you no longer have access.",
                    actionLabel = "Go back",
                    onAction = onBack,
                )
                state.isOffline -> ZkReplicaOfflineState(state = state, onRetry = onRetry)
                else -> ZkSpinner()
            }
        }
        PillClearance()
    }
}

@Composable
private fun EpicsHeader(project: Project, onOpenProject: () -> Unit) {
    val c = Zk.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = ZkDimens.page).padding(top = 2.dp, bottom = 10.dp)) {
        Row(
            Modifier.clickable(role = Role.Button, onClick = onOpenProject).padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ZkProjectIcon(project = project, size = 14.dp, tint = c.t3)
            ZkText(project.name, style = Zk.type.secondary, color = c.t3)
        }
        Spacer(Modifier.height(2.dp))
        ZkText(EPICS, Modifier.semantics { heading() }, style = Zk.type.title, color = c.t1)
    }
}

@Composable
private fun NewEpicRow(enabled: Boolean, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .heightIn(min = ZkDimens.row)
        .alpha(if (enabled) 1f else DISABLED_ALPHA)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = ZkDimens.page),
    verticalAlignment = Alignment.CenterVertically,
) {
    EpicIcon(ZkIcons.Plus)
    ZkText(NEW_EPIC, color = Zk.colors.t2)
}

@Composable
private fun EpicIcon(icon: ImageVector) = Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
    ZkIcon(icon, tint = Zk.colors.t3, size = 18.dp)
}

@Composable
private fun LiveEpicRow(
    epic: Epic,
    view: Replica,
    refused: String?,
    description: @Composable (Epic, Replica) -> Unit,
    onOpen: () -> Unit,
    onAction: (EpicMenuAction) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = ZkDimens.page, end = ZkDimens.page - 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EpicIcon(ZkIcons.Layers)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ZkText(epic.name, maxLines = 2)
            if (epic.description.isNotBlank()) description(epic, view)
            EpicProgressMark(remember(view, epic) { progressOf(view, epic) })
        }
        EpicMenuButton(epic, inAList = false, refused, onAction)
    }
}

@Composable
private fun ArchivedEpicRow(epic: Epic, issueCount: Int, canWrite: Boolean, onOpen: () -> Unit, onUnarchive: () -> Unit) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ZkDimens.row)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = ZkDimens.page, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EpicIcon(ZkIcons.Layers)
        Column(Modifier.weight(1f)) {
            ZkText(epic.name, maxLines = 2)
            ZkText("$issueCount ${if (issueCount == 1) "issue" else "issues"}", style = Zk.type.secondary, color = c.t3)
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(c.sel)
                .alpha(if (canWrite) 1f else DISABLED_ALPHA)
                .clickable(enabled = canWrite, role = Role.Button, onClick = onUnarchive)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            ZkText("Unarchive", style = Zk.type.secondary, color = c.t1)
        }
    }
}

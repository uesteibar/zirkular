package com.uesteibar.zirkular.ui.projects

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.Epic
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.ReplicaStore
import com.uesteibar.zirkular.replica.ReplicaWrites
import com.uesteibar.zirkular.replica.archivedEpics
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkReplicaOfflineState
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

private const val UNARCHIVE_DISABLED_ALPHA = 0.4f

/**
 * Archived epics of one project (`project/{id}/archived`), matching `web/src/views/ArchivedEpics.tsx`.
 * Reached only through the project's `⋯` menu.
 */
@Composable
fun ArchivedEpicsScreen(
    projectId: String,
    replica: ReplicaStore,
    writes: ReplicaWrites,
    toastState: ZkToastState,
    writeScope: CoroutineScope,
    onBack: () -> Unit,
    onOpenEpic: (projectId: String, epicId: String) -> Unit,
    onOpenProject: (String) -> Unit,
) {
    val state by replica.state.collectAsStateWithLifecycle()
    val localScope = rememberCoroutineScope()
    val actions = remember(writes, toastState, writeScope) { ProjectActions(writes, toastState, writeScope) }
    val view = state.view
    val writeRefused = state.writeRefusedReason
    val canWrite = writeRefused == null
    val project = view.projects[projectId]

    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        ZkTopBar(onBack = onBack)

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
            project == null -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZkEmptyState(
                        icon = ZkIcons.Box,
                        title = "Project not found",
                        message = "It may have been deleted or you no longer have access.",
                        actionLabel = "Go back",
                        onAction = onBack,
                    )
                }
                PillClearance()
            }
            else -> {
                val epics = remember(view, projectId) { archivedEpics(view, projectId) }
                ProjectArchivedHeader(project = project, onClickProject = { onOpenProject(project.id) })
                ZkWriteDisabledNote(state.pageWriteNote, Modifier.padding(horizontal = ZkDimens.page, vertical = 6.dp))
                if (epics.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ZkEmptyState(
                            icon = ZkIcons.Archive,
                            title = "No archived epics.",
                            message = "Epics you archive in ${project.name} appear here, ready to restore.",
                        )
                    }
                    PillClearance()
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = pillContentPadding(top = 4.dp, extraBottom = 12.dp),
                    ) {
                        items(epics, key = { it.id }) { epic ->
                            val count = epicIssueCount(view, epic.id)
                            ArchivedEpicRow(
                                epic = epic,
                                issueCount = count,
                                canWrite = canWrite,
                                onOpen = { onOpenEpic(project.id, epic.id) },
                                onUnarchive = { actions.toggleEpicArchived(epic) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectArchivedHeader(project: Project, onClickProject: () -> Unit) {
    val c = Zk.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = ZkDimens.page)
            .padding(top = 2.dp, bottom = 10.dp),
    ) {
        Row(
            Modifier
                .clickable(role = Role.Button, onClick = onClickProject)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ZkProjectIcon(project = project, size = 14.dp, tint = c.t3)
            ZkText(project.name, style = Zk.type.secondary, color = c.t3)
        }
        Spacer(Modifier.height(2.dp))
        ZkText(
            text = "Archived epics",
            modifier = Modifier.semantics { heading() },
            style = Zk.type.title,
            color = c.t1,
        )
    }
}

@Composable
private fun ArchivedEpicRow(
    epic: Epic,
    issueCount: Int,
    canWrite: Boolean,
    onOpen: () -> Unit,
    onUnarchive: () -> Unit,
) {
    val c = Zk.colors
    val stat = "$issueCount ${if (issueCount == 1) "issue" else "issues"}"
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ZkDimens.row)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = ZkDimens.page, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
            ZkIcon(ZkIcons.Layers, tint = c.t3, size = 18.dp)
        }
        Column(Modifier.weight(1f)) {
            ZkText(epic.name)
            ZkText(stat, style = Zk.type.secondary, color = c.t3)
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(c.sel)
                .then(if (canWrite) Modifier else Modifier.alpha(UNARCHIVE_DISABLED_ALPHA))
                .clickable(enabled = canWrite, role = Role.Button, onClick = onUnarchive)
                .padding(PaddingValues(horizontal = 12.dp, vertical = 7.dp)),
            contentAlignment = Alignment.Center,
        ) {
            ZkText("Unarchive", style = Zk.type.secondary, color = c.t1)
        }
    }
}

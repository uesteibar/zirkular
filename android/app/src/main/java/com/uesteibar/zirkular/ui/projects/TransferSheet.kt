package com.uesteibar.zirkular.ui.projects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.replica.Project
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.WriteResult
import com.uesteibar.zirkular.replica.projectIssues
import com.uesteibar.zirkular.ui.components.ZkActionSheet
import com.uesteibar.zirkular.ui.workspaces.AskFirst
import com.uesteibar.zirkular.ui.workspaces.WorkspaceActions
import com.uesteibar.zirkular.ui.workspaces.WorkspaceRow
import kotlinx.coroutines.CoroutineScope

/**
 * Takes [project] to another workspace of an owner: first where to, then what it loses there. The project
 * is held by the caller, as the replica forgets it when it leaves.
 */
@Composable
fun TransferSheet(
    project: Project?,
    workspaces: List<Workspace>,
    open: Workspace?,
    view: Replica,
    actions: WorkspaceActions,
    scope: CoroutineScope,
    onDismiss: () -> Unit,
) {
    // What the sheets say while they go away.
    var shown by remember { mutableStateOf(project) }
    if (project != null) shown = project
    val on = shown ?: return
    var to by remember(project) { mutableStateOf<Workspace?>(null) }

    ZkActionSheet(project != null && to == null, onDismiss, kicker = on.key, title = "Transfer to") {
        transferTargets(workspaces, open).forEach { workspace ->
            WorkspaceRow(workspace, at = workspaces.indexOf(workspace), onClick = { to = workspace })
        }
    }

    var lost by remember(to) { mutableStateOf<LeftBehind?>(null) }
    var problem by remember(to) { mutableStateOf<String?>(null) }
    LaunchedEffect(to) {
        val target = to ?: return@LaunchedEffect
        when (val there = actions.membersOf(target)) {
            is WriteResult.Ok -> lost = leftBehind(view, on.id, there.value.filter { it.revokedAt == null }.mapTo(HashSet()) { it.id })
            is WriteResult.Refused -> problem = there.message
        }
    }
    val issues = remember(to) { projectIssues(view, on.id).size }
    AskFirst(
        about = to,
        title = { "Transfer ${on.name} to ${it.name}?" },
        message = {
            when (issues) {
                0 -> "${on.key} goes to ${it.name}, where only its members see it."
                1 -> "${on.key} and its 1 issue go to ${it.name}, where only its members see them."
                else -> "${on.key} and its $issues issues go to ${it.name}, where only its members see them."
            }
        },
        warnings = lost?.let { transferWarning(it, to?.name.orEmpty()) }.orEmpty(),
        confirmLabel = { "Transfer project" },
        notReady = lost == null,
        problem = problem,
        scope = scope,
        act = { actions.transfer(on, it) },
        onDone = onDismiss,
        onDismiss = onDismiss,
    )
}

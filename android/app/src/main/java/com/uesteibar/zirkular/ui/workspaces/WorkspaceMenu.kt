package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.runtime.Composable
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.WorkspaceWaiting
import com.uesteibar.zirkular.ui.components.ZkMenuLabel
import com.uesteibar.zirkular.ui.components.ZkMenuRow
import com.uesteibar.zirkular.ui.icons.ZkIcons

/**
 * The member's workspaces in the navigation bar's menu, the open one checked, then the settings of that one and
 * a new one. [others] are the ones with something new. A member of a single workspace has nothing to pick, so its
 * row only names it.
 */
@Composable
fun WorkspaceMenu(
    workspaces: List<Workspace>,
    open: Workspace?,
    others: List<WorkspaceWaiting>,
    inSettings: Boolean,
    onOpen: (Workspace) -> Unit,
    onSettings: () -> Unit,
    onCreate: () -> Unit,
) {
    val severalToPick = workspaces.size > 1
    if (severalToPick) ZkMenuLabel("Workspaces")
    workspaces.forEachIndexed { at, workspace ->
        ZkMenuRow(
            label = workspace.name,
            leading = { WorkspaceChip(workspace.name, at) },
            onClick = { onOpen(workspace) }.takeIf { severalToPick },
            checked = severalToPick && workspace.id == open?.id,
            news = others.firstOrNull { it.slug == workspace.slug }?.count ?: 0,
        )
    }
    if (open != null) {
        ZkMenuRow(ZkIcons.Settings, open.name, onSettings, selected = inSettings, suffix = "settings")
    }
    ZkMenuRow(ZkIcons.Plus, "Create a workspace", onCreate)
}

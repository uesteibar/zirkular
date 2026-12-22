package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.WorkspaceRole
import com.uesteibar.zirkular.api.WorkspaceWaiting
import com.uesteibar.zirkular.ui.components.ZkActionSheet
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

fun roleLabel(role: String): String = if (role == WorkspaceRole.OWNER) "Owner" else "Member"

/** The member's workspaces, the open one checked. [others] are the ones with something new. */
@Composable
fun WorkspaceSwitcher(
    visible: Boolean,
    workspaces: List<Workspace>,
    open: Workspace?,
    others: List<WorkspaceWaiting>,
    onOpen: (Workspace) -> Unit,
    onDismiss: () -> Unit,
) {
    ZkActionSheet(visible, onDismiss) {
        ZkText(
            "Workspaces",
            Modifier.padding(horizontal = ZkDimens.page, vertical = 10.dp).semantics { heading() },
            style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold),
            color = Zk.colors.t3,
        )
        workspaces.forEachIndexed { at, workspace ->
            WorkspaceRow(
                workspace = workspace,
                at = at,
                open = workspace.id == open?.id,
                waiting = others.firstOrNull { it.slug == workspace.slug }?.count ?: 0,
                onClick = { onOpen(workspace) },
            )
        }
    }
}

@Composable
private fun WorkspaceRow(workspace: Workspace, at: Int, open: Boolean, waiting: Int, onClick: () -> Unit) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .height(ZkDimens.pickerRow)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { selected = open }
            .padding(horizontal = ZkDimens.page),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WorkspaceChip(workspace.name, at, size = 28.dp)
        ZkText(workspace.name, Modifier.weight(1f), style = if (open) Zk.type.bodyStrong else Zk.type.body)
        if (waiting > 0) {
            Box(
                Modifier
                    .height(22.dp)
                    .widthIn(min = 22.dp)
                    .clip(CircleShape)
                    .background(c.sel)
                    .padding(horizontal = 7.dp)
                    .semantics { contentDescription = "$waiting new" },
                contentAlignment = Alignment.Center,
            ) { ZkText("$waiting", style = Zk.type.caption.copy(fontWeight = FontWeight.SemiBold)) }
        } else {
            ZkText(roleLabel(workspace.role), style = Zk.type.secondary, color = c.t3)
        }
        if (open) ZkIcon(ZkIcons.Check, tint = c.t1, size = 18.dp)
    }
}

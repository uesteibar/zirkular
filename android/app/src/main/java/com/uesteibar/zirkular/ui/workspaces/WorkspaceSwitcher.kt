package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

private val CHIP = 28.dp

fun roleLabel(role: String): String = if (role == WorkspaceRole.OWNER) "Owner" else "Member"

/**
 * The member's workspaces, the open one checked, then the settings of that one and a new one. [others]
 * are the ones with something new.
 */
@Composable
fun WorkspaceSwitcher(
    visible: Boolean,
    workspaces: List<Workspace>,
    open: Workspace?,
    others: List<WorkspaceWaiting>,
    onOpen: (Workspace) -> Unit,
    onSettings: () -> Unit,
    onCreate: () -> Unit,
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
        if (workspaces.isNotEmpty()) ZkPopoverDivider()
        if (open != null) ActionRow(ZkIcons.Settings, "${open.name} settings", onSettings)
        ActionRow(ZkIcons.Plus, "Create a workspace", onCreate)
    }
}

@Composable
private fun ActionRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(ZkDimens.pickerRow)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ZkDimens.page),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(CHIP), contentAlignment = Alignment.Center) { ZkIcon(icon, tint = Zk.colors.t2, size = 18.dp) }
        ZkText(label, Modifier.weight(1f))
    }
}

/** A workspace to pick: its chip, its name, and what waits in it or else the reader's role there. */
@Composable
internal fun WorkspaceRow(workspace: Workspace, at: Int, onClick: () -> Unit, open: Boolean = false, waiting: Int = 0) {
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
        WorkspaceChip(workspace.name, at, size = CHIP)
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

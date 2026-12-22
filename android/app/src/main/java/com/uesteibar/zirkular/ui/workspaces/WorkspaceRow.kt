package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.WorkspaceRole
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

fun roleLabel(role: String): String = if (role == WorkspaceRole.OWNER) "Owner" else "Member"

/** A workspace to pick in a sheet: its chip, its name and the reader's role there. */
@Composable
internal fun WorkspaceRow(workspace: Workspace, at: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(ZkDimens.pickerRow)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ZkDimens.page),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WorkspaceChip(workspace.name, at, size = 28.dp)
        ZkText(workspace.name, Modifier.weight(1f))
        ZkText(roleLabel(workspace.role), style = Zk.type.secondary, color = Zk.colors.t3)
    }
}

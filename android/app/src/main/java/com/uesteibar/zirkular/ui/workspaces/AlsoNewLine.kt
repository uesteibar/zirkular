package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.api.WorkspaceWaiting
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.theme.Zk

/**
 * [WorkspaceIndicator.Line]: over the Inbox, the [others] with something new. Tapping one goes there;
 * when there is only one, the whole line does.
 */
@Composable
fun AlsoNewLine(
    others: List<WorkspaceWaiting>,
    workspaces: List<Workspace>,
    onOpen: (WorkspaceWaiting) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (others.isEmpty()) return
    val c = Zk.colors
    fun Modifier.opens(other: WorkspaceWaiting) =
        clickable(role = Role.Button, onClickLabel = "Switch to ${other.name}") { onOpen(other) }
    val only = others.singleOrNull()
    FlowRow(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.hover)
            .then(if (only != null) Modifier.opens(only) else Modifier)
            .padding(horizontal = 10.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        ZkText("Also new in", style = Zk.type.secondary, color = c.t3)
        others.forEach { other ->
            Row(
                Modifier
                    .height(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .then(if (only == null) Modifier.opens(other) else Modifier)
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WorkspaceChip(other.name, workspaces.indexOfFirst { it.slug == other.slug }, size = 18.dp)
                ZkText(other.name, Modifier.weight(1f, fill = false), style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium))
                ZkText("${other.count}", style = Zk.type.secondary, color = c.t2)
            }
        }
    }
}

/** [WorkspaceIndicator.Line]: on the pill, that there is something in the [others], and not how much. */
@Composable
fun BoxScope.WaitingDot(others: List<WorkspaceWaiting>) {
    if (others.isEmpty()) return
    val c = Zk.colors
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .offset(x = 1.dp, y = (-2).dp)
            .size(12.dp)
            .clip(CircleShape)
            .background(c.ink)
            .border(2.dp, c.bg, CircleShape)
            .semantics { contentDescription = "New in another workspace" },
    )
}

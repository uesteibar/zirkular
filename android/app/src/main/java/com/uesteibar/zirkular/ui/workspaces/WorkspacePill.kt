package com.uesteibar.zirkular.ui.workspaces

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Workspace
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

private val PILL_HEIGHT = 32.dp
private val PILL_MAX_WIDTH = 240.dp
private const val NO_WORKSPACE = "No workspace"

/**
 * The open workspace, at the top of a root page: it opens the switcher. The dot says that there is something
 * [newElsewhere]; how much, and where, is in the switcher.
 */
@Composable
fun WorkspacePill(
    workspace: Workspace?,
    at: Int,
    newElsewhere: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    val presses = remember { MutableInteractionSource() }
    // The touch target is as high as the other controls; the pill inside it is not.
    Box(
        modifier
            .height(ZkDimens.control)
            .clickable(presses, indication = null, role = Role.Button, onClickLabel = "Switch workspace", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box {
            Row(
                Modifier
                    .widthIn(max = PILL_MAX_WIDTH)
                    .height(PILL_HEIGHT)
                    .clip(CircleShape)
                    .background(c.hover)
                    .indication(presses, LocalIndication.current)
                    .padding(start = 6.dp, end = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (workspace != null) WorkspaceChip(workspace.name, at)
                ZkText(
                    workspace?.name ?: NO_WORKSPACE,
                    Modifier.weight(1f, fill = false),
                    style = Zk.type.label.copy(fontWeight = FontWeight.SemiBold),
                )
                ZkIcon(ZkIcons.ChevronDown, tint = c.t3, size = 14.dp)
            }
            if (newElsewhere) NewDot(Modifier.align(Alignment.TopEnd))
        }
    }
}

@Composable
private fun NewDot(modifier: Modifier) {
    val c = Zk.colors
    Box(
        modifier
            .offset(x = 1.dp, y = (-2).dp)
            .size(12.dp)
            .clip(CircleShape)
            .background(c.ink)
            .border(2.dp, c.bg, CircleShape)
            .semantics { contentDescription = "New in another workspace" },
    )
}

/** A root page below the pill of its workspace. The pill is under the status bar, so the page is not again. */
@Composable
fun UnderWorkspacePill(pill: @Composable () -> Unit, page: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
        Box(Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(start = 14.dp, end = ZkDimens.page, top = 2.dp)) { pill() }
        Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars)) { page() }
    }
}

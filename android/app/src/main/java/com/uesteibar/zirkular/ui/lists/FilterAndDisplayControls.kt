package com.uesteibar.zirkular.ui.lists

import com.uesteibar.zirkular.replica.FILTER_NONE
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.activeMembers
import com.uesteibar.zirkular.replica.projectEpics
import com.uesteibar.zirkular.ui.components.ZkChip
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.daily.DailyGrouping
import com.uesteibar.zirkular.ui.daily.availableDailyGroupings
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.views.PageSettings

/** Display options popover: layout (List/Board/Daily), grouping, Show Done, Show Canceled, Show sub-issues. */
@Composable
fun DisplayPopoverMenu(expanded: Boolean, onDismiss: () -> Unit, settings: PageSettings, onAll: Boolean) {
    val display = settings.display
    val daily = display.layout == ProjectLayout.Daily
    fun picks(pick: () -> Unit): () -> Unit = {
        pick()
        onDismiss()
    }
    ZkPopoverMenu(expanded = expanded, onDismiss = onDismiss, alignEnd = true) {
        PopoverSectionLabel("Layout")
        ProjectLayout.entries.forEach { layout ->
            PopoverCheckItem(layout.label, iconOf(layout), display.layout == layout, picks { settings.selectLayout(layout) })
        }
        ZkPopoverDivider()
        PopoverSectionLabel("Group by")
        if (daily) {
            availableDailyGroupings(singleProject = !onAll).forEach { by ->
                PopoverCheckItem(by.label, iconOf(by), display.dailyGrouping == by, picks { settings.selectDailyGrouping(by) })
            }
        } else {
            availableGroupings(onAll).forEach { by ->
                PopoverCheckItem(by.label, iconOf(by), display.grouping == by, picks { settings.selectGrouping(by) })
            }
        }
        ZkPopoverDivider()
        PopoverCheckItem("Show done issues", icon = null, display.showDone, settings::toggleDone)
        if (!daily) PopoverCheckItem("Show canceled issues", icon = null, display.showCanceled, settings::toggleCanceled)
        PopoverCheckItem("Show sub-issues", icon = null, display.subIssues, settings::toggleSubIssues)
    }
}

private fun iconOf(layout: ProjectLayout): ImageVector = when (layout) {
    ProjectLayout.List -> ZkIcons.List
    ProjectLayout.Board -> ZkIcons.Kanban
    ProjectLayout.Daily -> ZkIcons.CalendarCheck
}

private fun iconOf(by: DailyGrouping): ImageVector = when (by) {
    DailyGrouping.Project -> ZkIcons.Box
    DailyGrouping.Status -> ZkIcons.CircleDot
    DailyGrouping.None -> ZkIcons.List
}

private fun iconOf(by: Grouping): ImageVector = when (by) {
    Grouping.None -> ZkIcons.List
    Grouping.Epic -> ZkIcons.Layers
    Grouping.Assignee -> ZkIcons.UserRound
    Grouping.Project -> ZkIcons.Box
}

@Composable
internal fun PopoverSectionLabel(text: String) {
    ZkText(
        text = text,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        style = Zk.type.caption,
        color = Zk.colors.t3,
    )
}

@Composable
internal fun PopoverCheckItem(
    label: String,
    icon: ImageVector?,
    checked: Boolean,
    onClick: () -> Unit,
) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .height(ZkDimens.menuRow)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            ZkIcon(icon, tint = if (checked) c.t1 else c.t2, size = 18.dp)
            Spacer(Modifier.width(12.dp))
        }
        ZkText(label, Modifier.weight(1f), style = if (checked) Zk.type.bodyStrong else Zk.type.body)
        if (checked) {
            Spacer(Modifier.width(10.dp))
            ZkIcon(ZkIcons.Check, tint = c.t1, size = 16.dp)
        }
    }
}

/** A single popover item showing a project's icon and name. */
@Composable
internal fun PopoverProjectItem(
    project: com.uesteibar.zirkular.replica.Project,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(ZkDimens.menuRow)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        com.uesteibar.zirkular.ui.components.ZkProjectIcon(project = project, size = 18.dp, tint = Zk.colors.t2)
        Spacer(Modifier.width(12.dp))
        ZkText(project.name, Modifier.weight(1f), style = Zk.type.body)
    }
}

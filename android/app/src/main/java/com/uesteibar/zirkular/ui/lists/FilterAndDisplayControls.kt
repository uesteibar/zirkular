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
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

/**
 * Searchable multi-select filter picker for Epic, Assignee, and Label,
 * matching `web/src/views/ViewControls.tsx` `FilterButton` / `filterItems`.
 */
@Composable
fun FilterPickerOverlay(
    visible: Boolean,
    projectId: String?,
    includeEpic: Boolean,
    view: Replica,
    selected: IssueFilters,
    onToggle: (FilterKind, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable(visible) { mutableStateOf("") }
    val q = query.trim()

    val epics = if (includeEpic && projectId != null) {
        val list = listOf(FILTER_NONE to "No epic") + projectEpics(view, projectId).map { it.id to it.name }
        if (q.isEmpty()) list else list.filter { it.second.contains(q, ignoreCase = true) }
    } else {
        emptyList()
    }

    val members = activeMembers(view, "human") + activeMembers(view, "agent")
    val assignees = (listOf<Pair<String, String>>(FILTER_NONE to "No assignee") + members.map { it.id to it.name })
        .let { list -> if (q.isEmpty()) list else list.filter { it.second.contains(q, ignoreCase = true) } }

    val labels = view.labels.let { list ->
        if (q.isEmpty()) list else list.filter { it.contains(q, ignoreCase = true) }
    }

    ZkPickerCard(
        visible = visible,
        title = "Filter",
        onDismiss = onDismiss,
        query = query,
        onQueryChange = { query = it },
        searchPlaceholder = "Filter…",
        autoFocus = false,
    ) {
        if (epics.isNotEmpty()) {
            item(key = "sec-epic") {
                ZkSectionHeader("Epic")
            }
            items(epics, key = { "epic:${it.first}" }) { (id, label) ->
                ZkPickerRow(
                    label = label,
                    selected = id in selected.epic,
                    icon = if (id == FILTER_NONE) ZkIcons.X else ZkIcons.Layers,
                    onClick = { onToggle(FilterKind.Epic, id) },
                )
            }
        }
        if (assignees.isNotEmpty()) {
            item(key = "sec-assignee") {
                ZkSectionHeader("Assignee")
            }
            items(assignees, key = { "assignee:${it.first}" }) { (id, label) ->
                val member = if (id == FILTER_NONE) null else view.members[id]
                ZkPickerRow(
                    label = label,
                    selected = id in selected.assignee,
                    leading = {
                        if (member != null) {
                            ZkAvatar(member, size = 18.dp)
                        } else {
                            IssueAvatarWithClaim(member = null, hasActiveClaim = false, cutoutColor = Zk.colors.sheet, size = 18.dp)
                        }
                    },
                    onClick = { onToggle(FilterKind.Assignee, id) },
                )
            }
        }
        if (labels.isNotEmpty()) {
            item(key = "sec-label") {
                ZkSectionHeader("Label")
            }
            items(labels, key = { "label:$it" }) { label ->
                ZkPickerRow(
                    label = label,
                    selected = label in selected.label,
                    leading = {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(Zk.colors.t3))
                    },
                    onClick = { onToggle(FilterKind.Label, label) },
                )
            }
        }
    }
}

/** Removable chips for active filters, matching `web/src/views/ViewControls.tsx` `FilterChips`. */
@Composable
fun ActiveFilterChipsRow(
    selected: IssueFilters,
    view: Replica,
    includeEpic: Boolean,
    onRemove: (FilterKind, String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!hasFilters(selected, includeEpic = includeEpic)) return
    val kinds = if (includeEpic) FilterKind.entries else FilterKind.entries.filterNot { it == FilterKind.Epic }

    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = ZkDimens.page, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (kind in kinds) {
            for (value in selected.values(kind)) {
                val name = when (kind) {
                    FilterKind.Epic -> if (value == FILTER_NONE) "No epic" else view.epics[value]?.name ?: value
                    FilterKind.Assignee -> if (value == FILTER_NONE) "No assignee" else view.members[value]?.name ?: value
                    FilterKind.Label -> value
                }
                ZkChip(
                    onClick = { onRemove(kind, value) },
                    label = "${kind.label}: $name",
                    trailingIcon = ZkIcons.X,
                )
            }
        }
        ZkText(
            text = "Clear",
            modifier = Modifier
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClear)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            style = Zk.type.secondary,
            color = Zk.colors.t3,
        )
    }
}

/** Display options popover: layout (List/Board/Daily), grouping, Show Done, Show Canceled, Show sub-issues. */
@Composable
fun DisplayPopoverMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    layout: ProjectLayout,
    onSelectLayout: (ProjectLayout) -> Unit,
    groupings: List<Grouping>,
    activeGrouping: Grouping,
    onSelectGrouping: (Grouping) -> Unit,
    doneOpen: Boolean,
    onToggleDone: () -> Unit,
    canceledOpen: Boolean,
    onToggleCanceled: () -> Unit,
    showSubIssues: Boolean,
    onToggleSubIssues: () -> Unit,
    dailyGroupings: List<DailyGrouping> = emptyList(),
    activeDailyGrouping: DailyGrouping = DailyGrouping.Status,
    onSelectDailyGrouping: (DailyGrouping) -> Unit = {},
) {
    ZkPopoverMenu(expanded = expanded, onDismiss = onDismiss, alignEnd = true) {
        PopoverSectionLabel("Layout")
        PopoverCheckItem(
            label = "List",
            icon = ZkIcons.List,
            checked = layout == ProjectLayout.List,
            onClick = {
                onSelectLayout(ProjectLayout.List)
                onDismiss()
            },
        )
        PopoverCheckItem(
            label = "Board",
            icon = ZkIcons.Kanban,
            checked = layout == ProjectLayout.Board,
            onClick = {
                onSelectLayout(ProjectLayout.Board)
                onDismiss()
            },
        )
        PopoverCheckItem(
            label = "Daily",
            icon = ZkIcons.CalendarCheck,
            checked = layout == ProjectLayout.Daily,
            onClick = {
                onSelectLayout(ProjectLayout.Daily)
                onDismiss()
            },
        )
        if (layout == ProjectLayout.Daily) {
            if (dailyGroupings.isNotEmpty()) {
                ZkPopoverDivider()
                PopoverSectionLabel("Group by")
                dailyGroupings.forEach { g ->
                    val icon = when (g) {
                        DailyGrouping.Project -> ZkIcons.Box
                        DailyGrouping.Status -> ZkIcons.CircleDot
                        DailyGrouping.None -> ZkIcons.List
                    }
                    PopoverCheckItem(
                        label = g.label,
                        icon = icon,
                        checked = activeDailyGrouping == g,
                        onClick = {
                            onSelectDailyGrouping(g)
                            onDismiss()
                        },
                    )
                }
            }
        } else if (groupings.isNotEmpty()) {
            ZkPopoverDivider()
            PopoverSectionLabel("Group by")
            groupings.forEach { g ->
                val icon = when (g) {
                    Grouping.None -> ZkIcons.List
                    Grouping.Epic -> ZkIcons.Layers
                    Grouping.Assignee -> ZkIcons.UserRound
                    Grouping.Project -> ZkIcons.Box
                }
                PopoverCheckItem(
                    label = g.label,
                    icon = icon,
                    checked = activeGrouping == g,
                    onClick = {
                        onSelectGrouping(g)
                        onDismiss()
                    },
                )
            }
        }
        ZkPopoverDivider()
        PopoverCheckItem(
            label = "Show done issues",
            icon = null,
            checked = doneOpen,
            onClick = onToggleDone,
        )
        if (layout != ProjectLayout.Daily) {
            PopoverCheckItem(
                label = "Show canceled issues",
                icon = null,
                checked = canceledOpen,
                onClick = onToggleCanceled,
            )
        }
        PopoverCheckItem(
            label = "Show sub-issues",
            icon = null,
            checked = showSubIssues,
            onClick = onToggleSubIssues,
        )
    }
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
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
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

package com.uesteibar.zirkular.ui.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.LIST_ORDER
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.byRank
import com.uesteibar.zirkular.replica.doneRecent
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.ctxmenu.CtxMenuAnchor
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.shell.pillContentPadding
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens

/** Flat virtualized item model for [GroupedIssueList] (keeps 600-issue lists at 0 dropped frames). */
sealed interface GroupedListItem {
    val itemKey: String

    data class LaneHeader(
        val lane: Lane,
        val grouping: Grouping,
        val count: Int,
        val closed: Boolean,
    ) : GroupedListItem {
        override val itemKey: String = "lane:${lane.id}"
    }

    data class GroupDivider(val id: String) : GroupedListItem {
        override val itemKey: String = "div:$id"
    }

    data class StatusHeader(
        val laneId: String,
        val status: String,
        val count: Int,
        val collapsible: Boolean,
        val open: Boolean,
        val recentDoneCount: Int,
    ) : GroupedListItem {
        override val itemKey: String = "hdr:$laneId:$status"
    }

    data class IssueRow(
        val laneId: String,
        val issue: Issue,
    ) : GroupedListItem {
        override val itemKey: String = "issue:$laneId:${issue.key}"
    }

    data class ShowCanceledFooter(val count: Int) : GroupedListItem {
        override val itemKey: String = "footer:canceled"
    }
}

/**
 * Builds the flat virtualized list items for [GroupedIssueList] in `LIST_ORDER`,
 * matching `web/src/views/IssueRow.tsx` `GroupedIssues` and `StatusGroups`.
 */
fun buildGroupedListItems(
    issues: List<Issue>,
    doneOpen: Boolean,
    canceledOpen: Boolean,
    nowMs: Long,
    lanes: List<Lane>? = null,
    grouping: Grouping = Grouping.None,
    isLaneClosed: (String) -> Boolean = { false },
    /** False where a filter asks for the canceled issues: they cannot be put away then. */
    canceledCloses: Boolean = true,
): List<GroupedListItem> {
    if (issues.isEmpty()) return emptyList()
    val out = ArrayList<GroupedListItem>(issues.size + 16)

    fun appendStatusGroups(laneId: String, subset: List<Issue>, leadingDivider: Boolean) {
        val byStatus = subset.groupBy { it.status }
        var firstGroup = !leadingDivider
        for (status in LIST_ORDER) {
            if (!canceledOpen && status == IssueStatus.Canceled.wire) continue
            val group = byStatus[status]?.sortedWith(byRank) ?: continue
            if (group.isEmpty()) continue
            val isDone = status == IssueStatus.Done.wire
            val isCanceled = status == IssueStatus.Canceled.wire
            val open = !isDone || doneOpen
            if (!firstGroup) {
                out += GroupedListItem.GroupDivider("$laneId:$status")
            }
            firstGroup = false
            out += GroupedListItem.StatusHeader(
                laneId = laneId,
                status = status,
                count = group.size,
                collapsible = isDone || (isCanceled && canceledCloses),
                open = open,
                recentDoneCount = if (isDone) doneRecent(group, nowMs) else 0,
            )
            if (open) {
                for (item in group) {
                    out += GroupedListItem.IssueRow(laneId = laneId, issue = item)
                }
            }
        }
    }

    if (lanes != null) {
        lanes.forEachIndexed { idx, lane ->
            val mine = issues.filter(lane.match)
            val visibleCount = mine.count { canceledOpen || it.status != IssueStatus.Canceled.wire }
            val closed = isLaneClosed(lane.id)
            if (idx > 0) {
                out += GroupedListItem.GroupDivider("lane:${lane.id}")
            }
            out += GroupedListItem.LaneHeader(
                lane = lane,
                grouping = grouping,
                count = visibleCount,
                closed = closed,
            )
            if (!closed) {
                appendStatusGroups(lane.id, mine, leadingDivider = false)
            }
        }
    } else {
        appendStatusGroups(ALL_LANE, issues, leadingDivider = false)
    }

    val canceledCount = issues.count { it.status == IssueStatus.Canceled.wire }
    if (canceledCount > 0 && !canceledOpen) {
        out += GroupedListItem.ShowCanceledFooter(canceledCount)
    }
    return out
}

/** High-performance virtualized grouped issue list used by My issues and Project list view. */
@Composable
fun GroupedIssueList(
    issues: List<Issue>,
    view: Replica,
    me: String,
    nowMs: Long,
    doneOpen: Boolean,
    canceledOpen: Boolean,
    onToggleDone: () -> Unit,
    onToggleCanceled: () -> Unit,
    onOpenIssue: (String) -> Unit,
    modifier: Modifier = Modifier,
    showProjectIcon: Boolean = false,
    lanes: List<Lane>? = null,
    grouping: Grouping = Grouping.None,
    isLaneClosed: (String) -> Boolean = { false },
    onToggleLane: (String) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    highlightedIssueKey: String? = null,
    onIssueLongPress: ((CtxMenuAnchor) -> Unit)? = null,
) {
    val marks = remember(view, me) { IssueMarksIndex.build(view, me) }
    val items = remember(issues, doneOpen, canceledOpen, nowMs, lanes, grouping, isLaneClosed) {
        buildGroupedListItems(
            issues = issues,
            doneOpen = doneOpen,
            canceledOpen = canceledOpen,
            nowMs = nowMs,
            lanes = lanes,
            grouping = grouping,
            isLaneClosed = isLaneClosed,
        )
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = pillContentPadding(top = 4.dp),
    ) {
        groupedIssueListItems(
            items = items,
            view = view,
            marks = marks,
            nowMs = nowMs,
            showProjectIcon = showProjectIcon,
            onToggleDone = onToggleDone,
            onToggleCanceled = onToggleCanceled,
            onToggleLane = onToggleLane,
            onOpenIssue = onOpenIssue,
            highlightedIssueKey = highlightedIssueKey,
            onIssueLongPress = onIssueLongPress,
        )
    }
}

/**
 * Emits flat virtualized grouped-issue items directly into a parent [LazyColumn] (such as
 * [com.uesteibar.zirkular.ui.components.ZkLargeTitleScaffold]) so the page header, pinned
 * controls, group headers, and issue rows share one continuous scroll surface.
 */
fun LazyListScope.groupedIssueListItems(
    items: List<GroupedListItem>,
    view: Replica,
    marks: IssueMarksIndex,
    nowMs: Long,
    showProjectIcon: Boolean,
    onToggleDone: () -> Unit,
    onToggleCanceled: () -> Unit,
    onToggleLane: (String) -> Unit,
    onOpenIssue: (String) -> Unit,
    highlightedIssueKey: String? = null,
    onIssueLongPress: ((CtxMenuAnchor) -> Unit)? = null,
    epicLaneEnd: EpicLaneEnd? = null,
) {
    items(
        items = items,
        key = { it.itemKey },
        contentType = { it::class },
    ) { entry ->
        when (entry) {
            is GroupedListItem.GroupDivider -> {
                ZkDivider(Modifier.padding(top = 8.dp))
            }
            is GroupedListItem.LaneHeader -> {
                ListLaneHeader(
                    lane = entry.lane,
                    grouping = entry.grouping,
                    view = view,
                    count = entry.count,
                    closed = entry.closed,
                    onToggle = { onToggleLane(entry.lane.id) },
                    epicEnd = epicLaneEnd,
                )
            }
            is GroupedListItem.StatusHeader -> {
                StatusGroupHeader(
                    status = entry.status,
                    count = entry.count,
                    collapsible = entry.collapsible,
                    open = entry.open,
                    recentDoneCount = entry.recentDoneCount,
                    onToggle = if (entry.status == IssueStatus.Done.wire) onToggleDone else onToggleCanceled,
                )
            }
            is GroupedListItem.IssueRow -> {
                IssueRowItem(
                    issue = entry.issue,
                    view = view,
                    marks = marks,
                    nowMs = nowMs,
                    showProjectIcon = showProjectIcon,
                    onClick = { onOpenIssue(entry.issue.key) },
                    highlighted = entry.issue.key == highlightedIssueKey,
                    onLongPress = onIssueLongPress,
                )
            }
            is GroupedListItem.ShowCanceledFooter -> {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onToggleCanceled)
                        .padding(horizontal = ZkDimens.page, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ZkText(
                        text = "Show ${entry.count} canceled",
                        style = Zk.type.secondary,
                        color = Zk.colors.t3,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusGroupHeader(
    status: String,
    count: Int,
    collapsible: Boolean,
    open: Boolean,
    recentDoneCount: Int,
    onToggle: () -> Unit,
) {
    val c = Zk.colors
    val label = STATUS_LABEL[status] ?: status
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .then(if (collapsible) Modifier.clickable(role = Role.Button, onClick = onToggle) else Modifier)
            .padding(horizontal = ZkDimens.page, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (collapsible) {
            ZkIcon(
                icon = if (open) ZkIcons.ChevronDown else ZkIcons.ChevronRight,
                tint = c.t3,
                size = 14.dp,
            )
        }
        ZkText(
            text = label,
            modifier = Modifier.semantics { heading() },
            style = Zk.type.secondary,
            color = c.t3,
        )
        ZkText(
            text = "$count",
            style = Zk.type.secondary,
            color = c.t4,
        )
        Spacer(Modifier.weight(1f))
        if (recentDoneCount > 0) {
            ZkText(
                text = "$recentDoneCount in the last 24h",
                style = Zk.type.caption,
                color = c.t4,
            )
        }
    }
}

/** What ends the header of an epic's group: how far along the epic is, and its menu. */
typealias EpicLaneEnd = @Composable (epicId: String) -> Unit

private val EPIC_LANE_INSET = 12.dp
private val EPIC_LANE_SHAPE = RoundedCornerShape(12.dp)

@Composable
fun ListLaneHeader(
    lane: Lane,
    grouping: Grouping,
    view: Replica,
    count: Int,
    closed: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    epicEnd: EpicLaneEnd? = null,
    /** Room at the sides of the header: a board's column has its own. */
    inset: Dp = EPIC_LANE_INSET,
) {
    val c = Zk.colors
    val onEpicLane = grouping == Grouping.Epic && epicEnd != null
    Row(
        modifier
            .fillMaxWidth()
            .then(if (onEpicLane) Modifier.padding(horizontal = inset, vertical = 4.dp).clip(EPIC_LANE_SHAPE).background(c.wash) else Modifier)
            .heightIn(min = 42.dp)
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(horizontal = if (onEpicLane) ZkDimens.page - EPIC_LANE_INSET else ZkDimens.page, vertical = if (onEpicLane) 0.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ZkIcon(
            icon = if (closed) ZkIcons.ChevronRight else ZkIcons.ChevronDown,
            tint = c.t3,
            size = 15.dp,
        )
        LaneLeadIcon(lane = lane, grouping = grouping, view = view)
        ZkText(
            text = lane.label,
            modifier = Modifier.weight(1f, fill = onEpicLane).semantics { heading() },
            style = Zk.type.label,
            color = c.t1,
        )
        if (onEpicLane && lane.id != NO_LANE) epicEnd(lane.id) else ZkText("$count", style = Zk.type.secondary, color = c.t4)
    }
}

@Composable
fun LaneLeadIcon(lane: Lane, grouping: Grouping, view: Replica) {
    val c = Zk.colors
    when (grouping) {
        Grouping.Project -> {
            ZkProjectIcon(
                project = lane.projectId?.let { view.projects[it] },
                size = 16.dp,
                tint = c.t2,
            )
        }
        Grouping.Epic -> {
            ZkIcon(ZkIcons.Layers, tint = c.t2, size = 16.dp)
        }
        Grouping.Assignee -> {
            val member = lane.assigneeId?.let { view.members[it] }
            if (member != null) {
                ZkAvatar(member, size = 18.dp)
            } else {
                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                    IssueAvatarWithClaim(member = null, hasActiveClaim = false, cutoutColor = c.bg, size = 18.dp)
                }
            }
        }
        Grouping.None -> Unit
    }
}

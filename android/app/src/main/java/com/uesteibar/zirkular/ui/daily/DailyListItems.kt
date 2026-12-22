package com.uesteibar.zirkular.ui.daily

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.ctxmenu.CtxMenuAnchor
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.lists.IssueMarksIndex
import com.uesteibar.zirkular.ui.lists.issueStatusOf
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import java.time.LocalDate
import java.time.ZonedDateTime

private val TIME_GAP = 10.dp
private const val COMPLETED_GROUP_ID = "completed"

/**
 * Emits Daily view sections directly into a parent [androidx.compose.foundation.lazy.LazyColumn]
 * (such as [com.uesteibar.zirkular.ui.components.ZkLargeTitleScaffold]):
 * - Overdue group (on today only, with overdue date labels in strong text color)
 * - Grouped open issues for [selectedDay] (Project / Status / None), those with a time first and set a little apart
 * - Quiet empty state when no open or overdue issues exist for [selectedDay]
 * - Folded Completed group at the bottom when "Show done issues" is on and [content.completed] is non-empty
 */
fun LazyListScope.dailyIssueListItems(
    content: DailyDayContent,
    selectedDay: LocalDate,
    today: LocalDate,
    grouping: DailyGrouping,
    singleProject: Boolean,
    completedOpen: Boolean,
    onToggleCompleted: () -> Unit,
    view: Replica,
    me: String,
    marks: IssueMarksIndex,
    nowMs: Long,
    now: ZonedDateTime,
    actions: DailyActionController,
    onOpenIssue: (String) -> Unit,
    highlightedIssueKey: String? = null,
    onIssueLongPress: ((CtxMenuAnchor) -> Unit)? = null,
    upcoming: Map<String, UpcomingIssue> = emptyMap(),
    onOpenRecurring: (projectId: String, id: String) -> Unit = { _, _ -> },
    showAssignee: Boolean = true,
) {
    var hasEmittedSection = false

    if (content.overdue.isNotEmpty()) {
        hasEmittedSection = true
        item(key = "daily:hdr:overdue", contentType = "daily_hdr") {
            DailyGroupHeader(
                label = "Overdue",
                count = content.overdue.size,
                strong = true,
            )
        }
        items(
            items = content.overdue,
            key = { "daily:overdue:${it.key}" },
            contentType = { "daily_row" },
        ) { issue ->
            DailySwipeRow(
                issue = issue,
                view = view,
                marks = marks,
                nowMs = nowMs,
                showProjectIcon = !singleProject,
                due = dailyDue(issue, now, withDay = true),
                dimmed = false,
                highlighted = issue.key == highlightedIssueKey,
                completingTarget = actions.completing[issue.key],
                folding = issue.key in actions.folding,
                onClick = { onOpenIssue(issue.key) },
                onLongPress = onIssueLongPress,
                onToggleDone = { actions.toggleDone(issue, view, me) },
                onOpenDateSheet = { actions.openDateSheet(issue.key) },
                showAssignee = showAssignee,
            )
        }
    }

    val showProjectIconOnOpen = !singleProject && grouping != DailyGrouping.Project
    content.groups.forEach { group ->
        if (hasEmittedSection && group.label != null) {
            item(key = "daily:div:${group.id}", contentType = "daily_div") {
                ZkDivider(Modifier.padding(top = 8.dp))
            }
        }
        if (group.label != null) {
            item(key = "daily:hdr:${group.id}", contentType = "daily_hdr") {
                DailyGroupHeader(
                    label = group.label,
                    count = group.issues.size,
                    leading = when {
                        group.projectId != null -> {
                            { ZkProjectIcon(view.projects[group.projectId], size = 14.dp, tint = Zk.colors.t3) }
                        }
                        group.status != null -> {
                            { StatusGlyph(issueStatusOf(group.status), size = 14.dp) }
                        }
                        else -> null
                    },
                )
            }
        }
        hasEmittedSection = true
        rowsWithTimeGap(
            issues = group.issues,
            groupId = group.id,
            folding = { it in actions.folding },
            key = { "daily:open:${group.id}:${it.key}" },
            contentType = { if (isUpcoming(it)) "daily_upcoming" else "daily_row" },
        ) { issue ->
            val row = upcoming[issue.key]
            if (row != null) {
                DailyUpcomingRow(row, view, today, showProjectIconOnOpen, showAssignee, onOpenRecurring)
                return@rowsWithTimeGap
            }
            DailySwipeRow(
                issue = issue,
                view = view,
                marks = marks,
                nowMs = nowMs,
                showProjectIcon = showProjectIconOnOpen,
                due = dailyDue(issue, now),
                dimmed = false,
                highlighted = issue.key == highlightedIssueKey,
                completingTarget = actions.completing[issue.key],
                folding = issue.key in actions.folding,
                showAssignee = showAssignee,
                onClick = { onOpenIssue(issue.key) },
                onLongPress = onIssueLongPress,
                onToggleDone = { actions.toggleDone(issue, view, me) },
                onOpenDateSheet = { actions.openDateSheet(issue.key) },
            )
        }
    }

    if (content.isEmptyOpen) {
        val rel = relativeDayLabel(selectedDay, today)
        val title = if (rel != null) {
            "Nothing due ${rel.lowercase()}"
        } else {
            "Nothing due on ${longDayLabel(selectedDay)}"
        }
        item(key = "daily:empty", contentType = "daily_empty") {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 44.dp),
                contentAlignment = Alignment.Center,
            ) {
                ZkEmptyState(
                    icon = ZkIcons.CalendarCheck,
                    title = title,
                    message = "Issues with this due date show here. New issue sets it for you.",
                )
            }
        }
    }

    if (content.completed.isNotEmpty()) {
        if (hasEmittedSection || content.isEmptyOpen) {
            item(key = "daily:div:completed", contentType = "daily_div") {
                ZkDivider(Modifier.padding(top = 8.dp))
            }
        }
        item(key = "daily:hdr:completed", contentType = "daily_completed_hdr") {
            DailyCompletedHeader(
                count = content.completed.size,
                open = completedOpen,
                onToggle = onToggleCompleted,
            )
        }
        if (completedOpen) {
            rowsWithTimeGap(
                issues = content.completed,
                groupId = COMPLETED_GROUP_ID,
                folding = { it in actions.folding },
                key = { "daily:done:${it.key}" },
                contentType = { "daily_row" },
            ) { issue ->
                DailySwipeRow(
                    issue = issue,
                    view = view,
                    marks = marks,
                    nowMs = nowMs,
                    showProjectIcon = !singleProject,
                    due = dailyDue(issue, now),
                    dimmed = true,
                    highlighted = issue.key == highlightedIssueKey,
                    completingTarget = actions.completing[issue.key],
                    folding = issue.key in actions.folding,
                    showAssignee = showAssignee,
                    onClick = { onOpenIssue(issue.key) },
                    onLongPress = onIssueLongPress,
                    onToggleDone = { actions.toggleDone(issue, view, me) },
                    onOpenDateSheet = { actions.openDateSheet(issue.key) },
                )
            }
        }
    }
}

/**
 * The rows of one group, with a small gap between those with a time and the rest. The gap closes while the last row
 * on either side of it folds away, so the list does not jump when that row leaves.
 */
private fun LazyListScope.rowsWithTimeGap(
    issues: List<Issue>,
    groupId: String,
    folding: (key: String) -> Boolean,
    key: (Issue) -> String,
    contentType: (Issue) -> String,
    row: @Composable (Issue) -> Unit,
) {
    val gapAt = timeGapAt(issues) ?: issues.size
    val timed = issues.subList(0, gapAt)
    val rest = issues.subList(gapAt, issues.size)
    items(timed, key, contentType) { row(it) }
    if (timed.isNotEmpty() && rest.isNotEmpty()) {
        item(key = "daily:gap:$groupId", contentType = "daily_gap") {
            val parts = timed.any { !folding(it.key) } && rest.any { !folding(it.key) }
            val height by animateDpAsState(if (parts) TIME_GAP else 0.dp, tween(FOLD_EXIT_MS.toInt()), label = "daily_time_gap")
            Spacer(Modifier.height(height))
        }
    }
    items(rest, key, contentType) { row(it) }
}

@Composable
private fun DailyGroupHeader(
    label: String,
    count: Int,
    strong: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .padding(horizontal = ZkDimens.page, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leading != null) leading()
        ZkText(
            text = label,
            modifier = Modifier.semantics { heading() },
            style = if (strong) Zk.type.secondary.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium) else Zk.type.secondary,
            color = if (strong) c.t1 else c.t3,
        )
        ZkText(
            text = "$count",
            style = Zk.type.secondary,
            color = c.t4,
        )
    }
}

@Composable
private fun DailyCompletedHeader(
    count: Int,
    open: Boolean,
    onToggle: () -> Unit,
) {
    val c = Zk.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clickable(role = Role.Button, onClickLabel = if (open) "Collapse completed" else "Expand completed", onClick = onToggle)
            .padding(horizontal = ZkDimens.page, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusGlyph(IssueStatus.Done, size = 14.dp)
        ZkText(
            text = "Completed",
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
        ZkIcon(
            icon = if (open) ZkIcons.ChevronDown else ZkIcons.ChevronRight,
            tint = c.t3,
            size = 15.dp,
        )
    }
}

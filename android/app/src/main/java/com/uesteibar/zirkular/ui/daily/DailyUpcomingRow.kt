package com.uesteibar.zirkular.ui.daily

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.api.Occurrence
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkProjectIcon
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.lists.IssueAvatarWithClaim
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import java.time.LocalDate

/** Reads the periods to come between two days, of one project or of all. */
typealias OccurrencesFetch = suspend (from: LocalDate, to: LocalDate, projectId: String?) -> List<Occurrence>

/**
 * Daily's upcoming copies for the days the calendar shows around [shownWeek] and for [selectedDay], of
 * [projectId] or of every project, as rows; one a recurrence a day. They are asked again when a recurrence
 * changes, a copy is made or closes, or the day rolls over; offline there are none, since they cannot be checked.
 */
@Composable
fun rememberUpcomingCopies(
    fetch: OccurrencesFetch?,
    view: Replica,
    live: Boolean,
    shownWeek: LocalDate,
    selectedDay: LocalDate,
    today: LocalDate,
    projectId: String?,
): List<UpcomingIssue> {
    val ranges = remember(shownWeek, selectedDay, today) { rangesToAsk(shownRange(shownWeek), selectedDay, today) }
    val stamp = remember(view) { occurrencesStamp(view) }
    val occurrences by produceState<List<Occurrence>>(emptyList(), fetch, live, ranges, stamp, projectId) {
        if (fetch == null || !live) {
            value = emptyList()
            return@produceState
        }
        // A refused or failed read keeps what was read last; the next change asks again.
        value = runCatching { distinctPeriods(ranges.flatMap { fetch(it.from, it.to, projectId) }) }.getOrNull() ?: value
    }
    return remember(occurrences, view) { upcomingIssues(occurrences, view) }
}

/**
 * A copy a recurring issue will make on its day, as the row it will be, marked by a small repeat icon after its
 * title; a rule with several periods that day shows once, their count in the meta. It cannot be acted on yet: no
 * tick, no swipe, no menu. A tap opens the recurring issue.
 */
@Composable
fun DailyUpcomingRow(
    row: UpcomingIssue,
    view: Replica,
    today: LocalDate,
    showProjectIcon: Boolean,
    showAssignee: Boolean = true,
    onOpenRecurring: (projectId: String, id: String) -> Unit,
) {
    val c = Zk.colors
    val issue = row.issue
    val rec = issue.recurrenceId?.let { view.recurrences[it] }
    val note = rec?.let { upcomingNote(row, it.sentence, today) }
    val label = rec?.let { upcomingLabel(row, it.tz) } ?: issue.title
    val open = { rec?.let { onOpenRecurring(it.projectId, it.id) }; Unit }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ZkDimens.row)
            .clickable(role = Role.Button, onClick = open)
            .clearAndSetSemantics {
                contentDescription = listOfNotNull(label, note).joinToString(". ")
                role = Role.Button
                onClick { open(); true }
            }
            .padding(start = 10.dp, end = ZkDimens.page, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
            StatusGlyph(IssueStatus.Todo, size = 18.dp)
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (showProjectIcon) ZkProjectIcon(project = view.projects[issue.projectId], size = 12.dp, tint = c.t3)
                ZkText(issue.title, Modifier.weight(1f, fill = false), style = Zk.type.body, color = c.t1)
                ZkIcon(ZkIcons.Repeat, tint = c.t3, size = 13.dp)
            }
            if (note != null) ZkText(note, style = Zk.type.caption, color = c.t3)
        }
        if (showAssignee) {
            Spacer(Modifier.width(10.dp))
            IssueAvatarWithClaim(
                member = issue.assigneeId?.let { view.members[it] },
                hasActiveClaim = false,
                cutoutColor = c.bg,
                size = 22.dp,
            )
        }
    }
}

package com.uesteibar.zirkular.widget

import com.uesteibar.zirkular.replica.CardPlace
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.isClosed
import com.uesteibar.zirkular.replica.issuesOf
import com.uesteibar.zirkular.replica.placeOf
import com.uesteibar.zirkular.ui.daily.DailyDue
import com.uesteibar.zirkular.ui.daily.DailyGrouping
import com.uesteibar.zirkular.ui.daily.DoneToggle
import com.uesteibar.zirkular.ui.daily.buildDailyDayContent
import com.uesteibar.zirkular.ui.daily.dailyDue
import com.uesteibar.zirkular.ui.daily.doneToggle
import com.uesteibar.zirkular.ui.daily.timeGapAt
import java.time.Instant
import java.time.ZonedDateTime

/** How long a checked row stays in the widget, checked and struck; a second tap in that time takes the check back. */
const val CHECK_WINDOW_MS = 3_000L

const val OVERDUE_GROUP_LABEL = "Overdue"
private const val OVERDUE_GROUP_ID = "overdue"

/** A row checked in the widget: the issue as it was before the check, and when. */
data class WidgetCheck(val before: Issue, val atMs: Long, val place: CardPlace = CardPlace(before.status))

/** What a tap on a row's round check does in the widget: send the move, or open the issue when it needs a sheet. */
enum class CheckAction { Toggle, OpenIssue }

sealed interface TodayWidgetItem {
    data class Header(val id: String, val label: String, val count: Int, val projectId: String?, val strong: Boolean) : TodayWidgetItem

    /** [gapAfter]: the last of its group with a time, when rows without one follow. */
    data class Row(
        val issue: Issue,
        val due: DailyDue?,
        val checked: Boolean,
        val check: CheckAction,
        val gapAfter: Boolean = false,
    ) : TodayWidgetItem {
        /** A copy a recurrence already made: its row carries the repeat mark. */
        val recurring: Boolean get() = issue.recurrenceId != null
    }
}

data class TodayWidgetContent(val items: List<TodayWidgetItem>) {
    val isEmpty: Boolean get() = items.isEmpty()
}

private fun activeChecks(checks: Map<String, WidgetCheck>, nowMs: Long): Map<String, WidgetCheck> =
    checks.filterValues { nowMs - it.atMs < CHECK_WINDOW_MS }

/**
 * My Daily for the day of [now], as the widget shows it: the groups Daily builds with Project grouping and done hidden,
 * from my issues only. A row checked in the widget keeps its place, as it was, until its window ends.
 */
fun todayWidgetContent(
    view: Replica,
    me: String,
    now: ZonedDateTime,
    checks: Map<String, WidgetCheck>,
): TodayWidgetContent {
    val today = now.toLocalDate()
    val active = activeChecks(checks, now.toInstant().toEpochMilli())
    val myIssues = issuesOf(view)
        .map { active[it.key]?.before ?: it }
        .filter { it.assigneeId == me }
    val day = buildDailyDayContent(myIssues, view, me, today, today, DailyGrouping.Project, showDone = false, zone = now.zone)

    fun row(shown: Issue, due: DailyDue?, gapAfter: Boolean = false): TodayWidgetItem.Row {
        val current = view.issues.getValue(shown.key)
        val toggle = doneToggle(view, current, me, active[shown.key]?.before?.status, undoing = shown.key in active)
        val check = if (toggle is DoneToggle.Send) CheckAction.Toggle else CheckAction.OpenIssue
        return TodayWidgetItem.Row(shown, due, checked = shown.key in active, check = check, gapAfter = gapAfter)
    }

    val items = buildList {
        if (day.overdue.isNotEmpty()) {
            add(TodayWidgetItem.Header(OVERDUE_GROUP_ID, OVERDUE_GROUP_LABEL, day.overdue.size, projectId = null, strong = true))
            day.overdue.forEach { add(row(it, dailyDue(it, now, withDay = true))) }
        }
        day.groups.forEach { group ->
            add(TodayWidgetItem.Header(group.id, group.label.orEmpty(), group.issues.size, group.projectId, strong = false))
            val gapAt = timeGapAt(group.issues)
            group.issues.forEachIndexed { index, issue -> add(row(issue, dailyDue(issue, now), gapAfter = index + 1 == gapAt)) }
        }
    }
    return TodayWidgetContent(items)
}

/** When what the widget says next changes by the clock alone: a time on it passes, or its day ends. */
fun nextRedraw(content: TodayWidgetContent, now: ZonedDateTime): Instant {
    val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant()
    return content.items.filterIsInstance<TodayWidgetItem.Row>()
        .mapNotNull { row -> row.issue.dueAt?.let(Instant::ofEpochMilli) }
        .filter { it > now.toInstant() }
        .plus(midnight)
        .min()
}

/** The outcome of a tap on a row's check: the move to make, and the checks after it. */
data class CheckTap(val toggle: DoneToggle, val checks: Map<String, WidgetCheck>)

/**
 * A tap on [key]'s check. An open issue is checked (remembered as it was, for [CHECK_WINDOW_MS]); a tap on a
 * row checked inside its window takes the check back to the status it had.
 */
fun tapCheck(view: Replica, me: String, key: String, checks: Map<String, WidgetCheck>, nowMs: Long): CheckTap? {
    val issue = view.issues[key] ?: return null
    val active = activeChecks(checks, nowMs)
    val toggle = doneToggle(view, issue, me, active[key]?.before?.status, undoing = key in active)
    val next = when {
        toggle !is DoneToggle.Send -> active
        isClosed(toggle.target) -> active + (key to WidgetCheck(issue, nowMs, placeOf(view, issue)))
        else -> active - key
    }
    return CheckTap(toggle, next)
}

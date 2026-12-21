package com.uesteibar.zirkular.ui.daily

import com.uesteibar.zirkular.api.Occurrence
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.isClosed
import com.uesteibar.zirkular.ui.lists.IssueFilters
import com.uesteibar.zirkular.ui.lists.applyFilters
import com.uesteibar.zirkular.ui.repeat.nextRows
import java.time.LocalDate

private const val UPCOMING_KEY_PREFIX = "upcoming:"

/** A new copy goes first in its project's Todo, so an upcoming one sorts before every rank. */
private const val UPCOMING_RANK = ""

/**
 * An upcoming row: a recurrence's first period on a day without a copy, as the issue it will become, standing for
 * the [periods] it has that day; [lastAt] is the day's last of them.
 */
data class UpcomingIssue(val issue: Issue, val periods: Int, val lastAt: Long)

fun isUpcoming(issue: Issue): Boolean = issue.key.startsWith(UPCOMING_KEY_PREFIX)

private fun madeKey(recurrenceId: String, at: Long) = "$recurrenceId@$at"

/**
 * Daily's rows for the periods that have no copy yet, each the template as this replica has it, due on the
 * period's day. Queued periods never show: the open copy stands for them. A period whose copy exists here, or
 * whose recurrence is paused or gone here, drops before the server answers again. A recurrence shows once a day,
 * however many periods it has then.
 */
fun upcomingIssues(occurrences: List<Occurrence>, view: Replica): List<UpcomingIssue> {
    val made = view.issues.values.mapNotNullTo(HashSet()) { i -> i.recurrenceId?.let { id -> i.occurrenceAt?.let { madeKey(id, it) } } }
    val rows = LinkedHashMap<String, UpcomingIssue>()
    for (o in occurrences) {
        val rec = view.recurrences[o.recurrenceId] ?: continue
        if (o.queued || rec.paused || rec.projectId !in view.projects || madeKey(rec.id, o.at) in made) continue
        val dayKey = "${rec.id}/${o.day}"
        val row = rows[dayKey]
        if (row != null) {
            val first = minOf(row.issue.occurrenceAt!!, o.at)
            rows[dayKey] = UpcomingIssue(
                issue = row.issue.copy(key = UPCOMING_KEY_PREFIX + madeKey(rec.id, first), createdAt = first, occurrenceAt = first),
                periods = row.periods + 1,
                lastAt = maxOf(row.lastAt, o.at),
            )
            continue
        }
        val t = rec.template
        rows[dayKey] = UpcomingIssue(
            issue = Issue(
                key = UPCOMING_KEY_PREFIX + madeKey(rec.id, o.at),
                projectId = rec.projectId,
                number = 0,
                epicId = t.epicId,
                title = t.title,
                description = t.description,
                status = IssueStatus.Todo.wire,
                assigneeId = t.assigneeId,
                dueDate = o.day,
                complexity = t.complexity,
                labels = t.labels,
                rank = UPCOMING_RANK,
                creatorId = rec.makerId,
                createdAt = o.at,
                updatedAt = rec.updatedAt,
                recurrenceId = rec.id,
                occurrenceAt = o.at,
            ),
            periods = 1,
            lastAt = o.at,
        )
    }
    return rows.values.toList()
}

/** The meta of a row standing for several periods, "every 15 minutes · 40 today"; nothing for a single one. */
fun upcomingNote(row: UpcomingIssue, sentence: String, today: LocalDate): String? {
    if (row.periods < 2) return null
    val day = if (row.issue.dueDate == today.toString()) "today" else "that day"
    return "${sentence.replaceFirstChar { it.lowercase() }} · ${row.periods} $day"
}

/** What a screen reader says of the row: that it repeats, and when its copy is made, in the rule's zone. */
fun upcomingLabel(row: UpcomingIssue, tz: String): String {
    val (first, last) = nextRows(listOf(row.issue.occurrenceAt!!, row.lastAt), tz)
    val title = row.issue.title
    if (row.periods > 1) return "$title, repeats, ${row.periods} copies from ${first.time} to ${last.time}"
    val day = LocalDate.parse(row.issue.dueDate!!)
    return "$title, repeats, created ${longDayLabel(day)} at ${first.time}"
}

/** Which Daily a row is on: whose upcoming copies it shows. */
sealed interface DailyPage {
    /** My issues: the recurrences whose template assigns [memberId]. */
    data class Mine(val memberId: String) : DailyPage

    /** A project's page, or one of its epics. */
    data class Project(val projectId: String, val epicId: String? = null) : DailyPage

    data object All : DailyPage
}

/** The upcoming rows [page] shows, narrowed by its [filters] as they narrow real issues. */
fun upcomingOnPage(rows: List<Issue>, page: DailyPage, filters: IssueFilters = IssueFilters()): List<Issue> {
    val scoped = when (page) {
        is DailyPage.Mine -> rows.filter { it.assigneeId == page.memberId }
        is DailyPage.Project -> rows.filter { it.projectId == page.projectId && (page.epicId == null || it.epicId == page.epicId) }
        DailyPage.All -> rows
    }
    return applyFilters(scoped, filters)
}

/** Inclusive calendar days. The month grid shows at most six weeks, under the server's limit of 62 days. */
data class DayRange(val from: LocalDate, val to: LocalDate) {
    operator fun contains(day: LocalDate): Boolean = day in from..to
}

/** The days the calendar shows around [weekMonday], open or folded: its month's grid. */
fun shownRange(weekMonday: LocalDate): DayRange = monthGridForWeek(weekMonday).days.let { DayRange(it.first(), it.last()) }

/**
 * The calendar's days, and the selected day's week too when the calendar was paged away from it, each from
 * [today] on: a past day has no upcoming period, since one that passed is a copy or waits in the queue.
 */
fun rangesToAsk(shown: DayRange, day: LocalDate, today: LocalDate): List<DayRange> {
    val monday = mondayOf(day)
    val ranges = if (day in shown) listOf(shown) else listOf(shown, DayRange(monday, monday.plusDays(6)))
    return ranges.filter { it.to >= today }.map { if (it.from < today) it.copy(from = today) else it }
}

/**
 * What the server's upcoming periods depend on: each recurrence, and which copies exist and are closed. A new
 * stamp means asking again; other edits, a copy's move between open statuses among them, do not.
 */
fun occurrencesStamp(view: Replica): String =
    (
        view.recurrences.values.map { "${it.id}:${it.updatedAt}:${it.paused}" } +
            view.issues.values.filter { it.recurrenceId != null }.map { "${it.key}:${isClosed(it.status)}" }
        ).sorted().joinToString(",")

/** Overlapping ranges answer a period twice: each shows once. */
fun distinctPeriods(occurrences: List<Occurrence>): List<Occurrence> = occurrences.distinctBy { madeKey(it.recurrenceId, it.at) }

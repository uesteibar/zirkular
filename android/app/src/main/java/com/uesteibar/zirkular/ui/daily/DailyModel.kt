package com.uesteibar.zirkular.ui.daily

import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.replica.Issue
import com.uesteibar.zirkular.replica.LIST_ORDER
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.replica.STATUS_LABEL
import com.uesteibar.zirkular.replica.byRank
import com.uesteibar.zirkular.replica.dueLabel
import com.uesteibar.zirkular.replica.dueOf
import com.uesteibar.zirkular.replica.isClosed
import com.uesteibar.zirkular.replica.isOverdue
import com.uesteibar.zirkular.replica.isoDay
import com.uesteibar.zirkular.replica.issueNumberKey
import com.uesteibar.zirkular.replica.projectsPersonalFirst
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val LONG_DAY_FMT = DateTimeFormatter.ofPattern("EEE d MMM", Locale.US)
private val WEEKDAY_FMT = DateTimeFormatter.ofPattern("EEE", Locale.US)
private val SHORT_DAY_FMT = DateTimeFormatter.ofPattern("d MMM", Locale.US)
private val MONTH_YEAR_FMT = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)
private val OPEN_STATUS_ORDER: List<String> = LIST_ORDER.filterNot(::isClosed)

/** Grouping options inside Daily view. */
enum class DailyGrouping(val wire: String, val label: String) {
    Project("project", "Project"),
    Status("status", "Status"),
    None("none", "None"),
}

/** Groupings available in Daily: single project pages default to Status and omit redundant Project grouping. */
fun availableDailyGroupings(singleProject: Boolean): List<DailyGrouping> =
    if (singleProject) listOf(DailyGrouping.Status, DailyGrouping.None)
    else listOf(DailyGrouping.Project, DailyGrouping.Status, DailyGrouping.None)

/** Default Daily grouping: Project on My issues and All projects, Status on a single project page. */
fun defaultDailyGrouping(singleProject: Boolean): DailyGrouping =
    if (singleProject) DailyGrouping.Status else DailyGrouping.Project

/** Monday of the ISO week containing [day]. */
fun mondayOf(day: LocalDate): LocalDate =
    day.minusDays((day.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong())

/** Monday of the week following [today]'s week (matches demo `nextMonday`). */
fun nextMondayAfter(today: LocalDate): LocalDate = mondayOf(today).plusWeeks(1)

/** Seven consecutive days starting at [weekMonday] (Monday..Sunday). */
fun weekDays(weekMonday: LocalDate): List<LocalDate> =
    List(7) { offset -> weekMonday.plusDays(offset.toLong()) }

/**
 * Full Monday-first month grid anchored around [weekMonday].
 * The displayed month is the month of Thursday of [weekMonday] (ISO week-month rule, matching `round2.js`).
 */
data class MonthGrid(
    val year: Int,
    val month: Int,
    val startMonday: LocalDate,
    val rows: Int,
    val weekIndex: Int,
    val days: List<LocalDate>,
) {
    val yearMonth: YearMonth get() = YearMonth.of(year, month)

    /** 0-based cell index of [day] inside [days], or -1 when outside this month grid. */
    fun indexOf(day: LocalDate): Int {
        val diff = ChronoUnit.DAYS.between(startMonday, day).toInt()
        return if (diff in 0 until days.size) diff else -1
    }
}

/** Builds the Monday-first [MonthGrid] for the month containing Thursday of [weekMonday]. */
fun monthGridForWeek(weekMonday: LocalDate): MonthGrid {
    val monday = mondayOf(weekMonday)
    val thursday = monday.plusDays(3)
    val ym = YearMonth.of(thursday.year, thursday.monthValue)
    val startMonday = mondayOf(ym.atDay(1))
    val lastMonday = mondayOf(ym.atEndOfMonth())
    val rows = (ChronoUnit.DAYS.between(startMonday, lastMonday) / 7L).toInt() + 1
    val weekIndex = (ChronoUnit.DAYS.between(startMonday, monday) / 7L).toInt().coerceIn(0, rows - 1)
    val days = List(rows * 7) { offset -> startMonday.plusDays(offset.toLong()) }
    return MonthGrid(
        year = ym.year,
        month = ym.monthValue,
        startMonday = startMonday,
        rows = rows,
        weekIndex = weekIndex,
        days = days,
    )
}

/**
 * Advances the month shown by [weekMonday] by [deltaMonths] and returns the first ISO week Monday
 * whose Thursday lies inside that target month.
 */
fun stepMonthWeek(weekMonday: LocalDate, deltaMonths: Long): LocalDate {
    val current = monthGridForWeek(weekMonday).yearMonth
    val target = current.plusMonths(deltaMonths)
    // Day 4 of any month always lies in the first week whose Thursday is inside `target`.
    return mondayOf(target.atDay(4))
}

/** "Today", "Tomorrow", "Yesterday", or null for any other date. */
fun relativeDayLabel(day: LocalDate, today: LocalDate): String? = when (day) {
    today -> "Today"
    today.plusDays(1) -> "Tomorrow"
    today.minusDays(1) -> "Yesterday"
    else -> null
}

/** "Wed 23 Dec" (matches Variant D header). */
fun longDayLabel(day: LocalDate): String = day.format(LONG_DAY_FMT)

/** "23 Dec", or "23 Dec 2027" when in a different year from [today]. */
fun shortDayLabel(day: LocalDate, today: LocalDate): String {
    val base = day.format(SHORT_DAY_FMT)
    return if (day.year == today.year) base else "$base ${day.year}"
}

/** "December 2026". */
fun monthHeaderLabel(year: Int, month: Int): String = LocalDate.of(year, month, 1).format(MONTH_YEAR_FMT)

/** Primary Daily header label when the month is closed ("Today", "Tomorrow", "Yesterday", else "Wed 23 Dec"). */
fun dailyHeaderTitle(day: LocalDate, today: LocalDate): String =
    relativeDayLabel(day, today) ?: longDayLabel(day)

/** Secondary Daily header label shown beside the title ("Mon 21 Dec" for relative days, or year when another year). */
fun dailyHeaderSubtitle(day: LocalDate, today: LocalDate): String? = when {
    relativeDayLabel(day, today) != null -> longDayLabel(day)
    day.year != today.year -> day.year.toString()
    else -> null
}

/** Chip label for New Issue sheet ("Due Today", "Due Tomorrow, 15:00", "Due Dec 23", "Due Dec 23, 15:00"). */
fun newIssueDueChipLabel(due: Due, today: LocalDate): String =
    listOfNotNull("Due ${nearDayLabel(due.day, today)}", due.time).joinToString(", ")

/** The same for a date read from words: with its weekday ("Due Fri, Jan 1, 2027"), so that a wrong reading shows. */
fun newIssueWordsDueLabel(due: Due, today: LocalDate): String {
    val day = runCatching { LocalDate.parse(due.day) }.getOrNull()?.takeIf { relativeDayLabel(it, today) == null }
        ?: return newIssueDueChipLabel(due, today)
    return "Due ${day.format(WEEKDAY_FMT)}, ${dueLabel(due, today)}"
}

/** A day by its name when it has one ("Yesterday"), else its date ("Dec 19"). */
private fun nearDayLabel(day: String, today: LocalDate): String =
    runCatching { LocalDate.parse(day) }.getOrNull()?.let { relativeDayLabel(it, today) } ?: dueLabel(day, today)

/** An overdue day alone by its name when it has one, with a time as everywhere ("Dec 19, 15:00"). */
private fun overdueLabel(due: Due, today: LocalDate): String =
    if (due.time == null) nearDayLabel(due.day, today) else dueLabel(due, today)

/** What a Daily row says of its due date at its end, [late] in the strong style. */
data class DailyDue(val label: String, val late: Boolean)

/** The page says the day, so a row says its time. The Overdue group holds other days, so there it says the day too ([withDay]). */
fun dailyDue(issue: Issue, now: ZonedDateTime, withDay: Boolean = false): DailyDue? {
    val due = dueOf(issue, now.zone) ?: return null
    val label = if (withDay) overdueLabel(due, now.toLocalDate()) else due.time
    return label?.let { DailyDue(it, late = isOverdue(issue, now)) }
}

/** Where the rows with a time end and others follow: the index of the first one without, null when a list has only one kind. */
fun timeGapAt(issues: List<Issue>): Int? =
    issues.indexOfFirst { it.dueAt == null }.takeIf { it > 0 }

/** True for open issues that can appear in Daily (not Done, not Canceled). */
fun isDailyOpen(issue: Issue): Boolean = !isClosed(issue.status)

/** The reader's due day ascending, an issue with none last; in a day those with a time first, by moment. */
private fun byDue(zone: ZoneId): Comparator<Issue> =
    compareBy<Issue, String?>(nullsLast()) { dueOf(it, zone)?.day }.thenBy(nullsLast()) { it.dueAt }

/** The key's prefix, then its number ascending, a key with no number last: ZIR-9 before ZIR-12. */
private val byKey = Comparator<Issue> { a, b ->
    val prefix = a.key.substringBefore('-').compareTo(b.key.substringBefore('-'))
    if (prefix != 0) {
        prefix
    } else {
        compareValues(issueNumberKey(a.key) ?: Long.MAX_VALUE, issueNumberKey(b.key) ?: Long.MAX_VALUE)
    }
}

/** An upcoming copy's period: two of one project on a day share the empty rank, so the earlier comes first. */
private val byPeriod = Comparator<Issue> { a, b -> compareValues(a.occurrenceAt, b.occurrenceAt) }

/**
 * Daily's one row order, shared by every list in it: due day and time, then rank, then the project's place in [projectOrder]
 * (a project it misses last), then an upcoming copy's period, then the key. Equal ranks are common across projects,
 * so the later keys decide the order.
 */
fun dailyOrder(zone: ZoneId, projectOrder: List<String>): Comparator<Issue> {
    val projectIndex = projectOrder.withIndex().associate { (index, id) -> id to index }
    val byProject = Comparator<Issue> { a, b ->
        (projectIndex[a.projectId] ?: projectOrder.size).compareTo(projectIndex[b.projectId] ?: projectOrder.size)
    }
    return byDue(zone).thenComparing(byRank).thenComparing(byProject).thenComparing(byPeriod).thenComparing(byKey)
}

/** Open issues due on a day before [today], in Daily's row order. Issues without a due date never appear. */
fun overdueIssues(issues: List<Issue>, today: LocalDate, zone: ZoneId, projectOrder: List<String>): List<Issue> {
    val todayIso = isoDay(today)
    return issues
        .filter { issue -> isDailyOpen(issue) && dueOf(issue, zone)?.let { it.day < todayIso } == true }
        .sortedWith(dailyOrder(zone, projectOrder))
}

/** Open issues due on [day], in Daily's row order. */
fun dayOpenIssues(issues: List<Issue>, day: LocalDate, zone: ZoneId, projectOrder: List<String>): List<Issue> {
    val dayIso = isoDay(day)
    return issues
        .filter { dueOf(it, zone)?.day == dayIso && isDailyOpen(it) }
        .sortedWith(dailyOrder(zone, projectOrder))
}

/** Done issues due on [day], in Daily's row order. Canceled issues never appear in Daily. */
fun dayCompletedIssues(issues: List<Issue>, day: LocalDate, zone: ZoneId, projectOrder: List<String>): List<Issue> {
    val dayIso = isoDay(day)
    return issues
        .filter { dueOf(it, zone)?.day == dayIso && it.status == IssueStatus.Done.wire }
        .sortedWith(dailyOrder(zone, projectOrder))
}

/**
 * Open issues per ISO day (`YYYY-MM-DD`), the work that fills each day's glass in the calendar.
 * Open overdue issues count on [today], so past days stay empty; done, canceled and undated issues never count.
 */
fun openWorkByDay(issues: List<Issue>, today: LocalDate, zone: ZoneId): Map<String, Int> {
    val todayIso = isoDay(today)
    val work = HashMap<String, Int>()
    for (issue in issues) {
        val due = dueOf(issue, zone)
        if (due == null || !isDailyOpen(issue)) continue
        val day = maxOf(due.day, todayIso)
        work[day] = (work[day] ?: 0) + 1
    }
    return work
}

private const val GLASS_FULL = 10

/** How full a day's glass is, from 0 to 1: a tenth per open issue, full at [GLASS_FULL]. */
fun glassLevel(open: Int): Float = open.coerceAtMost(GLASS_FULL).toFloat() / GLASS_FULL

/** One section of open issues on a Daily day. */
data class DailyGroup(
    val id: String,
    val label: String?,
    val projectId: String? = null,
    val status: String? = null,
    val issues: List<Issue>,
)

/** Computed sections for [selectedDay] in Daily view. */
data class DailyDayContent(
    val overdue: List<Issue>,
    val groups: List<DailyGroup>,
    val completed: List<Issue>,
) {
    val isEmptyOpen: Boolean get() = overdue.isEmpty() && groups.isEmpty()
}

/**
 * Builds the Daily sections for [selectedDay]:
 * - Overdue open issues appear at the top on [today] only.
 * - Open issues due on [selectedDay] are grouped by [grouping] (Project / Status / None), manual order inside.
 * - Done issues due on [selectedDay] appear in [DailyDayContent.completed] only when [showDone] is true.
 * - Canceled issues and issues with no due date never appear.
 */
fun buildDailyDayContent(
    issues: List<Issue>,
    view: Replica,
    memberId: String,
    selectedDay: LocalDate,
    today: LocalDate,
    grouping: DailyGrouping,
    showDone: Boolean,
    zone: ZoneId,
): DailyDayContent {
    val projectOrder = projectsPersonalFirst(view, memberId).map { it.id }
    val overdue = if (selectedDay == today) overdueIssues(issues, today, zone, projectOrder) else emptyList()
    val open = dayOpenIssues(issues, selectedDay, zone, projectOrder)
    val groups = groupDailyOpenIssues(open, view, projectOrder, grouping, selectedDay, today, hasOverdue = overdue.isNotEmpty())
    val completed = if (showDone) dayCompletedIssues(issues, selectedDay, zone, projectOrder) else emptyList()
    return DailyDayContent(overdue = overdue, groups = groups, completed = completed)
}

private fun groupDailyOpenIssues(
    open: List<Issue>,
    view: Replica,
    orderedIds: List<String>,
    grouping: DailyGrouping,
    selectedDay: LocalDate,
    today: LocalDate,
    hasOverdue: Boolean,
): List<DailyGroup> {
    if (open.isEmpty()) return emptyList()
    return when (grouping) {
        DailyGrouping.None -> listOf(
            DailyGroup(
                id = "all",
                label = if (hasOverdue) dailyHeaderTitle(selectedDay, today) else null,
                issues = open,
            ),
        )
        DailyGrouping.Status -> {
            val byStatus = open.groupBy { it.status }
            OPEN_STATUS_ORDER.mapNotNull { status ->
                val list = byStatus[status] ?: return@mapNotNull null
                DailyGroup(
                    id = "status:$status",
                    label = STATUS_LABEL[status] ?: status,
                    status = status,
                    issues = list,
                )
            }
        }
        DailyGrouping.Project -> {
            val byProject = open.groupBy { it.projectId }
            val seen = HashSet<String>(orderedIds.size)
            val result = ArrayList<DailyGroup>(byProject.size)
            for (pid in orderedIds) {
                val list = byProject[pid] ?: continue
                seen += pid
                result += DailyGroup(
                    id = "project:$pid",
                    label = view.projects[pid]?.name ?: pid,
                    projectId = pid,
                    issues = list,
                )
            }
            for ((pid, list) in byProject) {
                if (pid in seen) continue
                result += DailyGroup(
                    id = "project:$pid",
                    label = view.projects[pid]?.name ?: pid,
                    projectId = pid,
                    issues = list,
                )
            }
            result
        }
    }
}

/** Status to restore when unchecking a Done issue in Daily: its prior open status, or Todo when unknown. */
fun reopenStatusFor(previousStatus: String?): String =
    previousStatus?.takeIf { !isClosed(it) } ?: IssueStatus.Todo.wire

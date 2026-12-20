package com.uesteibar.zirkular.replica

import com.uesteibar.zirkular.model.IssueStatus
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/*
 * A due date is a calendar day, `YYYY-MM-DD`, with no time and no zone: these read it as the reader's local day
 * (web/src/ui/dueDate.ts).
 */

private val SHORT = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private val MONTH_TITLE = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)
private const val DAYS_IN_WEEK = 7

private fun parseDay(day: String): LocalDate? = try {
    LocalDate.parse(day)
} catch (_: DateTimeParseException) {
    null
}

/** The `YYYY-MM-DD` of a calendar day. */
fun isoDay(day: LocalDate): String = day.toString()

/** "Dec 20", and "Dec 20, 2027" when the year is not the current one. */
fun dueLabel(day: String, today: LocalDate): String {
    val d = parseDay(day) ?: return day
    val text = d.format(SHORT)
    return if (d.year == today.year) text else "$text, ${d.year}"
}

/** Past its day and still open. A closed issue is never overdue; the day itself is not late yet. */
fun isOverdue(day: String?, status: String, today: LocalDate): Boolean =
    !day.isNullOrEmpty() && !isClosed(status) && day < isoDay(today)

fun isClosed(status: String): Boolean = status == IssueStatus.Done.wire || status == IssueStatus.Canceled.wire

/** The weeks of a month, Monday first: each cell is a `YYYY-MM-DD` or null for padding. [month] counts from 1. */
fun monthGrid(year: Int, month: Int): List<List<String?>> {
    val first = LocalDate.of(year, month, 1)
    val lead = first.dayOfWeek.value - DayOfWeek.MONDAY.value
    val cells = MutableList<String?>(lead) { null }
    for (d in 1..first.lengthOfMonth()) cells += isoDay(first.withDayOfMonth(d))
    while (cells.size % DAYS_IN_WEEK != 0) cells += null
    return cells.chunked(DAYS_IN_WEEK)
}

/** "December 2026". */
fun monthTitle(year: Int, month: Int): String = LocalDate.of(year, month, 1).format(MONTH_TITLE)

/** The year and month a picker opens on: the due date, else today. */
fun openOn(day: String?, today: LocalDate): Pair<Int, Int> {
    val d = day?.let(::parseDay) ?: today
    return d.year to d.monthValue
}

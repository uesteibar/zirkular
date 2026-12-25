package com.uesteibar.zirkular.replica

import kotlinx.serialization.Serializable
import com.uesteibar.zirkular.api.IssuePatch
import com.uesteibar.zirkular.model.IssueStatus
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/*
 * A due day is a calendar day, `YYYY-MM-DD`, with no zone: these read it as the reader's local day
 * (web/src/ui/dueDate.ts).
 */

private val SHORT = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private val MONTH_TITLE = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)
private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private const val DAYS_IN_WEEK = 7

/** When something is due, as the reader's own calendar and clock say it. [time] is `HH:MM`, null when only the day counts. */
@Serializable
data class Due(val day: String, val time: String? = null)

/** The day and clock of a moment in a zone. */
fun dueAt(at: Long, zone: ZoneId): Due {
    val local = Instant.ofEpochMilli(at).atZone(zone)
    return Due(isoDay(local.toLocalDate()), local.format(CLOCK))
}

/**
 * When an issue is due for a reader in [zone]. A time is one moment for everyone, so its day and clock come from
 * [Issue.dueAt]: the stored day and time are those of the zone it was set in.
 */
fun dueOf(issue: Issue, zone: ZoneId): Due? =
    issue.dueAt?.let { dueAt(it, zone) } ?: issue.dueDate?.takeIf { it.isNotEmpty() }?.let { Due(it) }

/**
 * The zone a due time was set in, or null when this device does not know it: the server's list of zones can be newer
 * than the one of the phone.
 */
fun zoneOrNull(name: String): ZoneId? = try {
    ZoneId.of(name)
} catch (_: DateTimeException) {
    null
}

/** The moment of a local day and time (ms). A time the clock skips moves forward by the gap, a repeated one is the first. */
fun localMoment(day: String, time: String, zone: ZoneId): Long =
    ZonedDateTime.of(LocalDate.parse(day), LocalTime.parse(time), zone).toInstant().toEpochMilli()

/** What a client writes for a choice: with a time always the day, the time and the zone of this device together. */
fun dueWrite(to: Due?, hadTime: Boolean, zone: ZoneId): IssuePatch = when {
    to == null -> IssuePatch(dueDate = SetTo(null))
    to.time != null -> IssuePatch(dueDate = SetTo(to.day), dueTime = SetTo(to.time), dueTz = SetTo(zone.id))
    hadTime -> IssuePatch(dueDate = SetTo(to.day), dueTime = SetTo(null))
    else -> IssuePatch(dueDate = SetTo(to.day))
}

private fun parseDay(day: String): LocalDate? = try {
    LocalDate.parse(day)
} catch (_: DateTimeParseException) {
    null
}

/** The `YYYY-MM-DD` of a calendar day. */
fun isoDay(day: LocalDate): String = day.toString()

/** The write that puts back what [before] had: a time in the zone it was set in, which may not be the zone of this device. */
fun dueRestore(before: Issue, hasTime: Boolean): IssuePatch = when {
    before.dueTime != null -> IssuePatch(dueDate = SetTo(before.dueDate), dueTime = SetTo(before.dueTime), dueTz = SetTo(before.dueTz))
    hasTime && before.dueDate != null -> IssuePatch(dueDate = SetTo(before.dueDate), dueTime = SetTo(null))
    else -> IssuePatch(dueDate = SetTo(before.dueDate))
}

/** "Dec 20", "Dec 20, 2027" when the year is not the current one, and "Dec 20, 15:00" with a time. */
fun dueLabel(due: Due, today: LocalDate): String = listOfNotNull(dueLabel(due.day, today), due.time).joinToString(", ")

fun dueLabel(day: String, today: LocalDate): String {
    val d = parseDay(day) ?: return day
    val text = d.format(SHORT)
    return if (d.year == today.year) text else "$text, ${d.year}"
}

/** Late and still open: with a time from that moment on, without one from the day after. A closed issue is never overdue. */
fun isOverdue(issue: Issue, now: ZonedDateTime): Boolean = when {
    isClosed(issue.status) -> false
    issue.dueAt != null -> issue.dueAt <= now.toInstant().toEpochMilli()
    else -> !issue.dueDate.isNullOrEmpty() && issue.dueDate < isoDay(now.toLocalDate())
}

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

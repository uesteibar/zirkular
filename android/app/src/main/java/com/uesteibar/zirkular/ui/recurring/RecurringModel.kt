package com.uesteibar.zirkular.ui.recurring

import com.uesteibar.zirkular.api.Occurrence
import com.uesteibar.zirkular.api.RecurrenceRead
import com.uesteibar.zirkular.replica.Recurrence
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.daily.longDayLabel
import com.uesteibar.zirkular.ui.daily.relativeDayLabel
import com.uesteibar.zirkular.ui.repeat.dayIn
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** What the server derives of a recurrence's progress: the next period, the periods waiting, and whether it ended. */
data class Progress(val nextAt: Long?, val queued: Int, val ended: Boolean)

fun RecurrenceRead.progress() = Progress(nextAt, queued, ended)

data class RecurringState(val kind: Kind, val text: String) {
    enum class Kind { Paused, Queued, Ended, Next }
}

/** "Tue 22 Dec", with the year when it is not this one. */
fun dayTitle(day: LocalDate, today: LocalDate): String = longDayLabel(day).let { if (day.year == today.year) it else "$it ${day.year}" }

/**
 * What a recurring issue's row says of it: Paused, the periods waiting, Ended, or the next copy's day.
 * [read] is the server's answer; only Paused is known without it.
 */
fun recurringState(paused: Boolean, tz: String, read: Progress?, today: LocalDate): RecurringState? {
    if (paused) return RecurringState(RecurringState.Kind.Paused, "Paused")
    if (read == null) return null
    if (read.queued > 0) return RecurringState(RecurringState.Kind.Queued, "${read.queued} queued")
    val next = read.nextAt
    if (read.ended || next == null) return RecurringState(RecurringState.Kind.Ended, "Ended")
    return RecurringState(RecurringState.Kind.Next, "Next ${dayTitle(LocalDate.parse(dayIn(next, tz)), today)}")
}

/** How many periods still to come the Upcoming list shows, after the queued ones. */
const val UPCOMING_FUTURE = 5

/** The server answers at most this many days apart in one read. */
private const val RANGE_DAYS = 62L

/** A rule that makes fewer periods than that within a year shows what it has. */
private const val MAX_WINDOWS = 6

/** The recurrence's periods not made yet: every queued one, then the next few. */
fun upcomingOf(occurrences: List<Occurrence>, id: String): List<Occurrence> {
    val mine = occurrences.filter { it.recurrenceId == id }
    return mine.filter { it.queued } + mine.filter { !it.queued }.take(UPCOMING_FUTURE)
}

/**
 * Reads the periods a window at a time, from the first queued one (or today), until enough are found.
 * Queued periods lie in the past, so a long queue starts at most one window back.
 */
suspend fun loadUpcoming(
    rec: Recurrence,
    read: Progress,
    today: LocalDate,
    fetch: suspend (from: LocalDate, to: LocalDate) -> List<Occurrence>,
): List<Occurrence> {
    val next = read.nextAt
    val queuedFrom = if (read.queued > 0 && next != null) LocalDate.parse(dayIn(next, rec.tz)) else today
    var from = maxOf(queuedFrom, today.minusDays(RANGE_DAYS))
    val found = mutableListOf<Occurrence>()
    repeat(MAX_WINDOWS) {
        val to = from.plusDays(RANGE_DAYS)
        found += fetch(from, to).filter { it.recurrenceId == rec.id }
        if (found.count { !it.queued } >= UPCOMING_FUTURE) return upcomingOf(found, rec.id)
        from = to.plusDays(1)
    }
    return upcomingOf(found, rec.id)
}

/** An Upcoming row's tag: Queued, or how far away its day is. */
fun upcomingTag(o: Occurrence, today: LocalDate): String {
    if (o.queued) return "Queued"
    val day = LocalDate.parse(o.day)
    return relativeDayLabel(day, today) ?: "In ${ChronoUnit.DAYS.between(today, day)} days"
}

/**
 * What changes a recurrence's progress: the recurrence itself, and its copies being made or moved. The server
 * derives `next_at` and `queued` from those, so a new stamp means asking again.
 */
fun readsStamp(view: Replica, ids: Set<String>): String =
    (
        ids.map { "$it:${view.recurrences[it]?.updatedAt ?: "-"}" } +
            view.issues.values.filter { it.recurrenceId in ids }.map { "${it.key}:${it.status}" }
        ).sorted().joinToString(",")

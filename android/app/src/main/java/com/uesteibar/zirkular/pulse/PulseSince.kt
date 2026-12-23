package com.uesteibar.zirkular.pulse

import com.uesteibar.zirkular.replica.STEP_MIN
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

// A moment the reader picked to see the Pulse from. The web has the same rules, in `views/pulse/pulse.ts`.

private val MOMENT = Regex("""\d+""")
private const val DAY_MS = 24 * 60 * 60_000L

/** The server takes moments of the last 30 days. The hour less is for a phone whose clock is not the server's. */
private const val KEPT_MS = 30 * DAY_MS - 60 * 60_000L

/** The picker has today and the days before it. */
private const val DAYS = 7

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val DAY_AT = DateTimeFormatter.ofPattern("EEEE 'at' HH:mm", Locale.US)
private val DATE_AT = DateTimeFormatter.ofPattern("d MMMM 'at' HH:mm", Locale.US)

/** The moment a kept period is, or null when it is a named one. */
fun momentOf(period: String): Long? = period.takeIf { MOMENT.matches(it) }?.toLongOrNull()

/** The picked moment while it can still be asked for. */
fun pickedMoment(period: String, now: Long): Long? = momentOf(period)?.takeIf { now - it <= KEPT_MS }

private fun local(at: Long, zone: ZoneId): ZonedDateTime = Instant.ofEpochMilli(at).atZone(zone)

/** The words of the server's headline for a moment (`Clock::since` in `src/pulse/text.rs`). */
fun sinceWords(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val moment = local(at, zone)
    val days = ChronoUnit.DAYS.between(moment.toLocalDate(), local(now, zone).toLocalDate())
    return moment.format(if (days <= 0) CLOCK else if (days < DAYS) DAY_AT else DATE_AT)
}

/** The days the picker has, today last. */
fun sinceDays(now: Long, zone: ZoneId = ZoneId.systemDefault()): List<LocalDate> {
    val today = local(now, zone).toLocalDate()
    return List(DAYS) { today.minusDays((DAYS - 1 - it).toLong()) }
}

private fun quarterOf(at: Long, zone: ZoneId): ZonedDateTime {
    val time = local(at, zone).truncatedTo(ChronoUnit.MINUTES)
    return time.minusMinutes((time.minute % STEP_MIN).toLong())
}

/** Where the picker starts: the start of the period shown, on a quarter, inside its days and not after now. */
fun sinceStart(from: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
    val first = sinceDays(now, zone).first().atStartOfDay(zone).toInstant().toEpochMilli()
    return maxOf(first, quarterOf(minOf(from, now), zone).toInstant().toEpochMilli())
}

/** [at] moved to another day: the time stays, and today stops at now. */
fun onDay(at: Long, day: LocalDate, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
    val moved = atTime(day, local(at, zone).toLocalTime(), zone)
    return minOf(moved, quarterOf(now, zone).toInstant().toEpochMilli())
}

/** A time of a day, as a moment. */
fun atTime(day: LocalDate, time: LocalTime, zone: ZoneId): Long = day.atTime(time).atZone(zone).toInstant().toEpochMilli()

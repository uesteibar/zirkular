package com.uesteibar.zirkular.replica

import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/*
 * A time of day is `HH:MM`, 24 hours. The ruler has one step for each quarter of an hour, counted from midnight
 * (web/src/ui/dueTime.ts).
 */

private const val HOUR_MIN = 60
private const val DAY_MIN = 24 * HOUR_MIN
const val STEP_MIN = 15
const val STEPS_PER_HOUR = HOUR_MIN / STEP_MIN
const val STEPS = DAY_MIN / STEP_MIN

/** 23:45: the last step a due time can take. */
const val LAST_STEP = STEPS - 1

private fun minutesOf(time: String): Int = time.take(2).toInt() * HOUR_MIN + time.drop(3).toInt()

private fun timeOf(minutes: Int): String = String.format(Locale.US, "%02d:%02d", minutes / HOUR_MIN, minutes % HOUR_MIN)

private val NAMED = mapOf("noon" to "12:00", "midnight" to "00:00")
private val TYPED = Regex("""^(\d{1,2})(?:[:.h]?(\d{2}))?\s*(am|pm|a|p)?$""")
private const val HALF_DAY = 12

/** What someone types for a time: `15`, `1530`, `15:30`, `3pm`, `3:30 pm`, `noon`. Null when it is no time of day. */
fun parseTime(text: String): String? {
    val typed = text.trim().lowercase(Locale.US)
    NAMED[typed]?.let { return it }
    val (hours, minutes, half) = TYPED.find(typed)?.destructured ?: return null
    val minute = minutes.ifEmpty { "0" }.toInt()
    var hour = hours.toInt()
    if (half.isNotEmpty()) {
        if (hour !in 1..HALF_DAY) return null
        hour = hour % HALF_DAY + if (half.startsWith("p")) HALF_DAY else 0
    }
    return if (hour * HOUR_MIN < DAY_MIN && minute < HOUR_MIN) timeOf(hour * HOUR_MIN + minute) else null
}

private const val MORNING = "09:00"
private const val LAST_HOUR = 23

/** The time `Add time` starts from: the next full hour today, the morning on any other day. */
fun startTime(day: String, now: ZonedDateTime): String =
    if (day == isoDay(now.toLocalDate())) timeOf((now.hour + 1).coerceAtMost(LAST_HOUR) * HOUR_MIN) else MORNING

/** A step on the time without the hand on it: a quarter goes to the next one on the clock, an hour keeps the minutes. It stays inside the day. */
fun laterBy(time: String, by: Int): String {
    val at = minutesOf(time)
    val from = when {
        abs(by) != STEP_MIN -> at
        by > 0 -> at / STEP_MIN * STEP_MIN
        else -> (at + STEP_MIN - 1) / STEP_MIN * STEP_MIN
    }
    return timeOf((from + by).coerceIn(0, at.coerceAtLeast(LAST_STEP * STEP_MIN)))
}

/** The place of a time on the ruler, in steps: a minute between two steps has a place between them. */
fun stepOf(time: String): Float = minutesOf(time) / STEP_MIN.toFloat()

/** The time a place on the ruler reads as. */
fun stepAt(place: Float): String = timeOf(place.roundToInt().coerceIn(0, LAST_STEP) * STEP_MIN)

/** The fastest a ruler is thrown, in steps per ms. */
const val FULL_SPEED = 0.15f

/** How long a throw takes to lose its speed (the time constant, ms), and the quick way of a ruler sent to a place. */
private const val COAST_MS = 230f
private const val GLIDE_MS = 70f

/** Closer than this to its place, in steps, the ruler is there. */
private const val RESTING = 0.02f

/** Where a moving ruler is, in steps. */
data class Spot(val place: Float, val resting: Boolean)

/** Where a ruler is, some ms after it left. A function of the time, so the frame rate of the screen changes nothing. */
typealias Motion = (ms: Float) -> Spot

/** A ruler sent from one place to another: quick at first, and it slows into it. */
fun glide(from: Float, to: Float, slowing: Float = GLIDE_MS): Motion = { ms ->
    val left = (to - from) * exp(-ms / slowing)
    if (abs(left) < RESTING) Spot(to, resting = true) else Spot(to - left, resting = false)
}

/** A ruler let go at [from] with a speed. The step it rests on is chosen at once, so it slows into it and never turns back. */
fun fling(from: Float, speed: Float, last: Int = LAST_STEP): Motion {
    val thrown = speed.coerceIn(-FULL_SPEED, FULL_SPEED)
    val rest = (from + thrown * COAST_MS).roundToInt().coerceIn(0, last).toFloat()
    // The first instant keeps the speed of the hand.
    return glide(from, rest, if (thrown == 0f) GLIDE_MS else ((rest - from) / thrown).coerceIn(GLIDE_MS, COAST_MS))
}

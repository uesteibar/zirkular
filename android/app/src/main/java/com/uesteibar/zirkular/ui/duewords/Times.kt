package com.uesteibar.zirkular.ui.duewords

import com.uesteibar.zirkular.replica.parseTime
import java.util.Locale

/* web/src/ui/dueWords/times.ts, ported one to one. */

/**
 * A time and the piece after it. [time] is null when it cannot be one ("at 25:00"). [said]: it has its "at". [exact]: it
 * is a time also without a day beside it, as "9:30" and "3pm" are and "at 9" is not.
 */
internal data class SaidTime(val end: Int, val time: String?, val said: Boolean, val exact: Boolean)

private val CLOCK = Regex("^[0-9]{1,2}:[0-9]{2}$")
private const val NOON = 12

/** "At 3" is the afternoon; "at 8" is the morning. */
private const val LAST_AFTERNOON_HOUR = 7

/** Nobody says "4 at night" of an evening. */
private const val FIRST_EVENING_HOUR = 5
private const val HOUR_MIN = 60

/** "15h" */
private const val HOURS = "h"

internal data class Half(val end: Int, val half: String? = null, val part: DayPart? = null)

/** "pm", "p.m." or "de la tarde", after an hour. */
internal fun halfAt(tokens: List<Token>, i: Int): Half? {
    val word = wordAt(tokens, i) ?: suffixAt(tokens, i)
    if (word == "am" || word == "pm") return Half(i + 1, half = word)
    if ((word == "a" || word == "p") && signAt(tokens, i + 1, ".") && suffixAt(tokens, i + 2) == "m") {
        return Half(if (signAt(tokens, i + 3, ".")) i + 4 else i + 3, half = "${word}m")
    }
    return phraseAt(tokens, i, HOUR_PARTS)?.let { Half(it.end, part = it.means) }
}

private fun hourIn(hour: Int, part: DayPart?): Int? {
    if (hour > NOON) return hour
    if (part == DayPart.Evening) return if (hour < FIRST_EVENING_HOUR || hour == NOON) null else hour + NOON
    if (part == DayPart.Afternoon) return (hour % NOON) + NOON
    return if (part != null || hour < 1 || hour > LAST_AFTERNOON_HOUR) hour else hour + NOON
}

private fun clock(hour: Int?, minutes: Int, half: String? = null): String? =
    hour?.let { parseTime("$it:${String.format(Locale.US, "%02d", minutes)}${half.orEmpty()}") }

/** The time that starts at [i]. [part] is the part of the day already said: "tonight at 9". */
internal fun timeAt(tokens: List<Token>, i: Int, part: DayPart? = null): SaidTime? {
    val start = if (signAt(tokens, i, ",")) i + 1 else i
    val named = phraseAt(tokens, start, NAMED_TIMES)
    if (named != null) return SaidTime(named.end, parseTime(named.means), said = isSaidAt(wordAt(tokens, start)), exact = true)

    val at = if (signAt(tokens, start, "@")) start + 1 else (phraseAt(tokens, start, AT)?.end ?: start)
    val said = at > start
    val token = tokens.getOrNull(at)
    if (token?.kind != Kind.Number || (token.glued && !signAt(tokens, at - 1, "@"))) return null
    val half = halfAt(tokens, at + 1)
    val inPart = half?.part ?: if (half != null) null else part
    fun known(end: Int, time: String?, exact: Boolean) = if (endsClean(tokens, end)) SaidTime(end, time, said, exact) else null

    if (CLOCK.matches(token.text)) {
        val (hour, minutes) = token.text.split(':').map(String::toInt)
        val end = half?.end ?: if (suffixAt(tokens, at + 1) == HOURS) at + 2 else at + 1
        return known(end, clock(if (inPart != null) hourIn(hour, inPart) else hour, minutes, half?.half), true)
    }
    val hour = numberAt(tokens, at) ?: return null
    if (half != null) return known(half.end, clock(if (half.half != null) hour else hourIn(hour, inPart), 0, half.half), true)
    // Half typed: "at 15:".
    if (!said || (signAt(tokens, at + 1, ":") && tokens[at + 1].glued)) return null
    val (end, time) = bareHour(tokens, at + 1, hour, inPart)
    return known(end, time, false)
}

/** An hour after "at", with what else can be said of it: "3 o'clock", "15h", "5 y media", "6 y media de la tarde". */
private fun bareHour(tokens: List<Token>, i: Int, hour: Int, part: DayPart?): Pair<Int, String?> {
    if (suffixAt(tokens, i) == HOURS) return i + 1 to clock(hour, 0)
    if (wordAt(tokens, i) == "o" && suffixAt(tokens, i + 2) == "clock") return i + 3 to clock(hourIn(hour, part), 0)
    val quarter = phraseAt(tokens, i, QUARTERS) ?: return i to clock(hourIn(hour, part), 0)
    val after = phraseAt(tokens, quarter.end, HOUR_PARTS)
    val full = hourIn(hour, after?.means ?: part)
    val minutes = full?.let { it * HOUR_MIN + quarter.means }
    return (after?.end ?: quarter.end) to (if (minutes == null || minutes < 0) null else clock(minutes / HOUR_MIN, minutes % HOUR_MIN))
}

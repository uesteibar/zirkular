package com.uesteibar.zirkular.ui.duewords

import java.time.LocalDate

/* web/src/ui/dueWords/repeatClauses.ts, ported one to one. */

/** What a repeat says besides what comes back. */
internal data class Clauses(
    val on: List<String>? = null,
    val part: DayPart? = null,
    val time: String? = null,
    val starting: String? = null,
    val until: String? = null,
    val times: Int? = null,
) {
    private val each get() = listOf(on, part, time, starting, until, times)

    /** Both together. Null when [more] says again what was said. */
    operator fun plus(more: Clauses): Clauses? {
        if (each.zip(more.each).any { (said, again) -> said != null && again != null }) return null
        return Clauses(more.on ?: on, more.part ?: part, more.time ?: time, more.starting ?: starting, more.until ?: until, more.times ?: times)
    }
}

/** One clause and the piece after it. No [says]: one that cannot be meant. */
private data class SaidClause(val end: Int, val says: Clauses?)

/** A date this far ahead needs its year: without one the server takes the next such day. */
private const val DAYS_WITHOUT_YEAR = 364L

private fun timeClause(line: List<Token>, i: Int, part: DayPart?): SaidClause? {
    val said = timeAt(line, i, part)
    if (said == null || (!said.said && !said.exact)) return null
    return SaidClause(said.end, said.time?.let { Clauses(time = it) })
}

private fun partClause(line: List<Token>, i: Int): SaidClause? =
    phraseAt(line, i, DAY_PARTS)?.let { SaidClause(it.end, Clauses(part = it.means)) }

private val ON_MARKERS = setOf("on", "el", "los")

private fun daysOf(unit: Span, line: List<Token>, i: Int, today: LocalDate): SaidDays? = when (unit) {
    Span.Week -> if (wordAt(line, i) == "weekdays") SaidDays(listOf("weekdays"), i + 1) else weekdaysAt(line, i)
    Span.Month -> monthDaysAt(line, i)
    Span.Year -> yearDayAt(line, i, today)
    else -> null
}

/** "On monday" after "every week", "el día 1" after "cada mes". */
private fun onClause(line: List<Token>, i: Int, unit: Span, today: LocalDate): SaidClause? {
    if (wordAt(line, i).orEmpty() !in ON_MARKERS) return null
    return daysOf(unit, line, i + 1, today)?.let { SaidClause(it.end, Clauses(on = it.on)) }
}

/** No [date]: one that is gone or not in the calendar. */
private data class GivenDate(val end: Int, val date: String?)

/** The date after "until" or "starting". */
private fun dateClause(line: List<Token>, i: Int, words: List<Phrase<Boolean>>, today: LocalDate): GivenDate? {
    val said = phraseAt(line, i, words) ?: return null
    val at = if (wordAt(line, said.end).orEmpty() in setOf("the", "el", "on")) said.end + 1 else said.end
    val found = dayAt(line, at, today) ?: return null
    val day = found.day?.takeIf { it >= today } ?: return GivenDate(found.end, null)
    val year = if (day > today.plusDays(DAYS_WITHOUT_YEAR)) " ${day.year}" else ""
    return GivenDate(found.end, dateOf(day) + year)
}

private fun startingClause(line: List<Token>, i: Int, today: LocalDate): SaidClause? =
    dateClause(line, i, STARTING, today)?.let { found -> SaidClause(found.end, found.date?.let { Clauses(starting = it) }) }

private fun untilClause(line: List<Token>, i: Int, today: LocalDate): SaidClause? =
    dateClause(line, i, UNTIL, today)?.let { found -> SaidClause(found.end, found.date?.let { Clauses(until = it) }) }

/** "For 3 times", "durante 3 veces". */
private fun timesClause(line: List<Token>, i: Int): SaidClause? {
    val times = if (wordAt(line, i).orEmpty() in FOR_TIMES) numberAt(line, i + 1) else null
    if (times == null || times == 0 || wordAt(line, i + 2).orEmpty() !in TIMES) return null
    return SaidClause(i + 3, Clauses(times = times))
}

private fun clauseAt(line: List<Token>, i: Int, unit: Span, today: LocalDate, part: DayPart?): SaidClause? {
    val at = if (signAt(line, i, ",")) i + 1 else i
    return timeClause(line, at, part)
        ?: partClause(line, at)
        ?: onClause(line, at, unit, today)
        ?: startingClause(line, at, today)
        ?: untilClause(line, at, today)
        ?: timesClause(line, at)
}

/** Every clause and the piece after the last one. */
internal data class SaidClauses(val end: Int, val says: Clauses)

/** Every clause after a head. Null when one cannot be meant, or says again what was said. */
internal fun clausesAt(line: List<Token>, head: Head, today: LocalDate): SaidClauses? {
    var end = head.end
    var says = Clauses(on = head.on.ifEmpty { null }, part = head.part)
    while (true) {
        val found = clauseAt(line, end, head.unit, today, says.part) ?: break
        says = found.says?.let { says + it } ?: return null
        end = found.end
    }
    return if (says.until != null && says.times != null) null else SaidClauses(end, says)
}

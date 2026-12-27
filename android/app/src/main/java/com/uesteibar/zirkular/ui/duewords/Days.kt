package com.uesteibar.zirkular.ui.duewords

import com.uesteibar.zirkular.ui.daily.nextMondayAfter
import java.time.LocalDate

/* web/src/ui/dueWords/days.ts, ported one to one. */

/**
 * A day and the piece after it. [day] is null when the words say one that cannot be meant: gone by, or not in the calendar.
 * [bare]: a day of the week or "today", which may be no plan at all. [last]: it counts only where a sentence ends.
 * [cued]: it needs a word such as "by", or a time.
 */
internal data class SaidDay(
    val end: Int,
    val day: LocalDate?,
    val bare: Boolean = false,
    val last: Boolean = false,
    val cued: Boolean = false,
    val part: DayPart? = null,
)

private const val DAYS_IN_WEEK = 7
private const val FRIDAY = 5
private const val MONTHS_IN_YEAR = 12

/** A date with no year that went by this lately is a memory; one from before that is next year's. */
private const val LATELY_DAYS = 120L
private val YEAR = Regex("^20[0-9]{2}$")
private const val MOST_FROM_NOW = 999

/** 0 is Sunday. */
private fun weekdayOf(day: LocalDate) = day.dayOfWeek.value % DAYS_IN_WEEK

/** Months past December run on into the next year. */
private fun firstOf(year: Int, month: Int) = LocalDate.of(year, 1, 1).plusMonths(month - 1L)

/** Null for a day the calendar does not have. */
private fun dayOf(year: Int, month: Int, date: Int): LocalDate? {
    val first = firstOf(year, month)
    return if (date in 1..first.lengthOfMonth()) first.withDayOfMonth(date) else null
}

private fun monthEnd(year: Int, month: Int): LocalDate = firstOf(year, month).let { it.withDayOfMonth(it.lengthOfMonth()) }

/** The next one, never today: "friday" on a Friday is a week away. */
private fun nextOn(weekday: Int, today: LocalDate): LocalDate =
    today.plusDays(((weekday - weekdayOf(today) + DAYS_IN_WEEK) % DAYS_IN_WEEK).let { if (it == 0) DAYS_IN_WEEK else it }.toLong())

private fun inYear(month: Int, date: Int, today: LocalDate): LocalDate? {
    val year = today.year
    val lately = listOf(year - 1, year).any { y ->
        val day = dayOf(y, month, date)
        day != null && day < today && day.plusDays(LATELY_DAYS) > today
    }
    if (lately) return null
    return listOf(year, year + 1).map { dayOf(it, month, date) }.firstOrNull { it != null && it >= today }
}

/** "The 5th": of this month, or of the next one once it is gone. */
private fun inMonth(date: Int, today: LocalDate): LocalDate? {
    val day = dayOf(today.year, today.monthValue, date)
    return if (day != null && day >= today) day else dayOf(today.year, today.monthValue + 1, date)
}

private fun fromNow(count: Int, unit: DateUnit, today: LocalDate): LocalDate = when (unit) {
    DateUnit.Day -> today.plusDays(count.toLong())
    DateUnit.Week -> today.plusWeeks(count.toLong())
    DateUnit.Month -> dayOf(today.year, today.monthValue + count, today.dayOfMonth) ?: monthEnd(today.year, today.monthValue + count)
}

private fun relative(to: Relative, today: LocalDate): LocalDate = when (to) {
    Relative.Today -> today
    Relative.Tomorrow -> today.plusDays(1)
    Relative.DayAfter -> today.plusDays(2)
    Relative.WeekEnd -> today.plusDays(((FRIDAY - weekdayOf(today) + DAYS_IN_WEEK) % DAYS_IN_WEEK).toLong())
    Relative.MonthEnd -> monthEnd(today.year, today.monthValue)
    Relative.NextWeek -> nextMondayAfter(today)
    Relative.NextMonth -> firstOf(today.year, today.monthValue + 1)
}

private data class SaidDate(val end: Int, val date: Int, val ordinal: Boolean)

/** A day of the month, with its "th" when it has one. */
private fun dateAt(tokens: List<Token>, i: Int): SaidDate? {
    val date = numberAt(tokens, i) ?: return null
    val ordinal = suffixAt(tokens, i + 1).orEmpty() in ORDINALS
    return SaidDate(if (ordinal) i + 2 else i + 1, date, ordinal)
}

private data class SaidYear(val end: Int, val year: Int)

/** "2028", ", 2028" or "de 2028", after a month and a day. */
private fun yearAt(tokens: List<Token>, i: Int): SaidYear? {
    val at = if (signAt(tokens, i, ",") || wordAt(tokens, i) == "de" || wordAt(tokens, i) == "del") i + 1 else i
    val token = tokens.getOrNull(at)
    return if (token?.kind == Kind.Number && YEAR.matches(token.text) && !token.glued && endsClean(tokens, at + 1)) SaidYear(at + 1, token.text.toInt()) else null
}

private fun calendarDay(tokens: List<Token>, end: Int, month: Int, date: Int, today: LocalDate): SaidDay {
    val year = yearAt(tokens, end)
    return if (year != null) SaidDay(year.end, dayOf(year.year, month, date)) else SaidDay(end, inYear(month, date, today))
}

private typealias Rule = (tokens: List<Token>, i: Int, today: LocalDate) -> SaidDay?

private val isoDate: Rule = rule@{ tokens, i, _ ->
    val token = tokens[i]
    if (token.kind != Kind.Date) return@rule null
    val (year, month, date) = token.text.split('-').map(String::toInt)
    SaidDay(i + 1, if (month in 1..MONTHS_IN_YEAR) dayOf(year, month, date) else null)
}

/** "Jan 15", "Jan. 15th, 2028". */
private val monthThenDay: Rule = rule@{ tokens, i, today ->
    val month = ENGLISH_MONTHS[wordAt(tokens, i).orEmpty()] ?: return@rule null
    val date = dateAt(tokens, if (signAt(tokens, i + 1, ".")) i + 2 else i + 1) ?: return@rule null
    calendarDay(tokens, date.end, month, date.date, today)
}

/** "15 January", "the 5th of January", "5 de enero de 2028". */
private val dayThenMonth: Rule = rule@{ tokens, i, today ->
    val start = if (wordAt(tokens, i) == "the") i + 1 else i
    val date = dateAt(tokens, start) ?: return@rule null
    val of = wordAt(tokens, date.end) == "of" || wordAt(tokens, date.end) == "de"
    val at = if (of) date.end + 1 else date.end
    val word = wordAt(tokens, at).orEmpty()
    val month = MONTHS[word] ?: return@rule null
    val day = calendarDay(tokens, at + 1, month, date.date, today)
    val verb = word == MONTH_AND_VERB && !of && !date.ordinal && day.end == at + 1
    day.copy(last = verb)
}

/** "The 5th". */
private val ordinal: Rule = rule@{ tokens, i, today ->
    if (wordAt(tokens, i) != "the") return@rule null
    val date = dateAt(tokens, i + 1)
    if (date?.ordinal == true) SaidDay(date.end, inMonth(date.date, today), last = true) else null
}

/** "In two weeks". */
private val later: Rule = rule@{ tokens, i, today ->
    val start = phraseAt(tokens, i, FROM_NOW)?.end ?: return@rule null
    val count = numberAt(tokens, start) ?: COUNTS[wordAt(tokens, start).orEmpty()]
    val unit = UNITS[wordAt(tokens, start + 1).orEmpty()]
    if (count == null || unit == null) return@rule null
    SaidDay(start + 2, if (count in 1..MOST_FROM_NOW) fromNow(count, unit, today) else null)
}

private val named: Rule = rule@{ tokens, i, today ->
    val said = phraseAt(tokens, i, RELATIVES) ?: return@rule null
    SaidDay(said.end, relative(said.means.day, today), bare = said.means.day in BARE_RELATIVES, part = said.means.part)
}

private fun weekdayAt(tokens: List<Token>, i: Int): Int? {
    val word = wordAt(tokens, i).orEmpty()
    return WEEKDAYS[word] ?: SHORT_WEEKDAYS[word]
}

/** "Next friday" is the one of next week. "El próximo viernes" and "el viernes que viene" are the coming one. */
private val nextWeekday: Rule = rule@{ tokens, i, today ->
    val next = wordAt(tokens, i)
    if (next != "next" && next != "proximo") return@rule null
    val weekday = weekdayAt(tokens, i + 1) ?: return@rule null
    val day = nextOn(weekday, today)
    SaidDay(i + 2, if (next == "next" && day < nextMondayAfter(today)) day.plusWeeks(1) else day)
}

private val weekday: Rule = rule@{ tokens, i, today ->
    val on = weekdayAt(tokens, i) ?: return@rule null
    val short = wordAt(tokens, i) !in WEEKDAYS
    val end = if (wordAt(tokens, i + 1) == "que" && wordAt(tokens, i + 2) == "viene") i + 3 else i + 1
    SaidDay(end, nextOn(on, today), bare = true, cued = short)
}

private val DATES = listOf(isoDate, monthThenDay, dayThenMonth, ordinal)
private fun firstOf(rules: List<Rule>, tokens: List<Token>, i: Int, today: LocalDate): SaidDay? =
    rules.firstNotNullOfOrNull { it(tokens, i, today) }

/** "Friday, Jan 15" and "el viernes 15" are one day. When the two do not agree it is neither. */
private val weekdayAndDate: Rule = rule@{ tokens, i, today ->
    val on = weekdayAt(tokens, i) ?: return@rule null
    val at = if (signAt(tokens, i + 1, ",")) i + 2 else i + 1
    if (tokens.getOrNull(at) == null) return@rule null
    val date = firstOf(DATES, tokens, at, today) ?: bareDate(tokens, at, today) ?: return@rule null
    SaidDay(date.end, date.day?.takeIf { weekdayOf(it) == on })
}

/** A number that can only be a day of the month: "el 15", "viernes 15", but not the "3" of "friday 3pm" or "friday 3-5". */
internal fun bareDate(tokens: List<Token>, i: Int, today: LocalDate): SaidDay? {
    val date = numberAt(tokens, i)
    if (date == null || tokens[i].glued || !endsClean(tokens, i + 1) || halfAt(tokens, i + 1) != null) return null
    return SaidDay(i + 1, inMonth(date, today), last = true)
}

/** The day that the words from [i] say. */
internal fun dayAt(tokens: List<Token>, i: Int, today: LocalDate): SaidDay? =
    if (i < tokens.size) firstOf(listOf(weekdayAndDate) + DATES + listOf(later, named, nextWeekday, weekday), tokens, i, today) else null

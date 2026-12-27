package com.uesteibar.zirkular.ui.duewords

import java.time.LocalDate

/* web/src/ui/dueWords/repeatHeads.ts, ported one to one. */

/** What comes back: every how many of which span and on which days of it. [end] is the piece after the words. */
internal data class Head(
    val unit: Span,
    val every: Int,
    val on: List<String>,
    val end: Int,
    val part: DayPart? = null,
    val adverb: Boolean = false,
)

private val WEEKEND = listOf("saturday", "sunday")
private val OF = setOf("of", "de")

/** "Of every month" comes back; "of the month" is one month's. */
private val EVERY_OF_MONTH = setOf("every", "each", "cada")

/** The piece after "every", "each", "cada" or "todos los". */
private fun afterEvery(line: List<Token>, i: Int): Int? {
    val word = wordAt(line, i).orEmpty()
    if (word !in EACH) return null
    if (word == "todos" || word == "todas") return if (wordAt(line, i + 1).orEmpty() in setOf("los", "las")) i + 2 else null
    return if (wordAt(line, i + 1) == "single") i + 2 else i + 1
}

private data class Interval(val every: Int, val end: Int)

/** "Other", "2" or "two". */
private fun intervalAt(line: List<Token>, i: Int): Interval? {
    if (wordAt(line, i) == "other") return Interval(2, i + 1)
    val count = numberAt(line, i) ?: COUNTS[wordAt(line, i).orEmpty()] ?: return Interval(1, i)
    return if (count >= 1 && suffixAt(line, i + 1).orEmpty() !in ORDINALS) Interval(count, i + 1) else null
}

/** "Day", "2 weeks", "other monday". */
private fun spanAt(line: List<Token>, i: Int): Head? {
    val (every, end) = intervalAt(line, i) ?: return null
    val span = phraseAt(line, end, SPANS)
        ?: return weekdaysAt(line, end)?.let { Head(Span.Week, every, it.on, it.end) }
    if (every == 1 || (span.means != Span.Weekday && span.means != Span.Weekend)) return Head(span.means, every, emptyList(), span.end)
    return if (span.means == Span.Weekend) Head(Span.Week, every, WEEKEND, span.end) else null
}

/** "Of every month", "de cada 2 meses". */
private fun ofEveryMonth(line: List<Token>, i: Int): Interval? {
    if (wordAt(line, i).orEmpty() !in OF || wordAt(line, i + 1).orEmpty() !in EVERY_OF_MONTH) return null
    val interval = intervalAt(line, i + 2) ?: return null
    val span = phraseAt(line, interval.end, SPANS)
    return if (span?.means == Span.Month) Interval(interval.every, span.end) else null
}

/** "On the last friday of every month", "el día 1 de cada mes": the days come first. */
private fun daysOfMonthAt(line: List<Token>, i: Int): Head? {
    val at = if (wordAt(line, i).orEmpty() in setOf("on", "los")) i + 1 else i
    val days = monthDaysAt(line, at) ?: return null
    return ofEveryMonth(line, days.end)?.let { Head(Span.Month, it.every, days.on, it.end) }
}

/** "Every 1st of the month", "every last friday of each month". */
private fun everyDayOfMonth(line: List<Token>, i: Int): Head? {
    val days = monthDaysAt(line, i)
    if (days == null || wordAt(line, days.end).orEmpty() !in OF) return null
    val said = wordAt(line, days.end + 1).orEmpty()
    val span = phraseAt(line, if (said == "the" || said in EVERY_OF_MONTH) days.end + 2 else days.end + 1, SPANS)
    return if (span?.means == Span.Month) Head(Span.Month, 1, days.on, span.end) else null
}

private fun everyAt(line: List<Token>, i: Int, today: LocalDate): Head? {
    val at = afterEvery(line, i) ?: return null
    REPEATED_PARTS[wordAt(line, at).orEmpty()]?.let { return Head(Span.Day, 1, emptyList(), at + 1, part = it) }
    yearDayAt(line, at, today)?.let { return Head(Span.Year, 1, it.on, it.end) }
    return everyDayOfMonth(line, at) ?: spanAt(line, at)
}

private fun adverbAt(line: List<Token>, i: Int): Head? =
    phraseAt(line, i, ADVERBS)?.let { Head(it.means, 1, emptyList(), it.end, adverb = true) }

internal fun headAt(line: List<Token>, i: Int, today: LocalDate): Head? = everyAt(line, i, today) ?: daysOfMonthAt(line, i) ?: adverbAt(line, i)

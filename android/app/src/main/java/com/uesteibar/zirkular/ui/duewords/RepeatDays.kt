package com.uesteibar.zirkular.ui.duewords

import java.time.LocalDate

/* web/src/ui/dueWords/repeatDays.ts, ported one to one. */

/** The days that a repeat names, as the English rule writes them, and the piece after them. */
internal data class SaidDays(val on: List<String>, val end: Int)

private const val LAST_OF_MONTH = 31
private val LIST_SIGNS = setOf(",", "&")
private val LIST_WORDS = setOf("and", "y", "e")

/** Said again inside a list: "every monday and every friday", "los lunes y los jueves". */
private val LIST_AGAIN = setOf("every", "each", "cada", "on", "los", "el")

private val ORDINAL_ENDINGS = listOf("th", "st", "nd", "rd")
private fun ordinalOf(n: Int): String = "$n${if (n % 100 in 11..13) "th" else ORDINAL_ENDINGS.getOrElse(n % 10) { "th" }}"

/** Where a list goes on after the item that ends at [end], or null where no comma or "and" says that it does. */
private fun listedAt(line: List<Token>, end: Int): Int? {
    var i = end
    if (line.getOrNull(i)?.takeIf { it.kind == Kind.Sign }?.text in LIST_SIGNS) i++
    if (wordAt(line, i).orEmpty() in LIST_WORDS) i++
    if (i == end) return null
    while (wordAt(line, i).orEmpty() in LIST_AGAIN) i++
    return i
}

private data class Item(val item: String, val end: Int)

/** The web's `listOf`: that name is Kotlin's own. */
private fun listAt(line: List<Token>, i: Int, itemAt: (Int) -> Item?): SaidDays? {
    var found = itemAt(i) ?: return null
    val on = mutableListOf(found.item)
    while (true) {
        found = listedAt(line, found.end)?.let(itemAt) ?: break
        on += found.item
    }
    return SaidDays(on, found.end)
}

/** "Monday", "mon, wed and fri". */
internal fun weekdaysAt(line: List<Token>, i: Int): SaidDays? =
    listAt(line, i) { k -> REPEATED_WEEKDAYS[wordAt(line, k).orEmpty()]?.let { Item(WEEKDAY_NAMES[it], k + 1) } }

private data class Nth(val nth: Int, val end: Int)

/** "Second" or "2nd". */
private fun nthAt(line: List<Token>, i: Int): Nth? {
    NTHS[wordAt(line, i).orEmpty()]?.let { return Nth(it, i + 1) }
    val number = numberAt(line, i) ?: return null
    return if (suffixAt(line, i + 1).orEmpty() in ORDINALS) Nth(number, i + 2) else null
}

private fun isDayWord(line: List<Token>, i: Int) = phraseAt(line, i, SPANS)?.means == Span.Day
private fun isWeekdayOfMonth(nth: Int) = nth in -1..5 && nth != 0

private fun pastArticle(line: List<Token>, i: Int) = if (wordAt(line, i).orEmpty() in setOf("the", "el")) i + 1 else i

/** "Last friday", "2nd tuesday": a weekday counted in its month. */
private fun countedWeekday(said: Nth, weekday: Int): Item? {
    if (!isWeekdayOfMonth(said.nth)) return null
    return Item("${if (said.nth < 0) "last" else ordinalOf(said.nth)} ${WEEKDAY_NAMES[weekday]}", said.end + 1)
}

/** "1st", "día 15". */
private fun numberedDayAt(line: List<Token>, at: Int): Item? {
    val said = if (isDayWord(line, at)) at + 1 else at
    val number = nthAt(line, said) ?: bareNumber(line, said)
    if (number == null || number.nth < 1 || number.nth > LAST_OF_MONTH) return null
    return Item(ordinalOf(number.nth), if (isDayWord(line, number.end)) number.end + 1 else number.end)
}

/** "The last friday", "the 1st", "el día 15", "the last day". */
private fun monthDayAt(line: List<Token>, i: Int): Item? {
    val at = pastArticle(line, i)
    val nth = nthAt(line, at)
    val weekday = nth?.let { REPEATED_WEEKDAYS[wordAt(line, it.end).orEmpty()] }
    if (weekday != null) return countedWeekday(nth, weekday)
    if (nth?.nth == -1) return if (isDayWord(line, nth.end)) Item("last day", nth.end + 1) else null
    return numberedDayAt(line, at)
}

private fun bareNumber(line: List<Token>, i: Int): Nth? = numberAt(line, i)?.let { Nth(it, i + 1) }

internal fun monthDaysAt(line: List<Token>, i: Int): SaidDays? = listAt(line, i) { monthDayAt(line, it) }

private fun isMonth(line: List<Token>, i: Int) = wordAt(line, i).orEmpty() in MONTHS

/** "5 january", "april 15th", "el 5 de enero": a day of every year. */
internal fun yearDayAt(line: List<Token>, i: Int, today: LocalDate): SaidDays? {
    val at = pastArticle(line, i)
    if (numberAt(line, at) == null && !isMonth(line, at)) return null
    val found = dayAt(line, at, today) ?: return null
    val day = found.day ?: return null
    if ((at until found.end).none { isMonth(line, it) }) return null
    return SaidDays(listOf(dateOf(day)), found.end)
}

/** "5 january", from 2027-01-05. */
internal fun dateOf(day: LocalDate): String = "${day.dayOfMonth} ${MONTH_NAMES[day.monthValue - 1]}"

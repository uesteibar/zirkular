package com.uesteibar.zirkular.ui.duewords

import java.time.LocalDate
import java.time.LocalDateTime

/* web/src/ui/dueWords/repeat.ts, ported one to one. */

/**
 * Reads repeats in English and Spanish words, on the device, into the English that the server's Repeat parser reads. A
 * wrong repeat keeps making issues, so one that cannot be read whole is not read at all. The web has the same reader;
 * android/parity/repeat-words.json holds both to the same examples: a new rule here needs its example there.
 */
data class RepeatWords(val rule: String, override val from: Int, override val to: Int) : Place

/** A repeat from [start] up to the piece [end]. No [rule]: one that cannot be read whole. */
private data class SaidRepeat(val start: Int, val end: Int, val rule: String?)

/** Signs that may part a repeat from what limits it. */
private val PARTING = setOf(",", "(", ";", ":", "-", "–", "—")
private val DASHES = setOf("-", "–", "—")
private val CLOSING = setOf(".", "!", "?", "…", ")")

/** "A week", "a while", "a row" after a word that may limit. */
private val AFTER_A_COUNT = setOf("while", "row", "half")

private fun signText(line: List<Token>, i: Int): String = line.getOrNull(i)?.takeIf { it.kind == Kind.Sign }?.text.orEmpty()

private fun isFigure(token: Token?) = token?.kind == Kind.Number || token?.kind == Kind.Date

/** Whether what stands at [i] is a day, a time or a number. */
private fun saysMore(line: List<Token>, i: Int, today: LocalDate): Boolean {
    val at = if (wordAt(line, i).orEmpty() in ARTICLES) i + 1 else i
    val word = wordAt(line, at).orEmpty()
    if (isFigure(line.getOrNull(at))) return true
    if (word in SAYS_MORE || word in WEEKDAYS || word in MONTHS) return true
    if (word in COUNTS) return phraseAt(line, at + 1, SPANS) != null || wordAt(line, at + 1).orEmpty() in AFTER_A_COUNT
    return dayAt(line, at, today) != null || timeAt(line, at)?.said == true
}

/** Whether nothing next to the words that end at [end] limits them. */
private fun isWhole(line: List<Token>, end: Int, today: LocalDate): Boolean {
    if (!endsClean(line, end)) return false
    var at = end
    while (signText(line, at) in PARTING) at++
    val token = line.getOrNull(at) ?: return true
    val word = wordAt(line, at).orEmpty()
    if (numberAt(line, at) != null || isFigure(token)) return false
    if (word in LIMITS || word in WEEKDAYS || word in MONTHS || (at == end && word in NAMED_BY_DAY)) return false
    if (token.text in MAY_LIMIT) return !saysMore(line, at + 1, today)
    return line.subList(end, at).none { it.text in DASHES } || !saysMore(line, at, today)
}

private data class Lead(val end: Int, val time: String)

/** A time said before the repeat: "at 9am every day". */
private fun leadAt(line: List<Token>, i: Int): Lead? {
    val said = timeAt(line, i) ?: return null
    val time = said.time ?: return null
    return if ((said.said || said.exact) && !signAt(line, i, ",")) Lead(said.end, time) else null
}

/** The words may open with "on" or "once": "on every monday", "once every 2 weeks". */
private fun openingAt(line: List<Token>, i: Int): Int {
    val before = wordAt(line, i - 1)
    if (before == "on" || before == "once") return i - 1
    return if (before == "vez" && wordAt(line, i - 2) == "una") i - 2 else i
}

private fun isAsked(line: List<Token>, start: Int): Boolean {
    val before = wordAt(line, start - 1).orEmpty()
    return startsClean(line, start) && before !in NOT_REPEATED_AFTER && before !in WEEKDAYS && before !in MONTHS
}

private fun listed(items: List<String>): String =
    if (items.size > 1) "${items.dropLast(1).joinToString(", ")} and ${items.last()}" else items[0]

/** What comes back, in the server's words. It takes only "and" between the days of a month. */
private fun cadenceOf(head: Head, on: List<String>?): String {
    val unit = head.unit.name.lowercase()
    val span = if (head.every == 1) unit else "${head.every} ${unit}s"
    if (on == null) return "every $span"
    if (head.unit == Span.Month) return "every $span on the ${on.joinToString(" and ")}"
    return if (head.unit == Span.Week && head.every == 1 && on[0] != "weekdays") "every ${listed(on)}" else "every $span on ${listed(on)}"
}

private fun ruleOf(head: Head, says: Clauses, lead: String?): String {
    val at = lead ?: says.time ?: says.part?.let(PART_TIMES::getValue)
    return listOfNotNull(
        cadenceOf(head, says.on),
        at?.let { "at $it" },
        says.starting?.let { "starting $it" },
        says.until?.let { "until $it" },
        says.times?.let { "for $it times" },
    ).joinToString(" ")
}

/**
 * "Daily" with nothing else counts only as the last word of a title, and not where it may be the name of a page: with a
 * capital, or after "on" or "to".
 */
private fun countsAlone(line: List<Token>, from: Int, end: Int, field: DueField): Boolean {
    if (field != DueField.Title || wordAt(line, from - 1).orEmpty() in NAMED_AFTER) return false
    return line.subList(from, end).none { it.capital } && line.subList(end, line.size).all { it.text in CLOSING }
}

/** The repeat said from [i] on. */
private fun repeatAt(line: List<Token>, i: Int, field: DueField, today: LocalDate): SaidRepeat? {
    val lead = leadAt(line, i)
    val head = headAt(line, lead?.end ?: i, today) ?: return null
    val start = if (lead != null) i else openingAt(line, i)
    if (!isAsked(line, start)) return null
    val (end, says) = clausesAt(line, head, today) ?: return SaidRepeat(start, head.end, null)
    if (head.adverb && lead == null && end == head.end && !countsAlone(line, i, end, field)) return null
    val whole = isWhole(line, end, today) && (lead == null || says.time == null)
    return SaidRepeat(start, end, if (whole) ruleOf(head, says, lead?.time) else null)
}

/** The repeats of one line, in the order written. Null when it says one that cannot be read whole. */
internal fun repeatsOn(line: List<Token>, field: DueField, today: LocalDate): List<RepeatWords>? {
    val found = mutableListOf<RepeatWords>()
    var i = 0
    while (i < line.size) {
        val said = repeatAt(line, i, field, today)
        if (said != null) found += RepeatWords(said.rule ?: return null, line[said.start].from, line[said.end - 1].to)
        i = said?.end ?: (i + 1)
    }
    return found
}

/** Every repeat in the text, in the order written. The last one is the one that counts. */
fun repeatWordsIn(text: String, field: DueField, at: LocalDateTime): List<RepeatWords> {
    val today = at.toLocalDate()
    return linesOf(text).flatMap { line -> repeatsOn(line, field, today).orEmpty() }
}

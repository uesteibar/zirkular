package com.uesteibar.zirkular.ui.duewords

import com.uesteibar.zirkular.replica.Due
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/*
 * web/src/ui/dueWords/read.ts, ported one to one.
 *
 * Reads due dates in English and Spanish words, on the device. A wrong date is worse than a missed one, so what may be a
 * past, a repeat, a range or a name is left alone. The web has the same reader; android/parity/due-words.json holds
 * both to the same examples: a new rule here needs its example there.
 */

enum class DueField { Title, Description }

/** Where words stand in a text, in UTF-16 units. */
interface Place {
    val from: Int
    val to: Int
}

/** A due date and its words in the text. */
data class DueWords(val day: String, val time: String?, override val from: Int, override val to: Int) : Place

private data class Now(val day: LocalDate, val time: String)

/** What was read from some place on, and the piece after it. No [due]: words of a day that is no due date. */
private data class Said(val end: Int, val due: Due?)

private val SENTENCE_ENDS = ".!?…;)".map(Char::toString).toSet()
private val PAUSES = SENTENCE_ENDS + setOf(",", ":")
private fun stopsAt(line: List<Token>, end: Int, signs: Set<String>): Boolean =
    line.getOrNull(end).let { it == null || (it.kind == Kind.Sign && it.text in signs) }

/** The word right before [i], also the "nd" of "2nd friday". */
private fun wordBefore(line: List<Token>, i: Int): String = line.getOrNull(i - 1)?.takeIf { it.kind == Kind.Word }?.text.orEmpty()

private fun isGone(due: Due, now: Now): Boolean {
    val today = now.day.toString()
    return due.day < today || (due.day == today && due.time != null && due.time <= now.time)
}

/** "At 5pm" and "by 5pm", after a day. */
private fun timeAfter(line: List<Token>, i: Int, part: DayPart?): SaidTime? =
    timeAt(line, i, part) ?: timeAt(line, phraseAt(line, i, TIME_DEADLINES)?.end ?: i, part)

private data class SaidDue(val end: Int, val day: SaidDay, val time: SaidTime?, val cue: String?, val deadline: Boolean)

/** A day with what belongs to it: the word before it, the part of the day and the time. */
private fun dueAt(line: List<Token>, i: Int, today: LocalDate): SaidDue? {
    val cue = phraseAt(line, i, CUES)
    val cued = cue?.let { dayAt(line, it.end, today) ?: if (it.means.article) bareDate(line, it.end, today) else null }
    val day = cued ?: dayAt(line, i, today) ?: return null
    val said = phraseAt(line, day.end, DAY_PARTS)
    val part = said?.means ?: day.part
    val dayEnd = said?.end ?: day.end
    val time = timeAfter(line, dayEnd, part)
    val words = cued?.let { line.subList(i, cue!!.end).joinToString(" ") { t -> t.text } }
    return SaidDue(time?.end ?: dayEnd, day.copy(part = part), time, cue = words, deadline = cued != null && cue!!.means.deadline)
}

/** The end of the range or the list that starts with the day before [end]: "monday to friday", "today or tomorrow". */
private fun joinedTo(line: List<Token>, end: Int, today: LocalDate, timed: Boolean): Int? {
    val joint = line.getOrNull(end)
    if (joint == null || joint.text !in JOINED_DAYS) return null
    val next = end + 1
    val other = dueAt(line, next, today)?.end ?: if (timed) timeAt(line, next)?.end else null
    if (other != null) return joinedTo(line, other, today, timed) ?: other
    return if (line[end - 1].kind == Kind.Number && line.getOrNull(next)?.kind == Kind.Number && joint.text in JOINED_NUMBERS) next + 1 else null
}

/** Whether a day said here is one to be done by, by what stands around it. */
private fun isPlan(line: List<Token>, i: Int, said: SaidDue, field: DueField): Boolean {
    val (end, day, time, cue, deadline) = said
    val before = wordBefore(line, i)
    val after = wordAt(line, end).orEmpty()
    if (before in NEVER_AFTER || after in PAST_AFTER || !endsClean(line, end)) return false
    if (cue == null && before in NOT_BARE_AFTER) return false
    if (day.cued && !deadline && time == null) return false
    if (day.last && time == null && !stopsAt(line, end, PAUSES)) return false
    if (!day.bare || time != null || (cue != null && cue != BARE_ARTICLE)) return true
    if (cue == null && line[i].text in WEEKDAYS && before.isNotEmpty() && after.isNotEmpty() && after !in GOES_ON) return false
    return if (field == DueField.Title) after !in NAMED_BY_DAY else stopsAt(line, end, SENTENCE_ENDS)
}

private fun dayFrom(line: List<Token>, i: Int, now: Now, field: DueField): Said? {
    val said = dueAt(line, i, now.day) ?: return null
    val (end, day, time) = said
    val joined = joinedTo(line, end, now.day, time != null)
    if (joined != null) return Said(joined, null)
    if (day.day == null || (time != null && time.time == null) || !isPlan(line, i, said, field)) return Said(end, null)
    return Said(end, Due(day.day.toString(), time?.time ?: day.part?.let(PART_TIMES::getValue)))
}

/** A time with no day before it: "at 9:30", "by noon" and "at 3pm tomorrow". Alone it is the next time the clock says so. */
private fun timeFrom(line: List<Token>, i: Int, now: Now, field: DueField): Said? {
    val deadline = phraseAt(line, i, TIME_DEADLINES)
    val time = timeAt(line, deadline?.end ?: i)
    if (time == null || (deadline == null && !time.said)) return null
    val day = dueAt(line, time.end, now.day)
    if (day != null && day.time == null) {
        val joined = joinedTo(line, day.end, now.day, false)
        val date = day.day.day
        val plan = joined == null && date != null && time.time != null && isPlan(line, i, day.copy(time = time), field)
        return Said(joined ?: day.end, if (plan) Due(date.toString(), time.time) else null)
    }
    if (!time.exact) return null
    val joined = joinedTo(line, time.end, now.day, true)
    val alone = joined == null && wordBefore(line, i) !in NEVER_AFTER && line.none { it.text in REPEATS }
    val plan = alone && time.time != null && (field == DueField.Title || deadline != null || stopsAt(line, time.end, SENTENCE_ENDS))
    val due = if (plan) Due((if (time.time!! > now.time) now.day else now.day.plusDays(1)).toString(), time.time) else null
    return Said(joined ?: time.end, due)
}

private fun isSpan(word: String?) = word != null && (word in UNITS || word in WEEKDAYS)

/** "Every week", "each 2 days", "todos los lunes": no day on such a line is a deadline. */
private fun comesBack(line: List<Token>): Boolean = line.withIndex().any { (k, t) ->
    val next = line.getOrNull(k + 1)
    val at = if (next != null && (next.kind == Kind.Number || next.text in EACH_OF)) k + 2 else k + 1
    t.text in EACH && isSpan(wordAt(line, at))
}

/** Words that say a repeat, read or not, never set a date too. */
private fun saysRepeat(line: List<Token>, field: DueField, today: LocalDate): Boolean =
    comesBack(line) || repeatsOn(line, field, today)?.size != 0

/** Every due date in the text, in the order written. The last one is the one that counts. */
fun dueWordsIn(text: String, field: DueField, at: LocalDateTime): List<DueWords> {
    val now = Now(at.toLocalDate(), String.format(Locale.US, "%02d:%02d", at.hour, at.minute))
    val found = mutableListOf<DueWords>()
    for (line in linesOf(text).filterNot { saysRepeat(it, field, now.day) }) {
        var i = 0
        while (i < line.size) {
            val said = if (startsClean(line, i)) dayFrom(line, i, now, field) ?: timeFrom(line, i, now, field) else null
            val due = said?.due
            if (due != null && !isGone(due, now)) found += DueWords(due.day, due.time, line[i].from, line[said.end - 1].to)
            i = said?.end ?: (i + 1)
        }
    }
    return found
}

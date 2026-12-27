package com.uesteibar.zirkular.ui.newissue

import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.ui.duewords.DueField
import com.uesteibar.zirkular.ui.duewords.DueWords
import com.uesteibar.zirkular.ui.duewords.SPACE
import com.uesteibar.zirkular.ui.duewords.dueWordsIn
import com.uesteibar.zirkular.ui.duewords.isSpace
import com.uesteibar.zirkular.ui.duewords.titleWithout
import kotlinx.serialization.Serializable
import java.time.LocalDateTime

/* web/src/shell/newIssueDue.ts, ported one to one. */

/**
 * What was done about the due date of a new issue. The words in its text are not in here: they are read again each time,
 * so "tomorrow" is the day after the one it is read on.
 */
@Serializable
data class DueChoice(
    /** Picked in the date picker, No due date included: after that no words count. */
    val byHand: Boolean = false,
    /** The date picked, or the day the sheet opened with (from Daily): words in the title take the place of that one. */
    val own: Due? = null,
    /** The words that were undone or turned down: they do not count again in this draft. */
    val refused: List<String> = emptyList(),
    /** The words of the description whose date was accepted. */
    val accepted: String? = null,
)

/** The description is the text as it is read ([DueText]), not the Markdown. */
data class NewIssueText(val title: String, val description: String) {
    operator fun get(field: DueField) = if (field == DueField.Title) title else description
}

data class FoundDue(val field: DueField, val words: DueWords)

/** [due] is what a create sends. [set] are the words it comes from, [offer] the ones that only suggest a date. */
data class DueNow(val due: Due?, val set: FoundDue?, val offer: FoundDue?)

fun freshDue(opened: Due?) = DueChoice(own = opened)

/**
 * What a kept draft opens with. One of an older version has only its date, which counts as picked by hand. The day it is
 * opened for (from Daily) takes the place of another one, picked or accepted.
 */
fun keptDue(due: Due?, choice: DueChoice?, day: String? = null): DueChoice {
    val kept = choice ?: freshDue(due).copy(byHand = due != null)
    return if (day == null || kept.own?.day == day) kept else freshDue(Due(day)).copy(refused = kept.refused)
}

private val SPACES = Regex("[$SPACE]+")

/** The words of a date as they are remembered, whatever their case and spaces. */
private fun phrase(words: String) = words.trim(::isSpace).lowercase().replace(SPACES, " ")
private fun phraseIn(text: String, words: DueWords) = phrase(text.substring(words.from, words.to))

fun dueNow(choice: DueChoice, text: NewIssueText, now: LocalDateTime, repeats: Boolean): DueNow {
    val own = DueNow(choice.own, null, null)
    if (choice.byHand || repeats) return own
    fun allowed(field: DueField, words: DueWords?) =
        words?.takeIf { phraseIn(text[field], it) !in choice.refused }?.let { FoundDue(field, it) }
    fun from(set: FoundDue) = DueNow(Due(set.words.day, set.words.time), set, null)

    val inTitle = allowed(DueField.Title, dueWordsIn(text.title, DueField.Title, now).lastOrNull())
    if (inTitle != null) return from(inTitle)
    val described = dueWordsIn(text.description, DueField.Description, now)
    val accepted = allowed(DueField.Description, described.lastOrNull { phraseIn(text.description, it) == choice.accepted })
    if (accepted != null) return from(accepted)
    return own.copy(offer = allowed(DueField.Description, described.lastOrNull()))
}

fun pickDue(choice: DueChoice, due: Due?) = choice.copy(byHand = true, own = due, accepted = null)

fun refuse(choice: DueChoice, words: String) = choice.copy(refused = choice.refused + phrase(words))

fun accept(choice: DueChoice, offer: DueWords, description: String) = choice.copy(accepted = phraseIn(description, offer))

/** The description was edited: an accepted date follows its own words, and goes when they go. */
fun edited(choice: DueChoice, before: String, after: String, now: LocalDateTime): DueChoice {
    if (choice.accepted == null || before == after) return choice
    val was = dueWordsIn(before, DueField.Description, now).lastOrNull { phraseIn(before, it) == choice.accepted } ?: return choice
    val place = placeAfter(was, before, after)
    val found = dueWordsIn(after, DueField.Description, now).firstOrNull { it.from < place.last && place.first < it.to }
    return choice.copy(accepted = found?.let { phraseIn(after, it) })
}

/** Where a piece of a text stands once one stretch of the text has been changed: from its first place to the one after it. */
private fun placeAfter(words: DueWords, before: String, after: String): IntRange {
    val shorter = minOf(before.length, after.length)
    var start = 0
    while (start < shorter && before[start] == after[start]) start++
    var same = 0
    while (same < shorter - start && before[before.length - 1 - same] == after[after.length - 1 - same]) same++
    val end = before.length - same
    val moved = after.length - before.length
    val from = if (words.from <= start) words.from else if (words.from >= end) words.from + moved else start
    val to = if (words.to <= start) words.to else if (words.to >= end) words.to + moved else end + moved
    return from..to
}

/** The words that set the date leave the title; all others stay. */
fun sentTitle(title: String, now: DueNow): String =
    if (now.set?.field == DueField.Title) titleWithout(title, now.set.words) else title.trim(::isSpace)

package com.uesteibar.zirkular.ui.newissue

import com.uesteibar.zirkular.replica.Due
import com.uesteibar.zirkular.ui.duewords.DueField
import com.uesteibar.zirkular.ui.duewords.DueWords
import com.uesteibar.zirkular.ui.duewords.dueWordsIn
import java.time.LocalDateTime

/* web/src/shell/newIssueDue.ts, ported one to one. */

/** What was done about the due date of a new issue. Words in the title take the place of the day Daily opened it with. */
typealias DueChoice = WordChoice<Due>

typealias FoundDue = Found<DueWords>

/** [due] is what a create sends. [set] are the words it comes from, [offer] the ones that only suggest a date. */
data class DueNow(val due: Due?, override val set: FoundDue?, val offer: FoundDue?) : WordsNow

fun freshDue(opened: Due?): DueChoice = freshChoice(opened)

/**
 * What a kept draft opens with. One of an older version has only its date, which counts as picked by hand. The day it is
 * opened for (from Daily) takes the place of another one, picked or accepted.
 */
fun keptDue(due: Due?, choice: DueChoice?, day: String? = null): DueChoice {
    val kept = choice ?: freshDue(due).copy(byHand = due != null)
    return if (day == null || kept.own?.day == day) kept else freshDue(Due(day)).copy(refused = kept.refused)
}

fun dueNow(choice: DueChoice, text: NewIssueText, now: LocalDateTime, repeats: Boolean): DueNow {
    if (choice.byHand || repeats) return DueNow(choice.own, null, null)
    val words = fromWords(choice, text) { said, field -> dueWordsIn(said, field, now) }
    val due = words.set?.words?.let { Due(it.day, it.time) } ?: choice.own
    return DueNow(due, words.set, words.offer)
}

/** The description was edited: an accepted date follows its own words, and goes when they go. */
fun dueEdited(choice: DueChoice, before: String, after: String, now: LocalDateTime): DueChoice =
    followed(choice, before, after) { dueWordsIn(it, DueField.Description, now) }

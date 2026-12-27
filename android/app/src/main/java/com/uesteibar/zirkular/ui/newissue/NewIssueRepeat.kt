package com.uesteibar.zirkular.ui.newissue

import com.uesteibar.zirkular.api.RecurrencePreview
import com.uesteibar.zirkular.ui.duewords.DueField
import com.uesteibar.zirkular.ui.duewords.Place
import com.uesteibar.zirkular.ui.duewords.RepeatWords
import com.uesteibar.zirkular.ui.duewords.repeatWordsIn
import com.uesteibar.zirkular.ui.repeat.RepeatDraft
import java.time.LocalDateTime

/* web/src/shell/newIssueRepeat.ts, ported one to one. */

/** What was done about the repeat of a new issue. */
typealias RepeatChoice = WordChoice<RepeatDraft>

typealias FoundRepeat = Found<RepeatWords>

/** A rule the server read, and the words it was read from. */
data class ReadRule(val rule: String, val field: DueField, val words: String, val preview: RecurrencePreview)

data class RepeatOffer(val found: FoundRepeat, val preview: RecurrencePreview)

/** [repeat] is what a create sends. [set] are the words it comes from, [offer] the ones that only suggest one. */
data class RepeatNow(val repeat: RepeatDraft?, override val set: FoundRepeat?, val offer: RepeatOffer?) : WordsNow

fun freshRepeat(): RepeatChoice = freshChoice(null)

/** A draft of an older version has only its repeat, which counts as picked by hand. One from words is read again. */
fun keptRepeat(draft: NewIssueDraft): RepeatChoice =
    draft.repeatChoice ?: freshRepeat().copy(byHand = draft.repeat != null, own = draft.repeat)

/** A recurrence has no due date of its own and keeps no file, so words must not set one unasked over either. */
fun holdsRepeat(due: DueChoice, attached: Boolean) = attached || (due.byHand && due.own != null) || due.accepted != null

/** The words that set or offer a repeat, whether the server has read their rule yet or not. */
fun repeatNow(choice: RepeatChoice, text: NewIssueText, now: LocalDateTime, held: Boolean): FromWords<RepeatWords> {
    if (choice.byHand) return FromWords(null, null)
    return fromWords(choice, text, held) { said, field -> repeatWordsIn(said, field, now) }
}

/**
 * Where the last answer of the server is drawn while newer words are read: on its own words while they are there, so
 * that words and sentence change together.
 */
private fun placeOfRead(words: RepeatWords, read: ReadRule, text: String): RepeatWords {
    val stays = words.rule != read.rule && text.startsWith(read.words, words.from)
    return words.copy(rule = read.rule, to = if (stays) words.from + read.words.length else words.to)
}

fun repeatShown(choice: RepeatChoice, words: FromWords<RepeatWords>, read: ReadRule?, text: NewIssueText): RepeatNow {
    val none = RepeatNow(if (choice.byHand) choice.own else null, null, null)
    val found = words.set ?: words.offer
    if (found == null || read?.field != found.field) return none
    val shown = Found(found.field, placeOfRead(found.words, read, text[found.field]))
    if (words.set != null) return none.copy(repeat = RepeatDraft(read.rule, null, read.preview), set = shown)
    return none.copy(offer = RepeatOffer(shown, read.preview))
}

/** The picker chose a rule, or removed the one shown: removing one that came from [set] words refuses those words. */
fun chooseRepeat(choice: RepeatChoice, set: FoundRepeat?, picked: RepeatDraft?, text: NewIssueText): RepeatChoice {
    if (picked == null && set != null) return refuse(choice, text[set.field].substring(set.words.from, set.words.to))
    return pick(choice, picked)
}

/** A field was edited: accepted words are followed through it, and are forgotten when they go. */
fun repeatEdited(choice: RepeatChoice, field: DueField, before: String, after: String, now: LocalDateTime): RepeatChoice =
    followed(choice, before, after) { repeatWordsIn(it, field, now) }

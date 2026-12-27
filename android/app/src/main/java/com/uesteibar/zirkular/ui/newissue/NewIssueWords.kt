package com.uesteibar.zirkular.ui.newissue

import com.uesteibar.zirkular.ui.duewords.DueField
import com.uesteibar.zirkular.ui.duewords.Place
import com.uesteibar.zirkular.ui.duewords.SPACE
import com.uesteibar.zirkular.ui.duewords.isSpace
import com.uesteibar.zirkular.ui.duewords.titleWithout
import kotlinx.serialization.Serializable

/* web/src/shell/newIssueWords.ts, ported one to one: what the due date and the repeat of a new issue share. */

/**
 * What was done about one of them. The words in the text are not in here: they are read again each time, so "tomorrow" is
 * the day after the one it is read on.
 */
@Serializable
data class WordChoice<T>(
    /** Picked in its picker, "none" included: after that no words count. */
    val byHand: Boolean = false,
    /** What was picked, or what the sheet opened with. */
    val own: T? = null,
    /** The words that were undone or turned down: they do not count again in this draft. */
    val refused: List<String> = emptyList(),
    /** The words of an offer that was accepted. */
    val accepted: String? = null,
)

/** The description is the text as it is read ([DueText]), not the Markdown. */
data class NewIssueText(val title: String, val description: String) {
    operator fun get(field: DueField) = if (field == DueField.Title) title else description
}

data class Found<out W : Place>(val field: DueField, val words: W)

/** [set] are the words a value comes from, [offer] the ones that only suggest one. */
data class FromWords<out W : Place>(val set: Found<W>?, val offer: Found<W>?)

/** Which of the two words are of. */
enum class WordsOf { Due, Repeat }

/** Words as they are drawn in a field: [set] ones give a value, the others only offer it. */
data class WordMark(val of: WordsOf, val set: Boolean, val from: Int, val to: Int)

/** What the words of a new issue set now. */
interface WordsNow {
    val set: Found<Place>?
}

fun <T> freshChoice(own: T?) = WordChoice(own = own)

private val SPACES = Regex("[$SPACE]+")

/** Words as they are remembered, whatever their case and spaces. */
private fun phrase(words: String) = words.trim(::isSpace).lowercase().replace(SPACES, " ")
private fun phraseIn(text: String, words: Place) = phrase(text.substring(words.from, words.to))

/**
 * The title wins over the description, and in one field the last words do. The description only offers, until its words
 * are accepted. When [held], the title only offers too.
 */
fun <W : Place> fromWords(choice: WordChoice<*>, text: NewIssueText, held: Boolean = false, read: (String, DueField) -> List<W>): FromWords<W> {
    fun allowed(field: DueField, words: W?) = words?.takeIf { phraseIn(text[field], it) !in choice.refused }?.let { Found(field, it) }
    fun taken(found: Found<W>?) = found?.takeIf { phraseIn(text[it.field], it.words) == choice.accepted }

    val inTitle = allowed(DueField.Title, read(text.title, DueField.Title).lastOrNull())
    val titled = if (held) taken(inTitle) else inTitle
    if (titled != null) return FromWords(titled, null)
    val described = read(text.description, DueField.Description)
    val accepted = allowed(DueField.Description, described.lastOrNull { phraseIn(text.description, it) == choice.accepted })
    if (accepted != null) return FromWords(accepted, null)
    return FromWords(null, inTitle ?: allowed(DueField.Description, described.lastOrNull()))
}

fun <T> pick(choice: WordChoice<T>, own: T?) = choice.copy(byHand = true, own = own, accepted = null)

fun <T> refuse(choice: WordChoice<T>, words: String) = choice.copy(refused = choice.refused + phrase(words))

fun <T> accept(choice: WordChoice<T>, offer: Found<Place>, text: NewIssueText) =
    choice.copy(accepted = phraseIn(text[offer.field], offer.words))

/** One field was edited: accepted words are followed through it, and are forgotten when they go. */
fun <T> followed(choice: WordChoice<T>, before: String, after: String, read: (String) -> List<Place>): WordChoice<T> {
    if (choice.accepted == null || before == after) return choice
    val was = read(before).lastOrNull { phraseIn(before, it) == choice.accepted } ?: return choice
    val place = placeAfter(was, before, after)
    val found = read(after).firstOrNull { it.from < place.last && place.first < it.to }
    return choice.copy(accepted = found?.let { phraseIn(after, it) })
}

/** Where a piece of a text stands once one stretch of the text has been changed: from its first place to the one after it. */
private fun placeAfter(words: Place, before: String, after: String): IntRange {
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

/** The words that set a value leave the title; all others stay. */
fun sentTitle(title: String, now: WordsNow): String {
    val set = now.set
    return if (set?.field == DueField.Title) titleWithout(title, set.words) else title.trim(::isSpace)
}

/** What the due date and the repeat of a new issue share: fields that the words of its text can fill. */
import type { DueField } from '../ui/dueWords/read'
import { titleWithout } from '../ui/dueWords/titleWithout'

/**
 * What was done about one of them. The words in the text are not in here: they are read again each time, so "tomorrow" is
 * the day after the one it is read on.
 */
export type WordChoice<T> = {
  /** Picked in its picker, "none" included: after that no words count. */
  byHand: boolean
  /** What was picked, or what the dialog opened with. */
  own: T | null
  /** The words that were undone or turned down: they do not count again in this draft. */
  refused: string[]
  /** The words of an offer that was accepted. */
  accepted: string | null
}

export type NewIssueText = Record<DueField, string>
export type Place = { from: number; to: number }
export type Found<W> = W & { field: DueField }
/** `set` are the words a value comes from, `offer` the ones that only suggest one. */
export type FromWords<W> = { set: Found<W> | null; offer: Found<W> | null }

export const freshChoice = <T>(own: T | null): WordChoice<T> => ({ byHand: false, own, refused: [], accepted: null })

/** Words as they are remembered, whatever their case and spaces. */
const phrase = (words: string) => words.trim().toLowerCase().replace(/\s+/g, ' ')
const phraseIn = (text: string, { from, to }: Place) => phrase(text.slice(from, to))

/**
 * The title wins over the description, and in one field the last words do. The description only offers, until its words
 * are accepted. When `held`, the title only offers too.
 */
export function fromWords<W extends Place>(choice: WordChoice<unknown>, text: NewIssueText, read: (text: string, field: DueField) => W[], held = false): FromWords<W> {
  const allowed = (field: DueField, words: W | undefined): Found<W> | null =>
    words && !choice.refused.includes(phraseIn(text[field], words)) ? { ...words, field } : null
  const taken = (found: Found<W> | null) => (found && phraseIn(text[found.field], found) === choice.accepted ? found : null)

  const inTitle = allowed('title', read(text.title, 'title').at(-1))
  const titled = held ? taken(inTitle) : inTitle
  if (titled) return { set: titled, offer: null }
  const described = read(text.description, 'description')
  const accepted = allowed('description', described.filter((w) => phraseIn(text.description, w) === choice.accepted).at(-1))
  if (accepted) return { set: accepted, offer: null }
  return { set: null, offer: inTitle ?? allowed('description', described.at(-1)) }
}

export const pick = <T>(choice: WordChoice<T>, own: T | null): WordChoice<T> => ({ ...choice, byHand: true, own, accepted: null })

export const refuse = <C extends WordChoice<unknown>>(choice: C, words: string): C => ({ ...choice, refused: [...choice.refused, phrase(words)] })

export const accept = <C extends WordChoice<unknown>>(choice: C, offer: Found<Place>, text: Partial<NewIssueText>): C => ({
  ...choice,
  accepted: phraseIn(text[offer.field]!, offer),
})

/** One field was edited: accepted words are followed through it, and are forgotten when they go. */
export function followed<C extends WordChoice<unknown>>(choice: C, before: string, after: string, read: (text: string) => Place[]): C {
  if (choice.accepted === null || before === after) return choice
  const was = read(before).filter((w) => phraseIn(before, w) === choice.accepted).at(-1)
  if (!was) return choice
  const place = placeAfter(was, before, after)
  const is = read(after).find((w) => w.from < place.to && place.from < w.to)
  return { ...choice, accepted: is ? phraseIn(after, is) : null }
}

/** Where a piece of a text stands once one stretch of the text has been changed. */
function placeAfter({ from, to }: Place, before: string, after: string): Place {
  const shorter = Math.min(before.length, after.length)
  let start = 0
  while (start < shorter && before[start] === after[start]) start++
  let same = 0
  while (same < shorter - start && before.at(-1 - same) === after.at(-1 - same)) same++
  const end = before.length - same
  const moved = after.length - before.length
  return { from: from <= start ? from : from >= end ? from + moved : start, to: to <= start ? to : to >= end ? to + moved : end + moved }
}

/** The words that set a value leave the title; all others stay. */
export const sentTitle = (title: string, { set }: { set: Found<Place> | null }) => (set?.field === 'title' ? titleWithout(title, set) : title.trim())

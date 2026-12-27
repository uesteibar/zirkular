import type { Due } from '../ui/dueDate'
import { dueWordsIn, type DueField, type DueWords } from '../ui/dueWords/read'
import { titleWithout } from '../ui/dueWords/titleWithout'

/**
 * What was done about the due date of a new issue. The words in its text are not in here: they are read again each time,
 * so "tomorrow" is the day after the one it is read on.
 */
export type DueChoice = {
  /** Picked in the date picker, No due date included: after that no words count. */
  byHand: boolean
  /** The date picked, or the day the dialog opened with (from Daily): words in the title take the place of that one. */
  own: Due | null
  /** The words that were undone or turned down: they do not count again in this draft. */
  refused: string[]
  /** The words of the description whose date was accepted. */
  accepted: string | null
}

export type NewIssueText = Record<DueField, string>
export type FoundDue = DueWords & { field: DueField }
/** `due` is what a create sends. `set` are the words it comes from, `offer` the ones that only suggest a date. */
export type DueNow = { due: Due | null; set: FoundDue | null; offer: FoundDue | null }

export const freshDue = (opened: Due | null): DueChoice => ({ byHand: false, own: opened, refused: [], accepted: null })

/**
 * What a kept draft opens with. One of an older version has only its date, which counts as picked by hand. The day it is
 * opened for (from Daily) takes the place of another one, picked or accepted.
 */
export function keptDue({ due, dueChoice }: { due: Due | null; dueChoice?: DueChoice }, day?: string): DueChoice {
  const kept = dueChoice ?? { ...freshDue(due), byHand: !!due }
  return !day || kept.own?.day === day ? kept : { ...freshDue({ day, time: null }), refused: kept.refused }
}

/** The words of a date as they are remembered, whatever their case and spaces. */
const phrase = (words: string) => words.trim().toLowerCase().replace(/\s+/g, ' ')
const phraseIn = (text: string, { from, to }: DueWords) => phrase(text.slice(from, to))

export function dueNow(choice: DueChoice, text: NewIssueText, now: Date, repeats: boolean): DueNow {
  const own: DueNow = { due: choice.own, set: null, offer: null }
  if (choice.byHand || repeats) return own
  const allowed = (field: DueField, words: DueWords | undefined): FoundDue | null =>
    words && !choice.refused.includes(phraseIn(text[field], words)) ? { ...words, field } : null
  const from = (set: FoundDue): DueNow => ({ due: { day: set.day, time: set.time }, set, offer: null })

  const inTitle = allowed('title', dueWordsIn(text.title, 'title', now).at(-1))
  if (inTitle) return from(inTitle)
  const described = dueWordsIn(text.description, 'description', now)
  const accepted = allowed('description', described.filter((w) => phraseIn(text.description, w) === choice.accepted).at(-1))
  if (accepted) return from(accepted)
  return { ...own, offer: allowed('description', described.at(-1)) }
}

export const pickDue = (choice: DueChoice, due: Due | null): DueChoice => ({ ...choice, byHand: true, own: due, accepted: null })

export const refuse = (choice: DueChoice, words: string): DueChoice => ({ ...choice, refused: [...choice.refused, phrase(words)] })

export const accept = (choice: DueChoice, offer: DueWords, { description }: Pick<NewIssueText, 'description'>): DueChoice => ({
  ...choice,
  accepted: phraseIn(description, offer),
})

/** The description was edited: an accepted date follows its own words, and goes when they go. */
export function edited(choice: DueChoice, before: string, after: string, now: Date): DueChoice {
  if (choice.accepted === null || before === after) return choice
  const was = dueWordsIn(before, 'description', now).filter((w) => phraseIn(before, w) === choice.accepted).at(-1)
  if (!was) return choice
  const place = placeAfter(was, before, after)
  const is = dueWordsIn(after, 'description', now).find((w) => w.from < place.to && place.from < w.to)
  return { ...choice, accepted: is ? phraseIn(after, is) : null }
}

/** Where a piece of a text stands once one stretch of the text has been changed. */
function placeAfter({ from, to }: DueWords, before: string, after: string): { from: number; to: number } {
  const shorter = Math.min(before.length, after.length)
  let start = 0
  while (start < shorter && before[start] === after[start]) start++
  let same = 0
  while (same < shorter - start && before.at(-1 - same) === after.at(-1 - same)) same++
  const end = before.length - same
  const moved = after.length - before.length
  return { from: from <= start ? from : from >= end ? from + moved : start, to: to <= start ? to : to >= end ? to + moved : end + moved }
}

/** The words that set the date leave the title; all others stay. */
export const sentTitle = (title: string, { set }: DueNow) => (set?.field === 'title' ? titleWithout(title, set) : title.trim())

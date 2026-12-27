import type { Due } from '../ui/dueDate'
import { dueWordsIn, type DueWords } from '../ui/dueWords/read'
import { followed, freshChoice, fromWords, type Found, type NewIssueText, type WordChoice } from './newIssueWords'

/** What was done about the due date of a new issue. Words in the title take the place of the day Daily opened it with. */
export type DueChoice = WordChoice<Due>

export type FoundDue = Found<DueWords>
/** `due` is what a create sends. `set` are the words it comes from, `offer` the ones that only suggest a date. */
export type DueNow = { due: Due | null; set: FoundDue | null; offer: FoundDue | null }

export const freshDue = (opened: Due | null): DueChoice => freshChoice(opened)

/**
 * What a kept draft opens with. One of an older version has only its date, which counts as picked by hand. The day it is
 * opened for (from Daily) takes the place of another one, picked or accepted.
 */
export function keptDue({ due, dueChoice }: { due: Due | null; dueChoice?: DueChoice }, day?: string): DueChoice {
  const kept = dueChoice ?? { ...freshDue(due), byHand: !!due }
  return !day || kept.own?.day === day ? kept : { ...freshDue({ day, time: null }), refused: kept.refused }
}

export function dueNow(choice: DueChoice, text: NewIssueText, now: Date, repeats: boolean): DueNow {
  const own: DueNow = { due: choice.own, set: null, offer: null }
  if (choice.byHand || repeats) return own
  const { set, offer } = fromWords(choice, text, (t, field) => dueWordsIn(t, field, now))
  return { due: set ? { day: set.day, time: set.time } : choice.own, set, offer }
}

/** The description was edited: an accepted date follows its own words, and goes when they go. */
export const dueEdited = (choice: DueChoice, before: string, after: string, now: Date): DueChoice =>
  followed(choice, before, after, (text) => dueWordsIn(text, 'description', now))

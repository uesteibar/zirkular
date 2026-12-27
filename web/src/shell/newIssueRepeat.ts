import type { RecurrencePreview } from '../api'
import type { DueField } from '../ui/dueWords/read'
import { repeatWordsIn, type RepeatWords } from '../ui/dueWords/repeat'
import type { RepeatDraft } from '../ui/RepeatPicker'
import type { DueChoice } from './newIssueDue'
import { followed, freshChoice, fromWords, pick, refuse, type Found, type FromWords, type NewIssueText, type Place, type WordChoice } from './newIssueWords'

/** What was done about the repeat of a new issue. */
export type RepeatChoice = WordChoice<RepeatDraft>
export type FoundRepeat = Found<RepeatWords>

/** A rule the server read, and the words it was read from. */
export type ReadRule = { rule: string; field: DueField; words: string; preview: RecurrencePreview }

/** `repeat` is what a create sends. `set` are the words it comes from, `offer` the ones that only suggest one. */
export type RepeatNow = {
  repeat: RepeatDraft | null
  set: FoundRepeat | null
  offer: (FoundRepeat & { preview: RecurrencePreview }) | null
}

export const freshRepeat = (): RepeatChoice => freshChoice<RepeatDraft>(null)

/** A draft of an older version has only its repeat, which counts as picked by hand. One from words is read again. */
export const keptRepeat = ({ repeat, repeatChoice }: { repeat: RepeatDraft | null; repeatChoice?: RepeatChoice }): RepeatChoice =>
  repeatChoice ?? { ...freshRepeat(), byHand: !!repeat, own: repeat }

/** A recurrence has no due date of its own and keeps no file, so words must not set one unasked over either. */
export const holdsRepeat = (due: DueChoice, attached: boolean) => attached || (due.byHand && !!due.own) || due.accepted !== null

/** The words that set or offer a repeat, whether the server has read their rule yet or not. */
export function repeatNow(choice: RepeatChoice, text: NewIssueText, now: Date, held: boolean): FromWords<RepeatWords> {
  if (choice.byHand) return { set: null, offer: null }
  return fromWords(choice, text, (t, field) => repeatWordsIn(t, field, now), held)
}

/**
 * Where the last answer of the server is drawn while newer words are read: on its own words while they are there, so
 * that words and sentence change together.
 */
function placeOfRead<W extends Place & { rule: string }>(words: W, read: ReadRule, text: string): W {
  const stays = words.rule !== read.rule && text.startsWith(read.words, words.from)
  return { ...words, rule: read.rule, ...(stays ? { to: words.from + read.words.length } : {}) }
}

export function repeatShown(choice: RepeatChoice, { set, offer }: FromWords<RepeatWords>, read: ReadRule | null, text: NewIssueText): RepeatNow {
  const none: RepeatNow = { repeat: choice.byHand ? choice.own : null, set: null, offer: null }
  const words = set ?? offer
  if (!words || read?.field !== words.field) return none
  const shown = placeOfRead(words, read, text[words.field])
  if (set) return { ...none, repeat: { text: read.rule, tz: null, preview: read.preview }, set: shown }
  return { ...none, offer: { ...shown, preview: read.preview } }
}

/** The picker chose a rule, or removed the one shown: removing one that came from `set` words refuses those words. */
export function chooseRepeat(choice: RepeatChoice, set: FoundRepeat | null, picked: RepeatDraft | null, text: NewIssueText): RepeatChoice {
  if (!picked && set) return refuse(choice, text[set.field].slice(set.from, set.to))
  return pick(choice, picked)
}

/** A field was edited: accepted words are followed through it, and are forgotten when they go. */
export const repeatEdited = (choice: RepeatChoice, field: DueField, before: string, after: string, now: Date): RepeatChoice =>
  followed(choice, before, after, (text) => repeatWordsIn(text, field, now))

import { isoDay } from '../dueDate'
import { dayAt } from './days'
import type { DueField } from './read'
import { clausesAt } from './repeatClauses'
import { headAt, type Head } from './repeatHeads'
import { timeAt } from './times'
import { endsClean, linesOf, numberAt, phraseAt, signAt, startsClean, wordAt, type Token } from './tokens'
import { ARTICLES, COUNTS, LIMITS, MAY_LIMIT, MONTHS, NAMED_AFTER, NAMED_BY_DAY, NOT_REPEATED_AFTER, PART_TIMES, SAYS_MORE, SPANS, WEEKDAYS } from './vocabulary'

/**
 * Reads repeats in English and Spanish words, on the device, into the English that the server's Repeat parser reads. A
 * wrong repeat keeps making issues, so one that cannot be read whole is not read at all. The phone has the same reader;
 * android/parity/repeat-words.json holds both to the same examples: a new rule here needs its example there.
 */
export type RepeatWords = { rule: string; from: number; to: number }

type Said = { start: number; end: number; rule: string }

/** Signs that may part a repeat from what limits it. */
const PARTING = new Set([...',(;:-–—'])
const DASHES = new Set([...'-–—'])
const CLOSING = new Set([...'.!?…)'])
/** "A week", "a while", "a row" after a word that may limit. */
const AFTER_A_COUNT = new Set(['while', 'row', 'half'])

const signText = (line: Token[], i: number) => (line[i]?.kind === 'sign' ? line[i]!.text : '')

/** Whether what stands at `i` is a day, a time or a number. */
function saysMore(line: Token[], i: number, today: string): boolean {
  const at = ARTICLES.has(wordAt(line, i) ?? '') ? i + 1 : i
  const word = wordAt(line, at) ?? ''
  if (line[at]?.kind === 'number' || line[at]?.kind === 'date') return true
  if (SAYS_MORE.has(word) || WEEKDAYS.has(word) || MONTHS.has(word)) return true
  if (COUNTS.has(word)) return !!phraseAt(line, at + 1, SPANS) || AFTER_A_COUNT.has(wordAt(line, at + 1) ?? '')
  return !!dayAt(line, at, today) || !!timeAt(line, at)?.said
}

/** Whether nothing next to the words that end at `end` limits them. */
function isWhole(line: Token[], end: number, today: string): boolean {
  if (!endsClean(line, end)) return false
  let at = end
  while (PARTING.has(signText(line, at))) at++
  const token = line[at]
  if (!token) return true
  const word = wordAt(line, at) ?? ''
  if (numberAt(line, at) !== undefined || token.kind === 'number' || token.kind === 'date') return false
  if (LIMITS.has(word) || WEEKDAYS.has(word) || MONTHS.has(word) || (at === end && NAMED_BY_DAY.has(word))) return false
  if (MAY_LIMIT.has(token.text)) return !saysMore(line, at + 1, today)
  return !line.slice(end, at).some((t) => DASHES.has(t.text)) || !saysMore(line, at, today)
}

/** A time said before the repeat: "at 9am every day". */
function leadAt(line: Token[], i: number) {
  const time = timeAt(line, i)
  return time?.time && (time.said || time.exact) && !signAt(line, i, ',') ? { end: time.end, time: time.time } : undefined
}

/** The words may open with "on" or "once": "on every monday", "once every 2 weeks". */
function openingAt(line: Token[], i: number): number {
  const before = wordAt(line, i - 1)
  if (before === 'on' || before === 'once') return i - 1
  return before === 'vez' && wordAt(line, i - 2) === 'una' ? i - 2 : i
}

function isAsked(line: Token[], start: number): boolean {
  const before = wordAt(line, start - 1) ?? ''
  return startsClean(line, start) && !NOT_REPEATED_AFTER.has(before) && !WEEKDAYS.has(before) && !MONTHS.has(before)
}

const listed = (items: string[]) => (items.length > 1 ? `${items.slice(0, -1).join(', ')} and ${items.at(-1)}` : items[0])

/** What comes back, in the server's words. It takes only "and" between the days of a month. */
function cadenceOf({ unit, every }: Head, on: string[] | undefined): string {
  const span = every === 1 ? unit : `${every} ${unit}s`
  if (!on) return `every ${span}`
  if (unit === 'month') return `every ${span} on the ${on.join(' and ')}`
  return unit === 'week' && every === 1 && on[0] !== 'weekdays' ? `every ${listed(on)}` : `every ${span} on ${listed(on)}`
}

function ruleOf(head: Head, { on, part, time, starting, until, times }: NonNullable<ReturnType<typeof clausesAt>>['says'], lead?: string): string {
  const at = lead ?? time ?? (part && PART_TIMES[part])
  return [cadenceOf(head, on), at && `at ${at}`, starting && `starting ${starting}`, until && `until ${until}`, times && `for ${times} times`]
    .filter(Boolean)
    .join(' ')
}

/**
 * "Daily" with nothing else counts only as the last word of a title, and not where it may be the name of a page: with a
 * capital, or after "on" or "to".
 */
function countsAlone(line: Token[], from: number, end: number, field: DueField): boolean {
  if (field !== 'title' || NAMED_AFTER.has(wordAt(line, from - 1) ?? '')) return false
  return !line.slice(from, end).some((t) => t.capital) && line.slice(end).every((t) => CLOSING.has(t.text))
}

/** The repeat said from `i` on. Null for one that cannot be read whole. */
function repeatAt(line: Token[], i: number, field: DueField, today: string): Said | null | undefined {
  const lead = leadAt(line, i)
  const head = headAt(line, lead?.end ?? i, today)
  if (!head) return undefined
  const start = lead ? i : openingAt(line, i)
  if (!isAsked(line, start)) return undefined
  const clauses = clausesAt(line, head, today)
  if (!clauses) return null
  const { end, says } = clauses
  if (head.adverb && !lead && end === head.end && !countsAlone(line, i, end, field)) return undefined
  if (!isWhole(line, end, today) || (lead && says.time)) return null
  return { start, end, rule: ruleOf(head, says, lead?.time) }
}

/** The repeats of one line, in the order written. Null when it says one that cannot be read whole. */
export function repeatsOn(line: Token[], field: DueField, today: string): RepeatWords[] | null {
  const found: RepeatWords[] = []
  for (let i = 0; i < line.length; ) {
    const said = repeatAt(line, i, field, today)
    if (said === null) return null
    if (said) found.push({ rule: said.rule, from: line[said.start]!.from, to: line[said.end - 1]!.to })
    i = said?.end ?? i + 1
  }
  return found
}

/** Every repeat in the text, in the order written. The last one is the one that counts. */
export function repeatWordsIn(text: string, field: DueField, at: Date): RepeatWords[] {
  const today = isoDay(at)
  return linesOf(text).flatMap((line) => repeatsOn(line, field, today) ?? [])
}

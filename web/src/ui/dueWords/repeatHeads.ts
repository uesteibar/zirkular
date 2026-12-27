import { monthDaysAt, weekdaysAt, yearDayAt } from './repeatDays'
import { numberAt, phraseAt, suffixAt, wordAt, type Token } from './tokens'
import { ADVERBS, COUNTS, EACH, ORDINALS, REPEATED_PARTS, SPANS, type DayPart, type Span } from './vocabulary'

/** What comes back: every how many of which span and on which days of it. `end` is the piece after the words. */
export type Head = { unit: Span; every: number; on: string[]; end: number; part?: DayPart; adverb?: boolean }

const WEEKEND = ['saturday', 'sunday']
const OF = new Set(['of', 'de'])
/** "Of every month" comes back; "of the month" is one month's. */
const EVERY_OF_MONTH = new Set(['every', 'each', 'cada'])

/** The piece after "every", "each", "cada" or "todos los". */
function afterEvery(line: Token[], i: number): number | undefined {
  const word = wordAt(line, i) ?? ''
  if (!EACH.has(word)) return undefined
  if (word === 'todos' || word === 'todas') return ['los', 'las'].includes(wordAt(line, i + 1) ?? '') ? i + 2 : undefined
  return wordAt(line, i + 1) === 'single' ? i + 2 : i + 1
}

/** "Other", "2" or "two". */
function intervalAt(line: Token[], i: number): { every: number; end: number } | undefined {
  if (wordAt(line, i) === 'other') return { every: 2, end: i + 1 }
  const count = numberAt(line, i) ?? COUNTS.get(wordAt(line, i) ?? '')
  if (count === undefined) return { every: 1, end: i }
  return count >= 1 && !ORDINALS.has(suffixAt(line, i + 1) ?? '') ? { every: count, end: i + 1 } : undefined
}

/** "Day", "2 weeks", "other monday". */
function spanAt(line: Token[], i: number): Head | undefined {
  const interval = intervalAt(line, i)
  if (!interval) return undefined
  const { every, end } = interval
  const span = phraseAt(line, end, SPANS)
  if (!span) {
    const days = weekdaysAt(line, end)
    return days && { unit: 'week', every, on: days.on, end: days.end }
  }
  if (every === 1 || (span.means !== 'weekday' && span.means !== 'weekend')) return { unit: span.means, every, on: [], end: span.end }
  return span.means === 'weekend' ? { unit: 'week', every, on: WEEKEND, end: span.end } : undefined
}

/** "Of every month", "de cada 2 meses". */
function ofEveryMonth(line: Token[], i: number): { every: number; end: number } | undefined {
  if (!OF.has(wordAt(line, i) ?? '') || !EVERY_OF_MONTH.has(wordAt(line, i + 1) ?? '')) return undefined
  const interval = intervalAt(line, i + 2)
  const span = interval && phraseAt(line, interval.end, SPANS)
  return span?.means === 'month' ? { every: interval!.every, end: span.end } : undefined
}

/** "On the last friday of every month", "el día 1 de cada mes": the days come first. */
function daysOfMonthAt(line: Token[], i: number): Head | undefined {
  const at = ['on', 'los'].includes(wordAt(line, i) ?? '') ? i + 1 : i
  const days = monthDaysAt(line, at)
  const month = days && ofEveryMonth(line, days.end)
  return month && { unit: 'month', every: month.every, on: days!.on, end: month.end }
}

/** "Every 1st of the month", "every last friday of each month". */
function everyDayOfMonth(line: Token[], i: number): Head | undefined {
  const days = monthDaysAt(line, i)
  if (!days || !OF.has(wordAt(line, days.end) ?? '')) return undefined
  const said = wordAt(line, days.end + 1) ?? ''
  const span = phraseAt(line, said === 'the' || EVERY_OF_MONTH.has(said) ? days.end + 2 : days.end + 1, SPANS)
  return span?.means === 'month' ? { unit: 'month', every: 1, on: days.on, end: span.end } : undefined
}

function everyAt(line: Token[], i: number, today: string): Head | undefined {
  const at = afterEvery(line, i)
  if (at === undefined) return undefined
  const part = REPEATED_PARTS.get(wordAt(line, at) ?? '')
  if (part) return { unit: 'day', every: 1, on: [], part, end: at + 1 }
  const date = yearDayAt(line, at, today)
  if (date) return { unit: 'year', every: 1, on: date.on, end: date.end }
  return everyDayOfMonth(line, at) ?? spanAt(line, at)
}

function adverbAt(line: Token[], i: number): Head | undefined {
  const said = phraseAt(line, i, ADVERBS)
  return said && { unit: said.means, every: 1, on: [], end: said.end, adverb: true }
}

export const headAt = (line: Token[], i: number, today: string): Head | undefined => everyAt(line, i, today) ?? daysOfMonthAt(line, i) ?? adverbAt(line, i)

import { addDays, nextMonday } from '../../views/daily/days'
import { isoDay, pad } from '../dueDate'
import { halfAt } from './times'
import { endsClean, numberAt, phraseAt, signAt, suffixAt, wordAt, type Token } from './tokens'
import { BARE_RELATIVES, COUNTS, ENGLISH_MONTHS, FROM_NOW, MONTH_AND_VERB, MONTHS, ORDINALS, RELATIVES, SHORT_WEEKDAYS, UNITS, WEEKDAYS, type DayPart, type Relative, type Unit } from './vocabulary'

/**
 * A day and the piece after it. `day` is null when the words say one that cannot be meant: gone by, or not in the calendar.
 * `bare`: a day of the week or "today", which may be no plan at all. `last`: it counts only where a sentence ends.
 * `cued`: it needs a word such as "by", or a time.
 */
export type SaidDay = { end: number; day: string | null; bare?: boolean; last?: boolean; cued?: boolean; part?: DayPart }

const DAYS_IN_WEEK = 7
const FRIDAY = 5
/** A date with no year that went by this lately is a memory; one from before that is next year's. */
const LATELY_DAYS = 120
const YEAR = /^20\d{2}$/
const MOST_FROM_NOW = 999

type Parts = { year: number; month: number; date: number }
const partsOf = (day: string): Parts => ({ year: Number(day.slice(0, 4)), month: Number(day.slice(5, 7)), date: Number(day.slice(8)) })
const weekdayOf = (day: string) => {
  const { year, month, date } = partsOf(day)
  return new Date(year, month - 1, date).getDay()
}
/** Null for a day the calendar does not have. Months past December run on into the next year. */
function dayOf(year: number, month: number, date: number): string | null {
  const first = new Date(year, month - 1, 1)
  const last = new Date(year, month, 0).getDate()
  return date >= 1 && date <= last ? `${first.getFullYear()}-${pad(first.getMonth() + 1)}-${pad(date)}` : null
}
const monthEnd = (year: number, month: number) => isoDay(new Date(year, month, 0))

/** The next one, never today: "friday" on a Friday is a week away. */
const nextOn = (weekday: number, today: string) => addDays(today, (weekday - weekdayOf(today) + DAYS_IN_WEEK) % DAYS_IN_WEEK || DAYS_IN_WEEK)

function inYear(month: number, date: number, today: string): string | null {
  const { year } = partsOf(today)
  const lately = [year - 1, year].some((y) => {
    const day = dayOf(y, month, date)
    return day && day < today && addDays(day, LATELY_DAYS) > today
  })
  if (lately) return null
  return [year, year + 1].map((y) => dayOf(y, month, date)).find((d) => d && d >= today) ?? null
}

/** "The 5th": of this month, or of the next one once it is gone. */
function inMonth(date: number, today: string): string | null {
  const { year, month } = partsOf(today)
  const day = dayOf(year, month, date)
  return day && day >= today ? day : dayOf(year, month + 1, date)
}

function fromNow(count: number, unit: Unit, today: string): string {
  if (unit !== 'month') return addDays(today, unit === 'week' ? count * DAYS_IN_WEEK : count)
  const { year, month, date } = partsOf(today)
  return dayOf(year, month + count, date) ?? monthEnd(year, month + count)
}

function relative(to: Relative, today: string): string {
  const { year, month } = partsOf(today)
  switch (to) {
    case 'today':
      return today
    case 'tomorrow':
      return addDays(today, 1)
    case 'day after':
      return addDays(today, 2)
    case 'week end':
      return addDays(today, (FRIDAY - weekdayOf(today) + DAYS_IN_WEEK) % DAYS_IN_WEEK)
    case 'month end':
      return monthEnd(year, month)
    case 'next week':
      return nextMonday(today)
    case 'next month':
      return dayOf(year, month + 1, 1)!
  }
}

/** A day of the month, with its "th" when it has one. */
function dateAt(tokens: Token[], i: number): { end: number; date: number; ordinal: boolean } | undefined {
  const date = numberAt(tokens, i)
  if (date === undefined) return undefined
  const ordinal = ORDINALS.has(suffixAt(tokens, i + 1) ?? '')
  return { end: ordinal ? i + 2 : i + 1, date, ordinal }
}

/** "2028", ", 2028" or "de 2028", after a month and a day. */
function yearAt(tokens: Token[], i: number): { end: number; year: number } | undefined {
  const at = signAt(tokens, i, ',') || wordAt(tokens, i) === 'de' || wordAt(tokens, i) === 'del' ? i + 1 : i
  const token = tokens[at]
  return token?.kind === 'number' && YEAR.test(token.text) && !token.glued && endsClean(tokens, at + 1) ? { end: at + 1, year: Number(token.text) } : undefined
}

function calendarDay(tokens: Token[], end: number, month: number, date: number, today: string): SaidDay {
  const year = yearAt(tokens, end)
  return year ? { end: year.end, day: dayOf(year.year, month, date) } : { end, day: inYear(month, date, today) }
}

type Rule = (tokens: Token[], i: number, today: string) => SaidDay | undefined

const isoDate: Rule = (tokens, i) => {
  const token = tokens[i]!
  if (token.kind !== 'date') return undefined
  const { year, month, date } = partsOf(token.text)
  return { end: i + 1, day: month >= 1 && month <= 12 ? dayOf(year, month, date) : null }
}

/** "Jan 15", "Jan. 15th, 2028". */
const monthThenDay: Rule = (tokens, i, today) => {
  const month = ENGLISH_MONTHS.get(wordAt(tokens, i) ?? '')
  if (!month) return undefined
  const date = dateAt(tokens, signAt(tokens, i + 1, '.') ? i + 2 : i + 1)
  return date && calendarDay(tokens, date.end, month, date.date, today)
}

/** "15 January", "the 5th of January", "5 de enero de 2028". */
const dayThenMonth: Rule = (tokens, i, today) => {
  const start = wordAt(tokens, i) === 'the' ? i + 1 : i
  const date = dateAt(tokens, start)
  if (!date) return undefined
  const of = wordAt(tokens, date.end) === 'of' || wordAt(tokens, date.end) === 'de'
  const at = of ? date.end + 1 : date.end
  const word = wordAt(tokens, at) ?? ''
  const month = MONTHS.get(word)
  if (!month) return undefined
  const day = calendarDay(tokens, at + 1, month, date.date, today)
  const verb = word === MONTH_AND_VERB && !of && !date.ordinal && day.end === at + 1
  return { ...day, last: verb }
}

/** "The 5th". */
const ordinal: Rule = (tokens, i, today) => {
  if (wordAt(tokens, i) !== 'the') return undefined
  const date = dateAt(tokens, i + 1)
  return date?.ordinal ? { end: date.end, day: inMonth(date.date, today), last: true } : undefined
}

/** "In two weeks". */
const later: Rule = (tokens, i, today) => {
  const start = phraseAt(tokens, i, FROM_NOW)?.end
  if (!start) return undefined
  const count = numberAt(tokens, start) ?? COUNTS.get(wordAt(tokens, start) ?? '')
  const unit = UNITS.get(wordAt(tokens, start + 1) ?? '')
  if (count === undefined || !unit) return undefined
  return { end: start + 2, day: count >= 1 && count <= MOST_FROM_NOW ? fromNow(count, unit, today) : null }
}

const named: Rule = (tokens, i, today) => {
  const said = phraseAt(tokens, i, RELATIVES)
  return said && { end: said.end, day: relative(said.means.day, today), bare: BARE_RELATIVES.has(said.means.day), part: said.means.part }
}

const weekdayAt = (tokens: Token[], i: number) => {
  const word = wordAt(tokens, i) ?? ''
  return WEEKDAYS.get(word) ?? SHORT_WEEKDAYS.get(word)
}

/**
 * "Next friday" is the one of next week. "El próximo viernes" and "el viernes que viene" are the coming one.
 */
const nextWeekday: Rule = (tokens, i, today) => {
  const next = wordAt(tokens, i)
  if (next !== 'next' && next !== 'proximo') return undefined
  const weekday = weekdayAt(tokens, i + 1)
  if (weekday === undefined) return undefined
  const day = nextOn(weekday, today)
  return { end: i + 2, day: next === 'next' && day < nextMonday(today) ? addDays(day, DAYS_IN_WEEK) : day }
}

const weekday: Rule = (tokens, i, today) => {
  const on = weekdayAt(tokens, i)
  if (on === undefined) return undefined
  const short = !WEEKDAYS.has(wordAt(tokens, i)!)
  const end = wordAt(tokens, i + 1) === 'que' && wordAt(tokens, i + 2) === 'viene' ? i + 3 : i + 1
  return { end, day: nextOn(on, today), bare: true, cued: short }
}

const DATES: Rule[] = [isoDate, monthThenDay, dayThenMonth, ordinal]
const firstOf = (rules: Rule[], ...at: Parameters<Rule>) => {
  for (const rule of rules) {
    const found = rule(...at)
    if (found) return found
  }
}

/** "Friday, Jan 15" and "el viernes 15" are one day. When the two do not agree it is neither. */
const weekdayAndDate: Rule = (tokens, i, today) => {
  const on = weekdayAt(tokens, i)
  if (on === undefined) return undefined
  const at = signAt(tokens, i + 1, ',') ? i + 2 : i + 1
  if (!tokens[at]) return undefined
  const date = firstOf(DATES, tokens, at, today) ?? bareDate(tokens, at, today)
  return date && { end: date.end, day: date.day && weekdayOf(date.day) === on ? date.day : null }
}

/** A number that can only be a day of the month: "el 15", "viernes 15", but not the "3" of "friday 3pm" or "friday 3-5". */
export const bareDate: Rule = (tokens, i, today) => {
  const date = numberAt(tokens, i)
  if (date === undefined || tokens[i]!.glued || !endsClean(tokens, i + 1) || halfAt(tokens, i + 1)) return undefined
  return { end: i + 1, day: inMonth(date, today), last: true }
}

/** The day that the words from `i` say. */
export const dayAt: Rule = (tokens, i, today) => (tokens[i] ? firstOf([weekdayAndDate, ...DATES, later, named, nextWeekday, weekday], tokens, i, today) : undefined)

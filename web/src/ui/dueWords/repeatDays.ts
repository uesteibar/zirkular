import { dayAt } from './days'
import { numberAt, phraseAt, suffixAt, wordAt, type Token } from './tokens'
import { MONTH_NAMES, MONTHS, NTHS, ORDINALS, REPEATED_WEEKDAYS, SPANS, WEEKDAY_NAMES } from './vocabulary'

/** The days that a repeat names, as the English rule writes them, and the piece after them. */
export type SaidDays = { on: string[]; end: number }

const LAST_OF_MONTH = 31
const LIST_SIGNS = new Set([...',&'])
const LIST_WORDS = new Set(['and', 'y', 'e'])
/** Said again inside a list: "every monday and every friday", "los lunes y los jueves". */
const LIST_AGAIN = new Set(['every', 'each', 'cada', 'on', 'los', 'el'])

const ORDINAL_ENDINGS = ['th', 'st', 'nd', 'rd']
const ordinalOf = (n: number) => `${n}${n % 100 >= 11 && n % 100 <= 13 ? 'th' : (ORDINAL_ENDINGS[n % 10] ?? 'th')}`

/** Where a list goes on after the item that ends at `end`, or nothing where no comma or "and" says that it does. */
function listedAt(line: Token[], end: number): number | undefined {
  let i = end
  if (LIST_SIGNS.has(line[i]?.kind === 'sign' ? line[i]!.text : '')) i++
  if (LIST_WORDS.has(wordAt(line, i) ?? '')) i++
  if (i === end) return undefined
  while (LIST_AGAIN.has(wordAt(line, i) ?? '')) i++
  return i
}

function listOf(line: Token[], i: number, itemAt: (i: number) => { item: string; end: number } | undefined): SaidDays | undefined {
  let found = itemAt(i)
  if (!found) return undefined
  const on = [found.item]
  let end = found.end
  for (let next = listedAt(line, end); next !== undefined && (found = itemAt(next)); next = listedAt(line, end)) {
    on.push(found.item)
    end = found.end
  }
  return { on, end }
}

/** "Monday", "mon, wed and fri". */
export const weekdaysAt = (line: Token[], i: number) =>
  listOf(line, i, (k) => {
    const day = REPEATED_WEEKDAYS.get(wordAt(line, k) ?? '')
    return day === undefined ? undefined : { item: WEEKDAY_NAMES[day]!, end: k + 1 }
  })

/** "Second" or "2nd". */
function nthAt(line: Token[], i: number): { nth: number; end: number } | undefined {
  const nth = NTHS.get(wordAt(line, i) ?? '')
  if (nth !== undefined) return { nth, end: i + 1 }
  const number = numberAt(line, i)
  return number !== undefined && ORDINALS.has(suffixAt(line, i + 1) ?? '') ? { nth: number, end: i + 2 } : undefined
}

const isDayWord = (line: Token[], i: number) => phraseAt(line, i, SPANS)?.means === 'day'
const isWeekdayOfMonth = (nth: number) => nth >= -1 && nth <= 5 && nth !== 0

const pastArticle = (line: Token[], i: number) => (['the', 'el'].includes(wordAt(line, i) ?? '') ? i + 1 : i)

/** "Last friday", "2nd tuesday": a weekday counted in its month. */
function countedWeekday({ nth, end }: { nth: number; end: number }, weekday: number) {
  if (!isWeekdayOfMonth(nth)) return undefined
  return { item: `${nth < 0 ? 'last' : ordinalOf(nth)} ${WEEKDAY_NAMES[weekday]}`, end: end + 1 }
}

/** "1st", "día 15". */
function numberedDayAt(line: Token[], at: number) {
  const said = isDayWord(line, at) ? at + 1 : at
  const number = nthAt(line, said) ?? bareNumber(line, said)
  if (!number || number.nth < 1 || number.nth > LAST_OF_MONTH) return undefined
  return { item: ordinalOf(number.nth), end: isDayWord(line, number.end) ? number.end + 1 : number.end }
}

/** "The last friday", "the 1st", "el día 15", "the last day". */
function monthDayAt(line: Token[], i: number): { item: string; end: number } | undefined {
  const at = pastArticle(line, i)
  const nth = nthAt(line, at)
  const weekday = nth && REPEATED_WEEKDAYS.get(wordAt(line, nth.end) ?? '')
  if (weekday !== undefined) return countedWeekday(nth!, weekday)
  if (nth?.nth === -1) return isDayWord(line, nth.end) ? { item: 'last day', end: nth.end + 1 } : undefined
  return numberedDayAt(line, at)
}

const bareNumber = (line: Token[], i: number) => {
  const nth = numberAt(line, i)
  return nth === undefined ? undefined : { nth, end: i + 1 }
}

export const monthDaysAt = (line: Token[], i: number) => listOf(line, i, (k) => monthDayAt(line, k))

const isMonth = (line: Token[], i: number) => MONTHS.has(wordAt(line, i) ?? '')

/** "5 january", "april 15th", "el 5 de enero": a day of every year. */
export function yearDayAt(line: Token[], i: number, today: string): SaidDays | undefined {
  const at = pastArticle(line, i)
  const number = numberAt(line, at) !== undefined
  if (!number && !isMonth(line, at)) return undefined
  const found = dayAt(line, at, today)
  if (!found?.day || !line.slice(at, found.end).some((_, k) => isMonth(line, at + k))) return undefined
  return { on: [dateOf(found.day)], end: found.end }
}

/** "5 january", from 2027-01-05. */
export const dateOf = (day: string) => `${Number(day.slice(8))} ${MONTH_NAMES[Number(day.slice(5, 7)) - 1]}`


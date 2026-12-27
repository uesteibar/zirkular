import { addDays } from '../../views/daily/days'
import { dayAt } from './days'
import { dateOf, monthDaysAt, weekdaysAt, yearDayAt, type SaidDays } from './repeatDays'
import type { Head } from './repeatHeads'
import { timeAt } from './times'
import { numberAt, phraseAt, signAt, wordAt, type Phrases, type Token } from './tokens'
import { DAY_PARTS, FOR_TIMES, STARTING, TIMES, UNTIL, type DayPart, type Span } from './vocabulary'

/** What a repeat says besides what comes back. */
type Clauses = { on?: string[]; part?: DayPart; time?: string; starting?: string; until?: string; times?: number }
type Said = { end: number; says: Clauses }

/** A date this far ahead needs its year: without one the server takes the next such day. */
const DAYS_WITHOUT_YEAR = 364

const timeClause = (line: Token[], i: number, part?: DayPart): Said | null | undefined => {
  const time = timeAt(line, i, part)
  if (!time || (!time.said && !time.exact)) return undefined
  return time.time === null ? null : { end: time.end, says: { time: time.time } }
}

const partClause = (line: Token[], i: number): Said | undefined => {
  const said = phraseAt(line, i, DAY_PARTS)
  return said && { end: said.end, says: { part: said.means } }
}

const ON_MARKERS = new Set(['on', 'el', 'los'])
const DAYS_OF: Partial<Record<Span, (line: Token[], i: number, today: string) => SaidDays | undefined>> = {
  week: (line, i) => (wordAt(line, i) === 'weekdays' ? { on: ['weekdays'], end: i + 1 } : weekdaysAt(line, i)),
  month: (line, i) => monthDaysAt(line, i),
  year: yearDayAt,
}

/** "On monday" after "every week", "el día 1" after "cada mes". */
const onClause = (line: Token[], i: number, unit: Span, today: string): Said | undefined => {
  const marker = wordAt(line, i) ?? ''
  if (!ON_MARKERS.has(marker)) return undefined
  const days = DAYS_OF[unit]?.(line, i + 1, today)
  return days && { end: days.end, says: { on: days.on } }
}

/** The date after "until" or "starting". Null for one that is gone or not in the calendar. */
function dateClause(line: Token[], i: number, words: Phrases<boolean>, today: string): { end: number; date: string } | null | undefined {
  const said = phraseAt(line, i, words)
  if (!said) return undefined
  const at = ['the', 'el', 'on'].includes(wordAt(line, said.end) ?? '') ? said.end + 1 : said.end
  const found = dayAt(line, at, today)
  if (!found) return undefined
  if (!found.day || found.day < today) return null
  const year = found.day > addDays(today, DAYS_WITHOUT_YEAR) ? ` ${found.day.slice(0, 4)}` : ''
  return { end: found.end, date: dateOf(found.day) + year }
}

const startingClause = (line: Token[], i: number, today: string): Said | null | undefined => {
  const found = dateClause(line, i, STARTING, today)
  return found && { end: found.end, says: { starting: found.date } }
}

const untilClause = (line: Token[], i: number, today: string): Said | null | undefined => {
  const found = dateClause(line, i, UNTIL, today)
  return found && { end: found.end, says: { until: found.date } }
}

/** "For 3 times", "durante 3 veces". */
const timesClause = (line: Token[], i: number): Said | undefined => {
  const times = FOR_TIMES.has(wordAt(line, i) ?? '') ? numberAt(line, i + 1) : undefined
  return times && TIMES.has(wordAt(line, i + 2) ?? '') ? { end: i + 3, says: { times } } : undefined
}

function clauseAt(line: Token[], i: number, unit: Span, today: string, part?: DayPart): Said | null | undefined {
  const at = signAt(line, i, ',') ? i + 1 : i
  const rules = [
    () => timeClause(line, at, part),
    () => partClause(line, at),
    () => onClause(line, at, unit, today),
    () => startingClause(line, at, today),
    () => untilClause(line, at, today),
    () => timesClause(line, at),
  ]
  for (const rule of rules) {
    const found = rule()
    if (found !== undefined) return found
  }
}

/** Every clause after a head. Null when one cannot be meant, or says again what was said. */
export function clausesAt(line: Token[], head: Head, today: string): { end: number; says: Clauses } | null {
  let end = head.end
  const says: Clauses = { part: head.part, ...(head.on.length ? { on: head.on } : {}) }
  for (let found = clauseAt(line, end, head.unit, today, says.part); found !== undefined; found = clauseAt(line, end, head.unit, today, says.part)) {
    if (!found || Object.keys(found.says).some((k) => says[k as keyof Clauses] !== undefined)) return null
    Object.assign(says, found.says)
    end = found.end
  }
  return says.until && says.times ? null : { end, says }
}

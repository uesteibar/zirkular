import { addDays } from '../../views/daily/days'
import { isoDay, pad, type Due } from '../dueDate'
import { bareDate, dayAt, type SaidDay } from './days'
import { repeatsOn } from './repeat'
import { timeAt, type SaidTime } from './times'
import { endsClean, linesOf, phraseAt, startsClean, wordAt, type Token } from './tokens'
import {
  BARE_ARTICLE, CUES, DAY_PARTS, EACH, EACH_OF, GOES_ON, JOINED_DAYS, JOINED_NUMBERS, NAMED_BY_DAY, NEVER_AFTER, NOT_BARE_AFTER, PART_TIMES, PAST_AFTER, REPEATS,
  TIME_DEADLINES, UNITS, WEEKDAYS, type DayPart,
} from './vocabulary'

/**
 * Reads due dates in English and Spanish words, on the device. A wrong date is worse than a missed one, so what may be a
 * past, a repeat, a range or a name is left alone. The phone has the same reader; android/parity/due-words.json holds
 * both to the same examples: a new rule here needs its example there.
 */
export type DueField = 'title' | 'description'
/** A due date and its words in the text: `from` and `to` are places in it, in UTF-16 units. */
export type DueWords = Due & { from: number; to: number }

type Now = { day: string; time: string }
/** What was read from some place on, and the piece after it. No `due`: words of a day that is no due date. */
type Said = { end: number; due: Due | null }

const SENTENCE_ENDS = new Set([...'.!?…;)'])
const PAUSES = new Set([...SENTENCE_ENDS, ...',:'])
const stopsAt = (line: Token[], end: number, signs: Set<string>) => !line[end] || (line[end]!.kind === 'sign' && signs.has(line[end]!.text))

/** The word right before `i`, also the "nd" of "2nd friday". */
const wordBefore = (line: Token[], i: number) => (line[i - 1]?.kind === 'word' ? line[i - 1]!.text : '')

const isGone = (due: Due, now: Now) => due.day < now.day || (due.day === now.day && due.time !== null && due.time <= now.time)

/** "At 5pm" and "by 5pm", after a day. */
const timeAfter = (line: Token[], i: number, part?: DayPart) => timeAt(line, i, part) ?? timeAt(line, phraseAt(line, i, TIME_DEADLINES)?.end ?? i, part)

type SaidDue = { end: number; day: SaidDay; time?: SaidTime; cue?: string; deadline: boolean }

/** A day with what belongs to it: the word before it, the part of the day and the time. */
function dueAt(line: Token[], i: number, today: string): SaidDue | undefined {
  const cue = phraseAt(line, i, CUES)
  const cued = cue && (dayAt(line, cue.end, today) ?? (cue.means.article ? bareDate(line, cue.end, today) : undefined))
  const day = cued ?? dayAt(line, i, today)
  if (!day) return undefined
  const said = phraseAt(line, day.end, DAY_PARTS)
  const part = said?.means ?? day.part
  const dayEnd = said?.end ?? day.end
  const time = timeAfter(line, dayEnd, part)
  const words = cued && line.slice(i, cue!.end).map((t) => t.text).join(' ')
  return { end: time?.end ?? dayEnd, day: { ...day, part }, time, cue: words, deadline: !!cued && !!cue!.means.deadline }
}

/** The end of the range or the list that starts with the day before `end`: "monday to friday", "today or tomorrow". */
function joinedTo(line: Token[], end: number, today: string, timed: boolean): number | undefined {
  const joint = line[end]
  if (!joint || !JOINED_DAYS.has(joint.text)) return undefined
  const next = end + 1
  const other = dueAt(line, next, today)?.end ?? (timed ? timeAt(line, next)?.end : undefined)
  if (other) return joinedTo(line, other, today, timed) ?? other
  return line[end - 1]!.kind === 'number' && line[next]?.kind === 'number' && JOINED_NUMBERS.has(joint.text) ? next + 1 : undefined
}

/** Whether a day said here is one to be done by, by what stands around it. */
function isPlan(line: Token[], i: number, { end, day, time, cue, deadline }: SaidDue, field: DueField): boolean {
  const before = wordBefore(line, i)
  const after = wordAt(line, end) ?? ''
  if (NEVER_AFTER.has(before) || PAST_AFTER.has(after) || !endsClean(line, end)) return false
  if (!cue && NOT_BARE_AFTER.has(before)) return false
  if (day.cued && !deadline && !time) return false
  if (day.last && !time && !stopsAt(line, end, PAUSES)) return false
  if (!day.bare || time || (cue && cue !== BARE_ARTICLE)) return true
  if (!cue && WEEKDAYS.has(line[i]!.text) && before && after && !GOES_ON.has(after)) return false
  return field === 'title' ? !NAMED_BY_DAY.has(after) : stopsAt(line, end, SENTENCE_ENDS)
}

function dayFrom(line: Token[], i: number, now: Now, field: DueField): Said | undefined {
  const said = dueAt(line, i, now.day)
  if (!said) return undefined
  const { end, day, time } = said
  const joined = joinedTo(line, end, now.day, !!time)
  if (joined) return { end: joined, due: null }
  if (!day.day || time?.time === null || !isPlan(line, i, said, field)) return { end, due: null }
  return { end, due: { day: day.day, time: time?.time ?? (day.part ? PART_TIMES[day.part] : null) } }
}

/** A time with no day before it: "at 9:30", "by noon" and "at 3pm tomorrow". Alone it is the next time the clock says so. */
function timeFrom(line: Token[], i: number, now: Now, field: DueField): Said | undefined {
  const deadline = phraseAt(line, i, TIME_DEADLINES)
  const time = timeAt(line, deadline?.end ?? i)
  if (!time || (!deadline && !time.said)) return undefined
  const day = dueAt(line, time.end, now.day)
  if (day && !day.time) {
    const joined = joinedTo(line, day.end, now.day, false)
    const plan = !joined && day.day.day && time.time && isPlan(line, i, { ...day, time }, field)
    return { end: joined ?? day.end, due: plan ? { day: day.day.day!, time: time.time } : null }
  }
  if (!time.exact) return undefined
  const joined = joinedTo(line, time.end, now.day, true)
  const alone = !joined && !NEVER_AFTER.has(wordBefore(line, i)) && !line.some((t) => REPEATS.has(t.text))
  const plan = alone && time.time && (field === 'title' || deadline || stopsAt(line, time.end, SENTENCE_ENDS))
  return { end: joined ?? time.end, due: plan ? { day: time.time! > now.time ? now.day : addDays(now.day, 1), time: time.time } : null }
}

const isSpan = (word = '') => UNITS.has(word) || WEEKDAYS.has(word)
/** "Every week", "each 2 days", "todos los lunes": no day on such a line is a deadline. */
const comesBack = (line: Token[]) =>
  line.some((t, k) => {
    const next = line[k + 1]
    const at = next && (next.kind === 'number' || EACH_OF.has(next.text)) ? k + 2 : k + 1
    return EACH.has(t.text) && isSpan(wordAt(line, at))
  })

/** Every due date in the text, in the order written. The last one is the one that counts. */
export function dueWordsIn(text: string, field: DueField, at: Date): DueWords[] {
  const now = { day: isoDay(at), time: `${pad(at.getHours())}:${pad(at.getMinutes())}` }
  const found: DueWords[] = []
  for (const line of linesOf(text)) {
    // Words that say a repeat, read or not, never set a date too.
    if (comesBack(line) || repeatsOn(line, field, now.day)?.length !== 0) continue
    for (let i = 0; i < line.length; ) {
      const said = startsClean(line, i) ? (dayFrom(line, i, now, field) ?? timeFrom(line, i, now, field)) : undefined
      if (said?.due && !isGone(said.due, now)) found.push({ ...said.due, from: line[i]!.from, to: line[said.end - 1]!.to })
      i = said?.end ?? i + 1
    }
  }
  return found
}

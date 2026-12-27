import { parseTime } from '../dueTime'
import { endsClean, numberAt, phraseAt, signAt, suffixAt, wordAt, type Token } from './tokens'
import { AT, HOUR_PARTS, isSaidAt, NAMED_TIMES, QUARTERS, type DayPart } from './vocabulary'

/**
 * A time and the piece after it. `time` is null when it cannot be one ("at 25:00"). `said`: it has its "at". `exact`: it
 * is a time also without a day beside it, as "9:30" and "3pm" are and "at 9" is not.
 */
export type SaidTime = { end: number; time: string | null; said: boolean; exact: boolean }

const CLOCK = /^\d{1,2}:\d{2}$/
const NOON = 12
/** "At 3" is the afternoon; "at 8" is the morning. */
const LAST_AFTERNOON_HOUR = 7
/** Nobody says "4 at night" of an evening. */
const FIRST_EVENING_HOUR = 5
const HOUR_MIN = 60
/** "15h" */
const HOURS = 'h'

type Half = { end: number; half?: string; part?: DayPart }

/** "pm", "p.m." or "de la tarde", after an hour. */
export function halfAt(tokens: Token[], i: number): Half | undefined {
  const word = wordAt(tokens, i) ?? suffixAt(tokens, i)
  if (word === 'am' || word === 'pm') return { end: i + 1, half: word }
  if ((word === 'a' || word === 'p') && signAt(tokens, i + 1, '.') && suffixAt(tokens, i + 2) === 'm') return { end: signAt(tokens, i + 3, '.') ? i + 4 : i + 3, half: `${word}m` }
  const part = phraseAt(tokens, i, HOUR_PARTS)
  return part && { end: part.end, part: part.means }
}

function hourIn(hour: number, part: DayPart | undefined): number | null {
  if (hour > NOON) return hour
  if (part === 'evening') return hour < FIRST_EVENING_HOUR || hour === NOON ? null : hour + NOON
  if (part === 'afternoon') return (hour % NOON) + NOON
  return part || hour < 1 || hour > LAST_AFTERNOON_HOUR ? hour : hour + NOON
}

const clock = (hour: number | null, minutes: number, half = '') => (hour === null ? null : parseTime(`${hour}:${String(minutes).padStart(2, '0')}${half}`))

/** The time that starts at `i`. `part` is the part of the day already said: "tonight at 9". */
export function timeAt(tokens: Token[], i: number, part?: DayPart): SaidTime | undefined {
  const start = signAt(tokens, i, ',') ? i + 1 : i
  const named = phraseAt(tokens, start, NAMED_TIMES)
  if (named) return { end: named.end, time: parseTime(named.means), said: isSaidAt(wordAt(tokens, start)), exact: true }

  const at = signAt(tokens, start, '@') ? start + 1 : (phraseAt(tokens, start, AT)?.end ?? start)
  const said = at > start
  const token = tokens[at]
  if (token?.kind !== 'number' || (token.glued && !signAt(tokens, at - 1, '@'))) return undefined
  const half = halfAt(tokens, at + 1)
  const inPart = half?.part ?? (half ? undefined : part)
  const known = (end: number, time: string | null, exact: boolean) => (endsClean(tokens, end) ? { end, time, said, exact } : undefined)

  if (CLOCK.test(token.text)) {
    const [hour, minutes] = token.text.split(':').map(Number) as [number, number]
    return known(half?.end ?? (suffixAt(tokens, at + 1) === HOURS ? at + 2 : at + 1), clock(inPart ? hourIn(hour, inPart) : hour, minutes, half?.half), true)
  }
  const hour = numberAt(tokens, at)
  if (hour === undefined) return undefined
  if (half) return known(half.end, clock(half.half ? hour : hourIn(hour, inPart), 0, half.half), true)
  // Half typed: "at 15:".
  if (!said || (signAt(tokens, at + 1, ':') && tokens[at + 1]!.glued)) return undefined
  return known(...bareHour(tokens, at + 1, hour, inPart), false)
}

/** An hour after "at", with what else can be said of it: "3 o'clock", "15h", "5 y media", "6 y media de la tarde". */
function bareHour(tokens: Token[], i: number, hour: number, part?: DayPart): [end: number, time: string | null] {
  if (suffixAt(tokens, i) === HOURS) return [i + 1, clock(hour, 0)]
  if (wordAt(tokens, i) === 'o' && suffixAt(tokens, i + 2) === 'clock') return [i + 3, clock(hourIn(hour, part), 0)]
  const quarter = phraseAt(tokens, i, QUARTERS)
  if (!quarter) return [i, clock(hourIn(hour, part), 0)]
  const after = phraseAt(tokens, quarter.end, HOUR_PARTS)
  const full = hourIn(hour, after?.means ?? part)
  const minutes = full === null ? null : full * HOUR_MIN + quarter.means
  return [after?.end ?? quarter.end, minutes === null || minutes < 0 ? null : clock(Math.floor(minutes / HOUR_MIN), minutes % HOUR_MIN)]
}

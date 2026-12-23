/** The rules of the Pulse page: what it asks for, and how it says the answer. Nothing here touches the page or the network. */

/** The periods the page can ask for. `left` is since the reader was last here, and is offered only when that is known.
 * `since` is what the answer calls a picked moment: it is asked for as epoch ms. */
export const PERIOD = { left: 'left', day: '24h', week: '7d', since: 'since' } as const

export const SLOT = { period: 'period', members: 'members', projects: 'projects' } as const
export type Slot = (typeof SLOT)[keyof typeof SLOT]
/** The two slots that take several picks. */
export type FilterSlot = typeof SLOT.members | typeof SLOT.projects

export type FactKind = 'activity' | 'review' | 'slow' | 'now' | 'blocked' | 'waiting' | 'needs_you'

/** Words of a sentence. With `issues` they open those issues, and with `slot` they are a selector.
 * A filter's selector has in `ids` who its words stand for. */
export type Piece = { text: string; issues?: string[]; slot?: Slot; ids?: string[] }
type Line = { text: string; pieces: Piece[] }

export type PulseChoice = { id: string; name: string; finished: number; /** Projects only. */ key?: string }
export type PulseFact = Line & { kind: FactKind }
export type PulseMember = { id: string; name: string; you: boolean; last_at: number | null; result: Line; facts: PulseFact[] }

/** What `GET /api/pulse` answers, as far as the page reads it. */
export type PulseAnswer = {
  since: number
  until: number
  period: { id: string; text: string }
  periods: { id: string; since: number; text: string }[]
  selected: Record<FilterSlot, string[]>
  choices: Record<FilterSlot, PulseChoice[]> & { all_projects: number; everyone: number; everyone_label?: string }
  headline: Line
  members: PulseMember[]
}

/** What the reader chose in one workspace. No pick in a filter means all of it. */
export type Picks = { period: string } & Record<FilterSlot, string[]>

export const DEFAULT_PICKS: Picks = { period: PERIOD.day, projects: [], members: [] }

const idsIn = (v: unknown): string[] => (Array.isArray(v) ? v.filter((id) => typeof id === 'string') : [])

/** The picks this device kept, or the defaults for whatever is missing or not readable. */
export function readPicks(kept: string): Picks {
  try {
    const v = JSON.parse(kept) as Partial<Record<keyof Picks, unknown>> | null
    return {
      period: typeof v?.period === 'string' ? v.period : DEFAULT_PICKS.period,
      projects: idsIn(v?.projects),
      members: idsIn(v?.members),
    }
  } catch {
    return DEFAULT_PICKS
  }
}

type ById = Record<string, unknown>
export type Known = Record<FilterSlot, ById>

/** The picks that are still in the data. The others stay kept, and count for nothing. */
export const known = (picked: readonly string[], data: ById) => picked.filter((id) => data[id])

/** What a press on a member's name leaves picked: only them, or everyone when they were the only one. */
export const only = (picked: readonly string[], id: string): string[] => (picked.length === 1 && picked[0] === id ? [] : [id])

/** The query of the request. Picks that are gone are left out, as the server refuses an id it does not know. */
export function pulseQuery(picks: Picks, data: Known, tz: string, now = Date.now()): Record<string, string> {
  // Everyone has members: without any, the data is not here yet, and no pick is known to be gone.
  const loaded = Object.keys(data.members).length > 0
  const projects = loaded ? known(picks.projects, data.projects) : picks.projects
  const members = loaded ? known(picks.members, data.members) : picks.members
  return {
    since: momentOf(picks.period) !== null && pickedMoment(picks.period, now) === null ? PERIOD.day : picks.period,
    tz,
    ...(projects.length ? { projects: projects.join() } : {}),
    ...(members.length ? { members: members.join() } : {}),
  }
}

/** The rows of an open menu. A new answer changes their counts and can add rows, but moves and removes none under the pointer. */
export function menuChoices(before: PulseChoice[], now: PulseChoice[]): PulseChoice[] {
  const fresh = new Map(now.map((c) => [c.id, c]))
  const had = new Set(before.map((c) => c.id))
  return [...before.map((c) => fresh.get(c.id) ?? c), ...now.filter((c) => !had.has(c.id))]
}

const PICTURES = 3

/** Whose pictures a selector shows: those its words stand for. A cached answer, an older server, or words for
 * nobody in particular have none: then the selected ones, or the first choices when none is. */
export const pictured = (selected: readonly string[], choices: readonly { id: string }[], ids?: readonly string[]) =>
  (ids?.length ? ids : selected.length ? selected : choices.map((c) => c.id)).slice(0, PICTURES)

/** A piece as the page draws it. `tail` is what must stay on the line of its words: a comma, a separator. */
export type Spoken = Piece & { tail: string }

/** The start of the text after some words that must not leave them: what touches them, or a separator. */
const TOUCHING = /^(?:\S+| ·(?= ))/
const NBSP = '\u00a0'
const tied = (text: string) => text.replaceAll(' · ', `${NBSP}· `)

/** The pieces of a sentence, ready to break into lines: no line starts with a comma or a separator. */
export function spoken(pieces: readonly Piece[]): Spoken[] {
  const out: Spoken[] = []
  for (const piece of pieces) {
    const before = out.at(-1)
    const plain = !piece.issues && !piece.slot
    const tail = plain && before && (before.issues || before.slot) ? (TOUCHING.exec(piece.text)?.[0] ?? '') : ''
    if (tail) before!.tail = tail.replace(' ', NBSP)
    const text = tied(piece.text.slice(tail.length))
    if (text) out.push({ ...piece, text, tail: '' })
  }
  return out
}

const SHOWN_ISSUES = 8

/** The issues an opened list shows, and the number on "Show all", which is 0 when there is nothing worth hiding. */
export function shownIssues(keys: string[], all: boolean): { shown: string[]; more: number } {
  if (all || keys.length <= SHOWN_ISSUES + 1) return { shown: keys, more: 0 }
  return { shown: keys.slice(0, SHOWN_ISSUES), more: keys.length }
}

export const capitalized = (text: string) => text.charAt(0).toUpperCase() + text.slice(1)

const LOCALE = 'en-GB'
/** From here on a weekday could be read as the wrong week. */
const WEEKDAY_DAYS = 6

const midnight = (at: number) => new Date(at).setHours(0, 0, 0, 0)
const DAY_MS = 24 * 60 * 60_000

/** When something happened: 14:05 for today, Mon 14:05 for the days before, 11 Mar, 14:05 from a week ago on. */
export function whenLabel(at: number, now: number): string {
  const d = new Date(at)
  const time = d.toLocaleTimeString(LOCALE, { hour: '2-digit', minute: '2-digit' })
  // A day with a clock change is not 24 hours long.
  const days = Math.round((midnight(now) - midnight(at)) / DAY_MS)
  if (days <= 0) return time
  if (days <= WEEKDAY_DAYS) return `${d.toLocaleDateString(LOCALE, { weekday: 'short' })} ${time}`
  return `${d.toLocaleDateString(LOCALE, { day: 'numeric', month: 'short' })}, ${time}`
}

/** A picked moment is kept as epoch ms. Null for a named period. */
export const momentOf = (period: string): number | null => (/^\d+$/.test(period) ? Number(period) : null)

/** The server takes a time up to 30 days back. The margin keeps a clock that differs from being refused. */
const KEPT_MS = 30 * DAY_MS - 60 * 60_000

/** The moment the reader picked, while the server would still take it. */
export function pickedMoment(period: string, now: number): number | null {
  const at = momentOf(period)
  return at !== null && now - at <= KEPT_MS ? at : null
}

/** What follows "Since", in the words of the headline (`Clock::since` in `src/pulse/text.rs`). */
export function sinceWords(at: number, now: number): string {
  const d = new Date(at)
  const time = d.toLocaleTimeString(LOCALE, { hour: '2-digit', minute: '2-digit' })
  const days = Math.round((midnight(now) - midnight(at)) / DAY_MS)
  if (days <= 0) return time
  if (days <= WEEKDAY_DAYS) return `${d.toLocaleDateString(LOCALE, { weekday: 'long' })} at ${time}`
  return `${d.toLocaleDateString(LOCALE, { day: 'numeric', month: 'long' })} at ${time}`
}

const PICKER_DAYS = 7
const QUARTER_MIN = 15

/** The midnights of the days a moment can be picked on: today and the six before. */
export function sinceDays(now: number): number[] {
  return Array.from({ length: PICKER_DAYS }, (_, i) => {
    const d = new Date(midnight(now))
    d.setDate(d.getDate() - (PICKER_DAYS - 1 - i))
    return d.getTime()
  })
}

/** The quarter of the clock a moment is in. */
const quarterOf = (at: number) => {
  const d = new Date(at)
  d.setMinutes(Math.floor(d.getMinutes() / QUARTER_MIN) * QUARTER_MIN, 0, 0)
  return d.getTime()
}

/** Where the picker starts for a period that began at `from`. */
export const sinceStart = (from: number, now: number) => Math.max(sinceDays(now)[0]!, quarterOf(Math.min(from, now)))

/** The time of `at` on the day that starts at `day`, and not after now. */
export function onDay(at: number, day: number, now: number): number {
  const time = new Date(at)
  const d = new Date(day)
  d.setHours(time.getHours(), time.getMinutes(), 0, 0)
  return Math.min(d.getTime(), quarterOf(now))
}

export const sameDay = (a: number, b: number) => midnight(a) === midnight(b)

export const offlineLabel = (until: number, now: number) => `Offline · as of ${whenLabel(until, now)}`

/** The label of the row for every member. A cached answer, or an older server, has none. */
export const everyoneLabel = (choices: { everyone_label?: string }) => choices.everyone_label ?? 'Everyone'

export const finishedLabel = (n: number) => (n ? `${n} ${n === 1 ? 'issue' : 'issues'} finished` : 'Nothing finished')

/** New events refresh the page at most this often. */
export const REFRESH_MS = 5000

/** How long a refresh for new events waits, after the last request. */
export const refreshWait = (lastAsked: number, now: number) => Math.max(0, lastAsked + REFRESH_MS - now)

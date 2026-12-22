import { ApiError, type RecurrencePreview } from '../api'
import type { RuleKind } from '../replica/types'

/** How long the typing must pause before the field is read on the server. */
export const PREVIEW_DEBOUNCE_MS = 150

export type RuleForm = 'English' | 'cron' | 'RRULE'
export type Example = { form: RuleForm; text: string }
/** A 400 about a rule text: what went wrong, and the working examples the server ends it with. */
export type Teaching = { headline: string; examples: Example[] }

const RRULE_TEXT = /^(RRULE:)?FREQ=/i
const CRON_TEXT = /^[\d*/,\-a-z]+( [\d*/,\-a-z]+){4}$/i
const QUOTED_EXAMPLE = /such as "([^"]+)"/g
const SENTENCE_END = '. '

/** What the server reads a text as: it says only `cron` or `rrule`, and English is kept as an RRULE. */
export function formOf(text: string, kind?: RuleKind): RuleForm {
  const t = text.trim()
  if (kind === 'cron' || (!kind && CRON_TEXT.test(t))) return 'cron'
  return RRULE_TEXT.test(t) ? 'RRULE' : 'English'
}

const capital = (s: string) => s.charAt(0).toUpperCase() + s.slice(1)

/**
 * The server ends a rule's teaching error with one sentence of examples, one per form. Examples come only from that
 * last sentence, so the quoted words of a one-sentence message stay in its headline.
 */
export function readTeaching(message: string): Teaching {
  const cut = message.lastIndexOf(SENTENCE_END)
  const examples = cut < 0 ? [] : [...message.slice(cut).matchAll(QUOTED_EXAMPLE)].map((m) => ({ form: formOf(m[1]!), text: m[1]! }))
  return examples.length ? { headline: capital(message.slice(0, cut + 1)), examples } : { headline: capital(message), examples: [] }
}

const ORDINAL_SUFFIX: Record<string, string> = { one: 'st', two: 'nd', few: 'rd', other: 'th' }
const ordinal = (n: number) => n + ORDINAL_SUFFIX[new Intl.PluralRules('en', { type: 'ordinal' }).select(n)]!
const weekdayName = (d: Date) => d.toLocaleDateString('en-GB', { weekday: 'long' })
const monthName = (d: Date) => d.toLocaleDateString('en-GB', { month: 'long' })

/** What an empty field offers, each naming today; a press fills the field with English the server reads. */
export function repeatPresets(today: Date): { label: string; text: string }[] {
  const weekday = weekdayName(today)
  const day = ordinal(today.getDate())
  const date = `${today.getDate()} ${monthName(today)}`
  return [
    { label: 'Every day', text: 'every day' },
    { label: 'Every weekday', text: 'every weekday' },
    { label: `Every week on ${weekday}`, text: `every ${weekday.toLowerCase()}` },
    { label: `Every month on the ${day}`, text: `every month on the ${day}` },
    { label: `Every year on ${date}`, text: `every year on ${date.toLowerCase()}` },
  ]
}

const ISO_DAY_LOCALE = 'en-CA'

/** The zone a recurrence is read in. A zone this browser's `Intl` does not know reads in UTC, as Android does. */
const zoneOf = (tz: string) => {
  try {
    new Intl.DateTimeFormat(ISO_DAY_LOCALE, { timeZone: tz })
    return tz
  } catch {
    return 'UTC'
  }
}

/** The calendar day (`YYYY-MM-DD`) of a moment in a zone: how the server dates a period. */
export const dayIn = (at: number, tz: string) =>
  new Intl.DateTimeFormat(ISO_DAY_LOCALE, { timeZone: zoneOf(tz), year: 'numeric', month: '2-digit', day: '2-digit' }).format(at)

export type NextRow = { at: number; weekday: string; day: string; time: string }

/** The next periods as the app writes days and times, read in the rule's zone: the zone the sentence speaks in. */
export function nextRows(next: number[], tz: string): NextRow[] {
  const zone = zoneOf(tz)
  return next.map((at) => {
    const d = new Date(at)
    return {
      at,
      weekday: d.toLocaleDateString('en-US', { weekday: 'short', timeZone: zone }),
      day: d.toLocaleDateString('en-US', { month: 'short', day: 'numeric', timeZone: zone }),
      time: d.toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit', timeZone: zone }),
    }
  })
}

/**
 * The field as last typed and what the server read of it. While `reading`, the last answer stays on screen so
 * nothing flashes; `tz` null leaves the zone to the server's default, which its answer names.
 */
export type PreviewState = { text: string; tz: string | null; reading: boolean; preview: RecurrencePreview | null; problem: Teaching | null }
export const NO_PREVIEW: PreviewState = { text: '', tz: null, reading: false, preview: null, problem: null }

export const canSet = (s: PreviewState) => !!s.text.trim() && !s.reading && !!s.preview && !s.problem

const READ_FAILED = 'Could not read the rule: check the connection and try again'

function teachingOf(e: unknown): Teaching {
  if (e instanceof ApiError && e.status === 400) return readTeaching(e.message)
  return { headline: e instanceof Error && e.message ? e.message : READ_FAILED, examples: [] }
}

type Read = (body: { text: string; tz?: string }, signal: AbortSignal) => Promise<RecurrencePreview>

/** Reads the field on the server once the typing pauses; an answer to an older text is dropped. */
export function createPreviewer(read: Read, onChange: (s: PreviewState) => void) {
  let state = NO_PREVIEW
  let timer: ReturnType<typeof setTimeout> | undefined
  let current: AbortController | null = null
  let settled: Promise<PreviewState> = Promise.resolve(state)

  const set = (patch: Partial<PreviewState>) => {
    state = { ...state, ...patch }
    onChange(state)
  }
  const stop = () => {
    clearTimeout(timer)
    timer = undefined
    current?.abort()
    current = null
  }
  const send = () => {
    stop()
    const asked = new AbortController()
    current = asked
    const { text, tz } = state
    settled = read({ text: text.trim(), ...(tz ? { tz } : {}) }, asked.signal).then(
      (preview) => {
        if (current === asked) set({ reading: false, preview, problem: null })
        return state
      },
      (e) => {
        if (current === asked) set({ reading: false, preview: null, problem: teachingOf(e) })
        return state
      },
    )
    return settled
  }

  return {
    type(text: string, tz: string | null) {
      stop()
      if (!text.trim()) return set({ text, tz, reading: false, preview: null, problem: null })
      set({ text, tz, reading: true })
      timer = setTimeout(send, PREVIEW_DEBOUNCE_MS)
    },
    /** Reads the field now when a read is waiting for the pause, and answers once it is read. */
    now(): Promise<PreviewState> {
      if (timer !== undefined) return send()
      return state.reading ? settled : Promise.resolve(state)
    },
    stop,
  }
}

/** Every IANA time zone this browser knows, to pick a recurrence's zone from. */
export const TIME_ZONES: string[] = typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : []

import { KIND } from './reducer'
import type { LogEvent } from './types'

/** Saves of the same text field by the same member this close to each other read as one edit. Same rule as the server (src/coalesce.rs). */
export const COALESCE_WINDOW_MS = 10 * 60 * 1000

const TEXT_FIELDS = ['title', 'description']

/** The field when the event changed exactly one text field and nothing else. */
function textField(e: LogEvent): string | null {
  if (e.kind !== KIND.issueUpdated) return null
  const keys = Object.keys(e.payload)
  return keys.length === 1 && TEXT_FIELDS.includes(keys[0]!) ? keys[0]! : null
}

const continues = (prev: LogEvent, next: LogEvent) => {
  const field = textField(prev)
  return field !== null && field === textField(next) && prev.actor === next.actor && next.at - prev.at <= COALESCE_WINDOW_MS
}

/**
 * Adjacent saves of one text field by one member become one event: the text before the first, the text after the last,
 * the position and time of the last. Idempotent, so events the server already folded fold again with the ones that arrived live.
 */
export function foldTextEdits(history: LogEvent[]): LogEvent[] {
  const out: LogEvent[] = []
  for (const e of history) {
    const prev = out[out.length - 1]
    if (prev && continues(prev, e)) {
      const field = textField(e)!
      out[out.length - 1] = { ...e, payload: { [field]: { from: prev.payload[field].from, to: e.payload[field].to } } }
    } else out.push(e)
  }
  return out
}

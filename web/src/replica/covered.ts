/**
 * The log can deliver a write's event before the write's own answer arrives. Until then the replica holds the real
 * event and the local copy of it, so here the local one is left out: each real event retires at most one local one.
 */
import { applyEvent, hasLabel, KIND, LOCAL_SEQ, type LabelChange } from './reducer'
import type { Delivered } from './settle'
import { removalOf, shareSubject } from './subjects'
import type { IssueLink, LogEvent, Replica } from './types'

export type Overlay = {
  id: number
  events: LogEvent[]
  /** Set once the server accepted the write: the highest seq it appended. */
  confirmedSeq: number | null
  /** Set once the server accepted a write and named no event of it: tells when the log has brought it. */
  delivered: Delivered | null
  /** The server accepted it and has yet to write it. */
  unwritten: boolean
  /** The newest seq told when the write was sent, so only a later event can be its own. Null while it waits to be sent. */
  since: number | null
  /** What the stream brought about its things after `since`. */
  seen: LogEvent[]
  /** The seqs the server answered with: these events are this write's and no other's. */
  own: number[]
  /** The seqs of writes that are gone: their events are accounted for. */
  taken: number[]
}

/** The overlays left when `gone` leaves after the server accepted it. */
export function retire(overlays: Overlay[], gone: Overlay): Overlay[] {
  const rest = overlays.filter((o) => o.id !== gone.id)
  return gone.own.length ? rest.map((o) => ({ ...o, taken: [...o.taken, ...gone.own] })) : rest
}

/** A delete, a restore and a reorder leave no line in the history of an issue. */
const inHistory = (e: LogEvent) => !removalOf(e.kind) && e.kind !== KIND.issueRanked

/** The local events the screen still has to add to `base`. */
export function uncovered(base: Replica, overlays: Overlay[]): LogEvent[] {
  const answered = new Set(overlays.flatMap((o) => o.own))
  /** `seq`, or `seq:field`, of what has already stood for a local event. */
  const used = new Set<string>()
  return overlays.flatMap((o) => {
    const { since } = o
    if (since === null) return o.events
    const mayBeOwn = o.own.length ? (seq: number) => o.own.includes(seq) : (seq: number) => !answered.has(seq) && !o.taken.includes(seq)
    return o.events.flatMap((local) => {
      const real = (inHistory(local) ? (base.history[local.issue_key ?? ''] ?? []) : o.seen).filter(
        (e) => e.seq !== LOCAL_SEQ && e.seq > since && mayBeOwn(e.seq) && e.kind === local.kind && e.actor === local.actor,
      )
      return left(local, real, used)
    })
  })
}

/** Adds a local event to the screen. An epic that is gone has no lane, so a card on its way there shows without one. */
export function applyLocal(r: Replica, local: LogEvent): Replica {
  const epic = local.kind === KIND.issueUpdated && local.payload.epic
  if (!epic?.to || r.epics[epic.to]) return applyEvent(r, local)
  return applyEvent(r, { ...local, payload: { ...local.payload, epic: { ...epic, to: null } } })
}

/** What of `local` no event in `real` stands for: nothing, itself, or the fields of an update still missing. */
function left(local: LogEvent, real: LogEvent[], used: Set<string>): LogEvent[] {
  if (local.kind !== KIND.issueUpdated) {
    const match = real.find((e) => !used.has(`${e.seq}`) && same(local, e))
    if (!match) return [local]
    used.add(`${match.seq}`)
    return []
  }
  // `due_at` is worked out from the other due fields, by each side on its own.
  const fields = Object.keys(local.payload).filter((f) => f !== 'due_at')
  const missing = fields.filter((field) => {
    const match = real.find((e) => !used.has(`${e.seq}:${field}`) && e.payload[field] && wrote(local.payload[field], e.payload[field]))
    if (match) used.add(`${match.seq}:${field}`)
    return !match
  })
  if (missing.length === fields.length) return [local]
  if (!missing.length) return []
  const kept = Object.entries(local.payload).filter(([f]) => f === 'due_at' || missing.includes(f))
  return [{ ...local, payload: Object.fromEntries(kept) }]
}

/** Whether the change `real` made is the one `mine` asks for: the same value, or the labels it adds and removes. */
function wrote(mine: { to: unknown } | LabelChange, real: { to: unknown } | LabelChange): boolean {
  const { add, remove } = mine as Partial<LabelChange>
  if (!add && !remove) return canonical(mine.to) === canonical(real.to)
  const { from, to } = real as LabelChange
  const gained = (add ?? []).every((n) => hasLabel(to, n) && !hasLabel(from, n))
  return gained && (remove ?? []).every((n) => hasLabel(from, n) && !hasLabel(to, n))
}

/** As the server stores a value: text trimmed, and a list by what it holds. */
export function canonical(v: unknown): string {
  if (Array.isArray(v)) return JSON.stringify([...new Set(v)].sort())
  return JSON.stringify(typeof v === 'string' ? v.trim() : (v ?? null))
}

/** `relates` reads both ways, and the server writes the direction it holds. */
export const sameLinkedPair = (a: IssueLink, b: IssueLink) => a.kind === b.kind && canonical([a.from, a.to]) === canonical([b.from, b.to])

/** Whether two events of one kind and actor say the same. Ids and mentions are the server's own. */
function same(local: LogEvent, real: LogEvent): boolean {
  const a = local.payload ?? {}
  const b = real.payload ?? {}
  const equal = (...fields: string[]) => fields.every((f) => canonical(a[f]) === canonical(b[f]))
  switch (local.kind) {
    case KIND.commentCreated:
      return equal('body', 'reply_to') && canonical(a.attachments ?? []) === canonical(b.attachments ?? [])
    case KIND.issueLinked:
    case KIND.issueUnlinked:
      return sameLinkedPair(a, b)
    case KIND.requestAnswered:
    case KIND.requestReopened:
    case KIND.requestResolved:
      return equal('id')
    default:
      return shareSubject(local, real)
  }
}

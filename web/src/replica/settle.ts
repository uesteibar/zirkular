/**
 * When a write the server accepted is over: its local copy goes once the log has brought what it did, and never because
 * time passed (ZIR-293). An answer that names its events is over when `base` has them. One that names none is over when
 * its `delivered` says so.
 */
import type { Written } from '../api'
import { canonical, retire, sameLinkedPair, type Overlay } from './covered'
import { KIND } from './reducer'
import { removalOf, shareSubject, subjectsOf } from './subjects'
import type { Epic, Issue, LogEvent, Member, Project, RecurrenceRead, Replica, View } from './types'

/**
 * Whether the log has brought `local`: by what the server told, and by what the stream brought since the write was sent.
 * `earlier`: the writes before it that are not over.
 */
export type Delivered = (local: LogEvent, told: Replica, seen: LogEvent[], earlier: Overlay[]) => boolean

/** What a write answers. The thing it changed comes with it, as the server has it now. */
export type Answer = Partial<{ issue: Issue; project: Project; epic: Epic; view: View; member: Member; recurrence: RecurrenceRead }> &
  Written & {
    /** For an answer without events that says nothing by itself (a 204). */
    delivered?: Delivered
    /** The server has yet to write it: a snapshot without it is not newer than it. */
    unwritten?: boolean
  }

/** `overlays` without what is over. `seq`: how far the log has come. */
export function settle(overlays: Overlay[], told: Replica, seq: number): Overlay[] {
  const left = overlays.map((o, i) => {
    const events = o.delivered ? o.events.filter((e) => !o.delivered!(e, told, o.seen, overlays.slice(0, i))) : o.events
    return events.length === o.events.length ? o : { ...o, events }
  })
  const over = (o: Overlay) => (o.confirmedSeq === null ? !!o.delivered && !o.events.length : o.confirmedSeq <= seq)
  return left.filter(over).reduce(retire, left)
}

/** Gives each write that is out what the stream brought about its things. */
export function noteSeen(overlays: Overlay[], events: LogEvent[]): Overlay[] {
  return overlays.map((o) => {
    if (o.since === null) return o
    const about = events.filter((e) => e.seq > o.since! && o.events.some((local) => shareSubject(local, e)))
    return about.length ? { ...o, seen: [...o.seen, ...about] } : o
  })
}

/** Over when the log brings that `actor` deleted this. What the log says after it may bring the thing back. */
export const deletedBy = (actor: string, kind: string, id: string): Delivered => (_, __, seen) =>
  seen.some((e) => e.kind === kind && e.actor === actor && subjectsOf(e).includes(id))

/** Someone deleted it first: over when the log brings that, or what came after it. */
export const alreadyGone = (kind: string, id: string): Delivered => (_, told, seen) => {
  const { gone, back, holds } = removalOf(kind)!
  return !holds(told, id) || seen.some((e) => (e.kind === gone || e.kind === back) && subjectsOf(e).includes(id))
}

const COLUMN: Record<string, string> = { assignee: 'assignee_id', epic: 'epic_id', access: 'agent_access' }

type Fields = Record<string, unknown>

/** The thing `local` changes as the log told it and as the server answered it, and the event kinds that change the same. */
function sides(local: LogEvent, told: Replica, answer: Answer): { now?: Fields; has?: Fields; kinds: string[]; fields?: string[] } | null {
  const [id = ''] = subjectsOf(local)
  const issue = (kinds: string[], field: string) => ({ now: told.issues[id], has: answer.issue, kinds, fields: [field] })
  switch (local.kind) {
    case KIND.issueUpdated:
      return { now: told.issues[id], has: answer.issue, kinds: [local.kind] }
    case KIND.issueRanked:
      return issue([local.kind], 'rank')
    case KIND.issuePaused:
    case KIND.issueResumed:
      return issue([KIND.issuePaused, KIND.issueResumed], 'paused_by')
    case KIND.issueReleased:
      return issue([KIND.issueReleased, KIND.issueClaimed], 'claim')
    case KIND.projectUpdated:
      return { now: told.projects[id], has: answer.project, kinds: [local.kind] }
    case KIND.projectAgentAccess:
      return { now: told.projects[id], has: answer.project, kinds: [local.kind, KIND.projectAgentInvited, KIND.projectAgentRemoved], fields: ['agent_access', 'agents'] }
    case KIND.epicUpdated:
      return { now: told.epics[id], has: answer.epic, kinds: [local.kind] }
    case KIND.viewUpdated:
      return { now: told.views[id], has: answer.view, kinds: [local.kind] }
    case KIND.memberUpdated:
      return { now: told.members[id], has: answer.member, kinds: [local.kind] }
    case KIND.recurrenceUpdated: {
      const now = told.recurrences[id]
      return { now: now && { ...now, ...now.template }, has: answer.recurrence && { ...answer.recurrence, ...answer.recurrence.template }, kinds: [local.kind] }
    }
    default:
      return null
  }
}

const isEmpty = (v: unknown) => !v || (Array.isArray(v) && !v.length)
const alike = (a: unknown, b: unknown) => (isEmpty(a) && isEmpty(b)) || canonical(a) === canonical(b)

/**
 * The server found it all done, so it wrote nothing: someone else did it, and the log may still have to bring that. Over
 * when the log shows what the server answered, or has changed the same again. What was sent is not what to look for:
 * the server trims a text and finds a label in another spelling.
 */
export const foundDone = (answer: Answer): Delivered => (local, told, seen, earlier) => {
  const removal = removalOf(local.kind)
  if (removal?.back === local.kind) {
    const about = (e: LogEvent) => shareSubject(local, e)
    if (seen.some((e) => e.kind === removal.back && about(e))) return true
    // Still there because the delete this takes back has yet to come.
    return removal.holds(told, subjectsOf(local)[0]!) && !earlier.some((o) => o.events.some((e) => e.kind === removal.gone && about(e)))
  }
  if (local.kind === KIND.issueLinked || local.kind === KIND.issueUnlinked) {
    const linked = told.links.some((l) => sameLinkedPair(l, local.payload))
    return linked === (local.kind === KIND.issueLinked) || seen.some((e) => (e.kind === KIND.issueLinked || e.kind === KIND.issueUnlinked) && sameLinkedPair(e.payload, local.payload))
  }
  if (local.kind === KIND.workspaceMemberRemoved) return told.members[local.payload.member]?.revoked_at !== null
  const thing = sides(local, told, answer)
  if (!thing?.now || !thing.has) return true
  const { now, has, kinds } = thing
  const again = seen.filter((e) => kinds.includes(e.kind) && shareSubject(local, e))
  if (thing.fields) return again.length > 0 || thing.fields.every((f) => alike(now[f], has[f]))
  // `due_at` is worked out from the other due fields, by each side on its own.
  const written = Object.keys(local.payload).filter((f) => f !== 'id' && f !== 'due_at')
  return written.every((f) => again.some((e) => e.payload[f] !== undefined) || alike(now[COLUMN[f] ?? f], has[COLUMN[f] ?? f]))
}

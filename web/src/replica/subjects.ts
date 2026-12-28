import { KIND } from './reducer'
import type { LogEvent, Replica } from './types'

type Removal = { gone: string; back: string; holds: (r: Replica, id: string) => boolean }

/** Each delete with its restore. They take the thing away or put it back whole, so no history of it says they happened. */
const REMOVALS: Removal[] = [
  { gone: KIND.issueDeleted, back: KIND.issueRestored, holds: (r, id) => !!r.issues[id] },
  { gone: KIND.epicDeleted, back: KIND.epicRestored, holds: (r, id) => !!r.epics[id] },
  { gone: KIND.viewDeleted, back: KIND.viewRestored, holds: (r, id) => !!r.views[id] },
  { gone: KIND.projectDeleted, back: KIND.projectRestored, holds: (r, id) => !!r.projects[id] },
  { gone: KIND.fileRemoved, back: KIND.fileRestored, holds: (r, id) => !!r.files[id] },
  { gone: KIND.recurrenceDeleted, back: KIND.recurrenceRestored, holds: (r, id) => !!r.recurrences[id] },
]

/** The delete and restore `kind` is one of. */
export const removalOf = (kind: string) => REMOVALS.find((r) => r.gone === kind || r.back === kind)

/** What happens to a request or a file is about it, not about the issue it hangs from. */
const OWN_ID = new Set<string>([
  KIND.requestCreated,
  KIND.requestAnswered,
  KIND.requestReopened,
  KIND.requestResolved,
  KIND.fileAdded,
  KIND.fileRemoved,
  KIND.fileRestored,
])

/** The key or id of what an event is about: the two ends of a link, and one thing for every other event. */
export function subjectsOf(e: LogEvent): string[] {
  const p = e.payload ?? {}
  if (e.kind === KIND.issueLinked || e.kind === KIND.issueUnlinked) return [p.from, p.to]
  if (OWN_ID.has(e.kind)) return [p.id]
  if (e.kind === KIND.workspaceMemberRemoved) return [p.member]
  const subject = e.issue_key ?? p.id
  return subject ? [subject] : []
}

export const shareSubject = (a: LogEvent, b: LogEvent) => {
  const subjects = subjectsOf(a)
  return subjectsOf(b).some((s) => subjects.includes(s))
}

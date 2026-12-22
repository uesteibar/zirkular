import { KIND } from './reducer'
import type { LogEvent, Member } from './types'

/** The workspace the replica holds, and who reads it. `mine` is the slug of every workspace of theirs. */
export type Place = { id: string; slug: string; mine: string[]; me: string }

/** What a batch of the log is for this workspace: the events its replica takes, and whether its snapshot is read again. */
export type Routed = { events: LogEvent[]; reload: boolean }

const APPLY = 'apply'
const RELOAD = 'reload'
const SKIP = 'skip'

/** One stream carries the events of every workspace; the replica holds one. Issue keys repeat, so nothing else may reach it. */
export function routeEvents(events: LogEvent[], place: Place, members: Record<string, Member>): Routed {
  const routed: Routed = { events: [], reload: false }
  for (const e of events) {
    const to = routeOf(e, place, members)
    if (to === APPLY) routed.events.push(e)
    if (to === RELOAD) routed.reload = true
  }
  return routed
}

function routeOf(e: LogEvent, place: Place, members: Record<string, Member>) {
  switch (e.kind) {
    case KIND.memberJoined:
      // It does not say where. `workspace.member_added` follows it, and does.
      return e.workspace === null ? SKIP : APPLY
    case KIND.workspaceMemberAdded:
      if (e.payload.id !== place.id) return SKIP
      return members[e.payload.member] && e.payload.member !== place.me ? APPLY : RELOAD
    case KIND.projectTransferred:
      if (e.payload.to === place.id) return RELOAD
      return e.payload.from === place.id ? APPLY : SKIP
    case KIND.workspaceMemberRemoved:
    case KIND.workspaceDeleted:
      return e.payload.id === place.id ? APPLY : SKIP
  }
  if (e.workspace === undefined || e.workspace === null || e.workspace === place.slug) return APPLY
  return place.mine.includes(e.workspace) ? SKIP : RELOAD
}

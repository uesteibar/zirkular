import { matchPath } from 'react-router'
import type { Workspace } from '../api'
import type { Replica } from '../replica/types'
import { remember, stored } from '../ui/state'
import { entryFor, groupInbox } from '../views/requestGroups'
import { goTo } from './navigator'
import { ROUTE } from './routes'

/** The page each workspace was on last, on this device: the part of its path after the slug, by workspace id. */
const KEY = 'zk-latest-view'

/** The navigation state of a page a switch restored: only such a page gives way to its list when it is gone. */
export const RESTORED = { restored: true } as const
export const isRestored = (state: unknown) => !!(state as Partial<typeof RESTORED> | null)?.restored

/** What is remembered: the pages of a workspace. Neither an unknown address nor a page outside one. */
const PAGES = Object.values(ROUTE).filter((route) => route !== ROUTE.workspace)

function all(): Record<string, string> {
  try {
    const value: unknown = JSON.parse(stored(KEY, '{}'))
    return value && typeof value === 'object' ? (value as Record<string, string>) : {}
  } catch {
    return {}
  }
}

export const latestView = (workspaceId: string): string | null => all()[workspaceId] ?? null

export function keepView(workspaceId: string, pathname: string) {
  if (!PAGES.some((route) => matchPath(route, pathname))) return
  const view = pathname.split('/').filter(Boolean).slice(1).join('/')
  remember(KEY, JSON.stringify({ ...all(), [workspaceId]: view }))
}

export function forgetViews() {
  try {
    localStorage.removeItem(KEY)
  } catch {
    // No storage: nothing was kept.
  }
}

/** Goes to another workspace: to its latest view, or to `fallback` when this device remembers none. */
export function goToWorkspace({ id, slug }: Pick<Workspace, 'id' | 'slug'>, fallback: string) {
  const view = latestView(id)
  if (view) goTo(`/${slug}/${view}`, { state: RESTORED })
  else goTo(fallback)
}

type Params = Record<string, string | undefined>
type Gone = { route: string; list: string; has: (view: Replica, params: Params, me: string) => boolean }

const hasProject = (view: Replica, p: Params) => !!view.projects[p.id!]

function hasRequest(view: Replica, p: Params, me: string) {
  const { pending, answered } = groupInbox(Object.values(view.requests), me)
  return !!entryFor(p.id!, [...pending, ...answered], view.requests, me)
}

/** The pages that name something, and the list each gives way to. */
const NAMED: Gone[] = [
  { route: ROUTE.issue, list: 'my', has: (view, p) => !!view.issues[p.key!] },
  { route: ROUTE.inboxEntry, list: 'inbox', has: (view, p) => !!view.issues[p.id!] },
  { route: ROUTE.decision, list: 'decisions', has: hasRequest },
  { route: ROUTE.project, list: 'projects', has: hasProject },
  { route: ROUTE.archived, list: 'projects', has: hasProject },
  { route: ROUTE.epics, list: 'projects', has: hasProject },
  // A gone view of a project that is there: the project's page says so itself.
  { route: ROUTE.view, list: 'projects', has: hasProject },
  { route: ROUTE.recurring, list: 'projects', has: hasProject },
  { route: ROUTE.epic, list: 'projects', has: (view, p) => hasProject(view, p) && !!view.epics[p.epicId!] },
  { route: ROUTE.recurrence, list: 'projects', has: (view, p) => hasProject(view, p) && view.recurrences[p.recurrenceId!]?.project_id === p.id },
  { route: ROUTE.member, list: 'members', has: (view, p) => !!view.members[p.id!] && !view.members[p.id!]!.revoked_at },
]

/** The list to show in place of `pathname`, after the slug, when what it names is not in the replica. */
export function listInstead(view: Replica, me: string, pathname: string): string | null {
  for (const { route, list, has } of NAMED) {
    const match = matchPath(route, pathname)
    if (match) return has(view, match.params, me) ? null : list
  }
  return null
}

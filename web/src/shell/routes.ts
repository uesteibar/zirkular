import { matchPath } from 'react-router'
import { currentWorkspace } from './workspace'

/** The pages of a workspace, by the first segment after its slug. */
const PAGE = {
  decisions: 'decisions',
  inbox: 'inbox',
  pulse: 'pulse',
  my: 'my',
  all: 'all',
  projects: 'projects',
  project: 'project',
  issue: 'issue',
  members: 'members',
  member: 'member',
  settings: 'settings',
} as const

const PAGES: readonly string[] = Object.values(PAGE)

const WORKSPACE = '/:workspace'

/** The sections of a page that a link can lead to, by the URL hash. */
export const SECTION = { notifications: 'notifications', devices: 'devices', people: 'people' } as const

/** The shape of each page's path, for `matchPath`. */
export const ROUTE = {
  workspace: WORKSPACE,
  decisions: `${WORKSPACE}/${PAGE.decisions}`,
  decision: `${WORKSPACE}/${PAGE.decisions}/:id`,
  inbox: `${WORKSPACE}/${PAGE.inbox}`,
  inboxEntry: `${WORKSPACE}/${PAGE.inbox}/:id`,
  pulse: `${WORKSPACE}/${PAGE.pulse}`,
  my: `${WORKSPACE}/${PAGE.my}`,
  all: `${WORKSPACE}/${PAGE.all}`,
  projects: `${WORKSPACE}/${PAGE.projects}`,
  project: `${WORKSPACE}/${PAGE.project}/:id`,
  view: `${WORKSPACE}/${PAGE.project}/:id/view/:viewId`,
  epics: `${WORKSPACE}/${PAGE.project}/:id/epics`,
  /** From when only the archived epics had a list: it leads to the Epics page. */
  archived: `${WORKSPACE}/${PAGE.project}/:id/archived`,
  recurring: `${WORKSPACE}/${PAGE.project}/:id/recurring`,
  recurrence: `${WORKSPACE}/${PAGE.project}/:id/recurring/:recurrenceId`,
  /** Leads to the project's issues, filtered to the epic: an epic has no page. */
  epic: `${WORKSPACE}/${PAGE.project}/:id/epic/:epicId`,
  issue: `${WORKSPACE}/${PAGE.issue}/:key`,
  members: `${WORKSPACE}/${PAGE.members}`,
  member: `${WORKSPACE}/${PAGE.member}/:id`,
  settings: `${WORKSPACE}/${PAGE.settings}`,
} as const

/** Whether `pathname` is the page of `route`, or one under it when `under` is set. */
export const isAt = (route: string, pathname: string, under = false) => !!matchPath({ path: route, end: !under }, pathname)

/** The key of the issue whose page is open. */
export const issueAt = (pathname: string): string | null => matchPath(ROUTE.issue, pathname)?.params.key ?? null
/** The id of the project whose page, or a page under it, is open. */
export const projectAt = (pathname: string): string | null => matchPath({ path: ROUTE.project, end: false }, pathname)?.params.id ?? null

/** The project page on screen: All issues, or one of its views. Null on any other page, the ones under the project too. */
export function issuesPageAt(pathname: string): { projectId: string; viewId: string | null } | null {
  const params: { id?: string; viewId?: string } | undefined = (matchPath(ROUTE.project, pathname) ?? matchPath(ROUTE.view, pathname))?.params
  return params?.id ? { projectId: params.id, viewId: params.viewId ?? null } : null
}

const paths = (slug: () => string) => {
  const at = (page: string) => (slug() ? `/${slug()}/${page}` : `/${page}`)
  const under = (page: string, id?: string) => at(id ? `${page}/${id}` : page)
  return {
    decisions: (id?: string) => under(PAGE.decisions, id),
    inbox: (key?: string) => under(PAGE.inbox, key),
    get pulse() {
      return at(PAGE.pulse)
    },
    get my() {
      return at(PAGE.my)
    },
    get all() {
      return at(PAGE.all)
    },
    get projects() {
      return at(PAGE.projects)
    },
    project: (id: string) => at(`${PAGE.project}/${id}`),
    view: (id: string, viewId: string) => at(`${PAGE.project}/${id}/view/${viewId}`),
    epics: (id: string) => at(`${PAGE.project}/${id}/epics`),
    epic: (id: string, epicId: string) => at(`${PAGE.project}/${id}/epic/${epicId}`),
    recurring: (id: string) => at(`${PAGE.project}/${id}/recurring`),
    recurrence: (id: string, recurrenceId: string) => at(`${PAGE.project}/${id}/recurring/${recurrenceId}`),
    issue: (key: string) => at(`${PAGE.issue}/${key}`),
    get members() {
      return at(PAGE.members)
    },
    member: (id: string) => at(`${PAGE.member}/${id}`),
    get settings() {
      return at(PAGE.settings)
    },
  }
}

/** Every path in the app, in one place. A page's path starts with the workspace on screen. */
export const path = paths(currentWorkspace)

/** The pages outside every workspace. */
export const outside = { signup: '/signup', connect: '/connect', invite: (code: string) => `/invite/${code}` } as const

/** The same pages in another workspace. */
export const pathIn = (slug: string) => paths(() => slug)

const firstSegments = (pathname: string) => pathname.split('/').filter(Boolean)

/**
 * Where a path from before workspaces, or no path at all, leads: the same page in the workspace used last, or in the
 * first one. `/connect` leads to that workspace's Inbox. Null when the path already names a workspace of mine, or
 * nothing at all. A slug can be a page's name, so `/inbox` is the workspace called inbox when there is one, and
 * `/inbox/ZIR-1` is still the old Inbox.
 */
export function redirectTo(pathname: string, mine: readonly string[], last: string | null): string | null {
  const home = last && mine.includes(last) ? last : mine[0]
  if (!home) return null
  const [first, second] = firstSegments(pathname)
  if (!first || isAt(outside.connect, pathname)) return pathIn(home).decisions()
  if (!PAGES.includes(first)) return null
  if (mine.includes(first) && (!second || PAGES.includes(second))) return null
  return `/${home}${pathname}`
}

/** What a switch keeps: these pages exist in every workspace. An issue or a project does not. */
const KEPT: Record<string, string> = {
  [PAGE.decisions]: PAGE.decisions,
  [PAGE.inbox]: PAGE.inbox,
  [PAGE.pulse]: PAGE.pulse,
  [PAGE.my]: PAGE.my,
  [PAGE.all]: PAGE.all,
  [PAGE.projects]: PAGE.projects,
  [PAGE.members]: PAGE.members,
  [PAGE.member]: PAGE.members,
  [PAGE.settings]: PAGE.settings,
}

/** The page a switch to the workspace `slug` lands on: the same kind of page when it has one, else My issues. */
export const samePageIn = (slug: string, pathname: string) => `/${slug}/${KEPT[firstSegments(pathname)[1] ?? ''] ?? PAGE.my}`

/** An issue key as a link carries it: `ZIR-12`. Request ids (`r_…`) and group ids (`issue:…`) never match. */
const ISSUE_KEY = /^[a-z][a-z0-9]*-\d+$/i
export const isIssueKey = (id: string) => ISSUE_KEY.test(id)

/** Decisions lived at `/inbox/<request or group id>` before the Inbox held issues; such a link goes on to Decisions. */
export const oldInboxRedirect = (id: string): string | null => (isIssueKey(id) ? null : path.decisions(id))

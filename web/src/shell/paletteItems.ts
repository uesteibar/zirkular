import { projectsPersonalFirst } from '../replica/personal'
import type { Issue, Member, Project, Replica, View } from '../replica/types'
import { issuesOf, projectViews } from '../replica/select'
import { path, SECTION } from './routes'
import { bestMatches, namesKey } from './wordMatch'

export const PALETTE_ISSUES = 6
export const PALETTE_ISSUES_SEARCHING = 12

type CommandId = 'decisions' | 'inbox' | 'pulse' | 'my' | 'daily' | 'projects' | 'all' | 'members' | 'profile' | 'settings' | 'notification-settings' | 'device-settings' | 'members-roles' | 'recurring' | 'epics' | 'new-issue' | 'new-project' | 'connect' | 'shortcuts' | 'delete-issue' | 'edit-title' | 'edit-description' | 'create-epic' | 'add-sub-issue'

/** `searchOnly` entries show only once something is typed. */
export type Command = { id: CommandId; label: string; icon: string; to?: () => string; hint?: string; searchOnly?: boolean }

/** The Inbox totals: open decisions and unread mentions of the current workspace, as its badge counts them. */
export type Waiting = { decisions: number; mentions: number }
export const NOTHING_WAITING: Waiting = { decisions: 0, mentions: 0 }

/** A row of "Waiting for you": it opens the Inbox on its segment. The keys differ from the commands' ones. */
export type WaitingRow = { key: 'waiting-decisions' | 'waiting-mentions'; label: string; to: string }

const goTo = (id: CommandId, name: string, icon: string, to: () => string, more: Partial<Command> = {}): Command => ({ id, label: `Go to ${name}`, icon, to, ...more })
const searched = { searchOnly: true }

/** The pages of the workspace. `memberId` is who is looking: their profile holds two of the settings areas. */
const pages = (memberId: string): Command[] => [
  goTo('decisions', 'Decisions', 'split', () => path.decisions(), { hint: 'G D' }),
  goTo('inbox', 'Mentions', 'inbox', () => path.inbox(), { hint: 'G I' }),
  goTo('pulse', 'Pulse', 'activity', () => path.pulse, { hint: 'G P' }),
  goTo('my', 'My issues', 'user-round', () => path.my, { hint: 'G M' }),
  goTo('daily', 'Daily', 'calendar-check', () => path.my, searched),
  goTo('projects', 'Projects', 'box', () => path.projects),
  goTo('all', 'All projects', 'layers', () => path.all),
  goTo('members', 'Members', 'users', () => path.members),
  goTo('profile', 'Profile', 'user-round', () => path.member(memberId), searched),
  goTo('settings', 'Workspace settings', 'settings', () => path.settings, searched),
  goTo('notification-settings', 'Notification settings', 'bell', () => `${path.member(memberId)}#${SECTION.notifications}`, searched),
  goTo('device-settings', 'Device settings', 'smartphone', () => `${path.member(memberId)}#${SECTION.devices}`, searched),
  goTo('members-roles', 'Workspace members and roles', 'users', () => `${path.settings}#${SECTION.people}`, searched),
]

const projectPages = (projectId: string): Command[] => [
  goTo('recurring', 'Recurring issues', 'repeat', () => path.recurring(projectId), searched),
  goTo('epics', 'Epics', 'layers', () => path.epics(projectId), searched),
]

const CREATE: Command[] = [
  { id: 'new-issue', label: 'Create issue', icon: 'plus', hint: 'C' },
  { id: 'new-project', label: 'Create project', icon: 'plus' },
  { id: 'connect', label: 'Connect an agent', icon: 'plug' },
]

const EDIT_ISSUE: Command[] = [
  { id: 'edit-title', label: 'Edit title', icon: 'pencil', hint: 'T' },
  { id: 'edit-description', label: 'Edit description', icon: 'pencil', hint: 'D' },
]
const CREATE_EPIC: Command = { id: 'create-epic', label: 'Create epic', icon: 'layers' }

const SHORTCUTS: Command = { id: 'shortcuts', label: 'Keyboard shortcuts', icon: 'command', searchOnly: true }

const ADD_SUB_ISSUE: Command = { id: 'add-sub-issue', label: 'Add sub-issue', icon: 'plus' }

const DELETE_ISSUE: Command = { id: 'delete-issue', label: 'Delete issue', icon: 'trash-2', hint: '⌘⌫' }

/** The rows of "Waiting for you" that the query keeps: each one only when its count is above zero, and then only if its label matches. */
export function waitingRows({ decisions, mentions }: Waiting, query: string): WaitingRow[] {
  const rows: WaitingRow[] = [
    ...(decisions > 0 ? [{ key: 'waiting-decisions' as const, label: decisions === 1 ? '1 open decision' : `${decisions} open decisions`, to: path.decisions() }] : []),
    ...(mentions > 0 ? [{ key: 'waiting-mentions' as const, label: mentions === 1 ? '1 unread mention' : `${mentions} unread mentions`, to: path.inbox() }] : []),
  ]
  const found = new Set(bestMatches(rows, query, (row) => row.label))
  return rows.filter((row) => found.has(row))
}

/** A saved view as the palette finds it: its row names the project too. */
export type ViewRow = { view: View; project: Project }

/**
 * The saved views the query matches over their project's key and name and their own. None before something is typed.
 * The views of the current project come first, then the best match, then the order of the projects as the Projects group lists them.
 */
function viewRows(r: Replica, query: string, projectId: string | null | undefined, memberId: string): ViewRow[] {
  if (!query.trim()) return []
  const rows = projectsPersonalFirst(r, memberId).flatMap((project) => projectViews(r, project.id).map((view) => ({ view, project })))
  const found = bestMatches(rows, query, ({ view, project }) => `${project.key} ${project.name} ${view.name}`)
  // A stable sort: within each half the best match stays first.
  return found.sort((a, b) => Number(b.project.id === projectId) - Number(a.project.id === projectId))
}

/** The issues the query matches over their key, project name and title: an exact key first, then the best match, then the latest. */
function issueRows(r: Replica, query: string): Issue[] {
  const latest = issuesOf(r).sort((a, b) => b.updated_at - a.updated_at)
  if (!query.trim()) return latest.slice(0, PALETTE_ISSUES)
  const found = bestMatches(latest, query, (i) => `${i.key} ${r.projects[i.project_id]?.name ?? ''} ${i.title}`)
  return found.sort((a, b) => Number(namesKey(query, b.key)) - Number(namesKey(query, a.key))).slice(0, PALETTE_ISSUES_SEARCHING)
}

/**
 * What the palette lists for a query: what waits for you, commands, issues (latest first), and projects, saved views
 * and people when searching. Some pages are commands only when searching too. `memberId` is who is looking: their personal project is listed first.
 * "Delete issue", "Add sub-issue" and the edit commands are offered only while an issue is open (`openIssue`),
 * "Create epic" and the project's pages only inside a project (`projectId`). "Keyboard shortcuts" only on a computer (`phone` is false).
 */
export function paletteResults(r: Replica, query: string, openIssue?: string | null, projectId?: string | null, memberId = '', waiting: Waiting = NOTHING_WAITING, phone = false) {
  const typed = !!query.trim()
  const issueOpen = !!openIssue && !!r.issues[openIssue]
  const offered = [...pages(memberId), ...(projectId ? projectPages(projectId) : []), ...CREATE, ...(phone ? [] : [SHORTCUTS]), ...(projectId ? [CREATE_EPIC] : []), ...(issueOpen ? [...EDIT_ISSUE, ADD_SUB_ISSUE, DELETE_ISSUE] : [])]
  const commands = bestMatches(offered.filter((c) => typed || !c.searchOnly), query, (c) => c.label)
  const projects = typed ? bestMatches(projectsPersonalFirst(r, memberId), query, (p) => `${p.key} ${p.name}`) : []
  const members = typed ? bestMatches(Object.values(r.members).filter((m) => !m.revoked_at), query, (m) => m.name) : []
  return { waiting: waitingRows(waiting, query), commands, projects, views: viewRows(r, query, projectId, memberId), issues: issueRows(r, query), members }
}

export type PaletteSection =
  | { title: 'Waiting for you'; items: WaitingRow[] }
  | { title: 'Commands'; items: Command[] }
  | { title: 'Projects'; items: Project[] }
  | { title: 'Views'; items: ViewRow[] }
  | { title: 'Issues'; items: Issue[] }
  | { title: 'Members'; items: Member[] }

/** The groups that have something to show, in the order on screen, which is also the order the arrow keys walk. */
export function paletteSections({ waiting, commands, projects, views, issues, members }: ReturnType<typeof paletteResults>): PaletteSection[] {
  const all: PaletteSection[] = [
    { title: 'Waiting for you', items: waiting },
    { title: 'Commands', items: commands },
    { title: 'Projects', items: projects },
    { title: 'Views', items: views },
    { title: 'Issues', items: issues },
    { title: 'Members', items: members },
  ]
  return all.filter((s) => s.items.length)
}

/**
 * The index of the row the palette selects: the one with `key`, while it is still listed, else the first. Selecting by key
 * keeps the highlight on the same row when rows arrive above it or leave while the palette is open.
 */
export function selectedAt(keys: readonly string[], key: string | null): number {
  const at = key === null ? -1 : keys.indexOf(key)
  return at < 0 ? 0 : at
}

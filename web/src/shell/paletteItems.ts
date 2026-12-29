import { projectsPersonalFirst } from '../replica/personal'
import type { Issue, Member, Project, Replica } from '../replica/types'
import { issuesOf } from '../replica/select'
import { path, SECTION } from './routes'

export const PALETTE_ISSUES = 6
export const PALETTE_ISSUES_SEARCHING = 12

type CommandId = 'decisions' | 'inbox' | 'pulse' | 'my' | 'daily' | 'projects' | 'all' | 'members' | 'profile' | 'settings' | 'notification-settings' | 'device-settings' | 'members-roles' | 'recurring' | 'epics' | 'new-issue' | 'new-project' | 'connect' | 'delete-issue' | 'edit-title' | 'edit-description' | 'create-epic' | 'add-sub-issue'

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

const ADD_SUB_ISSUE: Command = { id: 'add-sub-issue', label: 'Add sub-issue', icon: 'plus' }

const DELETE_ISSUE: Command = { id: 'delete-issue', label: 'Delete issue', icon: 'trash-2', hint: '⌘⌫' }

/** The rows of "Waiting for you" that the query keeps: each one only when its count is above zero, and then only if its label matches. */
export function waitingRows({ decisions, mentions }: Waiting, query: string): WaitingRow[] {
  const q = query.toLowerCase().trim()
  const rows: WaitingRow[] = [
    ...(decisions > 0 ? [{ key: 'waiting-decisions' as const, label: decisions === 1 ? '1 open decision' : `${decisions} open decisions`, to: path.decisions() }] : []),
    ...(mentions > 0 ? [{ key: 'waiting-mentions' as const, label: mentions === 1 ? '1 unread mention' : `${mentions} unread mentions`, to: path.inbox() }] : []),
  ]
  return rows.filter((row) => !q || row.label.toLowerCase().includes(q))
}

/**
 * What the palette lists for a query: what waits for you, commands, issues (latest first), and projects and people when
 * searching. Some pages are commands only when searching too. `memberId` is who is looking: their personal project is listed first.
 * "Delete issue", "Add sub-issue" and the edit commands are offered only while an issue is open (`openIssue`),
 * "Create epic" and the project's pages only inside a project (`projectId`).
 */
export function paletteResults(r: Replica, query: string, openIssue?: string | null, projectId?: string | null, memberId = '', waiting: Waiting = NOTHING_WAITING) {
  const q = query.toLowerCase().trim()
  const issueOpen = !!openIssue && !!r.issues[openIssue]
  const offered = [...pages(memberId), ...(projectId ? projectPages(projectId) : []), ...CREATE, ...(projectId ? [CREATE_EPIC] : []), ...(issueOpen ? [...EDIT_ISSUE, ADD_SUB_ISSUE, DELETE_ISSUE] : [])]
  const commands = offered.filter((c) => (q ? c.label.toLowerCase().includes(q) : !c.searchOnly))
  const waitingFound = waitingRows(waiting, q)
  const projects = q
    ? projectsPersonalFirst(r, memberId).filter((p) => p.name.toLowerCase().includes(q) || p.key.toLowerCase().includes(q))
    : []
  const issues = issuesOf(r)
    .filter((i) => !q || i.key.toLowerCase().includes(q) || i.title.toLowerCase().includes(q))
    .sort((a, b) => b.updated_at - a.updated_at)
    .slice(0, q ? PALETTE_ISSUES_SEARCHING : PALETTE_ISSUES)
  const members = Object.values(r.members).filter((m) => q && !m.revoked_at && m.name.toLowerCase().includes(q))
  return { waiting: waitingFound, commands, projects, issues, members }
}

export type PaletteSection =
  | { title: 'Waiting for you'; items: WaitingRow[] }
  | { title: 'Commands'; items: Command[] }
  | { title: 'Projects'; items: Project[] }
  | { title: 'Issues'; items: Issue[] }
  | { title: 'Members'; items: Member[] }

/** The groups that have something to show, in the order on screen, which is also the order the arrow keys walk. */
export function paletteSections({ waiting, commands, projects, issues, members }: ReturnType<typeof paletteResults>): PaletteSection[] {
  const all: PaletteSection[] = [
    { title: 'Waiting for you', items: waiting },
    { title: 'Commands', items: commands },
    { title: 'Projects', items: projects },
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

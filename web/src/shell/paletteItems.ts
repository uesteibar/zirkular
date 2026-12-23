import { projectsPersonalFirst } from '../replica/personal'
import type { Issue, Member, Project, Replica } from '../replica/types'
import { issuesOf } from '../replica/select'
import { path } from './routes'

export const PALETTE_ISSUES = 6
export const PALETTE_ISSUES_SEARCHING = 12

export type Command = { id: 'decisions' | 'inbox' | 'pulse' | 'my' | 'projects' | 'members' | 'new-issue' | 'new-project' | 'connect' | 'delete-issue' | 'edit-title' | 'edit-description' | 'create-epic' | 'add-sub-issue'; label: string; icon: string; to?: () => string; hint?: string }

const COMMANDS: Command[] = [
  { id: 'decisions', label: 'Go to Decisions', icon: 'split', to: () => path.decisions(), hint: 'G D' },
  { id: 'inbox', label: 'Go to Mentions', icon: 'inbox', to: () => path.inbox(), hint: 'G I' },
  { id: 'pulse', label: 'Go to Pulse', icon: 'activity', to: () => path.pulse, hint: 'G P' },
  { id: 'my', label: 'Go to My issues', icon: 'user-round', to: () => path.my, hint: 'G M' },
  { id: 'projects', label: 'Go to Projects', icon: 'box', to: () => path.projects },
  { id: 'members', label: 'Go to Members', icon: 'users', to: () => path.members },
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

/**
 * What the palette lists for a query: commands, issues (latest first), and projects and people when
 * searching. `memberId` is who is looking: their personal project is listed first.
 * "Delete issue", "Add sub-issue" and the edit commands are offered only while an issue is open (`openIssue`),
 * "Create epic" only inside a project (`projectId`).
 */
export function paletteResults(r: Replica, query: string, openIssue?: string | null, projectId?: string | null, memberId = '') {
  const q = query.toLowerCase().trim()
    const issueOpen = !!openIssue && !!r.issues[openIssue]
  const offered = [...COMMANDS, ...(projectId ? [CREATE_EPIC] : []), ...(issueOpen ? [...EDIT_ISSUE, ADD_SUB_ISSUE, DELETE_ISSUE] : [])]
  const commands = offered.filter((c) => !q || c.label.toLowerCase().includes(q))
  const projects = q
    ? projectsPersonalFirst(r, memberId).filter((p) => p.name.toLowerCase().includes(q) || p.key.toLowerCase().includes(q))
    : []
  const issues = issuesOf(r)
    .filter((i) => !q || i.key.toLowerCase().includes(q) || i.title.toLowerCase().includes(q))
    .sort((a, b) => b.updated_at - a.updated_at)
    .slice(0, q ? PALETTE_ISSUES_SEARCHING : PALETTE_ISSUES)
  const members = Object.values(r.members).filter((m) => q && !m.revoked_at && m.name.toLowerCase().includes(q))
  return { commands, projects, issues, members }
}

export type PaletteSection =
  | { title: 'Commands'; items: Command[] }
  | { title: 'Projects'; items: Project[] }
  | { title: 'Issues'; items: Issue[] }
  | { title: 'Members'; items: Member[] }

/** The groups that have something to show, in the order on screen, which is also the order the arrow keys walk. */
export function paletteSections({ commands, projects, issues, members }: ReturnType<typeof paletteResults>): PaletteSection[] {
  const all: PaletteSection[] = [
    { title: 'Commands', items: commands },
    { title: 'Projects', items: projects },
    { title: 'Issues', items: issues },
    { title: 'Members', items: members },
  ]
  return all.filter((s) => s.items.length)
}

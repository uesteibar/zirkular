import type { Replica } from '../replica/types'
import { issuesOf } from '../replica/select'

export const PALETTE_ISSUES = 6
export const PALETTE_ISSUES_SEARCHING = 12

export type Command = { id: 'inbox' | 'my' | 'projects' | 'members' | 'new-issue' | 'new-project' | 'connect' | 'delete-issue' | 'unclaimed' | 'edit-title' | 'edit-description'; label: string; icon: string; to?: string; hint?: string }

const COMMANDS: Command[] = [
  { id: 'inbox', label: 'Go to Inbox', icon: 'inbox', to: '/inbox', hint: 'G I' },
  { id: 'my', label: 'Go to My issues', icon: 'user-round', to: '/my', hint: 'G M' },
  { id: 'projects', label: 'Go to Projects', icon: 'box', to: '/projects' },
  { id: 'members', label: 'Go to Members', icon: 'users', to: '/members' },
  { id: 'new-issue', label: 'Create issue', icon: 'plus', hint: 'C' },
  { id: 'new-project', label: 'Create project', icon: 'plus' },
  { id: 'connect', label: 'Connect an agent', icon: 'plug' },
]

const UNCLAIMED_ON: Command = { id: 'unclaimed', label: 'Show unclaimed', icon: 'user-round-x' }
const UNCLAIMED_OFF: Command = { id: 'unclaimed', label: 'Show claimed too', icon: 'user-round-x' }

const EDIT_ISSUE: Command[] = [
  { id: 'edit-title', label: 'Edit title', icon: 'pencil', hint: 'T' },
  { id: 'edit-description', label: 'Edit description', icon: 'pencil', hint: 'D' },
]

const DELETE_ISSUE: Command = { id: 'delete-issue', label: 'Delete issue', icon: 'trash-2', hint: '⌘⌫' }

/**
 * What the palette lists for a query: commands, issues (latest first), and people when searching.
 * "Delete issue" and the edit commands are offered only while an issue is open (`openIssue`).
 */
export function paletteResults(r: Replica, query: string, openIssue?: string | null, unclaimedOnly = false) {
  const q = query.toLowerCase().trim()
  const all = [...COMMANDS, unclaimedOnly ? UNCLAIMED_OFF : UNCLAIMED_ON]
  const commands = (openIssue && r.issues[openIssue] ? [...all, ...EDIT_ISSUE, DELETE_ISSUE] : all).filter((c) => !q || c.label.toLowerCase().includes(q))
  const issues = issuesOf(r)
    .filter((i) => !q || i.key.toLowerCase().includes(q) || i.title.toLowerCase().includes(q))
    .sort((a, b) => b.updated_at - a.updated_at)
    .slice(0, q ? PALETTE_ISSUES_SEARCHING : PALETTE_ISSUES)
  const members = Object.values(r.members).filter((m) => q && !m.revoked_at && m.name.toLowerCase().includes(q))
  return { commands, issues, members }
}

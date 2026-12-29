import type { IssueMenuKind } from './issueMenus'
import { path } from './routes'

/** The plain keys of the property menus, on an issue or a row that the key is about. */
export const PROPERTY_KEYS: Record<string, IssueMenuKind> = { s: 'status', a: 'assignee', l: 'labels', e: 'epic' }

export const TOGGLE_SIDEBAR_KEY = '['

/** Cmd+K, or Ctrl+K: the palette. */
export const isFinderChord = (e: KeyboardEvent) => (e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k'

/** The keys that follow G: the page each one opens. The name is what the shortcuts list calls it. */
export const GO_TO: Record<string, { name: string; page: () => string }> = {
  d: { name: 'Decisions', page: () => path.decisions() },
  i: { name: 'Mentions', page: () => path.inbox() },
  p: { name: 'Pulse', page: () => path.pulse },
  m: { name: 'My issues', page: () => path.my },
}

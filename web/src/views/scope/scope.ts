/** The rules of the project switcher on Decisions and Inbox. Android keeps the same ones in `ProjectScope.kt`. */
import { bulkTargets, type BulkAction, type InboxRow } from '../inbox/rows'

export const ALL_LABEL = 'All projects'
type Projects = Record<string, { name: string }>
type ProjectOf<T> = (item: T) => string | undefined

/** The stored ids that are in the data. The others stay stored, and count for nothing. */
export const knownPicks = (stored: readonly string[], projects: Projects): ReadonlySet<string> => new Set(stored.filter((id) => projects[id]))

/** The items of the picked projects, all of them when none is. One whose project is not known yet is not hidden. */
export function narrow<T>(items: T[], projectOf: ProjectOf<T>, picked: ReadonlySet<string>): { shown: T[]; hidden: number } {
  if (!picked.size) return { shown: items, hidden: 0 }
  const shown = items.filter((item) => {
    const id = projectOf(item)
    return id === undefined || picked.has(id)
  })
  return { shown, hidden: items.length - shown.length }
}

export const toggled = (stored: readonly string[], id: string) => (stored.includes(id) ? stored.filter((x) => x !== id) : [...stored, id])

export const cleared = (stored: readonly string[], projects: Projects) => stored.filter((id) => !projects[id])

export function scopeName(picked: ReadonlySet<string>, projects: Projects): string {
  const [first] = picked
  if (first === undefined) return ALL_LABEL
  return picked.size === 1 ? projects[first]!.name : `${picked.size} projects`
}

/** The projects the list offers, in the order of `ordered`: those with something on the page, and the picked ones. */
export function offeredProjects<T>(ordered: string[], items: T[], projectOf: ProjectOf<T>, picked: ReadonlySet<string>) {
  const counts = new Map<string, number>()
  for (const item of items) {
    const id = projectOf(item)
    if (id !== undefined) counts.set(id, (counts.get(id) ?? 0) + 1)
  }
  return ordered.filter((id) => counts.has(id) || picked.has(id)).map((id) => ({ id, count: counts.get(id) ?? 0 }))
}

/** How many hidden rows a bulk action would have changed, had they been shown. */
export const untouched = (all: InboxRow[], shown: InboxRow[], action: BulkAction) => bulkTargets(all, action).length - bulkTargets(shown, action).length

export const hiddenNote = (hidden: number) => (hidden ? ` · ${hidden} hidden not touched` : '')

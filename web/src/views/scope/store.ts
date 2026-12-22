import { useMemo } from 'react'
import { create } from 'zustand'
import { useReplica } from '../../replica/store'
import { remember, stored } from '../../ui/state'
import { cleared, knownPicks, narrow, scopeName, toggled } from './scope'

/** Each page keeps its own projects, on this device. */
export type ScopePage = 'decisions' | 'inbox'
export const scopeKey = (page: ScopePage) => `zk-scope:${page}`

function read(page: ScopePage): string[] {
  try {
    const v: unknown = JSON.parse(stored(scopeKey(page), '[]'))
    return Array.isArray(v) ? v.filter((id) => typeof id === 'string') : []
  } catch {
    return []
  }
}

type ScopeStore = {
  picks: Record<ScopePage, string[]>
  toggle: (page: ScopePage, id: string) => void
  showAll: (page: ScopePage) => void
}

export const useScope = create<ScopeStore>((set, get) => {
  const keep = (page: ScopePage, ids: string[]) => {
    remember(scopeKey(page), JSON.stringify(ids))
    set((s) => ({ picks: { ...s.picks, [page]: ids } }))
  }
  return {
    picks: { decisions: read('decisions'), inbox: read('inbox') },
    toggle: (page, id) => keep(page, toggled(get().picks[page], id)),
    showAll: (page) => keep(page, cleared(get().picks[page], useReplica.getState().view.projects)),
  }
})

/** The picked projects of a page, as far as the data knows them. */
export function pickedNow(page: ScopePage) {
  return knownPicks(useScope.getState().picks[page], useReplica.getState().view.projects)
}

/** A page's items narrowed to its projects. `issueKeyOf` must not change between renders. */
export function useNarrowed<T>(page: ScopePage, items: T[], issueKeyOf: (item: T) => string) {
  const stored = useScope((s) => s.picks[page])
  const projects = useReplica((s) => s.view.projects)
  const issues = useReplica((s) => s.view.issues)
  const caughtUp = useReplica((s) => s.caughtUp)
  const picked = useMemo(() => knownPicks(stored, projects), [stored, projects])
  const narrowed = useMemo(() => narrow(items, (item) => issues[issueKeyOf(item)]?.project_id, picked), [items, issues, picked, issueKeyOf])
  return {
    ...narrowed,
    filtered: picked.size > 0,
    name: scopeName(picked, projects),
    /** An empty filtered list may still be filling while the replica catches up. */
    mayBeFilling: picked.size > 0 && !caughtUp,
  }
}

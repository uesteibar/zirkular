import { useEffect, useRef } from 'react'
import { useLocation, useNavigate } from 'react-router'
import { projectsPersonalFirst } from '../../replica/personal'
import { useReplica } from '../../replica/store'
import { useSession } from '../../session'
import { Icon } from '../../ui/icons'
import { closeMenu, menuSig, openMenu, type MenuItem } from '../../ui/menu'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { isMobile } from '../../ui/state'
import { ALL_LABEL, offeredProjects, scopeName } from './scope'
import { pickedNow, useScope, type ScopePage } from './store'

const ALL_ID = 'all'
const MENU_TITLE = 'Projects'
const sig = (page: ScopePage) => `scope:${page}`
/** Marks the history entry the phone sheet sits on, so Back closes the sheet and stays on the page. */
const SHEET_STATE = 'scopeSheet'
const onSheetEntry = () => !!(window.history.state as { usr?: Record<string, unknown> } | null)?.usr?.[SHEET_STATE]

/** The title switcher: the current projects, and the list that picks them. */
export function ScopeSwitcher<T>({ page, items, issueKeyOf }: { page: ScopePage; items: T[]; issueKeyOf: (item: T) => string }) {
  const stored = useScope((s) => s.picks[page])
  const projects = useReplica((s) => s.view.projects)
  const me = useSession((s) => s.member!.id)
  const navigate = useNavigate()
  const location = useLocation()
  const latest = useRef(items)
  latest.current = items
  const picked = new Set(stored.filter((id) => projects[id]))

  useEffect(() => {
    if (!location.state?.[SHEET_STATE] && isMobile() && menuSig() === sig(page)) closeMenu()
  }, [location, page])

  const rows = (): MenuItem[] => {
    const view = useReplica.getState().view
    const ordered = projectsPersonalFirst(view, me).map((p) => p.id)
    const offered = offeredProjects(ordered, latest.current, (item) => view.issues[issueKeyOf(item)]?.project_id, pickedNow(page))
    return [
      { id: ALL_ID, label: ALL_LABEL, lead: <Icon name="kanban" size="sm" />, note: String(latest.current.length), check: false },
      ...offered.map(({ id, count }) => ({ id, label: view.projects[id]!.name, lead: <ProjectIcon id={id} size="sm" />, note: String(count) })),
    ]
  }

  const open = (anchor: Element) => {
    const sheet = isMobile()
    openMenu(anchor, {
      sig: sig(page),
      kind: 'pick',
      title: MENU_TITLE,
      search: false,
      multi: true,
      items: rows(),
      itemsNow: rows,
      selected: () => {
        const now = [...pickedNow(page)]
        return now.length ? now : [ALL_ID]
      },
      onPick: (id) => {
        if (id !== ALL_ID) return useScope.getState().toggle(page, id)
        useScope.getState().showAll(page)
        closeMenu()
      },
      onClose: () => {
        if (sheet && onSheetEntry()) void navigate(-1)
      },
    })
    if (sheet && menuSig() === sig(page)) void navigate(location, { replace: false, state: { [SHEET_STATE]: true } })
  }

  return (
    <button type="button" className={'scope' + (picked.size ? ' has' : '')} aria-haspopup="listbox" onClick={(e) => open(e.currentTarget)}>
      <span>{scopeName(picked, projects)}</span>
      <Icon name="chevron-down" size="sm" />
    </button>
  )
}

/** The end of a filtered list: what the filter leaves out, and the way back. */
export function HiddenNote({ page, hidden }: { page: ScopePage; hidden: number }) {
  if (!hidden) return null
  return (
    <div className="scope-hidden">
      <span className="num">{hidden} in other projects</span>
      <span aria-hidden>·</span>
      <button type="button" onClick={() => useScope.getState().showAll(page)}>
        Show all
      </button>
    </div>
  )
}

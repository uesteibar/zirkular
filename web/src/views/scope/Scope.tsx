import { useRef } from 'react'
import { projectsPersonalFirst } from '../../replica/personal'
import { useReplica } from '../../replica/store'
import { useSession } from '../../session'
import { Icon } from '../../ui/icons'
import { closeMenu, menuSig, openMenu, type MenuItem } from '../../ui/menu'
import { useSheetEntry } from '../../ui/sheetEntry'
import { isMobile } from '../../ui/state'
import { pictured, SLOT } from '../pulse/pulse'
import { ChoiceTile, ROWS_WITHOUT_SEARCH } from '../pulse/Selector'
import { ALL_LABEL, heldOrder, offeredProjects, scopeName, waitingLine, type Offered } from './scope'
import { pickedNow, useScope, type ScopePage } from './store'

const ALL_ID = 'all'
const MENU_TITLE = 'Projects'
const sig = (page: ScopePage) => `scope:${page}`
const SHEET_STATE = 'scopeSheet'

/** The title switcher: the current projects, and the list that picks them. It looks like Pulse's selector. */
export function ScopeSwitcher<T>({ page, items, issueKeyOf }: { page: ScopePage; items: T[]; issueKeyOf: (item: T) => string }) {
  const stored = useScope((s) => s.picks[page])
  const projects = useReplica((s) => s.view.projects)
  const issues = useReplica((s) => s.view.issues)
  const me = useSession((s) => s.member!.id)
  const entry = useSheetEntry(SHEET_STATE, () => {
    if (menuSig() === sig(page)) closeMenu()
  })
  const latest = useRef(items)
  latest.current = items
  const picked = new Set(stored.filter((id) => projects[id]))

  const offeredNow = () => {
    const view = useReplica.getState().view
    const ordered = projectsPersonalFirst(view, me).map((p) => p.id)
    return offeredProjects(ordered, latest.current, (item) => view.issues[issueKeyOf(item)]?.project_id)
  }

  /** The rows of one opening of the list, which hold their places until it closes. */
  const listRows = () => {
    let held: Offered[] = []
    return (): MenuItem[] => {
      const view = useReplica.getState().view
      held = heldOrder(held, offeredNow())
      return [
        { id: ALL_ID, label: ALL_LABEL, sub: waitingLine(latest.current.length, page), lead: <Icon name="layers" /> },
        ...held.map(({ id, count }) => {
          const { name, key } = view.projects[id]!
          return { id, label: name, search: `${name} ${key}`, sub: waitingLine(count, page), lead: <ChoiceTile slot={SLOT.projects} id={id} /> }
        }),
      ]
    }
  }

  const open = (anchor: Element) => {
    const sheet = isMobile()
    const rows = listRows()
    const items = rows()
    openMenu(anchor, {
      sig: sig(page),
      kind: 'pick',
      title: MENU_TITLE,
      search: items.length > ROWS_WITHOUT_SEARCH,
      quietSearch: true,
      multi: true,
      items,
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
        if (sheet) entry.leave()
      },
    })
    if (sheet && menuSig() === sig(page)) entry.enter()
  }

  const listed = offeredProjects(
    projectsPersonalFirst(useReplica.getState().view, me).map((p) => p.id),
    items,
    (item) => issues[issueKeyOf(item)]?.project_id,
  )
  const tiles = pictured(
    listed.filter((p) => picked.has(p.id)).map((p) => p.id),
    listed,
  )

  return (
    <button type="button" className={'scope' + (picked.size ? ' has' : '')} aria-haspopup="listbox" onClick={(e) => open(e.currentTarget)}>
      {tiles.length > 0 && (
        <span className="pu-tiles">
          {tiles.map((id) => (
            <ChoiceTile key={id} slot={SLOT.projects} id={id} />
          ))}
        </span>
      )}
      <span className="scope-words">{scopeName(picked, projects)}</span>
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

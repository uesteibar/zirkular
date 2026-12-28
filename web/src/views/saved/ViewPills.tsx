import { useEffect, useRef, type KeyboardEvent, type ReactNode } from 'react'
import { useNavigate } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { projectViews } from '../../replica/select'
import { useReplica } from '../../replica/store'
import { path } from '../../shell/routes'
import { Icon } from '../../ui/icons'
import { FORM_OPENER_ATTR } from './focus'
import { openNewForm, useViews, type PageRef } from './page'
import { openViewMenu } from './viewMenu'

/** Where each arrow key leads from the pill at `at`, of `count`. */
const STEP: Record<string, (at: number, count: number) => number> = {
  ArrowRight: (at, count) => (at + 1) % count,
  ArrowLeft: (at, count) => (at - 1 + count) % count,
  Home: () => 0,
  End: (_, count) => count - 1,
}

/** The arrows move between the pills and open the one they reach, as tabs do. */
function onArrows(e: KeyboardEvent<HTMLElement>, open: (at: number) => void) {
  const step = STEP[e.key]
  const pills = [...e.currentTarget.querySelectorAll<HTMLElement>('[role="tab"]')]
  const from = pills.indexOf(e.target as HTMLElement)
  if (!step || from < 0 || e.metaKey || e.ctrlKey || e.altKey) return
  // Daily steps through its days with the same keys.
  e.preventDefault()
  const to = step(from, pills.length)
  pills[to]!.focus()
  open(to)
}

/** Pressed, a pill opens its view; the open one of a view opens its menu. */
function Pill({ on, viewId, onOpen, children }: { on: boolean; viewId?: string; onOpen: () => void; children: ReactNode }) {
  return (
    <button
      role="tab"
      aria-selected={on}
      tabIndex={on ? 0 : -1}
      className={on ? 'on' : ''}
      aria-haspopup={on && viewId ? 'menu' : undefined}
      onClick={(e) => (on && viewId ? openViewMenu(viewId, e.currentTarget) : onOpen())}
      onContextMenu={(e) => {
        if (!viewId) return
        e.preventDefault()
        openViewMenu(viewId, e.currentTarget)
      }}
    >
      <span className="ptab-name">{children}</span>
      {on && viewId && <Icon name="chevron-down" size="sm" />}
    </button>
  )
}

/** All issues, the project's views in their order, and the way to a new one. */
export function ViewPills({ page }: { page: PageRef }) {
  const { projectId, viewId } = page
  const navigate = useNavigate()
  const views = useReplica(useShallow((s) => projectViews(s.view, projectId)))
  const form = useViews((s) => s.form)
  const naming = form?.mode === 'new'
  const row = useRef<HTMLDivElement>(null)
  // The open pill is on screen, also when it was opened from a link.
  useEffect(() => {
    row.current?.querySelector('[aria-selected="true"]')?.scrollIntoView?.({ block: 'nearest', inline: 'center' })
  }, [viewId, naming, views.length])
  const onOf = (id: string | null) => !naming && viewId === id
  const addresses = [path.project(projectId), ...views.map((v) => path.view(projectId, v.id))]
  // Arrows can come faster than the page is drawn, so this does not ask which pill is open. That of a new view has no address.
  const openAt = (at: number) => addresses[at] && void navigate(addresses[at])
  return (
    <div className="tabs-scroll" ref={row}>
      <div className="ptabs" role="tablist" aria-label="Views" onKeyDown={(e) => onArrows(e, openAt)}>
        <Pill on={onOf(null)} onOpen={() => void navigate(path.project(projectId))}>
          All issues
        </Pill>
        {views.map((v) => (
          <Pill key={v.id} on={onOf(v.id)} viewId={v.id} onOpen={() => void navigate(path.view(projectId, v.id))}>
            {onOf(v.id) && form?.mode === 'edit' ? form.name || v.name : v.name}
          </Pill>
        ))}
        {naming ? (
          <Pill on onOpen={() => {}}>
            {form.name.trim() || 'New view'}
          </Pill>
        ) : (
          <button className="ptab-add" aria-label="New view" data-tip="New view" {...{ [FORM_OPENER_ATTR]: 'add' }} onClick={() => openNewForm(page, 'add')}>
            <Icon name="plus" size="sm" />
          </button>
        )}
      </div>
    </div>
  )
}

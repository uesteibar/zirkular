import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { useLocation, useNavigate } from 'react-router'
import { useReplica } from '../replica/store'
import type { Issue, Member, Project } from '../replica/types'
import { useSession } from '../session'
import { Icon, StatusIcon } from '../ui/icons'
import { AvById, Av } from '../ui/people'
import { ProjectIcon } from '../ui/ProjectIcon'
import { usePhone, useUi } from '../ui/state'
import { onEscapeWhenTop, useEscapeLayer } from '../ui/useEscape'
import { paletteResults, paletteSections, selectedAt, type Command, type PaletteSection, type ViewRow, type WaitingRow } from './paletteItems'
import { roleLine } from './roles'
import { issueAt, path, projectAt } from './routes'
import { useWorkspace } from './workspaces'
import { startEditing } from '../editor/editing'
import { openNewEpic } from './epics'
import { startSubIssue } from '../views/issue/SubIssues'
import { removeIssue } from '../views/removeIssue'
import { requestNewIssue } from './Topbar'
import { useInboxTotals } from '../views/inbox/SegmentBar'

type Entry = { key: string; run: () => void; node: ReactNode; waiting?: boolean }

/** One row of the list. Hovering a row that is not selected selects it. */
function PaletteRow({ entry, selected, onHover }: { entry: Entry; selected: boolean; onHover: () => void }) {
  return (
    <div
      className={'pal-item' + (entry.waiting ? ' waiting' : '') + (selected ? ' on' : '')}
      onMouseMove={() => {
        if (!selected) onHover()
      }}
      onClick={entry.run}
    >
      {entry.node}
    </div>
  )
}

/** The project the palette acts on: the one this page is in, or else the one of the open issue. */
function projectOfPlace(here: string, openIssue: string | null) {
  return projectAt(here) ?? (openIssue ? useReplica.getState().view.issues[openIssue]?.project_id : null) ?? null
}

/** ⌘K. The input is never re-rendered while typing: only the list below it is. */
export function Palette() {
  const navigate = useNavigate()
  const here = useLocation().pathname
  const openIssue = issueAt(here)
  const projectId = projectOfPlace(here, openIssue)
  const close = () => useUi.getState().setPalette(false)
  const isTop = useEscapeLayer()
  const view = useReplica((s) => s.view)
  const workspace = useWorkspace()
  const [query, setQuery] = useState('')
  /** The key of the selected row, not its place: rows that arrive or leave keep the highlight where it was. */
  const [sel, setSel] = useState<string | null>(null)
  const listRef = useRef<HTMLDivElement>(null)

  const memberId = useSession((s) => s.member?.id)
  const { decisions, mentions } = useInboxTotals()
  const phone = usePhone()

  const results = useMemo(
    () => paletteResults(view, query, openIssue, projectId, memberId, { decisions, mentions }, phone),
    [view, query, openIssue, projectId, memberId, decisions, mentions, phone],
  )

  const go = (to: string) => {
    close()
    void navigate(to)
  }
  const runCommand = (c: Command) => {
    close()
    if (c.id === 'daily') useUi.getState().showDaily()
    if (c.to) void navigate(c.to())
    else if (c.id === 'delete-issue' && openIssue) removeIssue(openIssue, navigate)
    else if (c.id === 'add-sub-issue' && openIssue) startSubIssue(openIssue)
    else if (c.id === 'edit-title') startEditing('title')
    else if (c.id === 'edit-description') startEditing('description')
    else if (c.id === 'create-epic' && projectId) openNewEpic({ projectId, anchor: document.querySelector('[data-act="new-epic"], .crumb-more') })
    else if (c.id === 'new-project') useUi.getState().setNewProject(true)
    else if (c.id === 'connect') useUi.getState().setConnect(true)
    else if (c.id === 'shortcuts') useUi.getState().setShortcuts(true)
    else requestNewIssue()
  }

  const waitingEntry = (w: WaitingRow): Entry => ({
    key: w.key,
    run: () => go(w.to),
    waiting: true,
    node: (
      <>
        <i className="ib-dot" aria-hidden />
        <span>{w.label}</span>
      </>
    ),
  })
  const commandEntry = (c: Command): Entry => ({
    key: c.id,
    run: () => runCommand(c),
    node: (
      <>
        <Icon name={c.icon} />
        <span>{c.label}</span>
        {c.hint && <span className="pal-hint">{c.hint}</span>}
      </>
    ),
  })
  const projectEntry = (p: Project): Entry => ({
    key: p.id,
    run: () => go(path.project(p.id)),
    node: (
      <>
        <ProjectIcon id={p.id} />
        <span className="r-title">
          <span>{p.name}</span>
        </span>
        <span className="key">{p.key}</span>
      </>
    ),
  })
  const viewEntry = ({ view: v, project }: ViewRow): Entry => ({
    key: `view-${v.id}`,
    run: () => go(path.view(project.id, v.id)),
    node: (
      <>
        <ProjectIcon id={project.id} />
        <span className="r-title pal-view">
          <span className="muted">{project.name}</span>
          <span className="muted">›</span>
          <span>{v.name}</span>
        </span>
      </>
    ),
  })
  const issueEntry = (i: Issue): Entry => ({
    key: i.key,
    run: () => go(path.issue(i.key)),
    node: (
      <>
        <StatusIcon status={i.status} />
        <span className="key">{i.key}</span>
        <span className="r-title">
          <span>{i.title}</span>
        </span>
        <AvById id={i.assignee_id} />
      </>
    ),
  })
  const memberEntry = (m: Member): Entry => ({
    key: m.id,
    run: () => go(path.member(m.id)),
    node: (
      <>
        <Av member={m} />
        <span>{m.name}</span>
        <span className="muted" style={{ marginLeft: 'auto' }}>
          {roleLine(workspace, m)}
        </span>
      </>
    ),
  })
  const entriesOf = (s: PaletteSection): Entry[] => {
    switch (s.title) {
      case 'Waiting for you':
        return s.items.map(waitingEntry)
      case 'Commands':
        return s.items.map(commandEntry)
      case 'Projects':
        return s.items.map(projectEntry)
      case 'Views':
        return s.items.map(viewEntry)
      case 'Issues':
        return s.items.map(issueEntry)
      case 'Members':
        return s.items.map(memberEntry)
    }
  }
  const sections = paletteSections(results).map((s) => ({ title: s.title, entries: entriesOf(s) }))
  const flat = sections.flatMap((s) => s.entries)
  const at = selectedAt(flat.map((entry) => entry.key), sel)
  const current = flat[at]

  useEffect(() => {
    listRef.current?.querySelector('.pal-item.on')?.scrollIntoView({ block: 'nearest' })
  }, [at, query])

  const onEscape = onEscapeWhenTop(isTop, (e: React.KeyboardEvent) => {
    e.preventDefault()
    // The palette is gone by the time the key reaches the document: the dialog under it must not get it.
    e.stopPropagation()
    close()
  })
  const onKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === 'Escape') {
      onEscape(e)
    } else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault()
      const step = e.key === 'ArrowDown' ? 1 : -1
      const next = flat[(at + step + flat.length) % Math.max(1, flat.length)]
      if (next) setSel(next.key)
    } else if (e.key === 'Enter') {
      e.preventDefault()
      flat[at]?.run()
    }
  }

  return (
    <>
      <div className="scrim" onClick={close} />
      <div className="palette" role="dialog" aria-modal="true" aria-label="Search" onKeyDown={onKeyDown}>
        <div className="palette-in">
          <Icon name="search" />
          <input
            id="pal-q"
            autoFocus
            autoComplete="off"
            placeholder="Search or run a command"
            defaultValue=""
            onChange={(e) => {
              setQuery(e.target.value)
              setSel(null)
            }}
          />
        </div>
        <div className="pal-list" ref={listRef}>
          {sections.length ? (
            sections.map((s) => (
              <div key={s.title}>
                <div className="pal-sec">{s.title}</div>
                {s.entries.map((entry) => (
                  <PaletteRow key={entry.key} entry={entry} selected={entry === current} onHover={() => setSel(entry.key)} />
                ))}
              </div>
            ))
          ) : (
            <div className="list-foot">No matches.</div>
          )}
        </div>
        <div className="pal-foot">
          <span>
            <kbd>↑</kbd>
            <kbd>↓</kbd> move
          </span>
          <span>
            <kbd>↵</kbd> open
          </span>
          <span>
            <kbd>esc</kbd> close
          </span>
        </div>
      </div>
    </>
  )
}

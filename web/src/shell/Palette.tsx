import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { useLocation, useNavigate } from 'react-router'
import { useReplica } from '../replica/store'
import type { Issue, Member, Project } from '../replica/types'
import { useSession } from '../session'
import { Icon, StatusIcon } from '../ui/icons'
import { AvById, Av } from '../ui/people'
import { ProjectIcon } from '../ui/ProjectIcon'
import { useUi } from '../ui/state'
import { paletteResults, paletteSections, type Command, type PaletteSection } from './paletteItems'
import { roleLine } from './roles'
import { issueAt, path, projectAt } from './routes'
import { useWorkspace } from './workspaces'
import { startEditing } from '../editor/editing'
import { openNewEpic } from './epics'
import { startSubIssue } from '../views/issue/SubIssues'
import { removeIssue } from '../views/removeIssue'
import { requestNewIssue } from './Topbar'

type Entry = { key: string; run: () => void; node: ReactNode }

/** ⌘K. The input is never re-rendered while typing: only the list below it is. */
export function Palette() {
  const navigate = useNavigate()
  const here = useLocation().pathname
  const openIssue = issueAt(here)
  const projectId = projectAt(here) ?? (openIssue ? useReplica.getState().view.issues[openIssue]?.project_id : null) ?? null
  const close = () => useUi.getState().setPalette(false)
  const view = useReplica((s) => s.view)
  const workspace = useWorkspace()
  const [query, setQuery] = useState('')
  const [sel, setSel] = useState(0)
  const listRef = useRef<HTMLDivElement>(null)

  const memberId = useSession((s) => s.member?.id)

  const results = useMemo(() => paletteResults(view, query, openIssue, projectId, memberId), [view, query, openIssue, projectId, memberId])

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
    else requestNewIssue()
  }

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
      case 'Commands':
        return s.items.map(commandEntry)
      case 'Projects':
        return s.items.map(projectEntry)
      case 'Issues':
        return s.items.map(issueEntry)
      case 'Members':
        return s.items.map(memberEntry)
    }
  }
  const sections = paletteSections(results).map((s) => ({ title: s.title, entries: entriesOf(s) }))
  const flat = sections.flatMap((s) => s.entries)
  const at = Math.min(sel, Math.max(0, flat.length - 1))

  useEffect(() => {
    listRef.current?.querySelector('.pal-item.on')?.scrollIntoView({ block: 'nearest' })
  }, [at, query])

  const onKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === 'Escape') {
      e.preventDefault()
      close()
    } else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault()
      const step = e.key === 'ArrowDown' ? 1 : -1
      setSel((at + step + flat.length) % Math.max(1, flat.length))
    } else if (e.key === 'Enter') {
      e.preventDefault()
      flat[at]?.run()
    }
  }

  let n = 0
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
              setSel(0)
            }}
          />
        </div>
        <div className="pal-list" ref={listRef}>
          {sections.length ? (
            sections.map((s) => (
              <div key={s.title}>
                <div className="pal-sec">{s.title}</div>
                {s.entries.map((entry) => {
                  const k = n++
                  return (
                    <div
                      key={entry.key}
                      className={'pal-item' + (k === at ? ' on' : '')}
                      onMouseMove={() => k !== at && setSel(k)}
                      onClick={entry.run}
                    >
                      {entry.node}
                    </div>
                  )
                })}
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

import { Link, NavLink, useLocation, useNavigate, matchPath } from 'react-router'
import { openMenu } from '../ui/menu'
import { DEFAULT_TAB, tabAt, type Tab } from './tabs'
import { useReplica } from '../replica/store'
import { projectEpics, sortedProjects } from '../replica/select'
import { pendingRowCount } from '../views/requestGroups'
import { useSession } from '../session'
import { Chevron, Icon, Mark } from '../ui/icons'
import { AvById } from '../ui/people'
import { useUi } from '../ui/state'
import { path } from './routes'
import { requestNewIssue } from './Topbar'
import { useEffect, useRef, useState } from 'react'
import { api } from '../api'
import { renameProject } from '../replica/actions'
import type { Epic, Project } from '../replica/types'
import { useEpicUi } from './epics'
import { EpicRenameRow, openEpicMenu } from './EpicUi'
import { openProjectMenu, useRowMenu } from './projectMenu'

/** A counter that nudges whenever its number changes. */
export function Count({ n }: { n: number }) {
  const ref = useRef<HTMLSpanElement>(null)
  const first = useRef(true)
  useEffect(() => {
    if (first.current) {
      first.current = false
      return
    }
    const el = ref.current
    if (!el) return
    el.classList.remove('bump')
    void el.offsetWidth
    el.classList.add('bump')
  }, [n])
  return n ? (
    <span ref={ref} className="count">
      {n}
    </span>
  ) : null
}

export function useInboxCount() {
  const me = useSession((s) => s.member!.id)
  // One row per issue group, as the inbox list shows it.
  return useReplica((s) => pendingRowCount(Object.values(s.view.requests), me))
}

/** The running build, quiet: short SHA at the foot of the sidebar. */
function BuildLine() {
  const [v, setV] = useState<{ sha: string; built_at: string } | null>(null)
  useEffect(() => {
    api.version().then(setV, () => {})
  }, [])
  // The line keeps its height before the version arrives, so the user row does not move.
  return (
    <div className="build-line" title={v ? `Built ${v.built_at}` : undefined}>
      {v?.sha ?? '\u00a0'}
    </div>
  )
}

const ACCOUNT_PROFILE = 'profile'
const ACCOUNT_SIGN_OUT = 'sign-out'

/** The user row opens a small menu: Profile, Sign out. */
function AccountButton({ active }: { active: boolean }) {
  const me = useSession((s) => s.member!)
  const navigate = useNavigate()
  const open = (anchor: Element) =>
    openMenu(anchor, {
      sig: 'account',
      kind: 'pick',
      title: me.name,
      search: false,
      items: [
        { id: ACCOUNT_PROFILE, label: 'Profile', lead: <Icon name="user-round" size="sm" /> },
        { id: ACCOUNT_SIGN_OUT, label: 'Sign out', lead: <Icon name="log-out" size="sm" /> },
      ],
      selected: () => [],
      onPick: (id) => {
        if (id === ACCOUNT_PROFILE) void navigate(path.member(me.id))
        else void useSession.getState().logout()
      },
    })
  return (
    <button className={'nav-item account' + (active ? ' on' : '')} aria-haspopup="menu" onClick={(e) => open(e.currentTarget)}>
      <AvById id={me.id} />
      <span>{me.name}</span>
      <span className="end">
        <Icon name="chevron-down" size="sm" />
      </span>
    </button>
  )
}

export function Sidebar() {
  const me = useSession((s) => s.member!)
  const view = useReplica((s) => s.view)
  const { pathname } = useLocation()
  const { projOpen, toggleProject, setPalette } = useUi()
  const inbox = useInboxCount()
  const on = (p: string, end = false) => !!matchPath({ path: p, end }, pathname)
  const cls = (active: boolean, extra = '') => `nav-item${extra}${active ? ' on' : ''}`

  return (
    <aside className="side" aria-label="Navigation">
      <div className="ws">
        <span className="mark">
          <Mark />
        </span>
        <span className="ws-name">Zirkular</span>
        <button className="icon-btn" onClick={() => requestNewIssue()} title="New issue (C)" aria-label="New issue">
          <Icon name="plus" />
        </button>
      </div>
      <button className="nav-item" onClick={() => setPalette(true)}>
        <Icon name="search" />
        <span>Search</span>
        <span className="end">
          <kbd>⌘K</kbd>
        </span>
      </button>
      <Link className={cls(on('/inbox'))} to={path.inbox()}>
        <Icon name="inbox" />
        <span>Inbox</span>
        <span className="end">
          <Count n={inbox} />
        </span>
      </Link>
      <Link className={cls(on(path.my))} to={path.my}>
        <Icon name="user-round" />
        <span>My issues</span>
      </Link>
      <div className="side-sec">
        <Link className={'side-sec-link' + (on(path.projects, true) ? ' on' : '')} to={path.projects}>
          Projects
        </Link>
        <button
          className="icon-btn sec-add"
          onClick={() => useUi.getState().setNewProject(true)}
          title="New project"
          aria-label="New project"
        >
          <Icon name="plus" size="sm" />
        </button>
      </div>
      {sortedProjects(view).map((p, k) => {
        // Like the prototype: the first project starts open.
        const open = projOpen[p.id] ?? k === 0
        return (
          <div key={p.id} style={{ display: 'contents' }}>
            <ProjectRow project={p} open={open} active={on(path.project(p.id), true)} onToggle={() => toggleProject(p.id)} />
            {open &&
              projectEpics(view, p.id).map((e) => <EpicRow key={e.id} epic={e} active={on(path.project(p.id, e.id), true)} />)}
          </div>
        )
      })}
      <div className="side-sec">Workspace</div>
      <NavLink className={cls(on('/members') || (on('/member/:id') && !on(path.member(me.id))))} to={path.members}>
        <Icon name="users" />
        <span>Members</span>
      </NavLink>
      <div className="side-foot">
        <AccountButton active={on(path.member(me.id))} />
        <BuildLine />
      </div>
    </aside>
  )
}

/** A sidebar epic: a hover `…` or a right-click for Rename and Delete epic…. */
function EpicRow({ epic: e, active }: { epic: Epic; active: boolean }) {
  const renaming = useEpicUi((s) => s.renaming === e.id)
  const menu = useRowMenu(e.id, (id, anchor) => openEpicMenu(id, anchor, 'row'))
  if (renaming) return <EpicRenameRow epic={e} />
  return (
    <div className="nav-row" {...menu}>
      <Link className={`nav-item sub${active ? ' on' : ''}`} to={path.project(e.project_id, e.id)}>
        <Icon name="layers" size="sm" />
        <span className="nav-name">{e.name}</span>
      </Link>
      <button className="row-more" aria-label={`${e.name} menu`} onClick={(ev) => openEpicMenu(e.id, ev.currentTarget, 'row')}>
        <Icon name="ellipsis" size="sm" />
      </button>
    </div>
  )
}

function ProjectRow({
  project: p,
  open,
  active,
  onToggle,
}: {
  project: Project
  open: boolean
  active: boolean
  onToggle: () => void
}) {
  const renaming = useUi((s) => s.renaming === p.id)
  const menu = useRowMenu(p.id)
  if (renaming) return <RenameRow project={p} />
  return (
    <div className="nav-row" {...menu}>
      <Link className={`nav-item${active ? ' on' : ''}`} to={path.project(p.id)}>
        <span
          style={{ display: 'contents' }}
          onClick={(e) => {
            e.preventDefault()
            e.stopPropagation()
            onToggle()
          }}
        >
          <Chevron open={open} />
        </span>
        <Icon name="box" />
        <span className="nav-name">{p.name}</span>
      </Link>
      <button className="row-more" aria-label={`${p.name} menu`} onClick={(e) => openProjectMenu(p.id, e.currentTarget)}>
        <Icon name="ellipsis" size="sm" />
      </button>
    </div>
  )
}

/** The name of the row becomes an input: Enter saves, Escape or leaving cancels. */
function RenameRow({ project: p }: { project: Project }) {
  const input = useRef<HTMLInputElement>(null)
  const done = useRef(false)
  useEffect(() => {
    input.current?.focus()
    input.current?.select()
  }, [])
  const finish = (save: boolean) => {
    if (done.current) return
    done.current = true
    useUi.getState().setRenaming(null)
    if (save) void renameProject(p.id, input.current?.value ?? '')
  }
  return (
    <div className="nav-item renaming">
      <span style={{ width: 14 }} />
      <Icon name="box" />
      <input
        ref={input}
        className="rename-in"
        defaultValue={p.name}
        aria-label="Project name"
        autoComplete="off"
        onKeyDown={(e) => {
          if (e.key === 'Enter') finish(true)
          else if (e.key === 'Escape') finish(false)
        }}
        onBlur={() => finish(false)}
      />
    </div>
  )
}

export function Tabbar() {
  const { pathname } = useLocation()
  const inbox = useInboxCount()
  // An issue belongs to the tab the user came from; opened from nowhere, to Projects.
  const origin = useRef<Tab>(DEFAULT_TAB)
  const here = tabAt(pathname)
  if (here) origin.current = here
  const current = here ?? origin.current
  const tab = (id: Tab, to: string, icon: string, label: string, extra?: React.ReactNode) => (
    <Link className={'tab' + (current === id ? ' on' : '')} to={to}>
      <Icon name={icon} />
      {extra}
      <span>{label}</span>
    </Link>
  )
  return (
    <nav className="tabbar" aria-label="Sections">
      {tab('inbox', path.inbox(), 'inbox', 'Inbox', <Count n={inbox} />)}
      {tab('my', path.my, 'user-round', 'My issues')}
      {tab('projects', path.projects, 'box', 'Projects')}
      {tab('members', path.members, 'users', 'Members')}
    </nav>
  )
}

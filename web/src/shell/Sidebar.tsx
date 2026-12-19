import { Link, NavLink, useLocation, useNavigate, matchPath } from 'react-router'
import { openMenu } from '../ui/menu'
import { DEFAULT_TAB, tabAt, type Tab } from './tabs'
import { useReplica } from '../replica/store'
import { archivedEpics, everyEpic, projectEpics, sortedProjects } from '../replica/select'
import { pendingRowCount } from '../views/requestGroups'
import { unreadCount } from '../views/inbox/rows'
import { useInbox } from '../views/inbox/store'
import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { AvById } from '../ui/people'
import { useUi } from '../ui/state'
import { NavCaret } from './NavCaret'
import { path } from './routes'
import { requestNewIssue } from './Topbar'
import { useEffect, useRef, useState } from 'react'
import { api } from '../api'
import { renameProject } from '../replica/actions'
import type { Epic, Project } from '../replica/types'
import { useEpicUi } from './epics'
import { EpicRenameRow, openEpicMenu } from './EpicUi'
import { openProjectMenu, useRowMenu } from './projectMenu'
import { personalProject } from '../replica/personal'
import { PersonalProjectRow } from './personalProject'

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

export function useDecisionsCount() {
  const me = useSession((s) => s.member!.id)
  // One row per issue group, as the Decisions list shows it.
  return useReplica((s) => pendingRowCount(Object.values(s.view.requests), me))
}

/** Unread rows of my Inbox. */
const useInboxCount = () => useInbox((s) => unreadCount(s.rows))

type Build = { sha: string; built_at: string }

/** The running build; the user menu shows it as its last line. */
function useBuild() {
  const [v, setV] = useState<Build | null>(null)
  useEffect(() => {
    api.version().then(setV, () => {})
  }, [])
  return v
}

const ACCOUNT_PROFILE = 'profile'
const ACCOUNT_SIGN_OUT = 'sign-out'
const ACCOUNT_BUILD = 'build'
const WORKSPACE_NAME = 'Zirkular'
const WS_MEMBERS = 'members'
const WS_INVITE = 'invite'
const WS_CONNECT = 'connect'
const WS_NEW_PROJECT = 'new-project'
const SECTION_PROJECTS = 'projects'
const SECTION_WORKSPACE = 'workspace'

/** The user row opens a small menu: Profile, Sign out, and the running build. */
function AccountButton({ active }: { active: boolean }) {
  const me = useSession((s) => s.member!)
  const navigate = useNavigate()
  const build = useBuild()
  const open = (anchor: Element) =>
    openMenu(anchor, {
      sig: 'account',
      kind: 'pick',
      title: me.name,
      search: false,
      items: [
        { id: ACCOUNT_PROFILE, label: 'Profile', lead: <Icon name="user-round" size="sm" /> },
        { id: ACCOUNT_SIGN_OUT, label: 'Sign out', lead: <Icon name="log-out" size="sm" /> },
        ...(build
          ? [{ id: ACCOUNT_BUILD, label: `Build ${build.sha}`, group: 'Version', disabled: true, reason: `Built ${build.built_at}` }]
          : []),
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

/** The workspace name with its initials chip; it opens the workspace menu. */
function WorkspaceButton() {
  const navigate = useNavigate()
  const open = (anchor: Element) =>
    openMenu(anchor, {
      sig: 'workspace',
      kind: 'pick',
      title: WORKSPACE_NAME,
      search: false,
      items: [
        { id: WS_MEMBERS, label: 'Members', lead: <Icon name="users" size="sm" /> },
        { id: WS_INVITE, label: 'Invite a human', lead: <Icon name="plus" size="sm" /> },
        { id: WS_CONNECT, label: 'Connect an agent', lead: <Icon name="plug" size="sm" /> },
        { id: WS_NEW_PROJECT, label: 'New project', lead: <Icon name="box" size="sm" /> },
      ],
      selected: () => [],
      onPick: (id) => {
        const ui = useUi.getState()
        if (id === WS_MEMBERS) void navigate(path.members)
        else if (id === WS_INVITE) ui.setInvite(true)
        else if (id === WS_CONNECT) ui.setConnect(true)
        else ui.setNewProject(true)
      },
    })
  return (
    <button className="ws-btn" aria-haspopup="menu" onClick={(e) => open(e.currentTarget)}>
      <span className="ws-chip" aria-hidden="true">
        {WORKSPACE_NAME.slice(0, 1)}
      </span>
      <span className="ws-name">{WORKSPACE_NAME}</span>
      <Icon name="chevron-down" size="sm" />
    </button>
  )
}

/** A section header that folds its section: the caret turns up while folded. */
function SectionToggle({ id, children }: { id: string; children: React.ReactNode }) {
  const closed = useUi((s) => !!s.sectionsClosed[id])
  return (
    <>
      {children}
      <button
        className="sec-fold"
        aria-expanded={!closed}
        aria-label={(closed ? 'Expand ' : 'Collapse ') + id}
        onClick={() => useUi.getState().toggleSection(id)}
      >
        <Icon name="chevron-down" size="sm" className={'sec-caret' + (closed ? ' closed' : '')} />
      </button>
    </>
  )
}

export function Sidebar() {
  const me = useSession((s) => s.member!)
  const view = useReplica((s) => s.view)
  const { pathname } = useLocation()
  const { projOpen, toggleProject, setPalette, sectionsClosed } = useUi()
  const decisions = useDecisionsCount()
  const inbox = useInboxCount()
  const on = (p: string, end = false) => !!matchPath({ path: p, end }, pathname)
  const personal = personalProject(view.projects, me.id)
  const shared = sortedProjects(view).filter((p) => p.id !== personal?.id)
  const cls = (active: boolean, extra = '') => `nav-item${extra}${active ? ' on' : ''}`

  return (
    <aside className="side" aria-label="Navigation">
      <div className="ws">
        <WorkspaceButton />
        <button className="icon-btn ghost" onClick={() => setPalette(true)} data-tip="Search  ⌘K" aria-label="Search">
          <Icon name="search" />
        </button>
        <button className="icon-btn ghost" onClick={() => requestNewIssue()} data-tip="New issue  C" aria-label="New issue">
          <Icon name="square-pen" />
        </button>
      </div>
      <Link className={cls(on(path.decisions()))} to={path.decisions()}>
        <Icon name="split" />
        <span>Decisions</span>
        <span className="end">
          <Count n={decisions} />
        </span>
      </Link>
      <Link className={cls(on(path.inbox()))} to={path.inbox()}>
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
      <Link className={cls(on(path.all))} to={path.all}>
        <Icon name="kanban" />
        <span>All projects</span>
      </Link>
      <div className="side-sec">
        <SectionToggle id={SECTION_PROJECTS}>
          <Link className={'side-sec-link' + (on(path.projects, true) ? ' on' : '')} to={path.projects}>
            Projects
          </Link>
        </SectionToggle>
        <button
          className="icon-btn sec-add"
          onClick={() => useUi.getState().setNewProject(true)}
          title="New project"
          aria-label="New project"
        >
          <Icon name="plus" size="sm" />
        </button>
      </div>
      {!sectionsClosed[SECTION_PROJECTS] && (
        <>
          {personal && (
            <>
              <PersonalGroup project={personal} />
              {shared.length > 0 && <div className="side-div" role="separator" />}
            </>
          )}
          {shared.map((p, k) => {
            // Until the user folds one: the project on screen is open, or the first when none is.
            const current = on(path.project(p.id), true)
            const open = projOpen[p.id] ?? (current || (k === 0 && !shared.some((q) => on(path.project(q.id), true))))
            return (
              <div key={p.id} style={{ display: 'contents' }}>
                <ProjectRow project={p} open={open} active={current} onToggle={() => toggleProject(p.id, open)} />
                {open && (
                  <>
                    {projectEpics(view, p.id).map((e) => <EpicRow key={e.id} epic={e} active={on(path.project(p.id, e.id), true)} />)}
                    <ArchivedRow projectId={p.id} active={on(path.archivedEpics(p.id), true)} />
                  </>
                )}
              </div>
            )
          })}
        </>
      )}
      <div className="side-sec">
        <SectionToggle id={SECTION_WORKSPACE}>Workspace</SectionToggle>
      </div>
      {!sectionsClosed[SECTION_WORKSPACE] && (
        <NavLink className={cls(on('/members') || (on('/member/:id') && !on(path.member(me.id))))} to={path.members}>
          <Icon name="users" />
          <span>Members</span>
        </NavLink>
      )}
      <div className="side-foot">
        <AccountButton active={on(path.member(me.id))} />
      </div>
    </aside>
  )
}

/** The personal project and its epics, ahead of the shared projects. Open by default, since it is the first place the owner works. */
function PersonalGroup({ project }: { project: Project }) {
  const view = useReplica((s) => s.view)
  const { pathname } = useLocation()
  const { projOpen, toggleProject } = useUi()
  const open = projOpen[project.id] ?? true
  return (
    <>
      <PersonalProjectRow project={project} open={open} onToggle={() => toggleProject(project.id, open)} />
      {open && (
        <>
          {projectEpics(view, project.id).map((e) => (
            <EpicRow key={e.id} epic={e} active={!!matchPath({ path: path.project(project.id, e.id), end: true }, pathname)} />
          ))}
          <ArchivedRow projectId={project.id} active={!!matchPath({ path: path.archivedEpics(project.id), end: true }, pathname)} />
        </>
      )}
    </>
  )
}

/** "Archived epics (N)" under a project, only while there are some. It opens the plain list. */
function ArchivedRow({ projectId, active }: { projectId: string; active: boolean }) {
  const count = useReplica((s) => archivedEpics(s.view, projectId).length)
  if (!count) return null
  return (
    <div className="nav-row">
      <Link className={`nav-item sub${active ? ' on' : ''}`} to={path.archivedEpics(projectId)}>
        <Icon name="archive" size="sm" />
        <span className="nav-name">Archived epics ({count})</span>
      </Link>
    </div>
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
  const hasEpics = useReplica((s) => everyEpic(s.view, p.id).length > 0)
  const menu = useRowMenu(p.id)
  if (renaming) return <RenameRow project={p} />
  return (
    <div className="nav-row" {...menu}>
      <Link className={`nav-item${active ? ' on' : ''}`} to={path.project(p.id)}>
        <Icon name="box" />
        <span className="nav-name">{p.name}</span>
        {hasEpics && <NavCaret open={open} onToggle={onToggle} />}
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
  const decisions = useDecisionsCount()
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
      {tab('decisions', path.decisions(), 'split', 'Decisions', <Count n={decisions} />)}
      {tab('inbox', path.inbox(), 'inbox', 'Inbox', <Count n={inbox} />)}
      {tab('my', path.my, 'user-round', 'My issues')}
      {tab('projects', path.projects, 'box', 'Projects')}
      {tab('members', path.members, 'users', 'Members')}
    </nav>
  )
}

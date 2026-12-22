import { Link, NavLink, useLocation, useNavigate, matchPath } from 'react-router'
import { openMenu } from '../ui/menu'
import { DEFAULT_TAB, tabAt, type Tab } from './tabs'
import { useReplica } from '../replica/store'
import { sortedProjects } from '../replica/select'
import { useInboxTotals } from '../views/inbox/SegmentBar'
import { inboxBadge, segmentPath } from './inboxNav'
import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { ProjectIcon } from '../ui/ProjectIcon'
import { ProjectIconButton } from './IconPicker'
import { AvById } from '../ui/people'
import { useUi } from '../ui/state'
import { path, ROUTE } from './routes'
import { requestNewIssue } from './Topbar'
import { useEffect, useRef, useState } from 'react'
import { api } from '../api'
import { renameProject } from '../replica/actions'
import type { Project } from '../replica/types'
import { openProjectMenu, useRowMenu } from './projectMenu'
import { personalProject } from '../replica/personal'
import { PersonalProjectRow } from './personalProject'
import { SidebarHandle } from './SidebarHandle'
import { MoreTab } from './MoreTab'
import { railTip } from './railTip'
import { WorkspaceButton } from './WorkspaceSwitcher'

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

/** The Inbox in the sidebar and in the tab bar: where it opens, its badge and its name for a screen reader. */
function useInboxNav() {
  const { decisions, mentions } = useInboxTotals()
  const segment = useUi((s) => s.inboxSegment)
  return { to: segmentPath(segment), ...inboxBadge(decisions, mentions) }
}

function Badge({ count, dot }: { count: number; dot: boolean }) {
  return dot ? <i className="ib-dot" aria-hidden /> : <Count n={count} />
}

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
const SECTION_PROJECTS = 'projects'
const SECTION_WORKSPACE = 'workspace'

/** The user row opens a small menu: Profile, Sign out, and the running build. */
function AccountButton({ active }: { active: boolean }) {
  const me = useSession((s) => s.member!)
  const navigate = useNavigate()
  const build = useBuild()
  const rail = useUi((s) => s.sideRail)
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
    <button className={'nav-item account' + (active ? ' on' : '')} aria-haspopup="menu" onClick={(e) => open(e.currentTarget)} {...railTip(rail, me.name)}>
      <AvById id={me.id} />
      <span className="nav-label">{me.name}</span>
      <span className="end">
        <Icon name="chevron-down" size="sm" />
      </span>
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
  const setPalette = useUi((s) => s.setPalette)
  const toggleSideRail = useUi((s) => s.toggleSideRail)
  const sectionsClosed = useUi((s) => s.sectionsClosed)
  const rail = useUi((s) => s.sideRail)
  const inbox = useInboxNav()
  const on = (p: string, end = false) => !!matchPath({ path: p, end }, pathname)
  const personal = personalProject(view.projects, me.id)
  const shared = sortedProjects(view).filter((p) => p.id !== personal?.id)
  const cls = (active: boolean, extra = '') => `nav-item${extra}${active ? ' on' : ''}`

  return (
    <>
      <aside className="side" aria-label="Navigation">
        <div className="ws">
          <WorkspaceButton />
          <div className="ws-acts">
            <button className="icon-btn ghost" onClick={() => setPalette(true)} data-tip="Search  ⌘K" aria-label="Search">
              <Icon name="search" />
            </button>
            <button className="icon-btn ghost" onClick={() => requestNewIssue()} data-tip="New issue  C" aria-label="New issue">
              <Icon name="square-pen" />
            </button>
            <button className="icon-btn ghost" onClick={toggleSideRail} data-tip="Collapse sidebar  [" aria-label="Collapse sidebar">
              <Icon name="panel-left" />
            </button>
          </div>
          {/* In the rail this one floats on its right edge, shown while the chip is pointed at or focused. */}
          <button className="rail-expand" onClick={toggleSideRail} data-tip="Expand sidebar  [" data-tip-side="right" aria-label="Expand sidebar">
            <Icon name="panel-left" size="sm" />
          </button>
        </div>
        <Link
          className={cls(on(path.decisions()) || on(path.inbox()), inbox.count || inbox.dot ? ' has-count' : '')}
          to={inbox.to}
          aria-label={inbox.name}
          {...railTip(rail, 'Inbox', inbox.count)}
        >
          <Icon name="inbox" />
          <span className="nav-label">Inbox</span>
          <span className="end">
            <Badge count={inbox.count} dot={inbox.dot} />
          </span>
        </Link>
        <Link className={cls(on(path.pulse))} to={path.pulse} {...railTip(rail, 'Pulse')}>
          <Icon name="activity" />
          <span className="nav-label">Pulse</span>
        </Link>
        <Link className={cls(on(path.my))} to={path.my} {...railTip(rail, 'My issues')}>
          <Icon name="user-round" />
          <span className="nav-label">My issues</span>
        </Link>
        <Link className={cls(on(path.all))} to={path.all} {...railTip(rail, 'All projects')}>
          <Icon name="kanban" />
          <span className="nav-label">All projects</span>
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
                <PersonalProjectRow project={personal} />
                {shared.length > 0 && <div className="side-div" role="separator" />}
              </>
            )}
            {shared.map((p) => (
              <ProjectRow key={p.id} project={p} active={on(path.project(p.id), true)} />
            ))}
          </>
        )}
        <div className="side-sec">
          <SectionToggle id={SECTION_WORKSPACE}>
            <span className="side-sec-label">Workspace</span>
          </SectionToggle>
        </div>
        {!sectionsClosed[SECTION_WORKSPACE] && (
          <NavLink className={cls(on(ROUTE.members) || (on(ROUTE.member) && !on(path.member(me.id))))} to={path.members} {...railTip(rail, 'Members')}>
            <Icon name="users" />
            <span className="nav-label">Members</span>
          </NavLink>
        )}
        <div className="side-foot">
          <AccountButton active={on(path.member(me.id))} />
        </div>
      </aside>
      <SidebarHandle />
    </>
  )
}

function ProjectRow({ project: p, active }: { project: Project; active: boolean }) {
  const renaming = useUi((s) => s.renaming === p.id)
  const rail = useUi((s) => s.sideRail)
  const menu = useRowMenu(p.id)
  if (renaming) return <RenameRow project={p} />
  return (
    <div className="nav-row" {...menu}>
      <Link className={`nav-item${active ? ' on' : ''}`} to={path.project(p.id)} {...railTip(rail, p.name)}>
        <ProjectIcon id={p.id} />
        <span className="nav-label nav-name">{p.name}</span>
      </Link>
      {/* Over the icon of the row; in the rail the whole chip is the link, the menu has Change icon. */}
      <ProjectIconButton id={p.id} className="row-ico" />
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
      <ProjectIcon id={p.id} />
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
  const inbox = useInboxNav()
  // An issue belongs to the tab the user came from; opened from nowhere, to Projects.
  const origin = useRef<Tab>(DEFAULT_TAB)
  const here = tabAt(pathname)
  if (here) origin.current = here
  const current = here ?? origin.current
  const tab = (id: Tab, to: string, icon: string, label: string, extra?: React.ReactNode, name?: string) => (
    <Link className={'tab' + (current === id ? ' on' : '')} to={to} aria-label={name}>
      <Icon name={icon} />
      {extra}
      <span>{label}</span>
    </Link>
  )
  return (
    <nav className="tabbar" aria-label="Sections">
      {tab('inbox', inbox.to, 'inbox', 'Inbox', <Badge count={inbox.count} dot={inbox.dot} />, inbox.name)}
      {tab('pulse', path.pulse, 'activity', 'Pulse')}
      {tab('my', path.my, 'user-round', 'My issues')}
      {tab('projects', path.projects, 'box', 'Projects')}
      <MoreTab on={current === 'more'} />
    </nav>
  )
}
